package com.apexdm.app

import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Mesin aturan filter adblock murni (tanpa Android) agar bisa diuji di JVM.
 *
 * Mendukung subset sintaks Adblock Plus / uBlock Origin yang dipakai
 * EasyList & EasyPrivacy:
 *  - `||domain^`, `||domain/path`, `||domain^$opsi` (indeks hash per domain,
 *    pencocokan suffix host, bukan scan linear)
 *  - `|http://...` berjangkar awal, pola generik substring/glob (`*`, `^`)
 *    yang diindeks per trigram literal wajibnya
 *  - pengecualian `@@...` (menang atas blokir, kecuali `$important`)
 *  - opsi `$domain=a.com|~b.com`, `$third-party` / `$~third-party`,
 *    `$denyallow=`, `$important`
 *  - kosmetik `##selector`, `domain##selector`, pengecualian `domain#@#selector`
 *  - baris hosts polos (`0.0.0.0 domain` / `domain`)
 *
 * Yang sengaja dilewati dengan aman (dihitung di [skippedRules]):
 * aturan regex `/.../`, kosmetik prosedural `#?#`/`#$#`/`#%#`, selector
 * dengan pseudo-class prosedural atau `:has(`, aturan yang hanya berlaku
 * untuk `$popup`/`$document` (tidak bisa diterapkan ke subresource), dan
 * aturan non-blokir (`$redirect=`, `$csp=`, `$removeparam=`, `$rewrite=`,
 * `$badfilter`, `@@...$generichide`/`$elemhide`/`$document`).
 */
class AdblockCore(val name: String) {

    /** Satu aturan jaringan. [rest] untuk aturan domain adalah sisa pola
     *  setelah domain (mis. "^" atau "/ads/…"), dicocokkan ke path+query.
     *  Untuk aturan generik [rest] adalah pola glob utuh. */
    class NetRule(
        val rest: String,
        val anchoredStart: Boolean,
        val anchoredEnd: Boolean,
        val domainInclude: List<String>?,
        val domainExclude: List<String>?,
        val hostExclude: List<String>?,
        val thirdParty: Boolean?, // true=hanya pihak ketiga, false=hanya pihak pertama
        val important: Boolean,
        // Potongan literal terpanjang pola generik: wajib muncul apa adanya
        // di URL, dipakai sebagai saringan cepat sebelum glob DP.
        val requiredLiteral: String = ""
    ) {
        /** Cap kunjungan pencocokan generik (hindari cek ganda per request). */
        var seenMark: Int = 0
    }

    // Aturan blokir & pengecualian terindeks per domain terdaftar.
    private val domainBlock = HashMap<String, MutableList<NetRule>>()
    private val domainExcept = HashMap<String, MutableList<NetRule>>()
    // Aturan generik terindeks per gram (3-6 char) dari literal terpanjangnya.
    private val genericBlock = HashMap<String, MutableList<NetRule>>()
    private val genericExcept = HashMap<String, MutableList<NetRule>>()
    private val alwaysBlock = ArrayList<NetRule>()
    private val alwaysExcept = ArrayList<NetRule>()
    private val gramLengths = BooleanArray(7) // panjang gram yang benar-benar ada
    private val matchCounter = AtomicInteger(0)

    val genericSelectors = LinkedHashSet<String>()
    private val domainSelectors = HashMap<String, MutableList<String>>()
    private val cosmeticExceptions = HashMap<String, HashSet<String>>()

    var networkRules = 0; private set       // aturan blokir jaringan
    var exceptionRules = 0; private set     // aturan @@ jaringan
    var cosmeticRules = 0; private set      // ## generik + per-domain yang diterima
    var skippedRules = 0; private set       // dilewati aman (regex/prosedural/dll)
    var title: String = ""; private set
    var version: String = ""; private set

    fun totalRules(): Int = networkRules + exceptionRules + cosmeticRules

    // ------------------------------------------------------------- parse

    fun parse(text: String) {
        for (line in text.lineSequence()) parseLine(line)
    }

    fun parseLines(lines: Sequence<String>) {
        for (line in lines) parseLine(line)
    }

    private fun parseLine(raw: String) {
        val line = raw.trim()
        if (line.isEmpty()) return
        if (line.startsWith("!")) {
            if (line.startsWith("! Title:")) title = line.substring(8).trim()
            if (line.startsWith("! Version:")) version = line.substring(10).trim()
            return
        }
        if (line.startsWith("[")) return // header [Adblock Plus 2.0]
        try {
            // Kosmetik prosedural/scriptlet: tidak didukung, lewati aman.
            if (line.contains("#?#") || line.contains("#$#") || line.contains("#%#") ||
                line.contains("#@?#") || line.contains("#@$#")) { skippedRules++; return }
            val excIdx = line.indexOf("#@#")
            if (excIdx >= 0) { parseCosmeticException(line, excIdx); return }
            val cosIdx = line.indexOf("##")
            if (cosIdx >= 0) { parseCosmetic(line, cosIdx); return }
            parseNetwork(line)
        } catch (e: Exception) {
            skippedRules++ // satu baris rusak tidak boleh menggagalkan daftar
        }
    }

    private fun validSelector(sel: String): Boolean {
        if (sel.isEmpty() || sel.length > 512) return false
        if (sel[0] in "+~>") return false
        if (sel.contains('{') || sel.contains('}') || sel.contains('<') ||
            sel.contains("/*") || sel.contains('\n')) return false
        // Satu selector tidak valid membatalkan SELURUH rule CSS gabungan,
        // jadi pseudo prosedural uBO/ABP dan :has( (WebView lama) dibuang.
        val low = sel.lowercase(Locale.US)
        for (bad in BAD_PSEUDOS) if (low.contains(bad)) return false
        return true
    }

    private fun parseCosmetic(line: String, idx: Int) {
        val left = line.substring(0, idx)
        val sel = line.substring(idx + 2).trim()
        if (!validSelector(sel)) { skippedRules++; return }
        if (left.isEmpty()) {
            if (genericSelectors.add(sel)) cosmeticRules++
            return
        }
        var added = false
        for (part in left.split(',')) {
            val d = part.trim().lowercase(Locale.US)
            if (d.isEmpty()) continue
            if (d.startsWith("~")) {
                // ~domain##sel = generik kecuali di domain itu.
                if (genericSelectors.add(sel)) cosmeticRules++
                cosmeticExceptions.getOrPut(d.substring(1)) { HashSet() }.add(sel)
            } else if (isDomain(d)) {
                val list = domainSelectors.getOrPut(d) { ArrayList() }
                if (sel !in list) { list.add(sel); added = true }
            }
        }
        if (added) cosmeticRules++
    }

    private fun parseCosmeticException(line: String, idx: Int) {
        val left = line.substring(0, idx)
        val sel = line.substring(idx + 3).trim()
        if (sel.isEmpty()) { skippedRules++; return }
        for (part in left.split(',')) {
            val d = part.trim().lowercase(Locale.US).removePrefix("~")
            if (isDomain(d)) cosmeticExceptions.getOrPut(d) { HashSet() }.add(sel)
        }
    }

    private class Options(
        var domainInclude: List<String>? = null,
        var domainExclude: List<String>? = null,
        var hostExclude: List<String>? = null,
        var thirdParty: Boolean? = null,
        var important: Boolean = false,
        var skip: Boolean = false
    )

    /** Pisahkan pola dan opsi `$...`. Null bila tidak ada opsi yang masuk akal. */
    private fun splitOptions(line: String): Pair<String, Options?> {
        val dollar = line.lastIndexOf('$')
        if (dollar <= 0) return line to null
        val tail = line.substring(dollar + 1)
        // Opsi hanya berisi huruf/angka dan ,=|~._- ; selain itu '$' adalah
        // bagian pola URL (mis. query), bukan pemisah opsi.
        if (tail.isEmpty() || tail.any { !(it.isLetterOrDigit() || it in ",=|~._-") }) {
            return line to null
        }
        val opt = Options()
        var sawKnown = false
        var positiveTypes = 0
        var onlyPopupOrDocument = true
        for (rawOpt in tail.split(',')) {
            val o = rawOpt.trim().lowercase(Locale.US)
            if (o.isEmpty()) continue
            val neg = o.startsWith("~")
            val body = if (neg) o.substring(1) else o
            val eq = body.indexOf('=')
            val key = if (eq >= 0) body.substring(0, eq) else body
            val value = if (eq >= 0) body.substring(eq + 1) else ""
            when (key) {
                "domain" -> {
                    sawKnown = true
                    val inc = ArrayList<String>(); val exc = ArrayList<String>()
                    for (p in value.split('|')) {
                        val d = p.trim()
                        if (d.isEmpty()) continue
                        if (d.startsWith("~")) exc.add(d.substring(1)) else inc.add(d)
                    }
                    if (inc.isNotEmpty()) opt.domainInclude = inc
                    if (exc.isNotEmpty()) opt.domainExclude = exc
                }
                "denyallow" -> {
                    sawKnown = true
                    opt.hostExclude = value.split('|').map { it.trim() }.filter { it.isNotEmpty() }
                }
                "third-party", "3p" -> { sawKnown = true; opt.thirdParty = !neg }
                "important" -> { sawKnown = true; opt.important = true }
                // Non-blokir / tidak bisa diterapkan ke subresource: lewati aturan.
                "redirect", "redirect-rule", "csp", "removeparam", "rewrite",
                "replace", "cookie", "badfilter", "generichide", "elemhide",
                "ehide", "shide", "scriptinject", "jsinject", "genericblock",
                "header", "permissions", "referrerpolicy" -> { sawKnown = true; opt.skip = true }
                "popup", "popunder", "document" -> {
                    sawKnown = true
                    if (!neg) positiveTypes++
                }
                in TYPE_OPTIONS -> {
                    sawKnown = true
                    if (!neg) { positiveTypes++; onlyPopupOrDocument = false }
                }
                // match-case, sitekey, collapse, donottrack, dll: abaikan saja.
                "match-case", "sitekey", "collapse", "donottrack", "object-subrequest",
                "background", "inline-script", "inline-font" -> sawKnown = true
                else -> { /* opsi tak dikenal: abaikan aman, aturan tetap dipakai */ }
            }
        }
        // Hanya $popup/$document positif (tanpa tipe subresource lain):
        // menerapkan ke semua subresource akan memblokir berlebihan.
        if (positiveTypes > 0 && onlyPopupOrDocument) opt.skip = true
        if (!sawKnown && opt.domainInclude == null && opt.thirdParty == null) {
            // '$' kemungkinan bagian pola, bukan opsi.
            return line to null
        }
        return line.substring(0, dollar) to opt
    }

    private fun parseNetwork(rawLine: String) {
        var line = rawLine
        var exception = false
        if (line.startsWith("@@")) { exception = true; line = line.substring(2) }
        if (line.isEmpty()) { skippedRules++; return }
        // Aturan tanpa pola, hanya opsi (mis. "$third-party,domain=x"):
        // butuh tahu tipe resource, tidak bisa diterapkan di sini.
        if (line.startsWith("$")) { skippedRules++; return }

        // Baris hosts: "0.0.0.0 domain" / "127.0.0.1 domain" / "domain".
        if (!exception && !line.startsWith("|") && !line.startsWith("/") &&
            !line.contains('$') && !line.contains('*') && !line.contains('^')) {
            val parts = line.split(Regex("\\s+"))
            val host = (if (parts.size >= 2) parts[1] else parts[0]).lowercase(Locale.US)
            if (isDomain(host) && host != "localhost" &&
                (parts.size == 1 || parts[0] == "0.0.0.0" || parts[0] == "127.0.0.1")) {
                addDomainRule(host, "", null, exception)
                return
            }
            if (parts.size >= 2) { skippedRules++; return }
        }

        val (patternRaw, opt) = splitOptions(line)
        if (opt != null && opt.skip) { skippedRules++; return }
        val pattern = patternRaw.lowercase(Locale.US)
        if (pattern.isEmpty()) { skippedRules++; return }
        // Aturan regex /.../ : dilewati aman (sedikit, dan rawan lambat).
        if (pattern.startsWith("/") && pattern.endsWith("/") && pattern.length > 2) {
            skippedRules++; return
        }

        if (pattern.startsWith("||")) {
            val rest0 = pattern.substring(2)
            // Domain = awalan [a-z0-9.-] ; sisanya pola path.
            var i = 0
            while (i < rest0.length && (rest0[i].isLetterOrDigit() || rest0[i] == '-' || rest0[i] == '.')) i++
            val domain = rest0.substring(0, i).trim('.')
            val rest = rest0.substring(i)
            if (isDomain(domain) && !rest.startsWith("*.")) {
                addDomainRule(domain, rest, opt, exception)
                return
            }
            // ||*.domain / domain tidak valid -> perlakukan generik di bawah.
        }

        // Pola generik / berjangkar.
        var pat = pattern
        var anchoredStart = false
        var anchoredEnd = false
        if (pat.startsWith("|")) { anchoredStart = true; pat = pat.substring(1) }
        if (pat.endsWith("|") && pat.length > 1) { anchoredEnd = true; pat = pat.dropLast(1) }
        if (pat.startsWith("||")) pat = pat.substring(2) // sisa kasus aneh di atas
        if (pat.isEmpty()) { skippedRules++; return }
        val rule = NetRule(pat, anchoredStart, anchoredEnd,
            opt?.domainInclude, opt?.domainExclude, opt?.hostExclude,
            opt?.thirdParty, opt?.important == true)
        addGenericRule(rule, exception)
    }

    private fun addDomainRule(domain: String, rest: String, opt: Options?, exception: Boolean) {
        var r = rest
        var anchoredEnd = false
        if (r.endsWith("|") && r.length > 1) { anchoredEnd = true; r = r.dropLast(1) }
        val rule = NetRule(r, false, anchoredEnd,
            opt?.domainInclude, opt?.domainExclude, opt?.hostExclude,
            opt?.thirdParty, opt?.important == true)
        val map = if (exception) domainExcept else domainBlock
        map.getOrPut(domain) { ArrayList() }.add(rule)
        if (exception) exceptionRules++ else networkRules++
    }

    private fun addGenericRule(rule: NetRule, exception: Boolean) {
        // Indeks trigram dari potongan literal terpanjang (wajib muncul apa
        // adanya di URL bila pola cocok). Potongan < 3 char -> selalu dicek.
        var best = ""
        var cur = StringBuilder()
        for (ch in rule.rest) {
            if (ch == '*' || ch == '^') {
                if (cur.length > best.length) best = cur.toString()
                cur = StringBuilder()
            } else cur.append(ch)
        }
        if (cur.length > best.length) best = cur.toString()
        if (best.length >= 3) {
            // Indeks gram s.d. 6 char dari literal wajib: bucket kecil
            // walau literalnya diawali potongan umum seperti "://ads".
            val gram = best.substring(0, minOf(6, best.length))
            val indexed = NetRule(rule.rest, rule.anchoredStart, rule.anchoredEnd,
                rule.domainInclude, rule.domainExclude, rule.hostExclude,
                rule.thirdParty, rule.important, best)
            gramLengths[gram.length] = true
            val map = if (exception) genericExcept else genericBlock
            map.getOrPut(gram) { ArrayList() }.add(indexed)
        } else {
            (if (exception) alwaysExcept else alwaysBlock).add(rule)
        }
        if (exception) exceptionRules++ else networkRules++
    }

    // ------------------------------------------------------------- cocok

    companion object {
        const val FLAG_BLOCK = 1
        const val FLAG_EXCEPTION = 2
        const val FLAG_IMPORTANT = 4

        private val BAD_PSEUDOS = arrayOf(
            ":has(", ":has-text", ":contains", ":xpath", ":matches-", ":-abp",
            ":style", ":remove", ":upward", ":min-text-length", ":watch-attr",
            ":others", ":if(", ":if-not", ":has-descendant", ":nth-ancestor",
            ":text(", ":matches", ":is(", ":where("
        )
        private val TYPE_OPTIONS = setOf(
            "script", "image", "stylesheet", "xmlhttprequest", "subdocument",
            "media", "font", "websocket", "ping", "other", "object", "fetch",
            "xhr", "frame", "beacon", "data", "ghide"
        )
        // Akhiran domain tingkat dua yang umum (untuk pihak pertama/ketiga).
        private val SECOND_LEVEL = setOf(
            "co.id", "or.id", "ac.id", "sch.id", "go.id", "my.id", "web.id",
            "co.uk", "org.uk", "com.au", "net.au", "com.br", "com.cn",
            "co.jp", "co.kr", "com.tw", "com.hk", "com.sg", "com.my",
            "co.in", "com.mx", "com.ar", "co.za", "com.tr", "com.vn"
        )

        fun isDomain(d: String): Boolean {
            if (d.length < 4 || !d.contains('.')) return false
            if (d.startsWith(".") || d.endsWith(".") || d.startsWith("-")) return false
            var hasLetter = false
            for (ch in d) {
                if (ch.isLetter()) hasLetter = true
                else if (!ch.isDigit() && ch != '-' && ch != '.') return false
            }
            val tld = d.substringAfterLast('.')
            return hasLetter && tld.length >= 2 && tld.all { it.isLetter() }
        }

        /** Domain terdaftar kasar: 2 label terakhir (3 untuk co.id dsb). */
        fun registrableDomain(host: String): String {
            val labels = host.split('.')
            if (labels.size <= 2) return host
            val last2 = labels[labels.size - 2] + "." + labels[labels.size - 1]
            return if (last2 in SECOND_LEVEL && labels.size >= 3)
                labels[labels.size - 3] + "." + last2 else last2
        }

        fun hostSuffixMatch(host: String, domain: String): Boolean =
            host == domain || host.endsWith(".$domain")

        private fun isSeparator(ch: Char): Boolean =
            !(ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == '.' || ch == '%')

        /**
         * Glob ABP: `*` = teks apa pun, `^` = satu karakter pemisah atau
         * akhir teks. Tanpa jangkar, pola boleh cocok di mana saja.
         */
        fun globMatch(pattern: String, text: String,
                      anchoredStart: Boolean, anchoredEnd: Boolean): Boolean {
            val pat = (if (anchoredStart) "" else "*") + pattern +
                (if (anchoredEnd) "" else "*")
            val p = pat.length; val t = text.length
            // DP dari belakang: dp[j] = pola[i..] cocok dengan teks[j..]
            var dp = BooleanArray(t + 1)
            dp[t] = true
            for (i in p - 1 downTo 0) {
                val next = BooleanArray(t + 1)
                val pc = pat[i]
                for (j in t downTo 0) {
                    next[j] = when (pc) {
                        '*' -> dp[j] || (j < t && next[j + 1])
                        '^' -> (j == t && dp[j]) ||
                            (j < t && isSeparator(text[j]) && dp[j + 1])
                        else -> j < t && text[j] == pc && dp[j + 1]
                    }
                }
                dp = next
            }
            return dp[0]
        }

        /** Host dari URL tanpa java.net.URL (lebih cepat & toleran). */
        fun hostOf(url: String): String {
            var s = url
            val scheme = s.indexOf("://")
            if (scheme >= 0) s = s.substring(scheme + 3)
            val end = s.indexOfFirst { it == '/' || it == '?' || it == '#' || it == ':' }
            val host = if (end >= 0) s.substring(0, end) else s
            return host.substringAfterLast('@').lowercase(Locale.US).trimEnd('.')
        }

        /** Path+query URL (mulai '/' atau '?' atau kosong) untuk pola domain. */
        fun pathOf(url: String): String {
            val scheme = url.indexOf("://")
            val start = if (scheme >= 0) scheme + 3 else 0
            var i = start
            while (i < url.length && url[i] != '/' && url[i] != '?' && url[i] != '#') i++
            return if (i < url.length) url.substring(i).lowercase(Locale.US) else ""
        }

        fun parseHosts(text: String): Set<String> {
            val out = HashSet<String>()
            for (line in text.lineSequence()) {
                val t = line.trim()
                if (t.isEmpty() || t.startsWith("#") || t.startsWith("!")) continue
                val parts = t.split(Regex("\\s+"))
                val host = (if (parts.size >= 2) parts[1] else parts[0]).lowercase(Locale.US)
                if (host.contains('.') && host != "localhost" &&
                    !host.startsWith("127.") && !host.startsWith("0.0.0.0")) {
                    out.add(host)
                }
                if (out.size > 60_000) break
            }
            return out
        }
    }

    private fun optionsPass(rule: NetRule, urlHost: String, pageHost: String?,
                            thirdParty: Boolean): Boolean {
        if (rule.thirdParty != null && rule.thirdParty != thirdParty) return false
        if (rule.hostExclude != null &&
            rule.hostExclude.any { hostSuffixMatch(urlHost, it) }) return false
        if (rule.domainInclude != null) {
            if (pageHost.isNullOrEmpty()) return false
            if (rule.domainInclude.none { hostSuffixMatch(pageHost, it) }) return false
        }
        if (rule.domainExclude != null && !pageHost.isNullOrEmpty() &&
            rule.domainExclude.any { hostSuffixMatch(pageHost, it) }) return false
        return true
    }

    /**
     * Bendera kecocokan untuk satu URL. Pemanggil menggabungkan antar daftar:
     * IMPORTANT menang atas EXCEPTION, EXCEPTION menang atas BLOCK.
     * [pageHost] null = tidak diketahui; diperlakukan pihak ketiga dan
     * aturan `$domain=` positif tidak diterapkan.
     */
    fun matchFlags(url: String, pageHost: String?): Int {
        val host = hostOf(url)
        if (host.isEmpty()) return 0
        val page = pageHost?.lowercase(Locale.US)?.trimEnd('.')?.ifEmpty { null }
        val thirdParty = page == null ||
            registrableDomain(host) != registrableDomain(page)
        val path = pathOf(url)
        var flags = 0

        // Aturan domain: jalan menaiki suffix host (sub.a.com -> a.com).
        var suffix = host
        while (true) {
            domainBlock[suffix]?.let { rules ->
                for (r in rules) {
                    if (!optionsPass(r, host, page, thirdParty)) continue
                    if (r.rest.isEmpty() ||
                        globMatch(r.rest, path, anchoredStart = true, r.anchoredEnd)) {
                        flags = flags or FLAG_BLOCK
                        if (r.important) flags = flags or FLAG_IMPORTANT
                    }
                }
            }
            domainExcept[suffix]?.let { rules ->
                for (r in rules) {
                    if (!optionsPass(r, host, page, thirdParty)) continue
                    if (r.rest.isEmpty() ||
                        globMatch(r.rest, path, anchoredStart = true, r.anchoredEnd)) {
                        flags = flags or FLAG_EXCEPTION
                    }
                }
            }
            val dot = suffix.indexOf('.')
            if (dot < 0) break
            suffix = suffix.substring(dot + 1)
            if (!suffix.contains('.')) break
        }

        // Aturan generik: kandidat dari gram URL saja.
        if (genericBlock.isNotEmpty() || genericExcept.isNotEmpty() ||
            alwaysBlock.isNotEmpty() || alwaysExcept.isNotEmpty()) {
            val urlLow = url.lowercase(Locale.US)
            val mark = matchCounter.incrementAndGet()
            fun check(r: NetRule, exception: Boolean) {
                if (r.seenMark == mark) return
                r.seenMark = mark
                if (r.requiredLiteral.isNotEmpty() &&
                    !urlLow.contains(r.requiredLiteral)) return
                if (!optionsPass(r, host, page, thirdParty)) return
                if (globMatch(r.rest, urlLow, r.anchoredStart, r.anchoredEnd)) {
                    flags = flags or (if (exception) FLAG_EXCEPTION else FLAG_BLOCK)
                    if (!exception && r.important) flags = flags or FLAG_IMPORTANT
                }
            }
            for (r in alwaysBlock) check(r, false)
            for (r in alwaysExcept) check(r, true)
            for (len in 3..6) {
                if (!gramLengths[len]) continue
                var i = 0
                while (i + len <= urlLow.length) {
                    val gram = urlLow.substring(i, i + len)
                    genericBlock[gram]?.let { for (r in it) check(r, false) }
                    genericExcept[gram]?.let { for (r in it) check(r, true) }
                    i++
                }
            }
        }
        return flags
    }

    fun isBlocked(url: String, pageHost: String?): Boolean {
        val f = matchFlags(url, pageHost)
        if (f and FLAG_IMPORTANT != 0) return true
        if (f and FLAG_EXCEPTION != 0) return false
        return f and FLAG_BLOCK != 0
    }

    // ------------------------------------------------------------- kosmetik

    /** Selector per-domain untuk host ini (termasuk domain induknya). */
    fun domainSelectorsFor(pageHost: String): List<String> {
        val out = ArrayList<String>()
        var suffix = pageHost.lowercase(Locale.US).trimEnd('.')
        while (true) {
            domainSelectors[suffix]?.let { out.addAll(it) }
            val dot = suffix.indexOf('.')
            if (dot < 0) break
            suffix = suffix.substring(dot + 1)
            if (!suffix.contains('.')) break
        }
        return out
    }

    /** Selector yang dikecualikan (#@#) untuk host ini. */
    fun cosmeticExceptionsFor(pageHost: String): Set<String> {
        val out = HashSet<String>()
        var suffix = pageHost.lowercase(Locale.US).trimEnd('.')
        while (true) {
            cosmeticExceptions[suffix]?.let { out.addAll(it) }
            val dot = suffix.indexOf('.')
            if (dot < 0) break
            suffix = suffix.substring(dot + 1)
            if (!suffix.contains('.')) break
        }
        return out
    }
}

package com.apexdm.app

import android.content.Context
import android.content.SharedPreferences
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Adblock "full" ApexDM: EasyList + EasyPrivacy (assets terkompresi,
 * diperbarui mingguan senyap), mesin aturan di [AdblockCore], kosmetik
 * CSS, scriptlet YouTube sederhana, saklar per daftar, dan statistik.
 *
 * Sumber & lisensi daftar: lihat FILTERS.md di akar proyek.
 * Whitelist per situs tetap urusan Browser (pengaturan situs "Blokir iklan").
 */
object Adblock {

    // Daftar bawaan assets diunduh 2026-12-20 (lihat FILTERS.md).
    private const val BUNDLED_EPOCH_MS = 1797724800000L // 2026-12-20T00:00:00Z
    private const val BUNDLED_DATE_LABEL = "20 Des 2026"
    private const val WEEK_MS = 7L * 24 * 3600 * 1000
    private const val MAX_COSMETIC_GENERIC = 2000
    private const val MAX_DOWNLOAD_BYTES = 12L * 1024 * 1024

    private class FilterList(
        val key: String,          // kunci prefs saklar
        val label: String,
        val asset: String,        // nama file di assets/filters/
        val urls: List<String>    // sumber update (utama, lalu mirror)
    )

    private val LISTS = listOf(
        FilterList(
            "adblock_easylist", "EasyList", "easylist.txt.gz",
            listOf(
                "https://easylist.to/easylist/easylist.txt",
                "https://easylist-downloads.adblockplus.org/easylist.txt"
            )
        ),
        FilterList(
            "adblock_easyprivacy", "EasyPrivacy", "easyprivacy.txt.gz",
            listOf(
                "https://easylist.to/easylist/easyprivacy.txt",
                "https://easylist-downloads.adblockplus.org/easyprivacy.txt"
            )
        )
    )

    // Host iklan/pelacak terkenal: aktif seketika sebelum assets selesai
    // dimuat, dan tetap jadi jaring pengaman bila assets gagal dibaca.
    private val BUILTIN_HOSTS = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "google-analytics.com", "googletagmanager.com", "googletagservices.com",
        "adservice.google.com", "pagead2.googlesyndication.com",
        "ads.yahoo.com", "advertising.com", "adnxs.com", "adsrvr.org",
        "amazon-adsystem.com", "adsystem.amazon.com", "moatads.com",
        "scorecardresearch.com", "quantserve.com", "outbrain.com",
        "taboola.com", "criteo.com", "criteo.net", "pubmatic.com",
        "rubiconproject.com", "openx.net", "casalemedia.com",
        "smartadserver.com", "adform.net", "adroll.com", "bidswitch.net",
        "3lift.com", "sharethrough.com", "teads.tv", "indexww.com",
        "media.net", "mgid.com", "revcontent.com", "propellerads.com",
        "popads.net", "popcash.net", "exoclick.com", "juicyads.com",
        "trafficjunky.net", "ero-advertising.com", "adsterra.com",
        "hilltopads.net", "clickadu.com", "onclickads.net", "adskeeper.com",
        "infolinks.com", "viglink.com", "skimresources.com",
        "connect.facebook.net", "graph.facebook.com", "analytics.twitter.com",
        "ads.twitter.com", "ads.linkedin.com", "snap.licdn.com",
        "bat.bing.com", "clarity.ms", "hotjar.com", "mixpanel.com",
        "segment.io", "amplitude.com", "fullstory.com", "mouseflow.com",
        "newrelic.com", "nr-data.net", "sentry.io", "bugsnag.com",
        "onesignal.com", "pushwoosh.com", "airship.com", "braze.com",
        "intercom.io", "drift.com", "crisp.chat", "tawk.to",
        "zopim.com", "livechatinc.com", "olark.com", "smartsupp.com",
        "adcolony.com", "applovin.com", "unityads.unity3d.com",
        "vungle.com", "chartboost.com", "inmobi.com", "mopub.com",
        "fyber.com", "ironsrc.com", "supersonicads.com", "tapjoy.com",
        "startapp.com", "airpush.com", "leadbolt.com", "senddroid.com",
        "admob.com", "adsense.com", "adwords.com", "adsafeprotected.com",
        "doubleverify.com", "iasds01.com", "adsymptotic.com",
        "yieldmo.com", "gumgum.com", "triplelift.com", "sovrn.com",
        "lijit.com", "contextweb.com", "pulsepoint.com", "spotxchange.com",
        "tremorhub.com", "undertone.com", "zingaya.com", "playbuzz.com",
        "content.ad", "adblade.com", "zedo.com", "adknowledge.com",
        "admarketplace.net", "adpushup.com", "ezoic.net", "monumetric.com"
    )

    private val builtinCore: AdblockCore = AdblockCore("Bawaan").apply {
        parse(BUILTIN_HOSTS.joinToString("\n") { "||$it^" })
    }

    @Volatile private var appContext: Context? = null
    @Volatile private var loaded = false
    /** Core per kunci daftar (sudah dimuat, aktif atau tidak). */
    @Volatile private var cores: Map<String, AdblockCore> = emptyMap()
    /** Kunci daftar yang saklarnya menyala. */
    @Volatile private var enabledKeys: Set<String> = LISTS.map { it.key }.toSet()
    /** Hosts lama hasil update AdAway versi sebelumnya, bila masih ada. */
    @Volatile private var legacyCore: AdblockCore? = null

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences("apexdm", Context.MODE_PRIVATE)

    private fun activeCores(): List<AdblockCore> {
        val out = ArrayList<AdblockCore>()
        out.add(builtinCore)
        for (list in LISTS) {
            if (list.key in enabledKeys) cores[list.key]?.let { out.add(it) }
        }
        legacyCore?.let { out.add(it) }
        return out
    }

    // ------------------------------------------------------------ API lama

    fun isBlocked(url: String): Boolean = isBlocked(url, null)

    fun count(): Int = activeCores().sumOf { it.networkRules }

    fun parseHosts(text: String): Set<String> = AdblockCore.parseHosts(text)

    // ------------------------------------------------------------ API baru

    fun isBlocked(url: String, pageHost: String?): Boolean {
        var flags = 0
        for (core in activeCores()) {
            flags = flags or core.matchFlags(url, pageHost)
            if (flags and AdblockCore.FLAG_IMPORTANT != 0) return true
        }
        if (flags and AdblockCore.FLAG_EXCEPTION != 0) return false
        return flags and AdblockCore.FLAG_BLOCK != 0
    }

    /**
     * CSS sembunyi elemen iklan untuk host halaman: selector per-domain
     * selalu disertakan, selector generik dibatasi [MAX_COSMETIC_GENERIC]
     * terpendek (paling umum, mis. `.ads`) supaya injeksi per halaman
     * tetap ringan. Pengecualian `#@#` dihormati. Kosong bila tidak ada.
     */
    // Cache selector generik terurut (terpendek dulu) per kombinasi daftar aktif.
    @Volatile private var genericCacheKey: List<AdblockCore>? = null
    @Volatile private var genericCache: List<String> = emptyList()

    private fun sortedGeneric(actives: List<AdblockCore>): List<String> {
        if (genericCacheKey == actives) return genericCache
        val generic = HashSet<String>()
        for (core in actives) generic.addAll(core.genericSelectors)
        val sorted = generic.sortedWith(compareBy({ it.length }, { it }))
        genericCacheKey = actives
        genericCache = sorted
        return sorted
    }

    fun cosmeticCss(pageHost: String): String {
        if (pageHost.isEmpty()) return ""
        val actives = activeCores()
        val exceptions = HashSet<String>()
        val domainSelectors = LinkedHashSet<String>()
        for (core in actives) {
            exceptions.addAll(core.cosmeticExceptionsFor(pageHost))
            domainSelectors.addAll(core.domainSelectorsFor(pageHost))
        }
        domainSelectors.removeAll(exceptions)
        val chosen = sortedGeneric(actives)
            .filter { it !in exceptions && it !in domainSelectors }
            .take(MAX_COSMETIC_GENERIC)
        val all = ArrayList<String>(domainSelectors.size + chosen.size)
        all.addAll(domainSelectors)
        all.addAll(chosen)
        if (all.isEmpty()) return ""
        return all.joinToString(",") +
            "{display:none !important;visibility:hidden !important;}"
    }

    /**
     * Scriptlet sederhana & aman. Saat ini hanya YouTube: klik tombol
     * lewati iklan bila muncul, dan bisukan video selama iklan tayang
     * (dipulihkan setelahnya). Bukan jaminan bebas iklan YouTube —
     * iklan yang disisipkan server / pemutar WebView bisa tidak
     * terdeteksi. Situs lain: kosong.
     */
    fun scriptletJs(pageHost: String): String {
        val host = pageHost.lowercase(Locale.US)
        val isYoutube = AdblockCore.hostSuffixMatch(host, "youtube.com") ||
            AdblockCore.hostSuffixMatch(host, "youtube-nocookie.com") ||
            host == "youtu.be"
        if (!isYoutube) return ""
        return """
            (function(){try{
              if(window.__apexdmYtAd)return;window.__apexdmYtAd=1;
              var wasMuted=null;
              setInterval(function(){try{
                var skip=document.querySelector(
                  '.ytp-skip-ad-button,.ytp-ad-skip-button,.ytp-ad-skip-button-modern');
                if(skip)skip.click();
                var player=document.querySelector('.html5-video-player');
                var video=document.querySelector('video');
                if(!player||!video)return;
                var ad=player.classList.contains('ad-showing')||
                       player.classList.contains('ad-interrupting');
                if(ad){
                  if(wasMuted===null)wasMuted=video.muted;
                  video.muted=true;
                }else if(wasMuted!==null){
                  video.muted=wasMuted;wasMuted=null;
                }
              }catch(e){}},500);
            }catch(e){}})();
        """.trimIndent()
    }

    fun listEnabled(context: Context, key: String): Boolean =
        prefs(context).getBoolean(key, true)

    fun setListEnabled(context: Context, key: String, enabled: Boolean) {
        prefs(context).edit().putBoolean(key, enabled).apply()
        enabledKeys = if (enabled) enabledKeys + key else enabledKeys - key
        // Bila daftar belum pernah dimuat (mis. init belum jalan), muat sekarang.
        if (!loaded) init(context)
    }

    // ------------------------------------------------------------ statistik

    private val statsLock = Any()
    private var blockedDate = ""
    private var blockedToday = 0
    private var lastSite = ""
    private var lastSiteCount = 0
    private var statsLoaded = false

    private fun todayLabel(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun loadStatsLocked(context: Context) {
        if (statsLoaded) return
        statsLoaded = true
        val sp = prefs(context)
        blockedDate = sp.getString("adblock_blocked_date", "") ?: ""
        blockedToday = sp.getInt("adblock_blocked_today", 0)
        lastSite = sp.getString("adblock_blocked_last_site", "") ?: ""
        lastSiteCount = sp.getInt("adblock_blocked_last_site_count", 0)
        if (blockedDate != todayLabel()) {
            blockedDate = todayLabel(); blockedToday = 0
        }
    }

    /** Catat satu permintaan yang diblokir (hari ini + situs terakhir). */
    fun noteBlocked(pageHost: String?) {
        synchronized(statsLock) {
            val ctx = appContext
            if (ctx != null) loadStatsLocked(ctx)
            val today = todayLabel()
            if (blockedDate != today) { blockedDate = today; blockedToday = 0 }
            blockedToday++
            val site = pageHost?.lowercase(Locale.US).orEmpty()
            if (site.isNotEmpty()) {
                if (site == lastSite) lastSiteCount++
                else { lastSite = site; lastSiteCount = 1 }
            }
            if (ctx != null) {
                prefs(ctx).edit()
                    .putString("adblock_blocked_date", blockedDate)
                    .putInt("adblock_blocked_today", blockedToday)
                    .putString("adblock_blocked_last_site", lastSite)
                    .putInt("adblock_blocked_last_site_count", lastSiteCount)
                    .apply()
            }
        }
    }

    /** Ringkasan adblock Bahasa Indonesia untuk layar Pengaturan. */
    fun stats(context: Context): String {
        val sb = StringBuilder()
        for (list in LISTS) {
            val core = cores[list.key]
            val state = if (listEnabled(context, list.key)) "aktif" else "nonaktif"
            if (core == null) {
                sb.append("${list.label}: memuat… ($state)\n")
            } else {
                sb.append("${list.label}: ${fmt(core.networkRules)} aturan jaringan, " +
                    "${fmt(core.cosmeticRules)} kosmetik, " +
                    "${fmt(core.exceptionRules)} pengecualian ($state)\n")
            }
        }
        sb.append("Bawaan: ${fmt(builtinCore.networkRules)} host iklan/pelacak\n")
        legacyCore?.let {
            sb.append("Hosts lama: ${fmt(it.networkRules)} host\n")
        }
        synchronized(statsLock) {
            loadStatsLocked(context)
            if (blockedDate != todayLabel()) { blockedDate = todayLabel(); blockedToday = 0 }
            sb.append("Diblokir hari ini: ${fmt(blockedToday)} permintaan")
            if (lastSite.isNotEmpty()) {
                sb.append(" (situs terakhir: $lastSite, ${fmt(lastSiteCount)})")
            }
            sb.append("\n")
        }
        val updatedAt = prefs(context).getLong("adblockUpdatedAt", 0)
        if (updatedAt > BUNDLED_EPOCH_MS) {
            val df = SimpleDateFormat("d MMM yyyy HH:mm", Locale("in", "ID"))
            sb.append("Terakhir update: ${df.format(Date(updatedAt))}")
        } else {
            sb.append("Terakhir update: daftar bawaan aplikasi ($BUNDLED_DATE_LABEL)")
        }
        return sb.toString()
    }

    private fun fmt(n: Int): String =
        String.format(Locale("in", "ID"), "%,d", n)

    // ------------------------------------------------------------ muat/update

    /**
     * Muat daftar dari assets (atau hasil update di filesDir bila lebih
     * baru) di background, lalu update mingguan senyap bila sudah >7 hari.
     * Panggil sekali; pemanggilan berikutnya tidak mengulang muat.
     */
    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        enabledKeys = LISTS.filter { listEnabled(ctx, it.key) }.map { it.key }.toSet()
        if (loaded) return
        loaded = true
        Thread({
            try {
                loadAll(ctx)
                val updatedAt = prefs(ctx).getLong("adblockUpdatedAt", 0)
                val effective = maxOf(updatedAt, BUNDLED_EPOCH_MS)
                if (System.currentTimeMillis() - effective > WEEK_MS) {
                    update(ctx)
                }
            } catch (e: Exception) { /* daftar bawaan tetap jalan */ }
        }, "apexdm-adblock").apply { isDaemon = true }.start()
    }

    private fun loadAll(context: Context) {
        val out = HashMap<String, AdblockCore>()
        for (list in LISTS) {
            loadOne(context, list)?.let { out[list.key] = it }
        }
        if (out.isNotEmpty()) cores = out
        // Hosts hasil update versi lama (AdAway) tetap dihormati bila ada.
        try {
            val legacy = File(context.filesDir, "adblock_hosts.txt")
            if (legacy.exists() && legacy.length() > 0) {
                val hosts = parseHosts(legacy.readText())
                if (hosts.size > 100) {
                    legacyCore = AdblockCore("Hosts lama").apply {
                        parse(hosts.joinToString("\n") { "||$it^" })
                    }
                }
            }
        } catch (e: Exception) { }
    }

    private fun loadOne(context: Context, list: FilterList): AdblockCore? {
        // Hasil update di filesDir menang bila lebih baru dari bawaan
        // dan parse-nya masuk akal (>10.000 aturan).
        val updatedAt = prefs(context).getLong("adblockUpdatedAt", 0)
        val file = File(File(context.filesDir, "filters"), list.asset)
        if (updatedAt > BUNDLED_EPOCH_MS && file.exists() && file.length() > 0) {
            try {
                val core = parseGzip(list.label, file.inputStream())
                if (core.totalRules() > 10_000) return core
            } catch (e: Exception) { /* jatuh ke assets */ }
        }
        return try {
            parseGzip(list.label, context.assets.open("filters/${list.asset}"))
        } catch (e: Exception) { null }
    }

    private fun parseGzip(name: String, input: InputStream): AdblockCore {
        val core = AdblockCore(name)
        BufferedReader(InputStreamReader(GZIPInputStream(input), "UTF-8")).use { reader ->
            core.parseLines(generateSequence { reader.readLine() })
        }
        return core
    }

    /**
     * Unduh ulang EasyList + EasyPrivacy ke filesDir, parse, ganti atomik.
     * Gagal di langkah mana pun = daftar lama tetap dipakai. Sinkron:
     * panggil dari background thread.
     */
    fun update(context: Context): Boolean {
        val ctx = context.applicationContext
        appContext = ctx
        return try {
            val downloaded = ArrayList<Triple<FilterList, ByteArray, AdblockCore>>()
            for (list in LISTS) {
                var text: String? = null
                for (url in list.urls) {
                    text = downloadText(url)
                    if (text != null) break
                }
                if (text == null) return false
                val core = AdblockCore(list.label).apply { parse(text) }
                // Tolak unduhan terpotong/rusak: judul harus cocok dan
                // jumlah aturan masuk akal.
                if (core.totalRules() <= 10_000) return false
                if (core.title.isNotEmpty() &&
                    !core.title.equals(list.label, ignoreCase = true)) return false
                val gz = gzip(text.toByteArray(Charsets.UTF_8))
                downloaded.add(Triple(list, gz, core))
            }
            // Semua daftar lolos: tulis ke file sementara lalu rename (atomik).
            val dir = File(ctx.filesDir, "filters").apply { mkdirs() }
            for ((list, gz, _) in downloaded) {
                val tmp = File(dir, list.asset + ".tmp")
                tmp.writeBytes(gz)
                val dest = File(dir, list.asset)
                if (!tmp.renameTo(dest)) {
                    dest.writeBytes(gz)
                    tmp.delete()
                }
            }
            cores = downloaded.associate { it.first.key to it.third }
            enabledKeys = LISTS.filter { listEnabled(ctx, it.key) }
                .map { it.key }.toSet()
            loaded = true
            prefs(ctx).edit()
                .putLong("adblockUpdatedAt", System.currentTimeMillis())
                .apply()
            true
        } catch (e: Exception) { false }
    }

    private fun downloadText(url: String): String? {
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", Engine.USER_AGENT)
            // Minta tanpa kompresi supaya panjang isi bisa diverifikasi
            // terhadap Content-Length (deteksi unduhan terpotong).
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (conn.responseCode != 200) return null
            val expected = conn.contentLengthLong
            val encoding = conn.contentEncoding?.lowercase(Locale.US)
            val raw = conn.inputStream
            val stream = if (encoding != null && encoding.contains("gzip")) {
                GZIPInputStream(raw)
            } else raw
            val bytes = stream.use { input ->
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    buf.write(chunk, 0, n)
                    if (buf.size() > MAX_DOWNLOAD_BYTES) return null
                }
                buf.toByteArray()
            }
            if (encoding == null && expected > 0 && bytes.size.toLong() != expected) {
                return null // terpotong
            }
            String(bytes, Charsets.UTF_8)
        } catch (e: Exception) { null }
    }

    private fun gzip(data: ByteArray): ByteArray {
        val buf = java.io.ByteArrayOutputStream()
        GZIPOutputStream(buf).use { it.write(data) }
        return buf.toByteArray()
    }
}

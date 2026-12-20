package com.apexdm.app

import java.net.URLDecoder
import java.util.Locale

/** Logika murni ApexDM (tanpa Android) agar bisa diuji di JVM. */
object Util {

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "tidak diketahui"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = bytes.toDouble(); var u = -1
        while (v >= 1024 && u < units.size - 1) { v /= 1024; u++ }
        if (v >= 100) return String.format(Locale.US, "%.0f %s", v, units[u])
        var s = String.format(Locale.US, "%.1f", v).replace('.', ',')
        if (s.endsWith(",0")) s = s.dropLast(2)
        return "$s ${units[u]}"
    }

    fun formatSpeed(bps: Double): String =
        if (bps <= 0) "0 B/dtk" else formatBytes(bps.toLong()) + "/dtk"

    fun formatEta(remaining: Long, bps: Double): String {
        if (remaining < 0 || bps <= 0) return "—"
        if (remaining == 0L) return "0 dtk"
        val sec = Math.ceil(remaining / bps).toLong()
        return when {
            sec < 60 -> "$sec dtk"
            sec < 3600 -> { val m = sec / 60; val s = sec % 60; if (s == 0L) "$m mnt" else "$m mnt $s dtk" }
            sec < 86400 -> { val h = sec / 3600; val m = (sec % 3600) / 60; if (m == 0L) "$h jam" else "$h jam $m mnt" }
            else -> { val d = sec / 86400; val h = (sec % 86400) / 3600; if (h == 0L) "$d hari" else "$d hari $h jam" }
        }
    }

    fun formatDuration(ms: Long): String {
        if (ms <= 0) return "—"
        val sec = ms / 1000
        return when {
            sec < 60 -> "${sec}dtk"
            sec < 3600 -> "${sec / 60}m${String.format(Locale.US, "%02d", sec % 60)}dtk"
            else -> "${sec / 3600}j${(sec % 3600) / 60}m"
        }
    }

    fun percent(done: Long, total: Long): Int = when {
        total <= 0 -> -1
        done <= 0 -> 0
        done >= total -> 100
        else -> (done * 100 / total).toInt()
    }

    // ------------------------------------------------------------ segmen

    /** Potongan file [start, end] inklusif; end=-1 berarti sampai habis. */
    class Segment(var start: Long, var end: Long, @Volatile var downloaded: Long = 0) {
        fun length(): Long = if (end < 0) -1 else end - start + 1
        fun isComplete(): Boolean = end >= 0 && downloaded >= length()
        fun nextByte(): Long = start + downloaded
        fun fraction(): Float = if (end < 0) 0f else (downloaded.toFloat() / length()).coerceIn(0f, 1f)
    }

    private const val MIN_CHUNK = 512L * 1024

    /**
     * Bagi file jadi chunk-chunk Range. Jumlah chunk = koneksi x 4 (dibatasi
     * ukuran minimum) supaya worker yang selesai duluan mengambil chunk
     * berikutnya — penyeimbang beban alami, pengganti work-stealing.
     */
    fun planSegments(size: Long, connections: Int): MutableList<Segment> {
        val out = mutableListOf<Segment>()
        if (size <= 0) { out.add(Segment(0, -1)); return out }
        val conn = connections.coerceIn(1, 16)
        val bySize = ((size + MIN_CHUNK - 1) / MIN_CHUNK).toInt()
        val n = maxOf(1, minOf(conn * 4, bySize))
        val base = size / n; val rem = (size % n).toInt()
        var pos = 0L
        for (i in 0 until n) {
            val len = base + if (i < rem) 1 else 0
            out.add(Segment(pos, pos + len - 1)); pos += len
        }
        return out
    }

    fun totalDownloaded(segments: List<Segment>): Long = segments.sumOf { it.downloaded }

    // ---------------------------------------------------------- privasi

    /**
     * Item tampil di daftar untuk filter status tertentu?
     * Item tersembunyi HANYA tampil di filter "Tersembunyi"; filter lain
     * (Semua/Mengunduh/Selesai, termasuk tab Selesai) tidak pernah
     * menampilkannya, jadi pencarian di sana juga tidak menemukannya.
     */
    fun matchesListFilter(hiddenFromList: Boolean, filter: String,
                          done: Boolean, doneOnly: Boolean = false): Boolean {
        if (filter == "Tersembunyi") return hiddenFromList
        if (hiddenFromList) return false
        return when {
            doneOnly -> done
            filter == "Mengunduh" -> !done
            filter == "Selesai" -> done
            else -> true
        }
    }

    /** Badge nav: hanya download aktif yang tidak tersembunyi. */
    fun visibleActiveCount(flags: List<Pair<Boolean, Boolean>>): Int =
        flags.count { (active, hiddenFromList) -> active && !hiddenFromList }

    /** Nama file tersembunyi fisik: diawali titik (tidak dobel). */
    fun hiddenFileName(name: String): String =
        if (name.startsWith(".")) name else ".$name"

    /** Kebalikan [hiddenFileName]: buang satu titik di depan. */
    fun shownFileName(name: String): String =
        if (name.startsWith(".")) name.drop(1) else name

    // ---------------------------------------------------------- nama file

    private val CD_STAR = Regex("filename\\*\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE)
    private val CD_NAME = Regex("filename\\s*=\\s*(\"[^\"]*\"|[^;]+)", RegexOption.IGNORE_CASE)
    private val URL_RE = Regex("https?://[^\\s<>\"']+", RegexOption.IGNORE_CASE)

    fun extractUrls(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        return URL_RE.findAll(text).map { m ->
            var u = m.value
            while (u.length > 8 && u.last() in ").,;:!?]}") u = u.dropLast(1)
            u
        }.distinct().toList()
    }

    fun extractUrl(text: String?): String? = extractUrls(text).firstOrNull()

    fun isHttpUrl(s: String?): Boolean {
        if (s == null) return false
        val t = s.trim().lowercase(Locale.US)
        return (t.startsWith("http://") || t.startsWith("https://")) && t.length > 10 && !t.contains(' ')
    }

    fun nameFromContentDisposition(cd: String?): String? {
        if (cd == null) return null
        CD_STAR.find(cd)?.let { m ->
            var v = m.groupValues[1].trim()
            val q1 = v.indexOf('\''); val q2 = if (q1 < 0) -1 else v.indexOf('\'', q1 + 1)
            if (q2 >= 0) v = v.substring(q2 + 1)
            percentDecode(v)?.takeIf { it.isNotBlank() }?.let { return sanitize(it) }
        }
        CD_NAME.find(cd)?.let { m ->
            var v = m.groupValues[1].trim()
            if (v.length >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length - 1)
            val slash = maxOf(v.lastIndexOf('/'), v.lastIndexOf('\\'))
            if (slash >= 0) v = v.substring(slash + 1)
            percentDecode(v)?.takeIf { it.isNotBlank() }?.let { return sanitize(it) }
        }
        return null
    }

    fun nameFromUrl(url: String?): String? {
        if (url == null) return null
        var u = url.substringBefore('?').substringBefore('#')
        val scheme = u.indexOf("://")
        if (scheme >= 0) {
            val pathStart = u.indexOf('/', scheme + 3)
            if (pathStart < 0) return null
            u = u.substring(pathStart)
        }
        val last = u.substringAfterLast('/')
        if (last.isBlank()) return null
        val decoded = percentDecode(last) ?: last
        return sanitize(decoded).takeIf { it.isNotBlank() && it.contains('.') }
    }

    private val MIME_EXT = mapOf(
        "video/mp4" to "mp4", "video/x-matroska" to "mkv", "video/webm" to "webm",
        "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/ogg" to "ogg",
        "audio/flac" to "flac", "audio/wav" to "wav",
        "application/vnd.android.package-archive" to "apk",
        "application/zip" to "zip", "application/x-rar-compressed" to "rar",
        "application/x-7z-compressed" to "7z", "application/pdf" to "pdf",
        "image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp",
        "image/gif" to "gif", "text/plain" to "txt"
    )

    fun resolveName(cd: String?, url: String?, mime: String?): String {
        nameFromContentDisposition(cd)?.let { return it }
        nameFromUrl(url)?.let { return it }
        val ext = mime?.substringBefore(';')?.trim()?.lowercase(Locale.US)?.let { MIME_EXT[it] }
        return if (ext != null) "unduhan.$ext" else "unduhan"
    }

    fun sanitize(name: String): String {
        var s = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().trim('.')
        if (s.length > 180) {
            val dot = s.lastIndexOf('.')
            s = if (dot > 0 && s.length - dot <= 12) s.substring(0, 180 - (s.length - dot)) + s.substring(dot)
                else s.substring(0, 180)
        }
        return s.ifBlank { "unduhan" }
    }

    fun percentDecode(s: String): String? = try {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (e: Exception) { null }

    fun extensionOf(name: String): String =
        name.substringAfterLast('.', "").lowercase(Locale.US)

    /** Kategori folder dari ekstensi/mime: Video/Audio/APK/Arsip/Gambar/Dokumen/Lainnya. */
    fun categoryOf(name: String, mime: String?): String {
        val ext = extensionOf(name)
        val m = mime?.lowercase(Locale.US) ?: ""
        return when {
            ext in setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "ts", "m4v") || m.startsWith("video/") -> "Video"
            ext in setOf("mp3", "m4a", "ogg", "opus", "flac", "wav", "aac") || m.startsWith("audio/") -> "Audio"
            ext == "apk" -> "APK"
            ext in setOf("zip", "rar", "7z", "tar", "gz", "xz", "bz2") -> "Arsip"
            ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic") || m.startsWith("image/") -> "Gambar"
            ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub", "csv") -> "Dokumen"
            else -> "Lainnya"
        }
    }

    fun acceptsRanges(header: String?): Boolean =
        header?.lowercase(Locale.US)?.contains("bytes") == true

    /** "bytes 0-0/10485760" -> 10485760; "bytes bintang/123" -> 123; gagal -> -1. */
    fun totalFromContentRange(cr: String?): Long {
        if (cr == null) return -1
        val slash = cr.lastIndexOf('/')
        if (slash < 0) return -1
        return cr.substring(slash + 1).trim().toLongOrNull() ?: -1
    }

    fun startFromContentRange(cr: String?): Long {
        if (cr == null) return -1
        val m = Regex("bytes\\s+(\\d+)-", RegexOption.IGNORE_CASE).find(cr) ?: return -1
        return m.groupValues[1].toLongOrNull() ?: -1
    }

    fun hostOf(url: String?): String {
        if (url == null) return ""
        return try { java.net.URL(url).host.lowercase(Locale.US) } catch (e: Exception) { "" }
    }

    /** Cocokkan host ke daftar blokir: host persis atau subdomain dari entri. */
    fun hostBlocked(host: String, blocked: Set<String>): Boolean {
        if (host.isEmpty()) return false
        var h = host
        while (true) {
            if (h in blocked) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
            if (!h.contains('.')) return h in blocked
        }
    }

    val MEDIA_EXT = setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp", "mp3", "m4a", "ogg", "opus", "flac", "wav", "aac")
    val FILE_EXT = MEDIA_EXT + setOf("apk", "zip", "rar", "7z", "tar", "gz", "xz", "pdf", "epub",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "iso", "bin", "dmg", "exe", "msi", "deb")

    fun looksLikeFileUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#')
        return extensionOf(path) in FILE_EXT
    }

    fun looksLikeMediaUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#')
        return extensionOf(path) in MEDIA_EXT
    }

    // ------------------------------------------------------- mesin pencari

    class SearchEngine(val name: String, val template: String)

    val SEARCH_ENGINES = listOf(
        SearchEngine("Google", "https://www.google.com/search?q=%s"),
        SearchEngine("DuckDuckGo", "https://duckduckgo.com/?q=%s"),
        SearchEngine("Bing", "https://www.bing.com/search?q=%s"),
        SearchEngine("Brave Search", "https://search.brave.com/search?q=%s"),
        SearchEngine("Ecosia", "https://www.ecosia.org/search?q=%s"),
        SearchEngine("Yandex", "https://yandex.com/search/?text=%s")
    )

    fun searchEngine(index: Int): SearchEngine =
        SEARCH_ENGINES[index.coerceIn(0, SEARCH_ENGINES.size - 1)]

    fun searchUrl(engineIndex: Int, query: String): String =
        String.format(Locale.US, searchEngine(engineIndex).template,
            java.net.URLEncoder.encode(query.trim(), "UTF-8"))

    private val DOMAIN_RE = Regex(
        "^([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(:\\d{1,5})?([/?#].*)?$")
    private val IP_RE = Regex(
        "^\\d{1,3}(\\.\\d{1,3}){3}(:\\d{1,5})?([/?#].*)?$")

    /** True bila teks terlihat seperti alamat web, bukan kata kunci pencarian. */
    fun isLikelyUrl(input: String): Boolean {
        val q = input.trim()
        if (q.isEmpty() || q.contains(' ') || q.contains('\n')) return false
        if (isHttpUrl(q)) return true
        val hostPart = q.substringBefore('/').substringBefore('?').substringBefore('#')
        if (hostPart.equals("localhost", ignoreCase = true) ||
            hostPart.lowercase(Locale.US).startsWith("localhost:")) return true
        return DOMAIN_RE.matches(q) || IP_RE.matches(q)
    }

    /**
     * Ubah ketikan address bar jadi URL final: URL/domain dibuka langsung,
     * selain itu dicari memakai mesin pencari terpilih. Null bila kosong.
     */
    fun resolveAddress(input: String, engineIndex: Int): String? {
        val q = input.trim()
        if (q.isEmpty()) return null
        if (isHttpUrl(q)) return q
        if (isLikelyUrl(q)) return "https://$q"
        return searchUrl(engineIndex, q)
    }
}

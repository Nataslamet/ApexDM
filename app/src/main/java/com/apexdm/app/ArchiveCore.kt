package com.apexdm.app

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Logika murni pengelola arsip ApexDM (tanpa Android) agar bisa diuji di JVM.
 *
 * Mendukung daftar + ekstrak ZIP (java.util.zip) dan TAR (parse header ustar
 * sendiri; TAR.GZ/TGZ dibungkus GZIPInputStream oleh pemanggil).
 * RAR/7z hanya dideteksi untuk pesan jujur — tidak dibuka di sini.
 */
object ArchiveCore {

    data class Entry(val name: String, val size: Long, val isDir: Boolean)

    enum class Kind { ZIP, TAR, TAR_GZ, RAR, SEVEN_Z, UNKNOWN }

    /** Hasil ekstrak: yang berhasil, yang ditolak (zip-slip), yang gagal. */
    class ExtractResult(
        val extracted: List<String>,
        val rejected: List<String>,
        val failed: List<String>,
        val cancelled: Boolean
    )

    // ------------------------------------------------------------ deteksi

    fun kindOf(name: String?): Kind {
        val n = (name ?: "").trim().lowercase(Locale.US)
        return when {
            n.endsWith(".tar.gz") || n.endsWith(".tgz") -> Kind.TAR_GZ
            n.endsWith(".zip") -> Kind.ZIP
            n.endsWith(".tar") -> Kind.TAR
            n.endsWith(".rar") -> Kind.RAR
            n.endsWith(".7z") -> Kind.SEVEN_Z
            else -> Kind.UNKNOWN
        }
    }

    /** Arsip yang dikenali ApexDM, termasuk RAR/7z (untuk pesan jujur). */
    fun isArchiveName(name: String?): Boolean = kindOf(name) != Kind.UNKNOWN

    fun isSupported(kind: Kind): Boolean =
        kind == Kind.ZIP || kind == Kind.TAR || kind == Kind.TAR_GZ

    /** Nama arsip tanpa ekstensi: "a.tar.gz" -> "a", "b.zip" -> "b". */
    fun baseName(name: String): String {
        val leaf = name.substringAfterLast('/').substringAfterLast('\\')
        val lower = leaf.lowercase(Locale.US)
        val cut = when {
            lower.endsWith(".tar.gz") -> leaf.length - 7
            lower.endsWith(".tgz") || lower.endsWith(".zip") ||
                lower.endsWith(".tar") || lower.endsWith(".rar") -> leaf.length - 4
            lower.endsWith(".7z") -> leaf.length - 3
            else -> leaf.lastIndexOf('.').takeIf { it > 0 } ?: leaf.length
        }
        return leaf.substring(0, cut).trim().ifBlank { "arsip" }
    }

    fun humanSize(bytes: Long): String = Util.formatBytes(bytes)

    // ------------------------------------------------------- keamanan path

    /**
     * Path entri aman diekstrak di bawah folder tujuan?
     * Tolak: kosong, absolut ("/x", "\x", "C:/x"), mengandung segmen ".."
     * (zip-slip, termasuk ".." di tengah), dan karakter NUL.
     */
    fun isSafePath(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        if (name.contains('\u0000')) return false
        val n = name.replace('\\', '/')
        if (n.startsWith("/")) return false
        if (n.length >= 2 && n[1] == ':' && n[0].isLetter()) return false
        for (seg in n.split('/')) {
            if (seg == "..") return false
        }
        return true
    }

    /**
     * Normalisasi path entri untuk ditampilkan/dipakai sebagai kunci:
     * backslash -> slash, buang segmen "." dan kosong, tanpa slash di ujung.
     * Segmen ".." TIDAK dibuang (biar isSafePath tetap menolaknya).
     */
    fun normalizePath(name: String): String =
        name.replace('\\', '/').split('/')
            .filter { it.isNotEmpty() && it != "." }
            .joinToString("/")

    // ------------------------------------------------------------- pohon

    /** Satu baris di folder aktif: folder (nyata/implisit) atau file. */
    class Node(
        val displayName: String,
        val path: String,          // path penuh ternormalisasi
        val isDir: Boolean,
        val size: Long,            // file: ukuran; folder: total isi (-1 bila ada yang tak diketahui)
        val count: Int             // folder: jumlah file di dalamnya
    )

    /**
     * Anak langsung dari [dir] ("" = akar). Folder implisit (tidak punya
     * entri sendiri di arsip) tetap muncul. Folder dulu, lalu nama A–Z.
     */
    fun childrenOf(entries: List<Entry>, dir: String): List<Node> {
        val prefix = if (dir.isEmpty()) "" else "$dir/"
        val folders = LinkedHashMap<String, LongArray>() // path -> [totalSize, count, unknownFlag]
        val files = ArrayList<Node>()
        for (e in entries) {
            val path = normalizePath(e.name)
            if (path.isEmpty() || !path.startsWith(prefix)) continue
            val rest = path.substring(prefix.length)
            if (rest.isEmpty()) continue
            val slash = rest.indexOf('/')
            if (slash >= 0 || e.isDir) {
                val folderName = if (slash >= 0) rest.substring(0, slash) else rest
                val folderPath = prefix + folderName
                val acc = folders.getOrPut(folderPath) { longArrayOf(0, 0, 0) }
                if (!e.isDir) {
                    acc[1]++
                    if (e.size < 0) acc[2] = 1 else acc[0] += e.size
                }
            } else {
                files.add(Node(rest, path, false, e.size, 0))
            }
        }
        val out = ArrayList<Node>()
        for ((path, acc) in folders) {
            out.add(Node(path.substringAfterLast('/'), path, true,
                if (acc[2] == 1L) -1 else acc[0], acc[1].toInt()))
        }
        out.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
        files.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
        out.addAll(files)
        return out
    }

    /** Cari entri file/folder yang path-nya mengandung [query] (abaikan huruf besar). */
    fun search(entries: List<Entry>, query: String): List<Entry> {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return emptyList()
        return entries.filter { normalizePath(it.name).lowercase(Locale.US).contains(q) }
    }

    /**
     * Perluas pilihan (path file/folder) jadi himpunan path file terpilih.
     * Folder terpilih = semua file di bawahnya.
     */
    fun expandSelection(entries: List<Entry>, selected: Set<String>): Set<String> {
        if (selected.isEmpty()) return emptySet()
        val out = HashSet<String>()
        for (e in entries) {
            if (e.isDir) continue
            val path = normalizePath(e.name)
            if (path in selected) { out.add(path); continue }
            for (s in selected) {
                if (path.startsWith("$s/")) { out.add(path); break }
            }
        }
        return out
    }

    /** Nama unik di dalam ZIP baru: "a.txt", "a (1).txt", ... */
    fun uniqueName(name: String, used: MutableSet<String>): String {
        if (used.add(name.lowercase(Locale.US))) return name
        val dot = name.lastIndexOf('.')
        var i = 1
        while (true) {
            val cand = if (dot > 0) name.substring(0, dot) + " ($i)" + name.substring(dot)
                       else "$name ($i)"
            if (used.add(cand.lowercase(Locale.US))) return cand
            i++
        }
    }

    // ---------------------------------------------------------------- ZIP

    /**
     * Iterasi entri ZIP; [handler] menerima stream isi entri (hanya valid
     * selama handler jalan) dan mengembalikan false untuk berhenti.
     * Entri terenkripsi melempar exception saat dibaca — pemanggil yang
     * mengubahnya jadi pesan jujur.
     */
    fun forEachZipEntry(input: InputStream, handler: (Entry, InputStream) -> Boolean) {
        val zip = ZipInputStream(input.buffered())
        while (true) {
            val ze = zip.nextEntry ?: break
            val entry = Entry(ze.name, ze.size, ze.isDirectory)
            val keepGoing = handler(entry, zip)
            zip.closeEntry()
            if (!keepGoing) break
        }
    }

    fun parseZip(input: InputStream): List<Entry> {
        val out = ArrayList<Entry>()
        forEachZipEntry(input) { e, _ -> out.add(e); true }
        return out
    }

    // ---------------------------------------------------------------- TAR

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var got = 0
        while (got < buf.size) {
            val r = input.read(buf, got, buf.size - got)
            if (r < 0) break
            got += r
        }
        return got
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        val buf = ByteArray(8192)
        while (left > 0) {
            val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (r < 0) break
            left -= r
        }
    }

    private fun tarString(block: ByteArray, off: Int, len: Int): String {
        var end = off
        val limit = off + len
        while (end < limit && block[end] != 0.toByte()) end++
        return String(block, off, end - off, Charsets.UTF_8).trim()
    }

    /** Ukuran TAR: oktal ASCII, atau base-256 biner bila bit tertinggi menyala. */
    private fun tarSize(block: ByteArray, off: Int, len: Int): Long {
        if (block[off].toInt() and 0x80 != 0) {
            var v = (block[off].toInt() and 0x7F).toLong()
            for (i in off + 1 until off + len) {
                v = (v shl 8) or (block[i].toInt() and 0xFF).toLong()
            }
            return v
        }
        val s = tarString(block, off, len).trim()
        if (s.isEmpty()) return 0
        return s.toLongOrNull(8) ?: 0
    }

    /** Stream terbatas tepat [size] byte dari stream TAR di bawahnya. */
    private class LimitedInputStream(
        private val base: InputStream, private var remaining: Long
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val r = base.read()
            if (r >= 0) remaining--
            return r
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val r = base.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (r > 0) remaining -= r
            return r
        }
        fun drain() { skipFully(base, remaining); remaining = 0 }
    }

    /**
     * Iterasi entri TAR (header ustar 512 byte). Menangani prefix ustar,
     * nama panjang GNU ('L'), dan header pax ('x'/'g', kunci path=).
     * [handler] menerima stream isi entri; sisa yang tak dibaca dilewati
     * beserta padding ke kelipatan 512. Return false = berhenti.
     */
    fun forEachTarEntry(input: InputStream, handler: (Entry, InputStream) -> Boolean) {
        val src = input.buffered()
        val block = ByteArray(512)
        var longName: String? = null
        var paxPath: String? = null
        while (true) {
            val got = readFully(src, block)
            if (got < 512) break
            if (block.all { it == 0.toByte() }) break // blok nol = akhir arsip
            val name0 = tarString(block, 0, 100)
            val size = tarSize(block, 124, 12)
            val type = block[156].toInt().toChar()
            val prefix = tarString(block, 345, 155)
            val padded = ((size + 511) / 512) * 512
            when (type) {
                'L' -> { // nama panjang GNU untuk entri berikutnya
                    val data = ByteArray(size.toInt().coerceAtMost(64 * 1024))
                    readFully(src, data)
                    skipFully(src, padded - data.size)
                    longName = String(data, Charsets.UTF_8).trimEnd('\u0000').trim()
                    continue
                }
                'x', 'g' -> { // header pax: "LEN KEY=VALUE\n" berurutan
                    val data = ByteArray(size.toInt().coerceAtMost(256 * 1024))
                    readFully(src, data)
                    skipFully(src, padded - data.size)
                    if (type == 'x') {
                        val text = String(data, Charsets.UTF_8)
                        var i = 0
                        while (i < text.length) {
                            val sp = text.indexOf(' ', i)
                            if (sp < 0) break
                            val len = text.substring(i, sp).toIntOrNull() ?: break
                            if (len <= 0 || i + len > text.length) break
                            val rec = text.substring(sp + 1, i + len).trimEnd('\n')
                            if (rec.startsWith("path=")) paxPath = rec.substring(5)
                            i += len
                        }
                    }
                    continue
                }
                'K' -> { skipFully(src, padded); continue } // tautan panjang, abaikan
            }
            val rawName = paxPath ?: longName
                ?: if (prefix.isNotEmpty()) "$prefix/$name0" else name0
            longName = null; paxPath = null
            val isDir = type == '5' || rawName.endsWith("/")
            val entry = Entry(rawName, if (isDir) 0 else size, isDir)
            val limited = LimitedInputStream(src, size)
            val keepGoing = handler(entry, limited)
            limited.drain()
            skipFully(src, padded - size)
            if (!keepGoing) break
        }
    }

    /** Daftar entri TAR saja (data dilewati dengan benar). */
    fun parseTar(input: InputStream): List<Entry> {
        val out = ArrayList<Entry>()
        forEachTarEntry(input) { e, _ -> out.add(e); true }
        return out
    }

    // ------------------------------------------------------------ ekstrak

    /**
     * Ekstrak lewat [sink] (tulis satu file). [selected] null = semua file;
     * selain itu hanya path ternormalisasi di himpunan itu.
     * Entri tak aman (zip-slip) ditolak + dicatat, tidak pernah ditulis.
     * [onProgress] (selesai, totalDiketahui-atau--1, nama) dipanggil per file.
     */
    fun extract(
        kind: Kind,
        input: InputStream,
        selected: Set<String>?,
        totalFiles: Int,
        isCancelled: () -> Boolean,
        onProgress: (Int, Int, String) -> Unit,
        sink: (Entry, InputStream) -> Unit
    ): ExtractResult {
        val extracted = ArrayList<String>()
        val rejected = ArrayList<String>()
        val failed = ArrayList<String>()
        var cancelled = false
        var done = 0
        val handler: (Entry, InputStream) -> Boolean = { entry, stream ->
            when {
                isCancelled() -> { cancelled = true; false }
                entry.isDir -> true
                else -> {
                    val path = normalizePath(entry.name)
                    when {
                        selected != null && path !in selected -> true
                        !isSafePath(entry.name) || path.isEmpty() -> {
                            rejected.add(entry.name); true
                        }
                        else -> {
                            try {
                                sink(Entry(path, entry.size, false), stream)
                                extracted.add(path)
                            } catch (e: Exception) {
                                if (!isCancelled()) {
                                    failed.add("$path (${e.message ?: "gagal"})")
                                }
                            }
                            done++
                            onProgress(done, totalFiles, path)
                            val stop = isCancelled()
                            if (stop) cancelled = true
                            !stop
                        }
                    }
                }
            }
        }
        when (kind) {
            Kind.ZIP -> forEachZipEntry(input, handler)
            Kind.TAR, Kind.TAR_GZ -> forEachTarEntry(input, handler)
            else -> throw IllegalArgumentException("Format arsip tidak didukung: $kind")
        }
        return ExtractResult(extracted, rejected, failed, cancelled)
    }

    /**
     * Ekstrak ZIP/TAR ke folder lokal (dipakai harness JVM; di Android
     * pemanggil memakai [extract] dengan sink MediaStore).
     * Pemeriksaan kanonis ganda di atas isSafePath.
     */
    fun extractToDir(
        kind: Kind,
        input: InputStream,
        destDir: File,
        selected: Set<String>? = null
    ): ExtractResult {
        destDir.mkdirs()
        val destCanon = destDir.canonicalFile
        return extract(kind, input, selected, -1, { false }, { _, _, _ -> }) { entry, stream ->
            val target = File(destCanon, entry.name).canonicalFile
            require(target.path.startsWith(destCanon.path + File.separator)) {
                "Path keluar folder tujuan: ${entry.name}"
            }
            target.parentFile?.mkdirs()
            FileOutputStream(target).use { out -> stream.copyTo(out) }
        }
    }
}

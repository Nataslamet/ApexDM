package com.apexdm.app

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Mesin download ApexDM: probe + unduh multi-koneksi Range dengan
 * pause/resume. Murni JVM (tanpa Android) supaya bisa diuji lokal.
 * File dipecah jadi chunk; sejumlah worker (koneksi) mengambil chunk
 * dari antrean, jadi worker yang selesai duluan membantu sisanya.
 */
object Engine {

    const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Mobile) ApexDM/1.1.0"
    private const val CONNECT_TIMEOUT = 20_000
    private const val READ_TIMEOUT = 30_000
    private const val MAX_REDIRECTS = 6
    private const val MAX_RETRIES = 5
    private const val BUFFER = 64 * 1024

    class Probe {
        var finalUrl: String = ""
        var name: String = "unduhan"
        var size: Long = -1
        var mime: String? = null
        var ranges: Boolean = false
        var rangesProven: Boolean = false
    }

    /** Header tambahan per download (cookie/referer/UA dari browser). */
    class Headers(
        var cookie: String? = null,
        var referer: String? = null,
        var userAgent: String? = null
    )

    class Job(
        var url: String,
        var size: Long = -1,
        var ranges: Boolean = false,
        var connections: Int = 8,
        var segments: MutableList<Util.Segment> = mutableListOf(),
        var partFile: File,
        var headers: Headers = Headers(),
        var retry: Boolean = true
    )

    enum class Result { DONE, PAUSED, CANCELLED }

    interface Listener {
        fun onProgress(downloadedTotal: Long)
        fun onNote(note: String)
    }

    /** Pembatas kecepatan global (byte/detik, 0 = tanpa batas). */
    class RateLimiter(@Volatile var bytesPerSec: Long = 0) {
        private var windowStart = System.currentTimeMillis()
        private var windowBytes = 0L
        @Synchronized
        fun acquire(n: Int, stopped: () -> Boolean) {
            val limit = bytesPerSec
            if (limit <= 0) return
            while (!stopped()) {
                val now = System.currentTimeMillis()
                if (now - windowStart >= 1000) { windowStart = now; windowBytes = 0 }
                if (windowBytes + n <= limit) { windowBytes += n; return }
                val wait = (1000 - (now - windowStart)).coerceIn(10, 1000)
                try { Thread.sleep(minOf(wait, 100)) } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt(); return
                }
            }
        }
    }

    class Control {
        @Volatile var pauseRequested = false
        @Volatile var cancelRequested = false
        internal val active: MutableSet<HttpURLConnection> =
            Collections.newSetFromMap(ConcurrentHashMap())
        fun requestPause() { pauseRequested = true; disconnectAll() }
        fun requestCancel() { cancelRequested = true; disconnectAll() }
        fun stopped(): Boolean = pauseRequested || cancelRequested
        internal fun disconnectAll() {
            for (c in active) try { c.disconnect() } catch (e: Exception) { }
        }
    }

    class HttpError(val code: Int) : IOException("Server menjawab HTTP $code" + hint(code)) {
        companion object {
            fun hint(code: Int): String = when (code) {
                401, 403 -> " — link mungkin butuh login/cookie browser, atau sudah kedaluwarsa"
                404, 410 -> " — file tidak ditemukan / link sudah mati"
                416 -> " — rentang byte ditolak server"
                429 -> " — server membatasi permintaan, coba lagi nanti"
                else -> if (code >= 500) " — server sedang bermasalah, coba lagi nanti" else ""
            }
        }
    }

    // ---------------------------------------------------------------- probe

    fun probe(url: String, headers: Headers = Headers()): Probe {
        if (!Util.isHttpUrl(url)) throw IOException("Link tidak valid. Tempel link http:// atau https:// yang lengkap.")
        val p = Probe(); p.finalUrl = url.trim()
        var headCd: String? = null
        var headError: IOException? = null
        try {
            val c = open("HEAD", p.finalUrl, null, headers)
            try {
                val code = c.responseCode
                if (code in 200..299) {
                    p.finalUrl = c.url.toString()
                    headCd = c.getHeaderField("Content-Disposition")
                    p.mime = c.contentType
                    p.size = c.contentLengthLong
                    p.ranges = Util.acceptsRanges(c.getHeaderField("Accept-Ranges"))
                } else headError = HttpError(code)
            } finally { c.disconnect() }
        } catch (e: IOException) { headError = e }

        val headDead = headError is HttpError && (headError.code == 404 || headError.code == 410)
        var getCd: String? = null
        var getError: IOException? = null
        if (!headDead) {
            try {
                val c = open("GET", p.finalUrl, "bytes=0-0", headers)
                try {
                    when (val code = c.responseCode) {
                        206 -> {
                            p.finalUrl = c.url.toString()
                            getCd = c.getHeaderField("Content-Disposition")
                            if (p.mime == null) p.mime = c.contentType
                            val total = Util.totalFromContentRange(c.getHeaderField("Content-Range"))
                            if (total > 0) p.size = total
                            p.ranges = true; p.rangesProven = true
                        }
                        in 200..299 -> {
                            p.finalUrl = c.url.toString()
                            getCd = c.getHeaderField("Content-Disposition")
                            if (p.mime == null) p.mime = c.contentType
                            val len = c.contentLengthLong
                            if (len > 0 && p.size <= 0) p.size = len
                            p.ranges = false; p.rangesProven = false
                        }
                        416 -> {
                            val total = Util.totalFromContentRange(c.getHeaderField("Content-Range"))
                            if (total >= 0) p.size = total
                            p.ranges = false
                        }
                        else -> getError = HttpError(code)
                    }
                } finally { c.disconnect() }
            } catch (e: IOException) { getError = e }
        }
        if (headError != null && (headDead || getError != null)) {
            throw if (getError is HttpError) getError else headError
        }
        p.name = Util.resolveName(getCd ?: headCd, p.finalUrl, p.mime)
        return p
    }

    // ------------------------------------------------------------- download

    fun download(job: Job, control: Control, listener: Listener,
                 limiter: RateLimiter = RateLimiter()): Result {
        job.partFile.parentFile?.mkdirs()
        val multi = job.ranges && job.size > 0
        if (job.segments.isEmpty()) {
            // PENTING: isi list yang sama, jangan ganti referensi. Manager/UI
            // memegang list ini (item.segments); menggantinya membuat UI dan
            // penyimpanan membaca list lama yang kosong -> progres tampil 0 B
            // padahal byte mengalir (bug v1.0.1 pada file besar).
            val planned = when {
                multi -> Util.planSegments(job.size, job.connections)
                job.size > 0 -> mutableListOf(Util.Segment(0, job.size - 1))
                else -> mutableListOf(Util.Segment(0, -1))
            }
            job.segments.addAll(planned)
        }
        if (!job.ranges) {
            val have = Util.totalDownloaded(job.segments)
            if (have > 0) {
                listener.onNote("Server tidak mendukung resume, download diulang dari awal.")
                job.segments.forEach { it.downloaded = 0 }
            } else if (job.size > 0) {
                listener.onNote("Server tidak mendukung multi-koneksi/resume, download jalan 1 koneksi.")
            } else {
                listener.onNote("Ukuran file tidak diketahui server, download jalan 1 koneksi.")
            }
            RandomAccessFile(job.partFile, "rw").use { it.setLength(0) }
        } else if (job.size > 0) {
            RandomAccessFile(job.partFile, "rw").use {
                if (it.length() != job.size) it.setLength(job.size)
            }
        } else if (!job.partFile.exists()) job.partFile.createNewFile()

        // Laporkan posisi awal (segmen baru terencana / resume) supaya UI dan
        // penyimpanan langsung konsisten, lalu batasi laporan berikutnya
        // ±2x/detik: byte parsial di dalam chunk tetap terbaca live dari
        // seg.downloaded, tapi UI/notifikasi tidak dibanjiri tiap buffer.
        listener.onProgress(Util.totalDownloaded(job.segments))
        val lastReport = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        val reporting = object : Listener {
            override fun onProgress(downloadedTotal: Long) {
                val now = System.currentTimeMillis()
                val prev = lastReport.get()
                if (now - prev >= 500 && lastReport.compareAndSet(prev, now)) {
                    listener.onProgress(downloadedTotal)
                }
            }
            override fun onNote(note: String) = listener.onNote(note)
        }

        val pending = job.segments.filter { !it.isComplete() }
        val next = AtomicInteger(0)
        val failure = AtomicReference<IOException?>(null)
        val workers = if (multi) job.connections.coerceIn(1, 16) else 1
        val threads = (0 until minOf(workers, maxOf(1, pending.size))).map { w ->
            Thread({
                while (!control.stopped() && failure.get() == null) {
                    val i = next.getAndIncrement()
                    if (i >= pending.size) break
                    try {
                        downloadSegment(job, pending[i], control, reporting, limiter)
                    } catch (e: IOException) {
                        if (!control.stopped()) {
                            failure.compareAndSet(null, e)
                            control.disconnectAll()
                        }
                    }
                }
            }, "apexdm-worker-$w")
        }
        threads.forEach { it.start() }
        for (t in threads) {
            var joined = false
            while (!joined) {
                try { t.join(); joined = true }
                catch (e: InterruptedException) {
                    Thread.currentThread().interrupt(); control.requestPause()
                }
            }
        }
        // Angka akhir yang persis (termasuk saat pause) untuk UI + simpan.
        listener.onProgress(Util.totalDownloaded(job.segments))
        if (control.cancelRequested) return Result.CANCELLED
        if (control.pauseRequested) return Result.PAUSED
        failure.get()?.let { throw it }

        val got = Util.totalDownloaded(job.segments)
        if (job.size > 0 && got != job.size) {
            throw IOException("Download belum utuh: dapat ${Util.formatBytes(got)} dari " +
                "${Util.formatBytes(job.size)}. Tekan Lanjut untuk meneruskan.")
        }
        if (job.size > 0 && job.partFile.length() != job.size) {
            throw IOException("Ukuran file hasil tidak cocok dengan server " +
                "(${Util.formatBytes(job.partFile.length())} vs ${Util.formatBytes(job.size)}).")
        }
        if (job.size <= 0) {
            val len = job.partFile.length()
            if (len == 0L) throw IOException("Server mengirim file kosong (0 byte).")
            job.size = len
            for (s in job.segments) if (s.end < 0) { s.end = len - 1; s.downloaded = len }
        }
        listener.onProgress(Util.totalDownloaded(job.segments))
        return Result.DONE
    }

    private fun downloadSegment(job: Job, seg: Util.Segment, control: Control,
                                listener: Listener, limiter: RateLimiter) {
        var attempt = 0
        while (!seg.isComplete() && !control.stopped()) {
            try {
                val from = seg.nextByte()
                val range = if (job.ranges || from > 0)
                    "bytes=$from-" + if (seg.end >= 0) seg.end.toString() else "" else null
                val c = open("GET", job.url, range, job.headers)
                control.active.add(c)
                try {
                    val code = c.responseCode
                    if (code == 416 && seg.end >= 0 && from > seg.end) {
                        seg.downloaded = seg.length(); return
                    }
                    if (code !in 200..299) throw HttpError(code)
                    if (range != null && code == 200 && (job.segments.size > 1 || from > 0)) {
                        throw IOException("Server menolak permintaan Range saat download berjalan. " +
                            "Tekan Lanjut untuk mencoba lagi.")
                    }
                    if (code == 206) {
                        val start = Util.startFromContentRange(c.getHeaderField("Content-Range"))
                        if (start >= 0 && start != from) {
                            throw IOException("Server mengirim byte dari posisi yang salah ($start, diminta $from).")
                        }
                    }
                    val input = c.inputStream
                    RandomAccessFile(job.partFile, "rw").use { raf ->
                        raf.seek(from)
                        val buf = ByteArray(BUFFER)
                        while (!control.stopped()) {
                            val n = input.read(buf)
                            if (n == -1) break
                            var write = n
                            if (seg.end >= 0) {
                                val remain = seg.end - seg.nextByte() + 1
                                if (remain <= 0) break
                                if (write > remain) write = remain.toInt()
                            }
                            limiter.acquire(write) { control.stopped() }
                            raf.write(buf, 0, write)
                            seg.downloaded += write
                            listener.onProgress(Util.totalDownloaded(job.segments))
                            if (seg.isComplete()) break
                        }
                    }
                    try { input.close() } catch (e: Exception) { }
                } finally {
                    control.active.remove(c); c.disconnect()
                }
                if (control.stopped() || seg.isComplete()) return
                if (seg.end < 0) { seg.end = seg.nextByte() - 1; return }
                throw IOException("Koneksi putus di tengah download.")
            } catch (e: IOException) {
                if (control.stopped()) return
                attempt++
                if (attempt > if (job.retry) MAX_RETRIES else 0) throw e
                val waitMs = minOf(16_000L, 1000L shl (attempt - 1))
                var slept = 0L
                while (slept < waitMs && !control.stopped()) {
                    try { Thread.sleep(minOf(200L, waitMs - slept)) }
                    catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt(); return
                    }
                    slept += 200
                }
            }
        }
    }

    /** Buka koneksi, ikuti redirect manual (termasuk ganti skema http/https). */
    internal fun open(method: String, url: String, range: String?,
                      headers: Headers): HttpURLConnection {
        var current = url
        var m = method
        for (i in 0..MAX_REDIRECTS) {
            val c = URL(current).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = CONNECT_TIMEOUT
            c.readTimeout = READ_TIMEOUT
            c.requestMethod = m
            c.setRequestProperty("User-Agent", headers.userAgent ?: USER_AGENT)
            c.setRequestProperty("Accept-Encoding", "identity")
            c.setRequestProperty("Accept", "*/*")
            headers.cookie?.let { if (it.isNotBlank()) c.setRequestProperty("Cookie", it) }
            headers.referer?.let { if (it.isNotBlank()) c.setRequestProperty("Referer", it) }
            if (range != null) c.setRequestProperty("Range", range)
            val code = c.responseCode
            if (code in intArrayOf(301, 302, 303, 307, 308)) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc.isNullOrBlank()) {
                    throw IOException("Server mengalihkan (HTTP $code) tanpa alamat tujuan.")
                }
                current = URL(URL(current), loc.trim()).toString()
                if (code == 303) m = "GET"
                continue
            }
            return c
        }
        throw IOException("Terlalu banyak pengalihan (redirect) dari server.")
    }
}

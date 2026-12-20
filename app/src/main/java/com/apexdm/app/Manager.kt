package com.apexdm.app

import android.content.ContentValues
import android.content.Context
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Pengelola antrean download: probe -> unduh multi-koneksi -> checksum ->
 * terbitkan ke Download/ApexDM/<kategori> via MediaStore.
 */
class Manager private constructor(private val app: Context) {

    val store = Store(app)
    val prefs = Prefs(app)
    val items: MutableList<Item> = store.load()
    val limiter = Engine.RateLimiter()
    private val controls = ConcurrentHashMap<String, Engine.Control>()
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "apexdm-manager").apply { isDaemon = true }
    }
    @Volatile var listener: (() -> Unit)? = null
    private var lastSave = 0L
    private var lastNotify = 0L

    init {
        limiter.bytesPerSec = prefs.speedLimitKbps.toLong() * 1024
    }

    companion object {
        @Volatile private var instance: Manager? = null
        fun get(context: Context): Manager =
            instance ?: synchronized(this) {
                instance ?: Manager(context.applicationContext).also { instance = it }
            }
    }

    fun item(id: String): Item? = items.firstOrNull { it.id == id }
    fun activeCount(): Int = items.count { it.isActive() }

    /** Untuk badge nav: download aktif tersembunyi tidak dihitung. */
    fun visibleActiveCount(): Int =
        Util.visibleActiveCount(items.map { it.isActive() to it.hiddenFromList })

    @Synchronized
    fun add(url: String, headers: Engine.Headers = Engine.Headers(),
            nameHint: String? = null, startNow: Boolean = true): Item =
        addConfigured(url, headers, DownloadOptions(name = nameHint), startNow)

    @Synchronized
    fun addConfigured(url: String, headers: Engine.Headers,
                      options: DownloadOptions, startNow: Boolean): Item {
        val item = Item(
            url = url.trim(),
            name = options.name ?: Util.nameFromUrl(url) ?: "unduhan",
            size = options.size,
            mime = options.mime,
            ranges = options.ranges,
            connections = (options.connections ?: prefs.connections).coerceIn(1, 16),
            cookie = headers.cookie,
            referer = headers.referer,
            userAgent = headers.userAgent,
            categoryOverride = options.category,
            wifiOnly = options.wifiOnly,
            nightOnly = options.nightOnly,
            retry = options.retry,
            hidden = options.hidden,
            hiddenFromList = options.hiddenFromList,
            status = if (startNow) Status.QUEUED else Status.PAUSED
        )
        items.add(0, item)
        persist(force = true); notifyChanged(force = true)
        if (startNow) pump()
        return item
    }

    fun pause(item: Item) {
        controls[item.id]?.requestPause()
        if (!item.isActive()) {
            item.status = Status.PAUSED; item.speedBps = 0.0
            persist(force = true); notifyChanged(force = true)
        }
    }

    fun resume(item: Item) {
        if (item.isActive() || item.status == Status.DONE) return
        item.error = null
        item.status = Status.QUEUED
        persist(force = true); notifyChanged(force = true)
        pump()
    }

    /**
     * Sembunyikan bekas download dari daftar. [hideFile] sekalian mengganti
     * nama file fisik jadi diawali titik via MediaStore. Mengembalikan
     * pesan hasil (jujur bila rename gagal; item tetap tersembunyi).
     */
    fun hideFromList(item: Item, hideFile: Boolean): String {
        item.hiddenFromList = true
        var msg = "Disembunyikan dari daftar."
        if (hideFile) {
            msg = when {
                item.savedUri == null ->
                    "Disembunyikan dari daftar. File fisik tidak ditemukan, jadi tidak ikut disembunyikan."
                item.hidden || (item.savedName?.startsWith(".") == true) -> {
                    item.hidden = true
                    "Disembunyikan dari daftar dan file."
                }
                renameSaved(item, Util.hiddenFileName(item.savedName ?: item.name)) -> {
                    item.hidden = true
                    "Disembunyikan dari daftar dan file."
                }
                else ->
                    "Disembunyikan dari daftar, tapi file gagal disembunyikan (rename ditolak sistem)."
            }
        }
        persist(force = true); notifyChanged(force = true)
        return msg
    }

    /** Tampilkan lagi di daftar; nama file titik dikembalikan aslinya. */
    fun showInList(item: Item): String {
        item.hiddenFromList = false
        var msg = "Ditampilkan lagi di daftar."
        val saved = item.savedName
        if (item.hidden && item.savedUri != null && saved != null && saved.startsWith(".")) {
            if (renameSaved(item, Util.shownFileName(saved))) {
                item.hidden = false
                msg = "Ditampilkan lagi, nama file dikembalikan."
            } else {
                msg = "Ditampilkan lagi di daftar, tapi nama file gagal dikembalikan (masih diawali titik)."
            }
        } else if (item.hidden && item.savedUri == null) {
            // Belum terbit ke Download (masih mengunduh): batalkan rencana titik.
            item.hidden = false
        }
        persist(force = true); notifyChanged(force = true)
        return msg
    }

    /** Ganti DISPLAY_NAME file tersimpan; savedName disegarkan dari MediaStore. */
    private fun renameSaved(item: Item, newName: String): Boolean {
        val uri = item.savedUri?.let { android.net.Uri.parse(it) } ?: return false
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, newName)
            }
            if (app.contentResolver.update(uri, values, null, null) <= 0) return false
            app.contentResolver.query(uri,
                arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) item.savedName = c.getString(0)
            }
            item.savedName == newName
        } catch (e: Exception) { false }
    }

    /** Hapus semua bekas tersembunyi dari daftar saja; file fisik tetap. */
    fun clearHiddenHistory(): Int {
        val targets = items.filter { it.hiddenFromList }
        for (item in targets) {
            controls[item.id]?.requestCancel()
            store.partFile(item).delete()
        }
        items.removeAll(targets.toSet())
        persist(force = true); notifyChanged(force = true)
        pump()
        return targets.size
    }

    fun cancelAndDelete(item: Item, deleteFile: Boolean) {
        controls[item.id]?.requestCancel()
        items.remove(item)
        store.partFile(item).delete()
        if (deleteFile && item.savedUri != null) {
            try {
                app.contentResolver.delete(android.net.Uri.parse(item.savedUri), null, null)
            } catch (e: Exception) { }
        }
        persist(force = true); notifyChanged(force = true)
        pump()
    }

    fun probeOnly(url: String, headers: Engine.Headers,
                  callback: (Engine.Probe?, String?) -> Unit) {
        pool.execute {
            try {
                val p = Engine.probe(url, headers)
                callback(p, null)
            } catch (e: Exception) {
                callback(null, e.message ?: "Gagal memeriksa link.")
            }
        }
    }

    private fun gateBlocked(item: Item): String? {
        if ((item.wifiOnly ?: prefs.wifiOnly) && !onWifi())
            return "Menunggu WiFi (mode WiFi saja aktif)"
        if (item.nightOnly ?: prefs.nightOnly) {
            val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            if (h >= 6) return "Menunggu jadwal malam (00.00–06.00)"
        }
        return null
    }

    private fun onWifi(): Boolean {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    @Synchronized
    fun pump() {
        for (item in items) {
            if (activeCount() >= prefs.maxConcurrent.coerceIn(1, 5)) break
            if (item.status == Status.QUEUED || item.status == Status.WAITING) {
                val gate = gateBlocked(item)
                if (gate != null) {
                    item.status = Status.WAITING; item.note = gate
                } else {
                    item.note = null
                    start(item)
                }
            }
        }
        if (activeCount() > 0) DownloadService.start(app)
        notifyChanged()
    }

    private fun start(item: Item) {
        item.status = Status.PROBING
        val control = Engine.Control()
        controls[item.id] = control
        pool.execute {
            val startedAt = System.currentTimeMillis()
            try {
                if (item.size <= 0) {
                    val p = Engine.probe(item.url, headersOf(item))
                    item.url = p.finalUrl
                    if (item.name.isBlank() || item.name == "unduhan") item.name = p.name
                    item.size = p.size
                    if (item.mime == null) item.mime = p.mime
                    item.ranges = p.ranges
                }
                if (control.stopped()) {
                    item.status = Status.PAUSED
                    return@execute
                }
                item.status = Status.DOWNLOADING
                persist(force = true); notifyChanged(force = true)
                DownloadService.start(app)
                var lastBytes = item.downloaded()
                var lastTime = System.currentTimeMillis()
                val job = Engine.Job(
                    url = item.url, size = item.size, ranges = item.ranges,
                    connections = item.connections, segments = item.segments,
                    partFile = store.partFile(item), headers = headersOf(item),
                    retry = item.retry
                )
                val result = Engine.download(job, control, object : Engine.Listener {
                    override fun onProgress(downloadedTotal: Long) {
                        // downloadedTotal = byte live semua segmen (termasuk
                        // parsial di dalam chunk); angka yang sama dipakai UI,
                        // notifikasi, ETA, dan yang disimpan berkala di bawah.
                        synchronized(item) {
                            val now = System.currentTimeMillis()
                            val dt = now - lastTime
                            if (dt >= 500 && downloadedTotal >= lastBytes) {
                                val inst = (downloadedTotal - lastBytes) * 1000.0 / dt
                                item.speedBps = if (item.speedBps <= 0) inst
                                                else item.speedBps * 0.6 + inst * 0.4
                                lastBytes = downloadedTotal; lastTime = now
                            }
                        }
                        persist(); notifyChanged()
                    }
                    override fun onNote(note: String) { item.note = note }
                }, limiter)
                item.segments = job.segments
                item.size = job.size
                item.activeMs += System.currentTimeMillis() - startedAt
                item.speedBps = 0.0
                when (result) {
                    Engine.Result.DONE -> finish(item)
                    Engine.Result.PAUSED -> item.status = Status.PAUSED
                    Engine.Result.CANCELLED -> item.status = Status.PAUSED
                }
            } catch (e: Exception) {
                item.activeMs += System.currentTimeMillis() - startedAt
                item.speedBps = 0.0
                if (control.pauseRequested) {
                    item.status = Status.PAUSED
                } else {
                    item.status = Status.ERROR
                    item.error = e.message ?: "Download gagal."
                }
            } finally {
                controls.remove(item.id)
                persist(force = true); notifyChanged(force = true)
                DownloadService.refresh(app)
                pump()
            }
        }
    }

    private fun headersOf(item: Item) = Engine.Headers(item.cookie, item.referer, item.userAgent)

    private fun finish(item: Item) {
        val part = store.partFile(item)
        item.sha256 = sha256(part)
        val published = publish(item, part)
        if (published != null) {
            item.savedUri = published.first
            item.savedName = published.second
            part.delete()
            item.note = "Tersimpan di Download/ApexDM/${item.category()}"
        } else {
            item.note = "Selesai, file ada di penyimpanan aplikasi (gagal menerbitkan ke Download)."
        }
        item.status = Status.DONE
        item.finishedAt = System.currentTimeMillis()
        item.error = null
        notifyDone(item)
    }

    /** Notifikasi selesai; item tersembunyi generik, tanpa nama/link. */
    private fun notifyDone(item: Item) {
        try {
            val nm = app.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel("apexdm_downloads") == null) {
                nm.createNotificationChannel(NotificationChannel(
                    "apexdm_downloads", "Download ApexDM",
                    NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Progres download file"
                })
            }
            val open = PendingIntent.getActivity(app, 3,
                Intent(app, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_DOWNLOAD)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notif = Notification.Builder(app, "apexdm_downloads")
                .setSmallIcon(R.drawable.ic_stat_download)
                .setContentTitle(if (item.hiddenFromList) "Download selesai" else item.name)
                .setContentText(
                    if (item.hiddenFromList) "File tersimpan."
                    else "Selesai • ${Util.formatBytes(item.size)}")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(2000 + (item.id.hashCode() and 0x3FF), notif)
        } catch (e: Exception) { }
    }

    /** Salin file parsial ke MediaStore Download/ApexDM/<kategori>. */
    private fun publish(item: Item, part: File): Pair<String, String>? {
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            val resolver = app.contentResolver
            val relPath = Environment.DIRECTORY_DOWNLOADS + "/ApexDM/" + item.category()
            val baseName = if (item.hidden && !item.name.startsWith("."))
                "." + item.name else item.name
            var display = baseName
            var attempt = 0
            while (existsInDownloads(relPath, display) && attempt < 50) {
                attempt++
                val dot = baseName.lastIndexOf('.')
                display = if (dot > 0) baseName.substring(0, dot) + " ($attempt)" + baseName.substring(dot)
                          else baseName + " ($attempt)"
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, display)
                put(MediaStore.Downloads.MIME_TYPE, item.mime ?: mimeOf(item.name))
                put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(part).use { input -> input.copyTo(out, 128 * 1024) }
            } ?: return null
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            uri.toString() to display
        } catch (e: Exception) { null }
    }

    private fun existsInDownloads(relPath: String, display: String): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        return try {
            app.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.RELATIVE_PATH}=? AND ${MediaStore.Downloads.DISPLAY_NAME}=?",
                arrayOf("$relPath/", display), null
            )?.use { it.count > 0 } ?: false
        } catch (e: Exception) { false }
    }

    fun mimeOf(name: String): String = when (Util.extensionOf(name)) {
        "mp4", "m4v" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"
        "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "ogg", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"; "wav" -> "audio/wav"; "aac" -> "audio/aac"
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"; "rar" -> "application/x-rar-compressed"
        "7z" -> "application/x-7z-compressed"; "pdf" -> "application/pdf"
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"
        "gif" -> "image/gif"; "txt" -> "text/plain"; "epub" -> "application/epub+zip"
        else -> "application/octet-stream"
    }

    fun openIntent(item: Item): Intent? {
        val uri = item.savedUri?.let { android.net.Uri.parse(it) } ?: return null
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, item.mime ?: mimeOf(item.name))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun shareIntent(item: Item): Intent {
        val send = Intent(Intent.ACTION_SEND)
        val uri = item.savedUri?.let { android.net.Uri.parse(it) }
        if (uri != null && item.status == Status.DONE) {
            send.type = item.mime ?: mimeOf(item.name)
            send.putExtra(Intent.EXTRA_STREAM, uri)
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            send.type = "text/plain"
            send.putExtra(Intent.EXTRA_TEXT, item.url)
        }
        return Intent.createChooser(send, "Bagikan").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    @Synchronized
    fun persist(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSave < 2000) return
        lastSave = now
        store.save(items)
    }

    fun notifyChanged(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotify < 400) return
        lastNotify = now
        listener?.invoke()
    }

    private fun sha256(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) { null }
}

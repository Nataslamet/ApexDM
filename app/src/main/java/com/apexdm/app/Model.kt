package com.apexdm.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class Status { QUEUED, PROBING, DOWNLOADING, PAUSED, DONE, ERROR, WAITING }

class Item(
    var id: String = UUID.randomUUID().toString(),
    var url: String = "",
    var name: String = "unduhan",
    var size: Long = -1,
    var mime: String? = null,
    var ranges: Boolean = false,
    var connections: Int = 8,
    var status: Status = Status.QUEUED,
    var segments: MutableList<Util.Segment> = mutableListOf(),
    var cookie: String? = null,
    var referer: String? = null,
    var userAgent: String? = null,
    var createdAt: Long = System.currentTimeMillis(),
    var finishedAt: Long = 0,
    var activeMs: Long = 0,
    var error: String? = null,
    var note: String? = null,
    var sha256: String? = null,
    var savedUri: String? = null,
    var savedName: String? = null,
    /** Kategori folder pilihan pengguna; null = otomatis dari nama/mime. */
    var categoryOverride: String? = null,
    /** null = ikut pengaturan global; true/false = pilihan per download. */
    var wifiOnly: Boolean? = null,
    var nightOnly: Boolean? = null,
    var retry: Boolean = true,
    /** File fisik disembunyikan: nama diawali titik di folder tujuan. */
    var hidden: Boolean = false,
    /** Bekas download disembunyikan dari daftar (file tetap ada). */
    var hiddenFromList: Boolean = false,
    @Volatile var speedBps: Double = 0.0
) {
    fun downloaded(): Long = Util.totalDownloaded(segments)
    fun percent(): Int = Util.percent(downloaded(), size)
    fun category(): String = categoryOverride ?: Util.categoryOf(name, mime)
    fun isActive(): Boolean = status == Status.DOWNLOADING || status == Status.PROBING
    fun isFinished(): Boolean = status == Status.DONE

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id); o.put("url", url); o.put("name", name); o.put("size", size)
        o.put("mime", mime ?: JSONObject.NULL); o.put("ranges", ranges)
        o.put("connections", connections); o.put("status", status.name)
        o.put("cookie", cookie ?: JSONObject.NULL)
        o.put("referer", referer ?: JSONObject.NULL)
        o.put("userAgent", userAgent ?: JSONObject.NULL)
        o.put("createdAt", createdAt); o.put("finishedAt", finishedAt)
        o.put("activeMs", activeMs)
        o.put("error", error ?: JSONObject.NULL); o.put("note", note ?: JSONObject.NULL)
        o.put("sha256", sha256 ?: JSONObject.NULL)
        o.put("savedUri", savedUri ?: JSONObject.NULL)
        o.put("savedName", savedName ?: JSONObject.NULL)
        o.put("categoryOverride", categoryOverride ?: JSONObject.NULL)
        o.put("wifiOnly", wifiOnly ?: JSONObject.NULL)
        o.put("nightOnly", nightOnly ?: JSONObject.NULL)
        o.put("retry", retry); o.put("hidden", hidden)
        o.put("hiddenFromList", hiddenFromList)
        val arr = JSONArray()
        for (s in segments) {
            val so = JSONObject()
            so.put("start", s.start); so.put("end", s.end); so.put("downloaded", s.downloaded)
            arr.put(so)
        }
        o.put("segments", arr)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): Item {
            fun str(k: String): String? = if (o.isNull(k)) null else o.optString(k).ifEmpty { null }
            val it = Item(
                id = o.optString("id", UUID.randomUUID().toString()),
                url = o.optString("url"),
                name = o.optString("name", "unduhan"),
                size = o.optLong("size", -1),
                mime = str("mime"),
                ranges = o.optBoolean("ranges"),
                connections = o.optInt("connections", 8),
                cookie = str("cookie"), referer = str("referer"), userAgent = str("userAgent"),
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                finishedAt = o.optLong("finishedAt"),
                activeMs = o.optLong("activeMs"),
                error = str("error"), note = str("note"), sha256 = str("sha256"),
                savedUri = str("savedUri"), savedName = str("savedName"),
                categoryOverride = str("categoryOverride"),
                wifiOnly = if (o.isNull("wifiOnly")) null else o.optBoolean("wifiOnly"),
                nightOnly = if (o.isNull("nightOnly")) null else o.optBoolean("nightOnly"),
                retry = o.optBoolean("retry", true),
                hidden = o.optBoolean("hidden", false),
                hiddenFromList = o.optBoolean("hiddenFromList", false)
            )
            it.status = try { Status.valueOf(o.optString("status", "PAUSED")) }
                        catch (e: Exception) { Status.PAUSED }
            // App ditutup saat jalan -> tampil sebagai dijeda, bisa dilanjut.
            if (it.status == Status.DOWNLOADING || it.status == Status.PROBING) {
                it.status = Status.PAUSED
            }
            val arr = o.optJSONArray("segments")
            if (arr != null) for (i in 0 until arr.length()) {
                val so = arr.optJSONObject(i) ?: continue
                it.segments.add(Util.Segment(
                    so.optLong("start"), so.optLong("end", -1), so.optLong("downloaded")))
            }
            return it
        }
    }
}

/** Penyimpanan daftar download (JSON di filesDir) + file parsial per item. */
class Store(private val context: Context) {
    private val file = File(context.filesDir, "downloads.json")
    val partDir: File = File(context.filesDir, "parts").apply { mkdirs() }

    @Synchronized
    fun load(): MutableList<Item> {
        if (!file.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(file.readText())
            val out = mutableListOf<Item>()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out.add(Item.fromJson(it)) }
            out
        } catch (e: Exception) { mutableListOf() }
    }

    @Synchronized
    fun save(items: List<Item>) {
        try {
            val arr = JSONArray()
            for (it in items) arr.put(it.toJson())
            val tmp = File(context.filesDir, "downloads.json.tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(file)
        } catch (e: Exception) { }
    }

    fun partFile(item: Item): File = File(partDir, item.id + ".part")
}

/** Pengaturan aplikasi (SharedPreferences). */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("apexdm", Context.MODE_PRIVATE)

    var connections: Int
        get() = sp.getInt("connections", 8)
        set(v) = sp.edit().putInt("connections", v).apply()
    var maxConcurrent: Int
        get() = sp.getInt("maxConcurrent", 2)
        set(v) = sp.edit().putInt("maxConcurrent", v).apply()
    /** Batas kecepatan KB/detik, 0 = tanpa batas. */
    var speedLimitKbps: Int
        get() = sp.getInt("speedLimitKbps", 0)
        set(v) = sp.edit().putInt("speedLimitKbps", v).apply()
    /** 0 ikut sistem, 1 terang, 2 gelap. */
    var themeMode: Int
        get() = sp.getInt("themeMode", 0)
        set(v) = sp.edit().putInt("themeMode", v).apply()
    var accent: Int
        get() = sp.getInt("accent", 0)
        set(v) = sp.edit().putInt("accent", v).apply()
    var adblock: Boolean
        get() = sp.getBoolean("adblock", true)
        set(v) = sp.edit().putBoolean("adblock", v).apply()
    var captureMedia: Boolean
        get() = sp.getBoolean("captureMedia", true)
        set(v) = sp.edit().putBoolean("captureMedia", v).apply()
    var wifiOnly: Boolean
        get() = sp.getBoolean("wifiOnly", false)
        set(v) = sp.edit().putBoolean("wifiOnly", v).apply()
    /** Jadwal malam: hanya jalan 00.00–06.00. */
    var nightOnly: Boolean
        get() = sp.getBoolean("nightOnly", false)
        set(v) = sp.edit().putBoolean("nightOnly", v).apply()
    var lastClipboardUrl: String?
        get() = sp.getString("lastClipboardUrl", null)
        set(v) = sp.edit().putString("lastClipboardUrl", v).apply()
    /** Indeks mesin pencari browser (lihat Util.SEARCH_ENGINES), 0 = Google. */
    var searchEngine: Int
        get() = sp.getInt("searchEngine", 0).coerceIn(0, Util.SEARCH_ENGINES.size - 1)
        set(v) = sp.edit().putInt("searchEngine",
            v.coerceIn(0, Util.SEARCH_ENGINES.size - 1)).apply()
    /** Kunci daftar tersembunyi dengan sidik jari/PIN perangkat. */
    var lockHiddenList: Boolean
        get() = sp.getBoolean("lockHiddenList", true)
        set(v) = sp.edit().putBoolean("lockHiddenList", v).apply()
    /** Download dari tab penyamaran otomatis tersembunyi dari daftar. */
    var autoHideIncognito: Boolean
        get() = sp.getBoolean("autoHideIncognito", true)
        set(v) = sp.edit().putBoolean("autoHideIncognito", v).apply()
    var adblockUpdatedAt: Long
        get() = sp.getLong("adblockUpdatedAt", 0)
        set(v) = sp.edit().putLong("adblockUpdatedAt", v).apply()

    /** Pengaturan per situs: host -> JSONObject {adblock, js, desktop, capture}. */
    fun siteSettings(host: String): JSONObject {
        val raw = sp.getString("site:$host", null) ?: return JSONObject()
        return try { JSONObject(raw) } catch (e: Exception) { JSONObject() }
    }
    fun putSiteSettings(host: String, o: JSONObject) {
        sp.edit().putString("site:$host", o.toString()).apply()
    }
}

/** Pilihan dari sheet konfirmasi "Unduh berkas", disimpan per download. */
class DownloadOptions(
    var name: String? = null,
    var size: Long = -1,
    var mime: String? = null,
    var ranges: Boolean = false,
    var connections: Int? = null,
    var category: String? = null,
    var wifiOnly: Boolean? = null,
    var nightOnly: Boolean? = null,
    var retry: Boolean = true,
    var hidden: Boolean = false,
    var hiddenFromList: Boolean = false
)

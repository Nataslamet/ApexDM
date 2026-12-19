package com.apexdm.app

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Blokir iklan berbasis daftar host: bawaan ringkas + pembaruan diam-diam
 * dari daftar publik AdAway (hosts.txt). Gagal update tidak mengganggu.
 */
object Adblock {

    private val BUILTIN = setOf(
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

    @Volatile private var hosts: Set<String> = BUILTIN
    @Volatile private var loaded = false

    fun isBlocked(url: String): Boolean {
        val host = Util.hostOf(url)
        return host.isNotEmpty() && Util.hostBlocked(host, hosts)
    }

    fun count(): Int = hosts.size

    /** Muat daftar hasil update (bila ada) di background; panggil sekali. */
    fun init(context: Context) {
        if (loaded) return
        loaded = true
        Thread({
            try {
                val file = File(context.filesDir, "adblock_hosts.txt")
                if (file.exists() && file.length() > 0) {
                    val parsed = parseHosts(file.readText())
                    if (parsed.size > 100) hosts = BUILTIN + parsed
                }
                val prefs = Prefs(context)
                val week = 7L * 24 * 3600 * 1000
                if (System.currentTimeMillis() - prefs.adblockUpdatedAt > week) {
                    update(context)
                }
            } catch (e: Exception) { }
        }, "apexdm-adblock").apply { isDaemon = true }.start()
    }

    /** Unduh daftar AdAway; simpan hanya bila parse masuk akal. */
    fun update(context: Context): Boolean {
        return try {
            val conn = URL("https://adaway.org/hosts.txt").openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", Engine.USER_AGENT)
            if (conn.responseCode != 200) return false
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val parsed = parseHosts(text)
            if (parsed.size < 100) return false
            File(context.filesDir, "adblock_hosts.txt").writeText(text)
            hosts = BUILTIN + parsed
            Prefs(context).adblockUpdatedAt = System.currentTimeMillis()
            true
        } catch (e: Exception) { false }
    }

    fun parseHosts(text: String): Set<String> {
        val out = HashSet<String>()
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            val parts = t.split(Regex("\\s+"))
            val host = (if (parts.size >= 2) parts[1] else parts[0]).lowercase()
            if (host.contains('.') && host != "localhost" &&
                !host.startsWith("127.") && !host.startsWith("0.0.0.0")) {
                out.add(host)
            }
            if (out.size > 60_000) break
        }
        return out
    }
}

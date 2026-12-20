package com.apexdm.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Message
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File

/** Riwayat + bookmark browser (JSON di filesDir). */
class BrowserStore(context: Context) {
    private val historyFile = File(context.filesDir, "browser_history.json")
    private val bookmarkFile = File(context.filesDir, "browser_bookmarks.json")

    data class Entry(val title: String, val url: String, val at: Long)

    private fun load(file: File): MutableList<Entry> {
        if (!file.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(file.readText())
            val out = mutableListOf<Entry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(Entry(o.optString("title"), o.optString("url"), o.optLong("at")))
            }
            out
        } catch (e: Exception) { mutableListOf() }
    }

    private fun save(file: File, entries: List<Entry>) {
        try {
            val arr = JSONArray()
            for (e in entries.take(500)) {
                arr.put(JSONObject().put("title", e.title).put("url", e.url).put("at", e.at))
            }
            file.writeText(arr.toString())
        } catch (e: Exception) { }
    }

    fun history(): MutableList<Entry> = load(historyFile)
    fun addHistory(title: String, url: String) {
        if (!Util.isHttpUrl(url)) return
        val list = history()
        list.removeAll { it.url == url }
        list.add(0, Entry(title.ifBlank { url }, url, System.currentTimeMillis()))
        save(historyFile, list)
    }
    fun clearHistory() { save(historyFile, emptyList()) }

    fun bookmarks(): MutableList<Entry> = load(bookmarkFile)
    fun addBookmark(title: String, url: String) {
        if (!Util.isHttpUrl(url)) return
        val list = bookmarks()
        if (list.any { it.url == url }) return
        list.add(0, Entry(title.ifBlank { url }, url, System.currentTimeMillis()))
        save(bookmarkFile, list)
    }
    fun removeBookmark(url: String) {
        save(bookmarkFile, bookmarks().filter { it.url != url })
    }
}

/**
 * Browser bawaan ApexDM: banyak tab, tangkap media, adblock, cegat download.
 * Dibangun di atas WebView sistem agar APK tetap ringan.
 */
@SuppressLint("SetJavaScriptEnabled")
class BrowserView(
    private val activity: Activity,
    private val manager: Manager,
    private val palette: () -> Ui.Palette,
    private val onDownloadQueued: () -> Unit
) {
    class Tab(var url: String, var title: String = "") {
        var webView: WebView? = null
        val media = linkedSetOf<String>()
        val resources = linkedSetOf<String>()
    }

    val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val prefs = manager.prefs
    private val store = BrowserStore(activity)
    private val tabs = mutableListOf<Tab>()
    private var activeIndex = 0
    private var incognito = false

    private lateinit var addressBar: android.widget.EditText
    private lateinit var tabCountBtn: TextView
    private lateinit var progress: ProgressBar
    private lateinit var webContainer: FrameLayout
    private lateinit var fabBadge: TextView
    private lateinit var fab: FrameLayout
    private lateinit var incognitoBar: TextView

    private val desktopUa =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"
    private val mobileUa =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"

    init {
        buildChrome()
        restoreTabs()
        if (tabs.isEmpty()) tabs.add(Tab("about:blank"))
        showTab(activeIndex.coerceIn(0, tabs.size - 1), loadIfNeeded = true)
    }

    private fun p() = palette()
    private fun dp(v: Int) = Ui.dp(activity, v)

    private fun buildChrome() {
        val p = p()
        // Baris alamat
        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(8), dp(6))
        }
        tabCountBtn = Ui.text(activity, "1", 14f, p.onSurface, bold = true).apply {
            gravity = Gravity.CENTER
            background = Ui.rounded(p.surfaceVariant, 10, activity, p.outline)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            isClickable = true
            setOnClickListener { showTabsDialog() }
        }
        bar.addView(tabCountBtn)
        addressBar = Ui.input(activity, p, "Cari atau ketik alamat web").apply {
            setPadding(dp(16), dp(10), dp(16), dp(10))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ ->
                navigate(addressBar.text.toString()); true
            }
        }
        bar.addView(addressBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(10); rightMargin = dp(4)
        })
        bar.addView(Ui.iconButton(activity, p, R.drawable.ic_refresh) {
            activeTab()?.webView?.reload()
        })
        bar.addView(Ui.iconButton(activity, p, R.drawable.ic_more) { showMenu() })
        root.addView(bar)

        incognitoBar = Ui.text(activity, "Mode penyamaran — riwayat tidak disimpan",
            13f, p.onPrimaryContainer, bold = true).apply {
            gravity = Gravity.CENTER
            background = Ui.rounded(p.primaryContainer, 0, activity)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            visibility = View.GONE
        }
        root.addView(incognitoBar)

        progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressDrawable = android.graphics.drawable.LayerDrawable(arrayOf(
                Ui.rounded(p.surfaceVariant, 3, activity),
                android.graphics.drawable.ClipDrawable(
                    Ui.rounded(p.primary, 3, activity), Gravity.START,
                    android.graphics.drawable.ClipDrawable.HORIZONTAL)
            ))
            visibility = View.GONE
        }
        root.addView(progress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))

        webContainer = FrameLayout(activity)
        root.addView(webContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Tombol tangkap media melayang
        fab = FrameLayout(activity).apply {
            background = Ui.ripple(activity, Ui.rounded(p.primary, 18, activity), p)
            isClickable = true
            elevation = dp(6).toFloat()
            setOnClickListener { showMediaDialog() }
        }
        val fabIcon = android.widget.ImageView(activity).apply {
            setImageResource(R.drawable.ic_download)
            setColorFilter(p.onPrimary)
            val pad = dp(14); setPadding(pad, pad, pad, pad)
        }
        fab.addView(fabIcon, FrameLayout.LayoutParams(dp(58), dp(58)))
        fabBadge = Ui.badge(activity, p, "0", 0xFFD93A5E.toInt(), android.graphics.Color.WHITE)
        fab.addView(fabBadge, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END))
        val fabParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = dp(18); bottomMargin = dp(22)
        }
        webContainer.addView(fab, fabParams)
        fab.visibility = View.GONE
    }

    // ------------------------------------------------------------------ tab

    private fun activeTab(): Tab? = tabs.getOrNull(activeIndex)

    private fun restoreTabs() {
        val sp = activity.getSharedPreferences("apexdm", Context.MODE_PRIVATE)
        val raw = sp.getString("browser_tabs", null) ?: return
        try {
            val o = JSONObject(raw)
            val arr = o.optJSONArray("tabs") ?: return
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val url = t.optString("url")
                if (url.isNotBlank()) tabs.add(Tab(url, t.optString("title")))
            }
            activeIndex = o.optInt("active", 0)
        } catch (e: Exception) { }
    }

    private fun persistTabs() {
        if (incognito) return
        try {
            val arr = JSONArray()
            for (t in tabs) arr.put(JSONObject().put("url", t.url).put("title", t.title))
            val o = JSONObject().put("tabs", arr).put("active", activeIndex)
            activity.getSharedPreferences("apexdm", Context.MODE_PRIVATE)
                .edit().putString("browser_tabs", o.toString()).apply()
        } catch (e: Exception) { }
    }

    fun newTab(url: String = "about:blank", switchTo: Boolean = true) {
        if (tabs.size >= 30) {
            toast("Tab sudah 30, tutup dulu yang tidak dipakai.")
            return
        }
        val tab = Tab(url)
        tabs.add(tab)
        if (switchTo) showTab(tabs.size - 1, loadIfNeeded = true)
        else { updateChrome(); persistTabs() }
    }

    private fun closeTab(index: Int) {
        val tab = tabs.getOrNull(index) ?: return
        tab.webView?.let { webContainer.removeView(it); it.destroy() }
        tabs.removeAt(index)
        if (tabs.isEmpty()) tabs.add(Tab("about:blank"))
        activeIndex = activeIndex.coerceIn(0, tabs.size - 1)
        showTab(activeIndex, loadIfNeeded = true)
    }

    private fun showTab(index: Int, loadIfNeeded: Boolean) {
        activeIndex = index
        val tab = tabs[index]
        // Lepas WebView tab lain dari kontainer (tetap hidup di memori tab).
        for (t in tabs) {
            val wv = t.webView
            if (wv != null && t !== tab && wv.parent === webContainer) {
                webContainer.removeView(wv)
            }
        }
        val wv = ensureWebView(tab)
        if (wv.parent == null) {
            webContainer.addView(wv, 0, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        if (loadIfNeeded && wv.url == null && tab.url != "about:blank") {
            wv.loadUrl(tab.url)
        }
        addressBar.setText(if (tab.url == "about:blank") "" else tab.url)
        updateChrome()
        persistTabs()
    }

    private fun updateChrome() {
        tabCountBtn.text = tabs.size.toString()
        val tab = activeTab()
        val count = tab?.media?.size ?: 0
        fab.visibility = if (count > 0 && prefs.captureMedia) View.VISIBLE else View.GONE
        fabBadge.text = count.toString()
        incognitoBar.visibility = if (incognito) View.VISIBLE else View.GONE
    }

    fun handleBack(): Boolean {
        val wv = activeTab()?.webView ?: return false
        if (wv.canGoBack()) { wv.goBack(); return true }
        return false
    }

    fun openUrl(url: String) {
        navigate(url)
    }

    private fun navigate(input: String) {
        val url = Util.resolveAddress(input, prefs.searchEngine) ?: return
        val tab = activeTab() ?: return
        tab.media.clear(); tab.resources.clear()
        ensureWebView(tab).loadUrl(url)
        updateChrome()
    }

    /** Pilihan mesin pencari (bottom sheet), tersimpan persisten. */
    fun showSearchEnginePicker() {
        val sheet = Ui.sheet(activity, p(), "Mesin pencari",
            "Dipakai saat mengetik kata kunci di address bar")
        Util.SEARCH_ENGINES.forEachIndexed { i, engine ->
            sheet.item(R.drawable.ic_search, engine.name,
                Util.hostOf(engine.template.replace("%s", "x")),
                checked = prefs.searchEngine == i) {
                prefs.searchEngine = i
                toast("Mesin pencari: ${engine.name}")
            }
        }
        sheet.show()
    }

    // -------------------------------------------------------------- WebView

    private inner class Bridge(private val tab: Tab) {
        @JavascriptInterface
        fun reportMedia(json: String) {
            try {
                val arr = JSONArray(json)
                activity.runOnUiThread {
                    var changed = false
                    for (i in 0 until arr.length()) {
                        val u = arr.optString(i)
                        if (Util.isHttpUrl(u)) {
                            if (tab.media.add(u)) changed = true
                            tab.resources.add(u)
                        }
                    }
                    if (changed && tab === activeTab()) updateChrome()
                }
            } catch (e: Exception) { }
        }

        @JavascriptInterface
        fun reportResources(json: String) {
            try {
                val arr = JSONArray(json)
                activity.runOnUiThread {
                    for (i in 0 until arr.length()) {
                        val u = arr.optString(i)
                        if (Util.isHttpUrl(u)) tab.resources.add(u)
                    }
                }
            } catch (e: Exception) { }
        }
    }

    private fun siteBool(host: String, key: String, default: Boolean): Boolean {
        val o = prefs.siteSettings(host)
        return if (o.has(key)) o.optBoolean(key, default) else default
    }

    private fun applySiteSettings(tab: Tab, url: String) {
        val wv = tab.webView ?: return
        val host = Util.hostOf(url)
        val js = siteBool(host, "js", true)
        val desktop = siteBool(host, "desktop", false)
        wv.settings.javaScriptEnabled = js
        wv.settings.userAgentString = if (desktop) desktopUa else mobileUa
        wv.settings.loadWithOverviewMode = desktop
        wv.settings.useWideViewPort = desktop
    }

    private fun ensureWebView(tab: Tab): WebView {
        tab.webView?.let { return it }
        val wv = WebView(activity)
        tab.webView = wv
        val settings = wv.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.mediaPlaybackRequiresUserGesture = false
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.userAgentString = mobileUa
        if (Build.VERSION.SDK_INT >= 26) settings.safeBrowsingEnabled = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.addJavascriptInterface(Bridge(tab), "ApexBridge")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView, request: WebResourceRequest
            ): WebResourceResponse? {
                val url = request.url.toString()
                val pageHost = Util.hostOf(tab.url)
                val adblockOn = prefs.adblock && siteBool(pageHost, "adblock", true)
                if (adblockOn && !request.isForMainFrame &&
                    Adblock.isBlocked(url, pageHost)) {
                    Adblock.noteBlocked(pageHost)
                    return WebResourceResponse(
                        "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                val captureOn = prefs.captureMedia && siteBool(pageHost, "capture", true)
                if (captureOn && (Util.looksLikeMediaUrl(url) ||
                        url.contains(".m3u8", ignoreCase = true))) {
                    activity.runOnUiThread {
                        if (tab.media.add(url)) {
                            tab.resources.add(url)
                            if (tab === activeTab()) updateChrome()
                        }
                    }
                }
                return null
            }

            override fun shouldOverrideUrlLoading(
                view: WebView, request: WebResourceRequest
            ): Boolean {
                val url = request.url.toString()
                return handleNavigation(tab, url, request.isForMainFrame)
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (url != tab.url) { tab.media.clear(); tab.resources.clear() }
                tab.url = url
                applySiteSettings(tab, url)
                if (tab === activeTab()) {
                    addressBar.setText(if (url == "about:blank") "" else url)
                    updateChrome()
                }
                persistTabs()
            }

            override fun onPageFinished(view: WebView, url: String) {
                tab.url = url
                tab.title = view.title ?: ""
                if (!incognito) store.addHistory(tab.title, url)
                injectScanners(tab)
                injectAdblock(tab, url)
                if (siteBool(Util.hostOf(url), "dark", false)) injectDarkMode(view)
                if (tab === activeTab()) updateChrome()
                persistTabs()
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (tab === activeTab()) {
                    progress.progress = newProgress
                    progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                }
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                tab.title = title ?: ""
                persistTabs()
            }

            override fun onCreateWindow(
                view: WebView, isDialog: Boolean, isUserGesture: Boolean,
                resultMsg: Message
            ): Boolean {
                // Blokir popup tanpa gestur pengguna (iklan).
                if (!isUserGesture && prefs.adblock) return false
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val newTab = Tab("about:blank")
                tabs.add(newTab)
                val newWv = ensureWebView(newTab)
                transport.webView = newWv
                resultMsg.sendToTarget()
                showTab(tabs.size - 1, loadIfNeeded = false)
                return true
            }
        }

        wv.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            interceptDownload(tab, url, userAgent, contentDisposition, mimeType)
        }

        wv.setOnLongClickListener {
            val result = wv.hitTestResult
            val target = result.extra
            if (target != null && Util.isHttpUrl(target)) {
                showLongPressMenu(tab, target, result.type)
                true
            } else false
        }
        return wv
    }

    private fun handleNavigation(tab: Tab, url: String, mainFrame: Boolean): Boolean {
        if (!mainFrame) return false
        val lower = url.lowercase()
        if (lower.startsWith("intent://") || lower.startsWith("market:") ||
            lower.startsWith("tel:") || lower.startsWith("mailto:") ||
            lower.startsWith("whatsapp:") || lower.startsWith("tg:")) {
            openExternal(url)
            return true
        }
        if (Util.isHttpUrl(url) && Util.looksLikeFileUrl(url)) {
            interceptDownload(tab, url, null, null, null)
            return true
        }
        return false
    }

    private fun headersFor(tab: Tab, url: String, userAgent: String?): Engine.Headers {
        val cookie = try { CookieManager.getInstance().getCookie(url) } catch (e: Exception) { null }
        return Engine.Headers(
            cookie = cookie,
            referer = tab.url.takeIf { Util.isHttpUrl(it) },
            userAgent = userAgent ?: tab.webView?.settings?.userAgentString
        )
    }

    private fun interceptDownload(tab: Tab, url: String, userAgent: String?,
                                  contentDisposition: String?, mimeType: String?) {
        if (!Util.isHttpUrl(url)) {
            toast("Link ini tidak bisa diunduh langsung.")
            return
        }
        val name = Util.nameFromContentDisposition(contentDisposition)
            ?: Util.nameFromUrl(url)
        // Semua jalur browser (cegat file, media, sumber daya, tekan lama)
        // lewat sheet konfirmasi "Unduh berkas" dulu.
        DownloadConfirm.show(activity, p(), manager, url,
            headersFor(tab, url, userAgent), nameHint = name,
            defaultHiddenFromList = incognito && prefs.autoHideIncognito) { added ->
            if (added) onDownloadQueued()
        }
    }

    private fun injectScanners(tab: Tab) {
        val wv = tab.webView ?: return
        val captureOn = prefs.captureMedia &&
            siteBool(Util.hostOf(tab.url), "capture", true)
        if (captureOn) {
            wv.evaluateJavascript(
                """(function(){try{var out=[];var els=document.querySelectorAll('video,audio,source');
                for(var i=0;i<els.length;i++){var s=els[i].currentSrc||els[i].src;
                if(s&&s.indexOf('http')===0)out.push(s);}
                ApexBridge.reportMedia(JSON.stringify(out));}catch(e){}})();""", null)
        }
        wv.evaluateJavascript(
            """(function(){try{var out=[];var els=document.querySelectorAll('a[href],img[src],video[src],audio[src],source[src]');
            for(var i=0;i<els.length&&out.length<300;i++){var s=els[i].href||els[i].src;
            if(s&&s.indexOf('http')===0)out.push(s);}
            ApexBridge.reportResources(JSON.stringify(out));}catch(e){}})();""", null)
    }

    /** Cosmetic hiding + scriptlet dari daftar filter (EasyList). */
    private fun injectAdblock(tab: Tab, url: String) {
        val wv = tab.webView ?: return
        val host = Util.hostOf(url)
        if (!prefs.adblock || !siteBool(host, "adblock", true)) return
        val css = Adblock.cosmeticCss(host)
        if (css.isNotEmpty()) {
            val esc = org.json.JSONObject.quote(css)
            wv.evaluateJavascript(
                "(function(){try{var id='apexdm-cosmetic';" +
                "var s=document.getElementById(id);" +
                "if(!s){s=document.createElement('style');s.id=id;" +
                "(document.head||document.documentElement).appendChild(s);}" +
                "s.textContent=$esc;}catch(e){}})();", null)
        }
        val js = Adblock.scriptletJs(host)
        if (js.isNotEmpty()) wv.evaluateJavascript(js, null)
    }

    private fun injectDarkMode(wv: WebView) {
        wv.evaluateJavascript(
            """(function(){var id='apexdm-dark';if(document.getElementById(id))return;
            var s=document.createElement('style');s.id=id;
            s.textContent='html{filter:invert(1) hue-rotate(180deg);background:#111}'+
            'img,video,canvas,picture{filter:invert(1) hue-rotate(180deg)}';
            document.head.appendChild(s);})();""", null)
    }

    // ----------------------------------------------------------------- menu

    private fun toast(msg: String) =
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()

    private fun showMenu() {
        val tab = activeTab() ?: return
        val host = Util.hostOf(tab.url)
        val sheet = Ui.sheet(activity, p(),
            if (host.isEmpty()) "Browser" else host,
            if (tab.title.isBlank()) null else tab.title.take(70))

        sheet.section("Tab")
        sheet.item(R.drawable.ic_plus, "Tab baru") { newTab() }
        sheet.toggle(R.drawable.ic_incognito, "Mode penyamaran",
            "Riwayat tidak disimpan", incognito) { toggleIncognito() }
        sheet.item(R.drawable.ic_copy, "Gandakan tab") { newTab(tab.url) }
        sheet.item(R.drawable.ic_close, "Tutup tab ini") { closeTab(activeIndex) }

        sheet.section("Halaman")
        sheet.item(R.drawable.ic_bookmark, "Tambah bookmark") {
            store.addBookmark(tab.title, tab.url); toast("Bookmark disimpan.")
        }
        sheet.item(R.drawable.ic_tabs, "Bookmark semua tab",
            "${tabs.size} tab") {
            tabs.forEach { store.addBookmark(it.title, it.url) }
            toast("${tabs.size} tab di-bookmark.")
        }
        sheet.item(R.drawable.ic_star, "Bookmark") {
            showEntriesDialog("Bookmark", store.bookmarks(), true)
        }
        sheet.item(R.drawable.ic_history, "Riwayat") {
            showEntriesDialog("Riwayat", store.history(), false)
        }
        sheet.item(R.drawable.ic_layers, "Lihat sumber daya halaman") {
            showResourcesDialog()
        }
        sheet.item(R.drawable.ic_media, "Media tertangkap",
            trailingText = tab.media.size.toString()) { showMediaDialog() }
        sheet.item(R.drawable.ic_search, "Cari di halaman") { showFindDialog() }

        sheet.section("Tautan")
        sheet.item(R.drawable.ic_link, "Salin tautan") { copyText(tab.url) }
        sheet.item(R.drawable.ic_share, "Bagikan tautan") { shareText(tab.url) }
        sheet.item(R.drawable.ic_external, "Buka dengan aplikasi lain") {
            openExternal(tab.url)
        }
        sheet.item(R.drawable.ic_clipboard, "Buka link dari clipboard") {
            showClipboardDialog()
        }

        if (host.isNotEmpty()) {
            sheet.section("Pengaturan situs ini")
            addSiteToggles(sheet, host)
        }
        sheet.section("Browser")
        sheet.item(R.drawable.ic_search, "Mesin pencari",
            trailingText = Util.searchEngine(prefs.searchEngine).name) {
            showSearchEnginePicker()
        }
        sheet.item(R.drawable.ic_eraser, "Bersihkan data browser") {
            showClearDataDialog()
        }
        sheet.show()
    }

    /** Toggle pengaturan per situs, dipakai di menu + sheet pengaturan situs. */
    private fun addSiteToggles(sheet: Ui.Sheet, host: String) {
        val current = prefs.siteSettings(host)
        fun bool(key: String, default: Boolean) =
            if (current.has(key)) current.optBoolean(key, default) else default
        fun put(key: String, v: Boolean, reload: Boolean) {
            current.put(key, v)
            prefs.putSiteSettings(host, current)
            activeTab()?.let { t ->
                applySiteSettings(t, t.url)
                if (reload) t.webView?.reload()
                if (key == "capture" && v) injectScanners(t)
                updateChrome()
            }
        }
        sheet.toggle(R.drawable.ic_shield, "Blokir iklan",
            "Matikan bila situs menolak adblock", bool("adblock", true)) { v ->
            put("adblock", v, reload = false)
        }
        sheet.toggle(R.drawable.ic_media, "Tangkap audio/video",
            "Deteksi media di situs ini", bool("capture", true)) { v ->
            put("capture", v, reload = false)
        }
        sheet.toggle(R.drawable.ic_desktop, "Situs desktop",
            "Tampilan seperti di komputer", bool("desktop", false)) { v ->
            put("desktop", v, reload = true)
        }
        sheet.toggle(R.drawable.ic_moon, "Mode gelap web",
            "Paksa halaman jadi gelap", bool("dark", false)) { v ->
            put("dark", v, reload = true)
        }
        sheet.toggle(R.drawable.ic_code, "JavaScript",
            "Matikan untuk halaman yang berat/berisik", bool("js", true)) { v ->
            put("js", v, reload = true)
        }
    }

    private fun toggleIncognito() {
        incognito = !incognito
        if (incognito) {
            toast("Mode penyamaran aktif. Riwayat tidak disimpan.")
        } else {
            // Keluar penyamaran: bersihkan cookie + cache sebisa WebView.
            try {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                tabs.forEach { it.webView?.clearCache(true) }
            } catch (e: Exception) { }
            toast("Keluar mode penyamaran, cookie dibersihkan.")
        }
        updateChrome()
        persistTabs()
    }

    private fun showTabsDialog() {
        val sheet = Ui.sheet(activity, p(), "Tab (${tabs.size})")
        tabs.forEachIndexed { i, t ->
            val title = t.title.ifBlank { t.url }
            sheet.item(R.drawable.ic_globe, title.take(60),
                if (t.url == "about:blank") "Tab kosong" else t.url.take(70),
                checked = i == activeIndex) { showTab(i, loadIfNeeded = true) }
        }
        sheet.divider()
        sheet.item(R.drawable.ic_plus, "Tab baru") { newTab() }
        sheet.item(R.drawable.ic_close, "Tutup tab aktif", danger = true) {
            closeTab(activeIndex)
        }
        sheet.show()
    }

    private fun showMediaDialog() {
        val tab = activeTab() ?: return
        if (tab.media.isEmpty()) {
            toast("Belum ada media tertangkap di halaman ini. Putar videonya dulu.")
            return
        }
        val list = tab.media.toList()
        val sheet = Ui.sheet(activity, p(), "Media tertangkap (${list.size})",
            "Ketuk untuk mengunduh pakai mesin ApexDM")
        for (url in list) {
            val name = Util.nameFromUrl(url) ?: url
            val ext = Util.extensionOf(url.substringBefore('?')).uppercase()
            val isHls = url.contains(".m3u8", ignoreCase = true)
            val kind = if (isHls) "Streaming HLS (belum didukung)" else ext
            sheet.item(R.drawable.ic_media, name, "$kind • ${Util.hostOf(url)}") {
                if (isHls) toast("Streaming HLS belum didukung di v1, rencananya v1.1.")
                else interceptDownload(tab, url, null, null, null)
            }
        }
        sheet.show()
    }

    private fun showResourcesDialog() {
        val tab = activeTab() ?: return
        injectScanners(tab)
        val list = tab.resources.toList()
        if (list.isEmpty()) {
            toast("Sumber daya belum terbaca, tunggu halaman selesai dimuat.")
            return
        }
        val sheet = Ui.sheet(activity, p(), "Sumber daya halaman (${list.size})")
        for (url in list) {
            val name = Util.nameFromUrl(url) ?: url.take(70)
            val ext = Util.extensionOf(url.substringBefore('?')).uppercase()
            sheet.item(R.drawable.ic_layers, name,
                if (ext.isEmpty()) Util.hostOf(url) else "$ext • ${Util.hostOf(url)}") {
                val sub = Ui.sheet(activity, p(),
                    Util.nameFromUrl(url) ?: "Sumber daya", url.take(90))
                sub.item(R.drawable.ic_download, "Unduh") {
                    interceptDownload(tab, url, null, null, null)
                }
                sub.item(R.drawable.ic_plus, "Buka tab baru") { newTab(url) }
                sub.item(R.drawable.ic_link, "Salin tautan") { copyText(url) }
                sub.show()
            }
        }
        sheet.show()
    }

    private fun showEntriesDialog(title: String, entries: List<BrowserStore.Entry>,
                                  isBookmark: Boolean) {
        if (entries.isEmpty()) { toast("$title kosong."); return }
        val sheet = Ui.sheet(activity, p(), title)
        for (entry in entries) {
            sheet.item(
                if (isBookmark) R.drawable.ic_bookmark else R.drawable.ic_history,
                entry.title.take(60), entry.url.take(70)) {
                val sub = Ui.sheet(activity, p(), entry.title.take(80), entry.url.take(90))
                sub.item(R.drawable.ic_globe, "Buka") { navigate(entry.url) }
                sub.item(R.drawable.ic_plus, "Tab baru") { newTab(entry.url) }
                sub.item(R.drawable.ic_link, "Salin tautan") { copyText(entry.url) }
                if (isBookmark) {
                    sub.item(R.drawable.ic_trash, "Hapus bookmark", danger = true) {
                        store.removeBookmark(entry.url)
                        toast("Bookmark dihapus.")
                    }
                }
                sub.show()
            }
        }
        sheet.show()
    }

    private fun showLongPressMenu(tab: Tab, url: String, type: Int) {
        val isImage = type == WebView.HitTestResult.IMAGE_TYPE ||
            type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        val sheet = Ui.sheet(activity, p(),
            if (isImage) "Gambar" else "Tautan", url.take(90))
        sheet.item(R.drawable.ic_download,
            if (isImage) "Unduh gambar" else "Unduh tautan") {
            interceptDownload(tab, url, null, null, null)
        }
        sheet.item(R.drawable.ic_plus, "Buka di tab baru") { newTab(url) }
        sheet.item(R.drawable.ic_link, "Salin tautan") { copyText(url) }
        sheet.item(R.drawable.ic_share, "Bagikan tautan") { shareText(url) }
        sheet.show()
    }

    private fun showFindDialog() {
        val p = p()
        val input = Ui.input(activity, p, "Kata yang dicari")
        val wrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(10), dp(24), dp(2))
            addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val sheet = Ui.sheet(activity, p, "Cari di halaman")
        sheet.view(wrap)
        sheet.item(R.drawable.ic_search, "Cari", dismissOnClick = false) {
            val q = input.text.toString()
            if (q.isNotBlank()) activeTab()?.webView?.findAllAsync(q)
        }
        sheet.item(R.drawable.ic_refresh, "Berikutnya", dismissOnClick = false) {
            activeTab()?.webView?.findNext(true)
        }
        sheet.buttons(null, "Selesai", onSecondary = {
            activeTab()?.webView?.clearMatches()
        })
        sheet.show()
    }

    private fun showClipboardDialog() {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(activity)?.toString()
        val urls = Util.extractUrls(text)
        if (urls.isEmpty()) { toast("Tidak ada link di clipboard."); return }
        val sheet = Ui.sheet(activity, p(), "${urls.size} link di clipboard")
        for (url in urls) {
            sheet.item(R.drawable.ic_link, url.take(70), Util.hostOf(url)) {
                newTab(url)
            }
        }
        sheet.divider()
        sheet.item(R.drawable.ic_tabs, "Buka semua jadi tab") {
            urls.forEach { newTab(it, switchTo = false) }
            showTab(tabs.size - 1, loadIfNeeded = true)
        }
        sheet.item(R.drawable.ic_download, "Antre unduh semua") {
            DownloadConfirm.showSequential(activity, p(), manager, urls,
                defaultHiddenFromList = incognito && prefs.autoHideIncognito) { added ->
                if (added > 0) {
                    toast("$added link masuk antrean.")
                    onDownloadQueued()
                }
            }
        }
        sheet.show()
    }

    private fun showSiteSettings(host: String) {
        if (host.isEmpty()) { toast("Buka situs dulu."); return }
        val sheet = Ui.sheet(activity, p(), "Pengaturan situs ini", host)
        addSiteToggles(sheet, host)
        sheet.buttons("Muat ulang", "Tutup", onPrimary = {
            activeTab()?.webView?.reload()
        })
        sheet.show()
    }

    private fun showClearDataDialog() {
        val checked = booleanArrayOf(true, false, true)
        val sheet = Ui.sheet(activity, p(), "Bersihkan data browser")
        sheet.checkItem("Cache halaman", null, checked[0]) { checked[0] = it }
        sheet.checkItem("Cookie", "Keluar dari semua situs", checked[1]) { checked[1] = it }
        sheet.checkItem("Riwayat", null, checked[2]) { checked[2] = it }
        sheet.buttons("Bersihkan", "Batal", onPrimary = {
            if (checked[0]) tabs.forEach { it.webView?.clearCache(true) }
            if (checked[1]) {
                try {
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                } catch (e: Exception) { }
            }
            if (checked[2]) store.clearHistory()
            toast("Data browser dibersihkan.")
        })
        sheet.show()
    }

    private fun copyText(text: String) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ApexDM", text))
        toast("Tautan disalin.")
    }

    private fun shareText(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        activity.startActivity(Intent.createChooser(intent, "Bagikan tautan"))
    }

    private fun openExternal(url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast("Tidak ada aplikasi untuk membuka link ini.")
        }
    }
}

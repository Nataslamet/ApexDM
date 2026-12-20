package com.apexdm.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {

    private lateinit var manager: Manager
    private lateinit var p: Ui.Palette
    private lateinit var content: FrameLayout
    private lateinit var navBar: LinearLayout
    private var currentTab = TAB_HOME
    private var browser: BrowserView? = null
    private var detailItemId: String? = null

    private var filterChip = "Semua"
    /** Daftar tersembunyi sudah dibuka kuncinya di sesi ini. */
    private var hiddenUnlocked = false
    private var categoryChip = "Semua"
    private var searchQuery = ""
    private var sortMode = 0 // 0 terbaru, 1 nama, 2 ukuran, 3 status
    private val speedSamples = mutableMapOf<String, MutableList<Double>>()
    private var listScroll: ScrollView? = null
    private var animateNextRender = true
    private val celebratedDone = mutableSetOf<String>()

    companion object {
        const val TAB_HOME = 0
        const val TAB_BROWSER = 1
        const val TAB_DOWNLOAD = 2
        const val TAB_DONE = 3
        const val TAB_SETTINGS = 4
        const val EXTRA_TAB = "tab"
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    /** Simpan log crash terakhir agar bisa disalin user dari Pengaturan. */
    private fun installCrashLog() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                java.io.File(filesDir, "crash.txt").writeText(
                    "ApexDM v1.2.1 crash ${java.util.Date()}\n" +
                    "thread=${thread.name}\n$sw")
            } catch (_: Exception) { }
            prev?.uncaughtException(thread, e)
        }
    }

    private fun showCrashLog() {
        val f = java.io.File(filesDir, "crash.txt")
        if (!f.exists()) { toast("Tidak ada log crash."); return }
        val log = try { f.readText().take(6000) } catch (e: Exception) { "Gagal membaca log: $e" }
        AlertDialog.Builder(this)
            .setTitle("Log crash terakhir")
            .setMessage(log)
            .setPositiveButton("Salin log") { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("ApexDM crash log", log))
                toast("Log crash disalin, tempel ke chat Muse.")
            }
            .setNeutralButton("Hapus log") { _, _ -> f.delete(); render() }
            .setNegativeButton("Tutup", null)
            .show()
    }
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLog()
        manager = Manager.get(this)
        p = Ui.palette(this, manager.prefs.themeMode, manager.prefs.accent)
        setTheme(if (p.dark) R.style.Theme_ApexDM_Dark else R.style.Theme_ApexDM)
        buildLayout()
        manager.listener = { runOnUiThread { onManagerChanged() } }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        handleIntent(intent, initial = true)
        showTab(intent?.getIntExtra(EXTRA_TAB, TAB_HOME) ?: TAB_HOME)
        // Parse filter adblock di background setelah UI tampil (splash singkat).
        Adblock.init(this)
        manager.pump()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent, initial = false)
        intent.getIntExtra(EXTRA_TAB, -1).takeIf { it >= 0 }?.let { showTab(it) }
    }

    override fun onResume() {
        super.onResume()
        manager.pump()
        // Detail item tersembunyi tidak boleh tetap tampil setelah terkunci.
        val detail = detailItemId?.let { manager.item(it) }
        if (detail != null && detail.hiddenFromList && !hiddenUnlocked) {
            detailItemId = null
            render()
        } else if (currentTab == TAB_HOME) render()
    }

    override fun onStop() {
        super.onStop()
        // Aplikasi ke background: kunci lagi daftar tersembunyi.
        lockHidden()
    }

    private fun lockHidden() {
        hiddenUnlocked = false
        if (filterChip == "Tersembunyi") filterChip = "Semua"
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            detailItemId != null -> { detailItemId = null; render() }
            currentTab == TAB_BROWSER && browser?.handleBack() == true -> { }
            currentTab != TAB_HOME -> showTab(TAB_HOME)
            else -> super.onBackPressed()
        }
    }

    private fun handleIntent(intent: Intent?, initial: Boolean) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val urls = Util.extractUrls(text)
                if (urls.isNotEmpty()) {
                    currentTab = TAB_DOWNLOAD
                    // Konfirmasi satu per satu; render ditunda sampai layout siap.
                    content.post {
                        DownloadConfirm.showSequential(this, p, manager, urls) { added ->
                            if (added > 0) toast("$added link masuk antrean ApexDM.")
                            render()
                        }
                    }
                }
            }
            Intent.ACTION_VIEW -> {
                val url = intent.dataString
                if (url != null && Util.isHttpUrl(url)) {
                    if (Util.looksLikeFileUrl(url)) {
                        currentTab = TAB_DOWNLOAD
                        content.post { showProbeDialog(url, Engine.Headers()) }
                    } else {
                        currentTab = TAB_BROWSER
                        ensureBrowser().openUrl(url)
                    }
                }
            }
        }
    }

    // --------------------------------------------------------------- layout

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.background)
        }
        content = FrameLayout(this).apply { setBackgroundColor(p.background) }
        root.addView(content, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(p.surface)
            setPadding(dp(8), dp(6), dp(8), dp(10))
        }
        root.addView(navBar)
        setContentView(root)
        buildNav()
    }

    private fun buildNav() {
        navBar.removeAllViews()
        val tabs = listOf(
            TAB_HOME to ("Beranda" to R.drawable.ic_home),
            TAB_BROWSER to ("Browser" to R.drawable.ic_globe),
            TAB_DOWNLOAD to ("Download" to R.drawable.ic_download),
            TAB_DONE to ("Selesai" to R.drawable.ic_check),
            TAB_SETTINGS to ("Atur" to R.drawable.ic_settings)
        )
        for ((tab, labelIcon) in tabs) {
            val (label, icon) = labelIcon
            val selected = tab == currentTab && detailItemId == null
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { detailItemId = null; showTab(tab) }
                Ui.pressBounce(this)
                setPadding(0, dp(2), 0, dp(2))
            }
            val pill = FrameLayout(this).apply {
                background = Ui.rounded(
                    if (selected) p.primaryContainer else Color.TRANSPARENT, 16, this@MainActivity)
            }
            val iv = ImageView(this).apply {
                setImageResource(icon)
                setColorFilter(if (selected) p.onPrimaryContainer else p.onSurfaceVariant)
                val pad = dp(6); setPadding(pad, pad, pad, pad)
            }
            pill.addView(iv, FrameLayout.LayoutParams(dp(56), dp(32)))
            // Badge jumlah download aktif di tab Download
            val active = manager.visibleActiveCount()
            if (tab == TAB_DOWNLOAD && active > 0) {
                val badge = Ui.badge(this, p, active.toString(),
                    0xFFD93A5E.toInt(), Color.WHITE)
                pill.addView(badge, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
            }
            cell.addView(pill)
            cell.addView(Ui.text(this, label, 12f,
                if (selected) p.onSurface else p.onSurfaceVariant,
                bold = selected, medium = !selected).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            })
            navBar.addView(cell, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun ensureBrowser(): BrowserView {
        if (browser == null) {
            browser = BrowserView(this, manager, { p }) {
                // Download dari browser masuk antrean; badge nav diperbarui.
                buildNav()
            }
        }
        return browser!!
    }

    private fun showTab(tab: Int) {
        if (tab != TAB_DOWNLOAD) lockHidden()
        currentTab = tab
        render()
    }

    private fun onManagerChanged() {
        for (item in manager.items) {
            if (item.isActive()) {
                val list = speedSamples.getOrPut(item.id) { mutableListOf() }
                list.add(item.speedBps)
                while (list.size > 40) list.removeAt(0)
            }
        }
        buildNav()
        // Jangan render ulang saat pengguna mengetik (tempel link / cari),
        // supaya teks dan fokus tidak hilang.
        val typing = currentFocus is android.widget.EditText
        if (!typing && (currentTab == TAB_DOWNLOAD || currentTab == TAB_DONE ||
            currentTab == TAB_HOME || detailItemId != null)) {
            render(preserveScroll = true)
        }
    }

    private fun render(preserveScroll: Boolean = false) {
        val scrollY = if (preserveScroll) listScroll?.scrollY ?: 0 else 0
        // Invarian anti-ghosting: batalkan semua animator halaman lama dan
        // reset transformasinya SEBELUM dilepas, lalu pasang tepat SATU
        // halaman baru berlatar buram. Tidak ada halaman lama yang tertinggal.
        for (i in 0 until content.childCount) Ui.cancelTree(content.getChildAt(i))
        content.removeAllViews()
        val detail = detailItemId?.let { manager.item(it) }
        val view = when {
            detail != null -> detailScreen(detail)
            currentTab == TAB_HOME -> homeScreen()
            currentTab == TAB_BROWSER -> ensureBrowser().root.apply {
                (parent as? ViewGroup)?.removeView(this)
            }
            currentTab == TAB_DOWNLOAD -> listScreen(doneOnly = false)
            currentTab == TAB_DONE -> listScreen(doneOnly = true)
            else -> settingsScreen()
        }
        if (view.background == null) view.setBackgroundColor(p.background)
        Ui.resetTransform(view)
        content.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        check(content.childCount == 1) { "content harus berisi tepat satu halaman" }
        animateNextRender = true
        if (preserveScroll && scrollY > 0) {
            listScroll?.post { listScroll?.scrollTo(0, scrollY) }
        }
        buildNav()
    }

    private fun header(title: String, subtitle: String? = null): LinearLayout {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(18), dp(16), dp(8))
        }
        val iconBox = FrameLayout(this).apply {
            background = Ui.rounded(p.primary, 16, this@MainActivity)
        }
        val iv = ImageView(this).apply {
            setImageResource(R.drawable.ic_download)
            setColorFilter(p.onPrimary)
            val pad = dp(11); setPadding(pad, pad, pad, pad)
        }
        iconBox.addView(iv, FrameLayout.LayoutParams(dp(48), dp(48)))
        wrap.addView(iconBox)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        texts.addView(Ui.text(this, title, 26f, p.onSurface, bold = true))
        if (subtitle != null) {
            texts.addView(Ui.text(this, subtitle, 14f, p.onSurfaceVariant).apply {
                setPadding(0, dp(3), 0, 0)
            })
        }
        wrap.addView(texts, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return wrap
    }

    private fun scrollColumn(): Pair<ScrollView, LinearLayout> {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(column)
        }
        listScroll = scroll
        return scroll to column
    }

    // -------------------------------------------------------------- beranda

    private fun homeScreen(): View {
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val active = manager.visibleActiveCount()
        outer.addView(header("ApexDM",
            if (active > 0) "$active download jalan" else "Downloader file besar + browser"))
        val (scroll, column) = scrollColumn()
        outer.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Kotak tempel link
        val pasteCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(p.surface, 24, this@MainActivity)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        pasteCard.addView(Ui.text(this, "Unduh dari link", 18f, p.onSurface, bold = true))
        pasteCard.addView(Ui.text(this,
            "Tempel satu atau banyak link. File dicek dulu: ukuran, tipe, dan bisa dilanjut atau tidak.",
            14f, p.onSurfaceVariant).apply { setPadding(0, dp(6), 0, dp(14)) })
        val input = Ui.input(this, p, "https://…", singleLine = false)
        pasteCard.addView(input)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        row.addView(Ui.tonalButton(this, p, "Tempel") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()
            if (!text.isNullOrBlank()) input.setText(text) else toast("Clipboard kosong.")
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(10)
        })
        row.addView(Ui.filledButton(this, p, "Cek & Unduh") {
            val urls = Util.extractUrls(input.text.toString())
            if (urls.isEmpty()) toast("Link tidak ditemukan. Tempel link http/https yang lengkap.")
            else if (urls.size == 1) showProbeDialog(urls[0], Engine.Headers())
            else {
                DownloadConfirm.showSequential(this, p, manager, urls) { added ->
                    if (added > 0) {
                        toast("$added link masuk antrean.")
                        showTab(TAB_DOWNLOAD)
                    }
                }
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
        pasteCard.addView(row)
        Ui.enter(pasteCard, 0)
        column.addView(pasteCard)

        // Banner clipboard
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = cm.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()
        val clipUrl = Util.extractUrl(clipText)
        if (clipUrl != null && clipUrl != manager.prefs.lastClipboardUrl) {
            val banner = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.rounded(p.primaryContainer, 20, this@MainActivity)
                setPadding(dp(16), dp(12), dp(8), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) }
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(Ui.text(this, "Link di clipboard", 14f,
                p.onPrimaryContainer, bold = true))
            texts.addView(Ui.text(this, clipUrl.take(70), 13f, p.onPrimaryContainer).apply {
                maxLines = 1
            })
            banner.addView(texts, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            banner.addView(Ui.filledButton(this, p, "Unduh") {
                manager.prefs.lastClipboardUrl = clipUrl
                showProbeDialog(clipUrl, Engine.Headers())
            })
            banner.addView(Ui.iconButton(this, p, R.drawable.ic_close) {
                manager.prefs.lastClipboardUrl = clipUrl
                render()
            })
            column.addView(banner)
        }

        // Ringkasan
        val done = manager.items.count { it.status == Status.DONE && !it.hiddenFromList }
        val totalBytes = manager.items.filter { it.status == Status.DONE && !it.hiddenFromList }
            .sumOf { maxOf(0, it.size) }
        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) }
        }
        stats.addView(statCard("$active", "sedang jalan"), LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(10) })
        stats.addView(statCard("$done", "selesai"), LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(10) })
        stats.addView(statCard(Util.formatBytes(totalBytes), "total terunduh"),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        Ui.enter(stats, 1)
        column.addView(stats)

        // Aksi cepat
        column.addView(Ui.text(this, "Aksi cepat", 18f, p.onSurface, bold = true).apply {
            setPadding(dp(4), dp(22), 0, dp(10))
        })
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(Ui.tonalButton(this, p, "Buka browser") { showTab(TAB_BROWSER) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(10)
            })
        actions.addView(Ui.tonalButton(this, p, "Lihat download") { showTab(TAB_DOWNLOAD) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        Ui.enter(actions, 2)
        column.addView(actions)

        val recent = manager.items.filter { !it.hiddenFromList }.take(3)
        if (recent.isNotEmpty()) {
            column.addView(Ui.text(this, "Terakhir", 18f, p.onSurface, bold = true).apply {
                setPadding(dp(4), dp(22), 0, dp(10))
            })
            recent.forEachIndexed { i, item ->
                val card = downloadCard(item); Ui.enter(card, i + 3); column.addView(card)
            }
        }
        return outer
    }

    private fun statCard(value: String, label: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = Ui.rounded(p.surface, 20, this@MainActivity)
            setPadding(dp(10), dp(16), dp(10), dp(16))
            addView(Ui.text(this@MainActivity, value, 20f, p.onSurface, bold = true).apply {
                gravity = Gravity.CENTER
            })
            addView(Ui.text(this@MainActivity, label, 12f, p.onSurfaceVariant).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            })
        }
    }

    // ------------------------------------------------------------ probe UI

    private fun showProbeDialog(url: String, headers: Engine.Headers) {
        DownloadConfirm.show(this, p, manager, url, headers) { added ->
            if (added) showTab(TAB_DOWNLOAD)
        }
    }

    // --------------------------------------------------------------- daftar

    private fun listScreen(doneOnly: Boolean): View {
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        outer.addView(header(if (doneOnly) "Selesai" else "Download",
            when {
                doneOnly -> "File yang sudah terunduh"
                filterChip == "Tersembunyi" -> "Bekas download tersembunyi"
                else -> "Antrean dan yang sedang jalan"
            }))

        // Cari + urut
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(10), dp(8))
        }
        val search = Ui.input(this, p, "Cari nama file…").apply {
            setText(searchQuery)
            setSelection(searchQuery.length)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { }
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { }
                override fun afterTextChanged(s: android.text.Editable?) {
                    val q = s?.toString() ?: ""
                    if (q != searchQuery) {
                        searchQuery = q
                        render(preserveScroll = true)
                        // Kembalikan fokus + kursor setelah render ulang.
                        content.post {
                            val et = findSearchInput(content)
                            et?.requestFocus()
                            et?.setSelection(et.text.length)
                        }
                    }
                }
            })
        }
        searchRow.addView(search, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(Ui.iconButton(this, p, R.drawable.ic_sort) { showSortDialog() })
        outer.addView(searchRow)

        // Chip status + kategori
        val chipsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(2), dp(16), dp(8))
        }
        val statusChips = if (doneOnly) listOf("Selesai")
                          else listOf("Semua", "Mengunduh", "Selesai", "Tersembunyi")
        for ((chipIndex, label) in statusChips.withIndex()) {
            val selected = (if (doneOnly) "Selesai" else filterChip) == label
            chipsRow.addView(Ui.chip(this, p, label, selected) {
                if (label == "Tersembunyi") openHiddenList()
                else {
                    if (filterChip == "Tersembunyi") lockHidden()
                    filterChip = label; render()
                }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        }
        for (i in 0 until chipsRow.childCount) Ui.enter(chipsRow.getChildAt(i), i, riseDp = 6)
        val categories = listOf("Semua", "Video", "Audio", "APK", "Arsip", "Gambar", "Dokumen")
        val catScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsRow)
        }
        outer.addView(catScroll)
        val catRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), 0, dp(16), dp(8))
        }
        for (cat in categories) {
            catRow.addView(Ui.chip(this, p, cat, categoryChip == cat) {
                categoryChip = cat; render()
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        }
        for (i in 0 until catRow.childCount) Ui.enter(catRow.getChildAt(i), i, riseDp = 6)
        outer.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(catRow)
        })

        val (scroll, column) = scrollColumn()
        outer.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        var items = manager.items.filter { item ->
            val statusOk = Util.matchesListFilter(
                item.hiddenFromList, filterChip,
                item.status == Status.DONE, doneOnly)
            val catOk = categoryChip == "Semua" || item.category() == categoryChip
            val queryOk = searchQuery.isBlank() ||
                item.name.contains(searchQuery, ignoreCase = true)
            statusOk && catOk && queryOk
        }
        items = when (sortMode) {
            1 -> items.sortedBy { it.name.lowercase() }
            2 -> items.sortedByDescending { it.size }
            3 -> items.sortedBy { it.status.ordinal }
            else -> items.sortedByDescending { it.createdAt }
        }
        if (items.isEmpty()) {
            column.addView(Ui.text(this,
                when {
                    doneOnly -> "Belum ada file selesai.\nHasil download akan muncul di sini."
                    filterChip == "Tersembunyi" ->
                        "Tidak ada bekas download tersembunyi.\nSembunyikan dari menu titik tiga per item."
                    else -> "Belum ada download.\nTempel link di Beranda atau buka Browser."
                },
                16f, p.onSurfaceVariant).apply {
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(48), dp(20), dp(20))
            })
        } else {
            items.forEachIndexed { i, item ->
                val card = downloadCard(item)
                if (i < 12) Ui.enter(card, i)
                column.addView(card)
            }
        }
        return outer
    }

    private fun findSearchInput(view: View): android.widget.EditText? {
        if (view is android.widget.EditText) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findSearchInput(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    /** Pilihan tunggal gaya bottom sheet (pengganti dialog daftar lama). */
    private fun choiceSheet(title: String, labels: List<String>, selected: Int,
                            iconRes: Int? = null, onPick: (Int) -> Unit) {
        val sheet = Ui.sheet(this, p, title)
        labels.forEachIndexed { i, label ->
            sheet.item(iconRes, label, checked = i == selected) { onPick(i) }
        }
        sheet.show()
    }

    private fun showSortDialog() {
        val labels = listOf("Terbaru", "Nama A–Z", "Ukuran terbesar", "Status")
        choiceSheet("Urutkan", labels, sortMode, R.drawable.ic_sort) { which ->
            sortMode = which
            render()
        }
    }

    private fun typeColor(category: String): Int = when (category) {
        "Video" -> 0xFFD93A5E.toInt()
        "Audio" -> 0xFF0E9F6E.toInt()
        "APK" -> 0xFF3DDC84.toInt()
        "Arsip" -> 0xFF7C4DFF.toInt()
        "Gambar" -> 0xFFF2994A.toInt()
        "Dokumen" -> 0xFF2D9CDB.toInt()
        else -> 0xFF8A93A6.toInt()
    }

    private fun statusLabel(item: Item): String = when (item.status) {
        Status.QUEUED -> "Antre"
        Status.WAITING -> "Menunggu"
        Status.PROBING -> "Memeriksa…"
        Status.DOWNLOADING -> "Mengunduh"
        Status.PAUSED -> "Dijeda"
        Status.DONE -> "Selesai"
        Status.ERROR -> "Gagal"
    }

    private fun downloadCard(item: Item): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(p.surface, 24, this@MainActivity)
            setPadding(dp(16), dp(14), dp(10), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
            isClickable = true
            setOnClickListener {
                if (item.status == Status.DONE && Player.isMedia(item)) playItem(item)
                else if (item.status == Status.DONE && Archive.isArchive(item))
                    Archive.show(this@MainActivity, item)
                else { detailItemId = item.id; render() }
            }
            Ui.pressBounce(this)
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val ext = Util.extensionOf(item.name).uppercase().ifEmpty { "FILE" }
        val iconBox = FrameLayout(this).apply {
            background = Ui.rounded(typeColor(item.category()), 16, this@MainActivity)
        }
        iconBox.addView(Ui.text(this, ext.take(4), 13f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(dp(56), dp(56)))
        top.addView(iconBox)

        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(6), 0)
        }
        texts.addView(Ui.text(this, item.name, 16f, p.onSurface, bold = true).apply {
            maxLines = 2
        })
        val meta = buildString {
            append(Util.formatBytes(item.size))
            append(" • "); append(statusLabel(item))
            if (item.status == Status.DONE && item.activeMs > 0) {
                append(" • "); append(Util.formatDuration(item.activeMs))
            }
        }
        texts.addView(Ui.text(this, meta, 13f, p.onSurfaceVariant).apply {
            setPadding(0, dp(4), 0, 0)
        })
        top.addView(texts, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // Tombol aksi utama: jeda / lanjut / buka
        val actionIcon = when (item.status) {
            Status.DOWNLOADING, Status.PROBING -> R.drawable.ic_pause
            Status.DONE -> when {
                Player.isMedia(item) -> R.drawable.ic_play
                Archive.isArchive(item) -> R.drawable.ic_layers
                else -> R.drawable.ic_open
            }
            else -> R.drawable.ic_play
        }
        val actionBg = FrameLayout(this).apply {
            background = Ui.rounded(p.surfaceVariant, 22, this@MainActivity)
            isClickable = true
            setOnClickListener { primaryAction(item) }
        }
        val actionIv = ImageView(this).apply {
            setImageResource(actionIcon)
            setColorFilter(when (item.status) {
                Status.DONE -> p.success
                Status.ERROR -> p.error
                Status.PAUSED -> p.warning
                else -> p.primary
            })
            val pad = dp(11); setPadding(pad, pad, pad, pad)
        }
        actionBg.addView(actionIv, FrameLayout.LayoutParams(dp(44), dp(44)))
        top.addView(actionBg)
        top.addView(Ui.iconButton(this, p, R.drawable.ic_more) { showItemMenu(item) })
        card.addView(top)

        // Progress
        val pct = item.percent()
        val progress = Ui.Progress(this, p).apply {
            fraction = if (pct < 0) 0f else pct / 100f
            barColor = when (item.status) {
                Status.DONE -> p.success
                Status.ERROR -> p.error
                Status.PAUSED, Status.WAITING -> p.warning
                else -> p.primary
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12); rightMargin = dp(6)
            }
        }
        card.addView(progress)

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), dp(6), 0)
        }
        bottom.addView(Ui.text(this, if (pct < 0) "—" else "$pct%", 14f,
            p.primary, bold = true))
        val middle = when {
            item.status == Status.ERROR -> item.error ?: "Gagal"
            item.isActive() && item.size > 0 ->
                "sisa ${Util.formatEta(item.size - item.downloaded(), item.speedBps)}"
            item.note != null -> item.note!!
            item.status == Status.DONE && item.sha256 != null -> "checksum aman"
            else -> ""
        }
        bottom.addView(Ui.text(this, middle, 13f,
            if (item.status == Status.ERROR) p.error else p.onSurfaceVariant).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(10), 0, dp(10), 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (item.ranges && item.status != Status.DONE) {
            bottom.addView(Ui.badge(this, p, "Bisa dilanjut",
                p.primaryContainer, p.onPrimaryContainer).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) }
            })
        }
        bottom.addView(Ui.text(this,
            if (item.isActive()) Util.formatSpeed(item.speedBps)
            else Util.formatBytes(item.downloaded()),
            13f, p.onSurfaceVariant, medium = true))
        card.addView(bottom)
        return card
    }

    private fun primaryAction(item: Item) {
        when (item.status) {
            Status.DOWNLOADING, Status.PROBING, Status.QUEUED, Status.WAITING ->
                manager.pause(item)
            Status.DONE -> {
                if (Player.isMedia(item)) { playItem(item); return }
                if (Archive.isArchive(item)) { Archive.show(this, item); return }
                val intent = manager.openIntent(item)
                if (intent == null) toast("File hasil tidak ditemukan.")
                else try { startActivity(intent) }
                     catch (e: Exception) { toast("Tidak ada aplikasi untuk membuka file ini.") }
            }
            else -> manager.resume(item)
        }
        render(preserveScroll = true)
    }

    private fun playItem(item: Item) {
        val playlist = manager.items.filter {
            it.status == Status.DONE && Player.isMedia(it) &&
                Player.isVideo(it) == Player.isVideo(item) &&
                (item.hiddenFromList || !it.hiddenFromList)
        }
        val idx = playlist.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
        Player.show(this, if (playlist.isEmpty()) listOf(item) else playlist, idx)
    }

    private fun showCreateZipPicker() {
        val done = manager.items.filter { it.status == Status.DONE && !it.hiddenFromList }
        if (done.isEmpty()) { toast("Belum ada file selesai untuk diarsipkan."); return }
        val selected = mutableSetOf<String>()
        val sheet = Ui.sheet(this, p, "Buat arsip ZIP",
            "Pilih file selesai yang mau digabung")
        for (item in done.take(50)) {
            sheet.checkItem(item.name, Util.formatBytes(item.size), false) { checked ->
                if (checked) selected.add(item.id) else selected.remove(item.id)
            }
        }
        sheet.buttons("Buat ZIP", "Batal", onPrimary = {
            val picked = done.filter { it.id in selected }
            if (picked.isEmpty()) toast("Pilih minimal satu file.")
            else Archive.createZip(this, picked) { name ->
                if (name.isNotEmpty()) toast("Arsip dibuat: $name")
            }
        })
        sheet.show()
    }

    private fun showItemMenu(item: Item) {
        val sheet = Ui.sheet(this, p, item.name.take(80),
            "${Util.formatBytes(item.size)} • ${statusLabel(item)}")
        if (item.isActive() || item.status == Status.QUEUED) {
            sheet.item(R.drawable.ic_pause, "Jeda") {
                manager.pause(item); render(preserveScroll = true)
            }
        } else if (item.status != Status.DONE) {
            sheet.item(R.drawable.ic_play, "Lanjut") {
                manager.resume(item); render(preserveScroll = true)
            }
        }
        sheet.item(R.drawable.ic_info, "Detail") { detailItemId = item.id; render() }
        if (item.status == Status.DONE && Player.isMedia(item)) {
            sheet.item(R.drawable.ic_play, "Putar di ApexDM") { playItem(item) }
        }
        if (item.status == Status.DONE && Archive.isArchive(item)) {
            sheet.item(R.drawable.ic_layers, "Buka arsip") { Archive.show(this, item) }
        }
        if (item.status == Status.DONE) {
            sheet.item(R.drawable.ic_open, "Buka dengan aplikasi lain") {
                val intent = manager.openIntent(item)
                if (intent == null) toast("File hasil tidak ditemukan.")
                else try { startActivity(intent) }
                     catch (e: Exception) { toast("Tidak ada aplikasi untuk membuka file ini.") }
            }
            sheet.item(R.drawable.ic_layers, "Buat arsip ZIP…") { showCreateZipPicker() }
        }
        sheet.item(R.drawable.ic_share, "Bagikan") {
            try { startActivity(manager.shareIntent(item)) }
            catch (e: Exception) { toast("Gagal membagikan.") }
        }
        sheet.item(R.drawable.ic_link, "Salin link") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("ApexDM", item.url))
            toast("Link disalin.")
        }
        sheet.divider()
        if (item.hiddenFromList) {
            sheet.item(R.drawable.ic_eye, "Tampilkan lagi") {
                toast(manager.showInList(item))
                render(preserveScroll = true)
            }
        } else {
            sheet.item(R.drawable.ic_eye_off, "Sembunyikan dari daftar") {
                hideItem(item)
            }
        }
        sheet.item(R.drawable.ic_trash, "Hapus dari daftar", danger = true) {
            confirmDelete(item, deleteFile = false)
        }
        if (item.status == Status.DONE) {
            sheet.item(R.drawable.ic_trash, "Hapus file + daftar", danger = true) {
                confirmDelete(item, deleteFile = true)
            }
        }
        sheet.show()
    }

    private fun confirmDelete(item: Item, deleteFile: Boolean) {
        AlertDialog.Builder(this)
            .setTitle("Hapus download?")
            .setMessage(
                if (deleteFile) "\"${item.name}\" dan filenya akan dihapus permanen."
                else "\"${item.name}\" dihapus dari daftar. File hasil tetap ada."
            )
            .setPositiveButton("Hapus") { _, _ ->
                manager.cancelAndDelete(item, deleteFile)
                if (detailItemId == item.id) detailItemId = null
                render(preserveScroll = true)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Sembunyikan item; item selesai ditawari sekalian file fisiknya. */
    private fun hideItem(item: Item) {
        if (item.status != Status.DONE || item.savedUri == null) {
            toast(manager.hideFromList(item, hideFile = false))
            if (detailItemId == item.id) detailItemId = null
            render(preserveScroll = true)
            return
        }
        val sheet = Ui.sheet(this, p, "Sembunyikan download",
            item.name.take(70))
        sheet.item(R.drawable.ic_eye_off, "Sembunyikan daftar saja",
            "Hilang dari daftar, file tetap terlihat di folder") {
            toast(manager.hideFromList(item, hideFile = false))
            if (detailItemId == item.id) detailItemId = null
            render(preserveScroll = true)
        }
        sheet.item(R.drawable.ic_eye_off, "Sembunyikan daftar + file",
            "Nama file diawali titik, tidak muncul di galeri/file manager") {
            toast(manager.hideFromList(item, hideFile = true))
            if (detailItemId == item.id) detailItemId = null
            render(preserveScroll = true)
        }
        sheet.show()
    }

    /** Buka filter Tersembunyi, dengan kunci perangkat bila diaktifkan. */
    private fun openHiddenList() {
        if (!manager.prefs.lockHiddenList || hiddenUnlocked) {
            hiddenUnlocked = true
            filterChip = "Tersembunyi"
            render()
            return
        }
        val kg = getSystemService(KeyguardManager::class.java)
        if (kg == null || !kg.isDeviceSecure) {
            AlertDialog.Builder(this)
                .setTitle("Perangkat belum terkunci")
                .setMessage(
                    "HP ini belum punya PIN/pola/password atau sidik jari, " +
                    "jadi daftar tersembunyi tidak bisa dikunci. " +
                    "Siapa pun yang membuka ApexDM bisa melihatnya. " +
                    "Aktifkan kunci layar di Pengaturan Android untuk perlindungan.")
                .setPositiveButton("Tetap masuk") { _, _ ->
                    hiddenUnlocked = true
                    filterChip = "Tersembunyi"
                    render()
                }
                .setNegativeButton("Batal", null)
                .show()
            return
        }
        // Sidik jari/wajah SELALU diminta lebih dulu. PIN/password hanya
        // fallback eksplisit (tombol "Pakai PIN") atau bila biometrik memang
        // tidak tersedia/terdaftar, dengan penjelasan jujur ke pengguna.
        val bm = getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        // canAuthenticate butuh USE_BIOMETRIC di manifest; tanpa itu
        // SecurityException (crash v1.2.1). Izin sudah ditambah, dan
        // panggilan ini tetap dibungkus: kegagalan apa pun jatuh ke PIN,
        // tidak pernah crash.
        val canBio = try {
            if (Build.VERSION.SDK_INT >= 30 && bm != null) {
                bm.canAuthenticate(
                    android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK)
            } else android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
        } catch (e: SecurityException) {
            android.hardware.biometrics.BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
        } catch (e: Exception) {
            android.hardware.biometrics.BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
        }
        when (canBio) {
            android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS ->
                promptBiometricFirst()
            android.hardware.biometrics.BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                explainThenPin(
                    "Sidik jari/wajah belum terdaftar di HP ini, jadi yang " +
                    "diminta PIN/password kunci layar. Daftarkan sidik jari " +
                    "di Pengaturan Android > Biometrik bila ingin membuka " +
                    "daftar ini dengan sidik jari.")
            else -> explainThenPin(
                "Biometrik tidak tersedia di HP ini saat ini, jadi yang " +
                "diminta PIN/password kunci layar.")
        }
    }

    private fun unlockHiddenAndRender() {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            hiddenUnlocked = true
            filterChip = "Tersembunyi"
            render()
        }
    }

    private fun explainThenPin(message: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("Daftar tersembunyi")
            .setMessage(message)
            .setPositiveButton("Lanjut pakai PIN") { _, _ -> promptDeviceCredential() }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Tahap 1: biometrik saja, tombol negatif beralih ke PIN. */
    private fun promptBiometricFirst() {
        try {
            val prompt = BiometricPrompt.Builder(this)
                .setTitle("Daftar tersembunyi")
                .setSubtitle("Sentuh sensor sidik jari untuk membuka")
                .setNegativeButton("Pakai PIN", mainExecutor) { _, _ ->
                    promptDeviceCredential()
                }
                .apply {
                    if (Build.VERSION.SDK_INT >= 30) {
                        setAllowedAuthenticators(
                            android.hardware.biometrics.BiometricManager.Authenticators
                                .BIOMETRIC_WEAK)
                    }
                }
                .build()
            prompt.authenticate(CancellationSignal(), mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult?) {
                        unlockHiddenAndRender()
                    }
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        // 10=user canceled, 13=negative button (sudah ke PIN), 5=canceled
                        if (errorCode == 7 || errorCode == 9) {
                            // 7=lockout, 9=lockout permanen: tawarkan PIN.
                            explainThenPin(
                                "Sidik jari terkunci sementara karena terlalu " +
                                "banyak percobaan gagal, jadi yang diminta " +
                                "PIN/password kunci layar.")
                        } else if (errorCode != 10 && errorCode != 13 && errorCode != 5) {
                            toast("Verifikasi gagal: ${errString ?: "coba lagi"}")
                        }
                    }
                })
        } catch (e: SecurityException) {
            explainThenPin(
                "Sidik jari tidak bisa dipakai saat ini, jadi yang " +
                "diminta PIN/password kunci layar.")
        } catch (e: Exception) {
            explainThenPin(
                "Sidik jari tidak bisa dipakai saat ini, jadi yang " +
                "diminta PIN/password kunci layar.")
        }
    }

    /** Tahap 2 (fallback): kredensial perangkat PIN/pola/password. */
    private fun promptDeviceCredential() {
        try {
            val prompt = BiometricPrompt.Builder(this)
                .setTitle("Daftar tersembunyi")
                .setSubtitle("Masukkan PIN/pola/password kunci layar")
                .apply {
                    if (Build.VERSION.SDK_INT >= 30) {
                        setAllowedAuthenticators(
                            android.hardware.biometrics.BiometricManager.Authenticators
                                .DEVICE_CREDENTIAL)
                    } else {
                        @Suppress("DEPRECATION")
                        setDeviceCredentialAllowed(true)
                    }
                }
                .build()
            prompt.authenticate(CancellationSignal(), mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult?) {
                        unlockHiddenAndRender()
                    }
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        if (errorCode != 10 && errorCode != 13 && errorCode != 5) {
                            toast("Verifikasi gagal: ${errString ?: "coba lagi"}")
                        }
                    }
                })
        } catch (e: SecurityException) {
            toast("Verifikasi perangkat tidak tersedia, daftar tetap terkunci")
        } catch (e: Exception) {
            toast("Verifikasi perangkat tidak tersedia, daftar tetap terkunci")
        }
    }

    // --------------------------------------------------------------- detail

    private fun detailScreen(item: Item): View {
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(14), dp(16), dp(4))
        }
        topBar.addView(Ui.iconButton(this, p, R.drawable.ic_back) {
            detailItemId = null; render()
        })
        topBar.addView(Ui.text(this, "Detail download", 22f, p.onSurface, bold = true).apply {
            setPadding(dp(6), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(Ui.iconButton(this, p, R.drawable.ic_more) { showItemMenu(item) })
        outer.addView(topBar)

        val (scroll, column) = scrollColumn()
        outer.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val pct = item.percent()
        val ringWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(10)
            }
        }
        ringWrap.addView(Ui.Ring(this, p).apply {
            fraction = if (pct < 0) 0f else pct / 100f
        })
        val ringTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        ringTexts.addView(Ui.text(this, if (pct < 0) "—" else "$pct%",
            44f, p.onSurface, bold = true).apply { gravity = Gravity.CENTER })
        ringTexts.addView(Ui.text(this,
            if (item.isActive()) Util.formatSpeed(item.speedBps) else statusLabel(item),
            16f, p.primary, medium = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        })
        ringTexts.addView(Ui.text(this,
            if (item.isActive() && item.size > 0)
                "sisa ${Util.formatEta(item.size - item.downloaded(), item.speedBps)}"
            else "",
            14f, p.onSurfaceVariant).apply { gravity = Gravity.CENTER })
        ringWrap.addView(ringTexts, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        if (item.status == Status.DONE && celebratedDone.add(item.id)) {
            val check = Ui.CheckDraw(this, p)
            ringWrap.addView(check, FrameLayout.LayoutParams(
                dp(64), dp(64), Gravity.BOTTOM or Gravity.END))
        }
        column.addView(ringWrap)
        if (item.status == Status.PROBING) {
            column.addView(Ui.Shimmer(this, p).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(14); leftMargin = dp(24); rightMargin = dp(24)
                }
            })
        }

        column.addView(Ui.text(this, item.name, 20f, p.onSurface, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(16), dp(8), 0)
        })
        column.addView(Ui.text(this,
            "${Util.formatBytes(item.downloaded())} dari ${Util.formatBytes(item.size)}",
            15f, p.onSurfaceVariant).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        })

        // Segmen part
        if (item.segments.isNotEmpty()) {
            column.addView(Ui.text(this,
                "${item.connections} koneksi • ${item.segments.size} potongan",
                14f, p.onSurfaceVariant, medium = true).apply {
                setPadding(dp(4), dp(22), 0, dp(8))
            })
            val segRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (seg in item.segments.take(32)) {
                val bar = Ui.Progress(this, p).apply { fraction = seg.fraction() }
                segRow.addView(bar, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = dp(4)
                })
            }
            column.addView(segRow)
        }

        // Grafik kecepatan
        val samples = speedSamples[item.id]
        if (!samples.isNullOrEmpty()) {
            val graphCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.rounded(p.surface, 24, this@MainActivity)
                setPadding(dp(18), dp(16), dp(18), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) }
            }
            graphCard.addView(Ui.text(this, "Kecepatan", 14f,
                p.onSurfaceVariant, medium = true))
            graphCard.addView(Ui.SpeedGraph(this, p).apply { this.samples = samples.toList() })
            column.addView(graphCard)
        }

        // Info
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(20), dp(4), 0)
        }
        fun infoRow(label: String, value: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(7), 0, dp(7))
            }
            row.addView(Ui.text(this, label, 15f, p.onSurfaceVariant, medium = true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Ui.text(this, value, 15f, p.onSurface, medium = true).apply {
                gravity = Gravity.END
                maxLines = 2
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f))
            info.addView(row)
        }
        infoRow("Status", statusLabel(item))
        infoRow("Resume", if (item.ranges) "Didukung server" else "Tidak didukung server")
        infoRow("Kategori", item.category())
        infoRow("Simpan ke", "Download/ApexDM/${item.category()}")
        if (item.activeMs > 0) infoRow("Durasi download", Util.formatDuration(item.activeMs))
        item.sha256?.let { infoRow("SHA-256", it.take(24) + "…") }
        item.note?.let { infoRow("Catatan", it) }
        item.error?.let { infoRow("Error", it) }
        infoRow("Link", item.url.take(90))
        column.addView(info)

        // Tombol aksi
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(22), 0, 0)
        }
        val primaryLabel = when (item.status) {
            Status.DOWNLOADING, Status.PROBING, Status.QUEUED, Status.WAITING -> "Jeda"
            Status.DONE -> when {
                Player.isMedia(item) -> "Putar di ApexDM"
                Archive.isArchive(item) -> "Buka arsip"
                else -> "Buka file"
            }
            else -> "Lanjut"
        }
        buttons.addView(Ui.filledButton(this, p, primaryLabel) { primaryAction(item) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f).apply {
                rightMargin = dp(12)
            })
        buttons.addView(Ui.outlinedButton(this, p, "Hapus", p.error) {
            confirmDelete(item, deleteFile = item.status == Status.DONE)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(buttons)
        return outer
    }

    // ------------------------------------------------------------ pengaturan

    private fun settingsScreen(): View {
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        outer.addView(header("Pengaturan", "ApexDM v1.2.1"))
        val (scroll, column) = scrollColumn()
        outer.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val prefs = manager.prefs

        fun section(title: String) {
            column.addView(Ui.text(this, title, 14f, p.primary, bold = true).apply {
                setPadding(dp(6), dp(20), 0, dp(8))
            })
        }
        fun card(): LinearLayout {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.rounded(p.surface, 24, this@MainActivity)
                setPadding(dp(6), dp(6), dp(6), dp(6))
            }
            column.addView(c)
            return c
        }
        fun choiceRow(parent: LinearLayout, title: String, value: String,
                      onClick: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                isClickable = true
                setOnClickListener { onClick() }
            }
            row.addView(Ui.text(this, title, 16f, p.onSurface, medium = true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Ui.text(this, value, 15f, p.primary, bold = true))
            parent.addView(row)
        }

        section("DOWNLOAD")
        val dlCard = card()
        choiceRow(dlCard, "Koneksi per file", "${prefs.connections} part") {
            val options = intArrayOf(1, 2, 4, 8, 16)
            choiceSheet("Koneksi per file",
                options.map { "$it koneksi" },
                options.indexOf(prefs.connections).coerceAtLeast(0),
                R.drawable.ic_layers) { which ->
                prefs.connections = options[which]
                render()
            }
        }
        dlCard.addView(Ui.divider(this, p))
        choiceRow(dlCard, "Download bersamaan", "${prefs.maxConcurrent} file") {
            val options = intArrayOf(1, 2, 3, 4, 5)
            choiceSheet("Download bersamaan",
                options.map { "$it file" },
                options.indexOf(prefs.maxConcurrent).coerceAtLeast(0),
                R.drawable.ic_download) { which ->
                prefs.maxConcurrent = options[which]
                render(); manager.pump()
            }
        }
        dlCard.addView(Ui.divider(this, p))
        choiceRow(dlCard, "Batas kecepatan",
            if (prefs.speedLimitKbps <= 0) "Tanpa batas"
            else "${prefs.speedLimitKbps} KB/dtk") {
            val input = Ui.input(this, p, "KB/detik, 0 = tanpa batas").apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(prefs.speedLimitKbps.toString())
            }
            val wrap = LinearLayout(this).apply {
                setPadding(dp(20), dp(16), dp(20), dp(4))
                addView(input, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            AlertDialog.Builder(this)
                .setTitle("Batas kecepatan")
                .setView(wrap)
                .setPositiveButton("Simpan") { _, _ ->
                    val v = input.text.toString().toIntOrNull() ?: 0
                    prefs.speedLimitKbps = v.coerceAtLeast(0)
                    manager.limiter.bytesPerSec = prefs.speedLimitKbps.toLong() * 1024
                    render()
                }
                .setNegativeButton("Batal", null)
                .show()
        }
        dlCard.addView(Ui.divider(this, p))
        dlCard.addView(Ui.switchRow(this, p, "WiFi saja",
            "Download menunggu koneksi WiFi", prefs.wifiOnly) { v ->
            prefs.wifiOnly = v; manager.pump()
        })
        dlCard.addView(Ui.divider(this, p))
        dlCard.addView(Ui.switchRow(this, p, "Jadwal malam",
            "Hanya jalan pukul 00.00–06.00", prefs.nightOnly) { v ->
            prefs.nightOnly = v; manager.pump()
        })

        section("BROWSER")
        val brCard = card()
        choiceRow(brCard, "Mesin pencari",
            Util.searchEngine(prefs.searchEngine).name) {
            val sheet = Ui.sheet(this, p, "Mesin pencari",
                "Dipakai saat mengetik kata kunci di address bar")
            Util.SEARCH_ENGINES.forEachIndexed { i, engine ->
                sheet.item(R.drawable.ic_search, engine.name,
                    Util.hostOf(engine.template.replace("%s", "x")),
                    checked = prefs.searchEngine == i) {
                    prefs.searchEngine = i
                    render()
                }
            }
            sheet.show()
        }
        brCard.addView(Ui.divider(this, p))
        brCard.addView(Ui.switchRow(this, p, "Blokir iklan",
            "EasyList + EasyPrivacy: aturan domain, pengecualian, dan sembunyi elemen iklan",
            prefs.adblock) { v ->
            prefs.adblock = v
        })
        brCard.addView(Ui.divider(this, p))
        brCard.addView(Ui.switchRow(this, p, "Daftar EasyList",
            "Aturan iklan utama", Adblock.listEnabled(this, "adblock_easylist")) { v ->
            Adblock.setListEnabled(this, "adblock_easylist", v)
        })
        brCard.addView(Ui.divider(this, p))
        brCard.addView(Ui.switchRow(this, p, "Daftar EasyPrivacy",
            "Aturan pelacak/privasi", Adblock.listEnabled(this, "adblock_easyprivacy")) { v ->
            Adblock.setListEnabled(this, "adblock_easyprivacy", v)
        })
        brCard.addView(Ui.divider(this, p))
        brCard.addView(Ui.switchRow(this, p, "Tangkap audio/video",
            "Tombol download muncul saat media ketemu", prefs.captureMedia) { v ->
            prefs.captureMedia = v
        })
        brCard.addView(Ui.divider(this, p))
        choiceRow(brCard, "Filter adblock", "${Adblock.count()} aturan") {
            toast("Memperbarui filter adblock…")
            Thread {
                val ok = Adblock.update(this)
                runOnUiThread {
                    toast(if (ok) "Filter adblock diperbarui: ${Adblock.count()} aturan."
                          else "Gagal update filter, daftar lama tetap dipakai.")
                    render()
                }
            }.start()
        }
        brCard.addView(Ui.text(this, Adblock.stats(this), 13f,
            p.onSurfaceVariant).apply {
            setPadding(dp(16), dp(10), dp(16), dp(14))
        })

        section("PRIVASI")
        val privCard = card()
        privCard.addView(Ui.switchRow(this, p, "Kunci daftar tersembunyi",
            "Minta sidik jari/PIN untuk membuka filter Tersembunyi",
            prefs.lockHiddenList) { v ->
            prefs.lockHiddenList = v
            if (v) lockHidden()
        })
        privCard.addView(Ui.divider(this, p))
        privCard.addView(Ui.switchRow(this, p, "Sembunyikan dari penyamaran",
            "Download dari tab penyamaran otomatis tersembunyi dari daftar",
            prefs.autoHideIncognito) { v ->
            prefs.autoHideIncognito = v
        })
        privCard.addView(Ui.divider(this, p))
        val hiddenCount = manager.items.count { it.hiddenFromList }
        choiceRow(privCard, "Hapus semua bekas tersembunyi",
            if (hiddenCount == 0) "Kosong" else "$hiddenCount item") {
            if (hiddenCount == 0) {
                toast("Tidak ada bekas tersembunyi.")
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Hapus bekas tersembunyi?")
                    .setMessage(
                        "$hiddenCount item tersembunyi dihapus dari daftar. " +
                        "File fisiknya tetap ada di folder tujuan.")
                    .setPositiveButton("Hapus") { _, _ ->
                        val n = manager.clearHiddenHistory()
                        toast("$n bekas tersembunyi dihapus dari daftar.")
                        render()
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            }
        }

        section("TAMPILAN")
        val uiCard = card()
        val themeLabels = arrayOf("Ikuti sistem", "Terang", "Gelap")
        choiceRow(uiCard, "Tema", themeLabels[prefs.themeMode.coerceIn(0, 2)]) {
            choiceSheet("Tema", themeLabels.toList(), prefs.themeMode,
                R.drawable.ic_moon) { which ->
                prefs.themeMode = which
                recreate()
            }
        }
        uiCard.addView(Ui.divider(this, p))
        val accentLabels = arrayOf("Biru", "Ungu", "Hijau", "Merah")
        choiceRow(uiCard, "Warna aksen", accentLabels[prefs.accent.coerceIn(0, 3)]) {
            choiceSheet("Warna aksen", accentLabels.toList(), prefs.accent,
                R.drawable.ic_star) { which ->
                prefs.accent = which
                recreate()
            }
        }

        section("TENTANG")
        val aboutCard = card()
        choiceRow(aboutCard, "Versi", "1.2.1") { }
        if (java.io.File(filesDir, "crash.txt").exists()) {
            aboutCard.addView(Ui.divider(this, p))
            choiceRow(aboutCard, "Log crash terakhir", "Lihat / salin") { showCrashLog() }
        }
        aboutCard.addView(Ui.divider(this, p))
        choiceRow(aboutCard, "Cek update GitHub", "Periksa") { checkUpdate() }
        aboutCard.addView(Ui.divider(this, p))
        aboutCard.addView(Ui.text(this,
            "ApexDM — downloader file besar multi-koneksi dengan browser bawaan. " +
            "Hasil download tersimpan di Download/ApexDM per kategori. " +
            "v1.2.0: pemutar media + subtitle, pengelola arsip ZIP/TAR, " +
            "adblock EasyList+EasyPrivacy. Torrent, HLS, RAR/7z, dan DRM belum didukung.",
            14f, p.onSurfaceVariant).apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
        })
        return outer
    }

    private fun checkUpdate() {
        toast("Memeriksa update…")
        Thread {
            var message: String
            var apkUrl: String? = null
            var tag: String? = null
            try {
                val conn = URL(
                    "https://api.github.com/repos/Nataslamet/ApexDM/releases/latest"
                ).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 15_000
                conn.setRequestProperty("User-Agent", Engine.USER_AGENT)
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                if (conn.responseCode == 404) {
                    message = "Repo GitHub ApexDM belum diterbitkan, jadi belum ada update."
                } else if (conn.responseCode != 200) {
                    message = "GitHub menjawab HTTP ${conn.responseCode}, coba lagi nanti."
                } else {
                    val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                    tag = json.optString("tag_name")
                    val assets = json.optJSONArray("assets")
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val a = assets.optJSONObject(i) ?: continue
                            if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                                apkUrl = a.optString("browser_download_url")
                                break
                            }
                        }
                    }
                    message = when {
                        tag.isNullOrBlank() -> "Tidak ada rilis ditemukan."
                        tag.removePrefix("v") == "1.2.1" ->
                            "Kamu sudah memakai versi terbaru ($tag)."
                        apkUrl != null -> "Update $tag tersedia. Unduh APK-nya sekarang?"
                        else -> "Rilis $tag ada, tapi tanpa file APK."
                    }
                }
            } catch (e: Exception) {
                message = "Gagal memeriksa update: ${e.message ?: "koneksi bermasalah"}"
            }
            runOnUiThread {
                val builder = AlertDialog.Builder(this)
                    .setTitle("Update ApexDM")
                    .setMessage(message)
                    .setNegativeButton("Tutup", null)
                if (apkUrl != null && tag?.removePrefix("v") != "1.2.1") {
                    builder.setPositiveButton("Unduh update") { _, _ ->
                        manager.add(apkUrl!!, nameHint = "ApexDM-$tag.apk")
                        toast("Update masuk antrean. Selesai unduh, ketuk file untuk install.")
                        showTab(TAB_DOWNLOAD)
                    }
                }
                builder.show()
            }
        }.start()
    }
}

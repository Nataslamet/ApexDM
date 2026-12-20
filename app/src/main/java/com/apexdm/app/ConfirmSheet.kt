package com.apexdm.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Environment
import android.os.StatFs
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Sheet konfirmasi "Unduh berkas" gaya 1DM+ versi Material 3 bottom sheet.
 * Dipakai semua jalur masuk: tempel link, share, cegat download browser,
 * media tertangkap, dan sumber daya halaman.
 *
 * Sheet tampil seketika dengan status "memeriksa…", lalu terisi hasil probe
 * (ukuran/resume/nama) — tidak ada angka karangan.
 */
object DownloadConfirm {

    val CATEGORIES = listOf("Video", "Audio", "APK", "Arsip", "Gambar", "Dokumen", "Lainnya")

    fun typeColor(category: String): Int = when (category) {
        "Video" -> 0xFFD93A5E.toInt()
        "Audio" -> 0xFF0E9F6E.toInt()
        "APK" -> 0xFF1FA855.toInt()
        "Arsip" -> 0xFF7C4DFF.toInt()
        "Gambar" -> 0xFFF2994A.toInt()
        "Dokumen" -> 0xFF2D9CDB.toInt()
        else -> 0xFF8A93A6.toInt()
    }

    /** Tampilkan sheet untuk satu link. [onDone] dipanggil setelah sheet tutup
     *  (true bila download ditambahkan), untuk antrean konfirmasi berurutan. */
    fun show(activity: Activity, p: Ui.Palette, manager: Manager,
             url: String, headers: Engine.Headers = Engine.Headers(),
             nameHint: String? = null,
             defaultHiddenFromList: Boolean = false,
             onDone: (Boolean) -> Unit = {}) {
        Session(activity, p, manager, url, headers, nameHint,
            defaultHiddenFromList, onDone).show()
    }

    /** Banyak link: konfirmasi satu per satu, Batal melewati link itu. */
    fun showSequential(activity: Activity, p: Ui.Palette, manager: Manager,
                       urls: List<String>,
                       headers: Engine.Headers = Engine.Headers(),
                       defaultHiddenFromList: Boolean = false,
                       onAllDone: (Int) -> Unit = {}) {
        var added = 0
        fun next(i: Int) {
            if (i >= urls.size) { onAllDone(added); return }
            show(activity, p, manager, urls[i], headers,
                defaultHiddenFromList = defaultHiddenFromList) { ok ->
                if (ok) added++
                next(i + 1)
            }
        }
        next(0)
    }

    private class Session(
        private val activity: Activity,
        private val p: Ui.Palette,
        private val manager: Manager,
        private val initialUrl: String,
        private val headers: Engine.Headers,
        nameHint: String?,
        defaultHiddenFromList: Boolean,
        private val onDone: (Boolean) -> Unit
    ) {
        private fun dp(v: Int) = Ui.dp(activity, v)
        private fun toast(msg: String) =
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()

        private var probe: Engine.Probe? = null
        private var probeError: String? = null
        private var probing = false
        private var finished = false
        private var nameEdited = false
        private var categoryManual = false
        private var category: String
        private var connections: Int = manager.prefs.connections
        private var wifiOnly: Boolean = manager.prefs.wifiOnly
        private var nightOnly: Boolean = manager.prefs.nightOnly
        private var retry: Boolean = true
        private var hidden: Boolean = false
        private var hiddenFromList: Boolean = defaultHiddenFromList

        private lateinit var sheet: Ui.Sheet
        private lateinit var urlInput: EditText
        private lateinit var nameInput: EditText
        private lateinit var extLabel: TextView
        private lateinit var resumeBadge: TextView
        private lateinit var sizeValue: TextView
        private lateinit var storageValue: TextView
        private lateinit var warningText: TextView
        private lateinit var folderValue: TextView
        private lateinit var iconBox: FrameLayout
        private lateinit var iconText: TextView
        private lateinit var chipsRow: LinearLayout
        private lateinit var startButton: TextView

        private val initialName: String =
            nameHint ?: Util.nameFromUrl(initialUrl) ?: "unduhan"

        init {
            category = Util.categoryOf(initialName, null)
        }

        private fun extOf(name: String): String {
            val ext = Util.extensionOf(name)
            return if (ext.isEmpty() || ext.length > 10) "" else ext
        }

        private fun baseOf(name: String): String {
            val ext = extOf(name)
            return if (ext.isEmpty()) name else name.dropLast(ext.length + 1)
        }

        private fun finalName(): String {
            val ext = extOf(probe?.name ?: initialName)
            var base = nameInput.text.toString().trim()
            if (ext.isNotEmpty() && base.lowercase(Locale.US).endsWith(".$ext")) {
                base = base.dropLast(ext.length + 1)
            }
            val full = if (ext.isEmpty()) base else "$base.$ext"
            return Util.sanitize(full.ifBlank { initialName })
        }

        fun show() {
            sheet = Ui.sheet(activity, p, "Unduh berkas")
            sheet.onDismissListener = {
                if (!finished) { finished = true; onDone(false) }
            }

            // Ikon tipe file di judul
            iconBox = FrameLayout(activity)
            iconText = Ui.text(activity, "", 12f, Color.WHITE, bold = true).apply {
                gravity = Gravity.CENTER
            }
            iconBox.addView(iconText, FrameLayout.LayoutParams(dp(46), dp(46)))
            sheet.titleIcon(iconBox)

            val body = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(6), dp(24), dp(6))
            }
            sheet.view(body)

            fun label(text: String) {
                body.addView(Ui.text(activity, text, 13f, p.primary, bold = true)
                    .apply { setPadding(0, dp(16), 0, dp(7)) })
            }
            fun infoRow(name: String): TextView {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6), 0, dp(6))
                }
                row.addView(Ui.text(activity, name, 15f, p.onSurfaceVariant, medium = true),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val value = Ui.text(activity, "…", 15f, p.onSurface, medium = true)
                    .apply { gravity = Gravity.END }
                row.addView(value, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.5f))
                body.addView(row)
                return value
            }
            fun switchRow(title: String, subtitle: String, checked: Boolean,
                          onChange: (Boolean) -> Unit) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(52)
                    setPadding(0, dp(4), 0, dp(4))
                }
                val texts = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                }
                texts.addView(Ui.text(activity, title, 16f, p.onSurface, medium = true))
                texts.addView(Ui.text(activity, subtitle, 13f, p.onSurfaceVariant)
                    .apply { setPadding(0, dp(2), 0, 0) })
                row.addView(texts, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val sw = Ui.switch(activity, p, checked, onChange)
                row.addView(sw)
                row.setOnClickListener { sw.isChecked = !sw.isChecked }
                body.addView(row)
            }

            // ---- Tautan
            label("Tautan")
            val urlRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            urlInput = Ui.input(activity, p, "https://…").apply {
                setText(initialUrl)
                setPadding(dp(14), dp(11), dp(14), dp(11))
            }
            urlRow.addView(urlInput, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            urlRow.addView(Ui.iconButton(activity, p, R.drawable.ic_refresh) {
                runProbe()
            })
            body.addView(urlRow)

            val linkActions = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(9), 0, 0)
            }
            resumeBadge = Ui.badge(activity, p, "Memeriksa…",
                p.surfaceVariant, p.onSurfaceVariant)
            linkActions.addView(resumeBadge)
            linkActions.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
            linkActions.addView(Ui.iconButton(activity, p, R.drawable.ic_link) {
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE)
                    as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(
                    "ApexDM", urlInput.text.toString().trim()))
                toast("Tautan disalin.")
            })
            linkActions.addView(Ui.iconButton(activity, p, R.drawable.ic_share) {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, urlInput.text.toString().trim())
                }
                activity.startActivity(Intent.createChooser(intent, "Bagikan tautan"))
            })
            body.addView(linkActions)
            body.addView(Ui.Shimmer(activity, p).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
            })

            // ---- Simpan sebagai
            label("Simpan sebagai")
            val nameRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.rounded(p.surfaceVariant, 16, activity)
                setPadding(dp(4), dp(2), dp(14), dp(2))
            }
            nameInput = EditText(activity).apply {
                setText(baseOf(initialName))
                textSize = 15f
                setTextColor(p.onSurface)
                setHintTextColor(p.onSurfaceVariant)
                hint = "nama file"
                background = null
                isSingleLine = true
                setPadding(dp(12), dp(11), dp(4), dp(11))
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        if (!applyingProbe) nameEdited = true
                        if (!categoryManual) {
                            category = Util.categoryOf(finalName(), probe?.mime)
                            refreshFolder()
                        }
                        refreshIcon()
                    }
                })
            }
            nameRow.addView(nameInput, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            extLabel = Ui.text(activity, "", 15f, p.onSurfaceVariant, bold = true)
            nameRow.addView(extLabel)
            body.addView(nameRow)

            // ---- Ukuran + penyimpanan + folder
            sizeValue = infoRow("Ukuran file")
            storageValue = infoRow("Penyimpanan bebas")
            warningText = Ui.text(activity, "", 13f, p.error, bold = true).apply {
                visibility = View.GONE
                setPadding(0, dp(2), 0, dp(4))
            }
            body.addView(warningText)

            val folderRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(52)
                isClickable = true
                background = Ui.ripple(activity,
                    Ui.rounded(Color.TRANSPARENT, 16, activity), p)
                setPadding(dp(4), dp(6), dp(4), dp(6))
                setOnClickListener { showCategoryPicker() }
            }
            folderRow.addView(Ui.text(activity, "Folder tujuan", 15f,
                p.onSurfaceVariant, medium = true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            folderValue = Ui.text(activity, "", 15f, p.primary, bold = true)
                .apply { gravity = Gravity.END }
            folderRow.addView(folderValue, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.5f))
            body.addView(folderRow)

            // ---- Jumlah part
            label("Jumlah part (koneksi)")
            chipsRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            body.addView(chipsRow)
            refreshChips()

            // ---- Opsi per download
            label("Opsi")
            switchRow("Hanya WiFi", "Menunggu WiFi untuk download ini", wifiOnly) {
                wifiOnly = it
            }
            switchRow("Coba lagi otomatis", "Ulangi koneksi yang putus (5×)", retry) {
                retry = it
            }
            switchRow("Jadwal malam", "Hanya jalan pukul 00.00–06.00", nightOnly) {
                nightOnly = it
            }

            // ---- Lanjutan (buka-tutup)
            val advancedBody = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }
            val chevron = Ui.text(activity, "›", 22f, p.onSurfaceVariant, bold = true)
            val advancedHeader = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(52)
                isClickable = true
                background = Ui.ripple(activity,
                    Ui.rounded(Color.TRANSPARENT, 16, activity), p)
                setPadding(dp(4), dp(6), dp(4), dp(6))
                setOnClickListener {
                    val open = advancedBody.visibility != View.VISIBLE
                    advancedBody.visibility = if (open) View.VISIBLE else View.GONE
                    chevron.rotation = if (open) 90f else 0f
                }
            }
            advancedHeader.addView(Ui.text(activity, "Opsi lanjutan", 16f,
                p.onSurface, medium = true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            advancedHeader.addView(chevron)
            body.addView(advancedHeader)
            body.addView(advancedBody)
            // File tersembunyi via MediaStore: DISPLAY_NAME diawali titik.
            val hiddenRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(52)
                setPadding(0, dp(4), 0, dp(4))
            }
            val hiddenTexts = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            hiddenTexts.addView(Ui.text(activity, "File tersembunyi", 16f,
                p.onSurface, medium = true))
            hiddenTexts.addView(Ui.text(activity,
                "Nama file diawali titik di folder tujuan", 13f, p.onSurfaceVariant)
                .apply { setPadding(0, dp(2), 0, 0) })
            hiddenRow.addView(hiddenTexts, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val hiddenSwitch = Ui.switch(activity, p, hidden) { hidden = it }
            hiddenRow.addView(hiddenSwitch)
            hiddenRow.setOnClickListener { hiddenSwitch.isChecked = !hiddenSwitch.isChecked }
            advancedBody.addView(hiddenRow)
            // Sembunyikan bekasnya dari daftar download (file tetap ada).
            val hideListRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(52)
                setPadding(0, dp(4), 0, dp(4))
            }
            val hideListTexts = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            hideListTexts.addView(Ui.text(activity, "Sembunyikan dari daftar", 16f,
                p.onSurface, medium = true))
            hideListTexts.addView(Ui.text(activity,
                "Tidak muncul di daftar download, notifikasi generik",
                13f, p.onSurfaceVariant).apply { setPadding(0, dp(2), 0, 0) })
            hideListRow.addView(hideListTexts, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val hideListSwitch = Ui.switch(activity, p, hiddenFromList) {
                hiddenFromList = it
            }
            hideListRow.addView(hideListSwitch)
            hideListRow.setOnClickListener {
                hideListSwitch.isChecked = !hideListSwitch.isChecked
            }
            advancedBody.addView(hideListRow)

            // ---- Tombol footer lengket: Batal / Tambah / Mulai
            val footer = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(20), dp(12), dp(20), dp(18))
            }
            footer.addView(Ui.outlinedButton(activity, p, "Batal") {
                sheet.dismiss()
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = dp(10) })
            footer.addView(Ui.tonalButton(activity, p, "Tambah") {
                confirm(startNow = false)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = dp(10) })
            startButton = Ui.filledButton(activity, p, "Mulai") {
                confirm(startNow = true)
            }
            footer.addView(startButton, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
            sheet.footer(footer)

            refreshIcon()
            refreshFolder()
            refreshStorage()
            sheet.show()
            runProbe()
        }

        private var applyingProbe = false

        private fun refreshIcon() {
            val name = try { finalName() } catch (e: Exception) { initialName }
            val ext = extOf(name).uppercase(Locale.US).ifEmpty { "FILE" }
            iconText.text = ext.take(4)
            iconBox.background = Ui.rounded(typeColor(category), 14, activity)
            val e = extOf(probe?.name ?: initialName)
            extLabel.text = if (e.isEmpty()) "" else ".$e"
        }

        private fun refreshFolder() {
            folderValue.text = "Download/ApexDM/$category  ›"
        }

        private fun storageFreeTotal(): Pair<Long, Long> {
            return try {
                val stat = StatFs(Environment.getExternalStorageDirectory().path)
                stat.availableBytes to stat.totalBytes
            } catch (e: Exception) { -1L to -1L }
        }

        private fun refreshStorage() {
            val (free, total) = storageFreeTotal()
            storageValue.text = if (free < 0) "tidak diketahui" else {
                val pct = if (total > 0) (free * 100 / total).toInt() else 0
                "${Util.formatBytes(free)} / ${Util.formatBytes(total)} ($pct% bebas)"
            }
            val size = probe?.size ?: -1
            val notEnough = size > 0 && free >= 0 && size > free
            warningText.visibility = if (notEnough) View.VISIBLE else View.GONE
            if (notEnough) {
                warningText.text = "Ruang tidak cukup: file ${Util.formatBytes(size)}, " +
                    "bebas ${Util.formatBytes(free)}. Kosongkan ruang dulu, " +
                    "atau tekan Tambah untuk antre nanti."
            }
            startButton.alpha = if (notEnough) 0.45f else 1f
            startButton.isClickable = !notEnough
        }

        private fun refreshChips() {
            chipsRow.removeAllViews()
            for (n in intArrayOf(1, 2, 4, 8, 16)) {
                val chip = Ui.chip(activity, p, n.toString(), connections == n) {
                    connections = n
                    refreshChips()
                }
                chipsRow.addView(chip, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (n != 16) rightMargin = dp(8)
                })
            }
        }

        private fun showCategoryPicker() {
            val picker = Ui.sheet(activity, p, "Folder tujuan",
                "Download/ApexDM/<kategori>")
            for (cat in CATEGORIES) {
                picker.item(R.drawable.ic_layers, cat,
                    "Download/ApexDM/$cat", checked = category == cat) {
                    category = cat
                    categoryManual = true
                    refreshFolder()
                    refreshIcon()
                }
            }
            picker.show()
        }

        private fun runProbe() {
            val url = urlInput.text.toString().trim()
            if (!Util.isHttpUrl(url)) {
                probe = null
                probeError = "Link tidak valid."
                applyProbeState()
                return
            }
            if (probing) return
            probing = true
            probeError = null
            applyProbeState()
            manager.probeOnly(url, headers) { result, error ->
                activity.runOnUiThread {
                    probing = false
                    if (!sheet.isShowing) return@runOnUiThread
                    // Abaikan hasil lama bila link sudah diganti pengguna.
                    if (urlInput.text.toString().trim() != url) return@runOnUiThread
                    probe = result
                    probeError = error
                    if (result != null) {
                        applyingProbe = true
                        if (urlInput.text.toString().trim() != result.finalUrl) {
                            urlInput.setText(result.finalUrl)
                        }
                        if (!nameEdited) nameInput.setText(baseOf(result.name))
                        applyingProbe = false
                        if (!categoryManual) {
                            category = Util.categoryOf(finalName(), result.mime)
                        }
                    }
                    applyProbeState()
                }
            }
        }

        private fun applyProbeState() {
            val pr = probe
            when {
                probing -> {
                    resumeBadge.text = "Memeriksa…"
                    resumeBadge.background = Ui.rounded(p.surfaceVariant, 10, activity)
                    resumeBadge.setTextColor(p.onSurfaceVariant)
                    sizeValue.text = "memeriksa…"
                }
                pr == null -> {
                    resumeBadge.text = "Lanjut: N/A"
                    resumeBadge.background = Ui.rounded(p.surfaceVariant, 10, activity)
                    resumeBadge.setTextColor(p.onSurfaceVariant)
                    sizeValue.text = probeError?.take(60) ?: "tidak diketahui"
                }
                pr.ranges -> {
                    resumeBadge.text = "Bisa dilanjut"
                    resumeBadge.background = Ui.rounded(
                        p.primaryContainer, 10, activity)
                    resumeBadge.setTextColor(p.onPrimaryContainer)
                    sizeValue.text = sizeText(pr.size)
                }
                else -> {
                    resumeBadge.text = "Tidak bisa dilanjut"
                    resumeBadge.background = Ui.rounded(p.surfaceVariant, 10, activity)
                    resumeBadge.setTextColor(p.warning)
                    sizeValue.text = sizeText(pr.size)
                }
            }
            refreshIcon()
            refreshFolder()
            refreshStorage()
        }

        private fun sizeText(size: Long): String =
            if (size < 0) "tidak diketahui"
            else "${Util.formatBytes(size)} (${formatExact(size)} byte)"

        private fun formatExact(bytes: Long): String =
            String.format(Locale.US, "%,d", bytes).replace(',', '.')

        private fun confirm(startNow: Boolean) {
            val url = urlInput.text.toString().trim()
            if (!Util.isHttpUrl(url)) {
                toast("Link tidak valid. Tempel link http/https yang lengkap.")
                return
            }
            val name = finalName()
            if (name.isBlank() || name == "unduhan" && nameInput.text.isBlank()) {
                toast("Nama file kosong.")
                return
            }
            val options = DownloadOptions(
                name = name,
                size = probe?.size ?: -1,
                mime = probe?.mime,
                ranges = probe?.ranges ?: false,
                connections = connections,
                category = category,
                wifiOnly = wifiOnly,
                nightOnly = nightOnly,
                retry = retry,
                hidden = hidden,
                hiddenFromList = hiddenFromList
            )
            manager.addConfigured(probe?.finalUrl ?: url, headers, options, startNow)
            finished = true
            sheet.dismiss()
            toast(when {
                hiddenFromList && startNow -> "Mulai mengunduh file tersembunyi."
                hiddenFromList -> "Masuk antrean tersembunyi (jeda)."
                startNow -> "Mulai mengunduh: $name"
                else -> "Masuk antrean (jeda): $name"
            })
            onDone(true)
        }
    }
}

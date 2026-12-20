package com.apexdm.app

import android.app.Activity
import android.app.Dialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pengelola arsip ApexDM: buka ZIP/TAR/TAR.GZ/TGZ dari file hasil download
 * (item.savedUri), jelajahi pohon folder, cari, pratinjau gambar/teks,
 * ekstrak semua/terpilih ke Download/ApexDM/<nama-arsip>/ via MediaStore,
 * dan buat ZIP baru dari item selesai terpilih.
 *
 * RAR/7z dan ZIP berpassword TIDAK dibuka setengah-setengah: pengguna
 * diberi pesan jujur + tombol buka aplikasi lain.
 */
object Archive {

    private const val MAX_ROWS = 400
    private const val TEXT_PREVIEW_BYTES = 64 * 1024
    private const val IMAGE_PREVIEW_BYTES = 16 * 1024 * 1024

    private class CancelledException : Exception("dibatalkan")

    // ------------------------------------------------------------ API publik

    /** ZIP/TAR/TAR.GZ/TGZ yang bisa dibuka, plus RAR/7z (pesan jujur). */
    fun isArchive(item: Item): Boolean =
        ArchiveCore.isArchiveName(item.savedName ?: item.name)

    fun show(activity: Activity, item: Item) {
        val p = palette(activity)
        val kind = ArchiveCore.kindOf(item.savedName ?: item.name)
        when {
            kind == ArchiveCore.Kind.UNKNOWN ->
                toast(activity, "Bukan file arsip yang dikenali (ZIP/TAR/TAR.GZ/RAR/7z)")
            kind == ArchiveCore.Kind.RAR || kind == ArchiveCore.Kind.SEVEN_Z -> {
                val label = if (kind == ArchiveCore.Kind.RAR) "RAR" else "7z"
                messageSheet(activity, p, item.savedName ?: item.name,
                    "$label belum didukung di ApexDM, ekstrak pakai aplikasi lain.",
                    "Buka aplikasi lain") { openOtherApp(activity, item) }
            }
            item.savedUri == null ->
                toast(activity, "File belum tersimpan, arsip belum bisa dibuka")
            else -> loadAndBrowse(activity, p, item, kind)
        }
    }

    /**
     * Buat ZIP dari item selesai terpilih ke
     * Download/ApexDM/Arsip/ApexDM-<timestamp>.zip.
     * [onDone] dipanggil di UI thread dengan nama file hasil, atau ""
     * bila gagal/dibatalkan (alasannya ditampilkan ke pengguna).
     */
    fun createZip(activity: Activity, items: List<Item>, onDone: (String) -> Unit) {
        val p = palette(activity)
        val usable = items.filter { it.savedUri != null }
        if (usable.isEmpty()) {
            toast(activity, "Tidak ada file selesai yang bisa dimasukkan ke ZIP")
            onDone("")
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val fileName = "ApexDM-$stamp.zip"
        val cancelled = AtomicBoolean(false)
        val progress = ProgressUi(activity, p, "Membuat ZIP") { cancelled.set(true) }
        progress.show()
        Thread {
            var uri: Uri? = null
            try {
                val relPath = Environment.DIRECTORY_DOWNLOADS + "/ApexDM/Arsip"
                uri = insertDownload(activity, relPath, fileName, "application/zip")
                    ?: throw IllegalStateException("MediaStore menolak membuat file ZIP")
                val actualName = displayNameOf(activity, uri) ?: fileName
                val out = activity.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Tidak bisa menulis file ZIP")
                val used = HashSet<String>()
                ZipOutputStream(out.buffered()).use { zip ->
                    usable.forEachIndexed { index, item ->
                        if (cancelled.get()) throw CancelledException()
                        val leaf = Util.sanitize(
                            (item.savedName ?: item.name)
                                .substringAfterLast('/').substringAfterLast('\\'))
                        val entryName = ArchiveCore.uniqueName(leaf, used)
                        progress.update(index, usable.size,
                            "Memasukkan $entryName (${index + 1}/${usable.size})")
                        val input = activity.contentResolver
                            .openInputStream(Uri.parse(item.savedUri))
                            ?: throw IllegalStateException("File ${item.name} tidak bisa dibaca")
                        input.use { src ->
                            zip.putNextEntry(ZipEntry(entryName))
                            copyWithCancel(src, zip, cancelled) { bytes ->
                                progress.status(
                                    "$entryName • ${Util.formatBytes(bytes)}")
                            }
                            zip.closeEntry()
                        }
                    }
                }
                finishPending(activity, uri)
                activity.runOnUiThread {
                    progress.dismiss()
                    toast(activity, "ZIP dibuat: Download/ApexDM/Arsip/$actualName")
                    onDone(actualName)
                }
            } catch (e: Exception) {
                uri?.let { runCatching { activity.contentResolver.delete(it, null, null) } }
                val wasCancelled = e is CancelledException || cancelled.get()
                activity.runOnUiThread {
                    progress.dismiss()
                    if (wasCancelled) toast(activity, "Pembuatan ZIP dibatalkan")
                    else messageSheet(activity, p, "Gagal membuat ZIP",
                        "ZIP tidak jadi dibuat: ${e.message ?: "kesalahan tidak diketahui"}",
                        null, null)
                    onDone("")
                }
            }
        }.apply { isDaemon = true }.start()
    }

    // ------------------------------------------------------------- penjelajah

    private fun loadAndBrowse(activity: Activity, p: Ui.Palette, item: Item,
                              kind: ArchiveCore.Kind) {
        val cancelled = AtomicBoolean(false)
        val progress = ProgressUi(activity, p, "Membuka arsip") { cancelled.set(true) }
        progress.status("Membaca daftar isi ${item.savedName ?: item.name}…")
        progress.show()
        Thread {
            try {
                val entries = openArchiveStream(activity, item, kind).use { input ->
                    when (kind) {
                        ArchiveCore.Kind.ZIP -> ArchiveCore.parseZip(input)
                        else -> ArchiveCore.parseTar(input)
                    }
                }
                activity.runOnUiThread {
                    progress.dismiss()
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (cancelled.get()) return@runOnUiThread
                    if (entries.isEmpty()) {
                        messageSheet(activity, p, item.savedName ?: item.name,
                            "Arsip ini kosong.", null, null)
                    } else {
                        Browser(activity, p, item, kind, entries).show()
                    }
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    progress.dismiss()
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    when {
                        cancelled.get() -> Unit
                        isEncryptedError(e) -> messageSheet(activity, p,
                            item.savedName ?: item.name,
                            "ZIP ini berpassword/terenkripsi dan belum didukung di " +
                                "ApexDM. Ekstrak pakai aplikasi lain.",
                            "Buka aplikasi lain") { openOtherApp(activity, item) }
                        else -> messageSheet(activity, p, "Gagal membuka arsip",
                            "Isi arsip tidak bisa dibaca: " +
                                (e.message ?: "file rusak atau format tidak dikenali"),
                            null, null)
                    }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** Keadaan penjelajah satu arsip (folder aktif, pencarian, pilihan). */
    private class Browser(
        private val activity: Activity,
        private val p: Ui.Palette,
        private val item: Item,
        private val kind: ArchiveCore.Kind,
        private val entries: List<ArchiveCore.Entry>
    ) {
        private var currentDir = ""
        private var query = ""
        private var selectMode = false
        private val selected = LinkedHashSet<String>()

        private lateinit var listBox: LinearLayout
        private lateinit var pathText: TextView
        private lateinit var upButton: View
        private lateinit var selectButton: TextView
        private lateinit var extractSelectedButton: TextView
        private lateinit var searchInput: android.widget.EditText
        private var sheet: Ui.Sheet? = null

        fun show() {
            val fileCount = entries.count { !it.isDir }
            val total = entries.filter { !it.isDir && it.size > 0 }.sumOf { it.size }
            val sheet = Ui.sheet(activity, p, item.savedName ?: item.name,
                "$fileCount file • ${Util.formatBytes(total)} • ketuk file untuk pratinjau")
            this.sheet = sheet

            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(activity, 20), Ui.dp(activity, 8),
                    Ui.dp(activity, 20), Ui.dp(activity, 4))
            }
            searchInput = Ui.input(activity, p, "Cari nama di dalam arsip…")
            searchInput.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString() ?: ""
                    render()
                }
            })
            root.addView(searchInput)

            val pathRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, Ui.dp(activity, 6), 0, 0)
            }
            upButton = Ui.iconButton(activity, p, R.drawable.ic_back) {
                currentDir = currentDir.substringBeforeLast('/', "")
                render()
            }
            pathRow.addView(upButton)
            pathText = Ui.text(activity, "Akar", 14f, p.onSurfaceVariant, medium = true)
            pathRow.addView(pathText, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            root.addView(pathRow)

            listBox = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            root.addView(listBox)
            sheet.view(root)
            sheet.footer(footerBar())
            render()
            sheet.show()
        }

        private fun footerBar(): LinearLayout {
            val bar = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 10),
                    Ui.dp(activity, 16), Ui.dp(activity, 16))
                setBackgroundColor(p.surface)
            }
            val topRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            selectButton = Ui.tonalButton(activity, p, "Pilih") {
                selectMode = !selectMode
                if (!selectMode) selected.clear()
                render()
            }
            topRow.addView(selectButton, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val all = Ui.outlinedButton(activity, p, "Ekstrak semua") {
                extract(null)
            }
            topRow.addView(all, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = Ui.dp(activity, 10)
            })
            bar.addView(topRow)
            extractSelectedButton = Ui.filledButton(activity, p, "Ekstrak terpilih") {
                val files = ArchiveCore.expandSelection(entries, selected)
                if (files.isEmpty()) toast(activity, "Pilih file/folder dulu")
                else extract(files)
            }
            bar.addView(extractSelectedButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(activity, 10)
            })
            return bar
        }

        /** Segarkan label tombol footer tanpa menggambar ulang daftar. */
        private fun updateFooter() {
            if (!::selectButton.isInitialized) return
            selectButton.text = if (selectMode) "Batal pilih" else "Pilih"
            extractSelectedButton.visibility =
                if (selectMode) View.VISIBLE else View.GONE
            if (selectMode) {
                val n = ArchiveCore.expandSelection(entries, selected).size
                extractSelectedButton.text = "Ekstrak terpilih ($n file)"
            }
        }

        private fun render() {
            if (!::listBox.isInitialized) return
            listBox.removeAllViews()
            upButton.visibility = if (currentDir.isEmpty()) View.GONE else View.VISIBLE
            pathText.text = when {
                query.isNotBlank() -> "Hasil cari \"$query\""
                currentDir.isEmpty() -> "Akar arsip"
                else -> currentDir
            }
            updateFooter()

            if (query.isNotBlank()) {
                val hits = ArchiveCore.search(entries, query)
                if (hits.isEmpty()) {
                    listBox.addView(emptyNote("Tidak ada yang cocok dengan \"$query\"."))
                    return
                }
                for (e in hits.take(MAX_ROWS)) {
                    val path = ArchiveCore.normalizePath(e.name)
                    listBox.addView(row(
                        displayName = path.substringAfterLast('/'),
                        subtitle = path + " • " + sizeLabel(e.size, e.isDir),
                        path = path, isDir = e.isDir, entry = e))
                }
                if (hits.size > MAX_ROWS) {
                    listBox.addView(emptyNote(
                        "…dan ${hits.size - MAX_ROWS} hasil lain, persempit pencarian."))
                }
                return
            }

            val children = ArchiveCore.childrenOf(entries, currentDir)
            if (children.isEmpty()) {
                listBox.addView(emptyNote("Folder ini kosong."))
                return
            }
            for (node in children.take(MAX_ROWS)) {
                val entry = entries.firstOrNull {
                    ArchiveCore.normalizePath(it.name) == node.path && it.isDir == node.isDir
                }
                val subtitle = if (node.isDir) {
                    "${node.count} file • ${sizeLabel(node.size, false)}"
                } else sizeLabel(node.size, false)
                listBox.addView(row(node.displayName, subtitle, node.path,
                    node.isDir, entry))
            }
            if (children.size > MAX_ROWS) {
                listBox.addView(emptyNote(
                    "…dan ${children.size - MAX_ROWS} entri lain di folder ini."))
            }
        }

        private fun emptyNote(text: String): TextView =
            Ui.text(activity, text, 14f, p.onSurfaceVariant).apply {
                setPadding(Ui.dp(activity, 4), Ui.dp(activity, 16),
                    Ui.dp(activity, 4), Ui.dp(activity, 16))
            }

        private fun sizeLabel(size: Long, isDir: Boolean): String = when {
            isDir -> "folder"
            size < 0 -> "ukuran tidak diketahui"
            else -> Util.formatBytes(size)
        }

        private fun row(displayName: String, subtitle: String, path: String,
                        isDir: Boolean, entry: ArchiveCore.Entry?): LinearLayout {
            val unsafe = !ArchiveCore.isSafePath(path)
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = Ui.dp(activity, 54)
                setPadding(Ui.dp(activity, 8), Ui.dp(activity, 6),
                    Ui.dp(activity, 8), Ui.dp(activity, 6))
                background = Ui.ripple(activity,
                    Ui.rounded(Color.TRANSPARENT, 16, activity), p)
                isClickable = true
                setOnClickListener {
                    when {
                        isDir -> {
                            currentDir = path
                            if (query.isNotBlank()) searchInput.setText("")
                            render()
                        }
                        entry != null -> preview(entry)
                    }
                }
                setOnLongClickListener {
                    if (!selectMode) {
                        selectMode = true
                        selected.add(path)
                        render()
                    }
                    true
                }
            }
            if (selectMode) {
                val cb = CheckBox(activity).apply {
                    isChecked = path in selected
                    buttonTintList = android.content.res.ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                        intArrayOf(p.primary, p.onSurfaceVariant))
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) selected.add(path) else selected.remove(path)
                        updateFooter()
                    }
                }
                row.addView(cb)
            }
            row.addView(ImageView(activity).apply {
                setImageResource(iconFor(displayName, isDir))
                setColorFilter(if (isDir) p.primary else p.onSurfaceVariant)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(activity, 26), Ui.dp(activity, 26)).apply {
                    leftMargin = Ui.dp(activity, 4); rightMargin = Ui.dp(activity, 12)
                }
            })
            val texts = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            texts.addView(Ui.text(activity, displayName, 16f, p.onSurface,
                medium = true).apply { maxLines = 1 })
            texts.addView(Ui.text(activity,
                if (unsafe) "$subtitle • path tidak aman, akan ditolak saat ekstrak"
                else subtitle,
                13f, if (unsafe) p.error else p.onSurfaceVariant).apply {
                maxLines = 1
                setPadding(0, Ui.dp(activity, 2), 0, 0)
            })
            row.addView(texts, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (isDir) {
                row.addView(ImageView(activity).apply {
                    setImageResource(R.drawable.ic_open)
                    setColorFilter(p.onSurfaceVariant)
                    layoutParams = LinearLayout.LayoutParams(
                        Ui.dp(activity, 20), Ui.dp(activity, 20))
                })
            }
            return row
        }

        // -------------------------------------------------------- pratinjau

        private fun preview(entry: ArchiveCore.Entry) {
            val path = ArchiveCore.normalizePath(entry.name)
            val ext = Util.extensionOf(path)
            val isImage = ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
            val isText = ext in setOf("txt", "md", "json", "xml", "csv", "log",
                "ini", "yml", "yaml", "kt", "java", "py", "js", "ts", "html",
                "css", "sh", "properties", "gradle", "lrc", "srt", "toml")
            if (!isImage && !isText) {
                infoPreview(entry, path, "Pratinjau tidak tersedia untuk tipe file ini.")
                return
            }
            if (isImage && entry.size > IMAGE_PREVIEW_BYTES) {
                infoPreview(entry, path,
                    "Gambar terlalu besar untuk pratinjau (${Util.formatBytes(entry.size)}).")
                return
            }
            val limit = if (isImage) IMAGE_PREVIEW_BYTES else TEXT_PREVIEW_BYTES + 1
            Thread {
                try {
                    val bytes = readEntryBytes(activity, item, kind, path, limit)
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        when {
                            bytes == null -> toast(activity,
                                "Entri tidak ditemukan di dalam arsip")
                            isImage -> imagePreview(entry, path, bytes)
                            else -> textPreview(entry, path, bytes)
                        }
                    }
                } catch (e: Exception) {
                    activity.runOnUiThread {
                        if (isEncryptedError(e)) {
                            messageSheet(activity, p, path.substringAfterLast('/'),
                                "ZIP ini berpassword/terenkripsi dan belum didukung " +
                                    "di ApexDM. Ekstrak pakai aplikasi lain.",
                                "Buka aplikasi lain") { openOtherApp(activity, item) }
                        } else {
                            toast(activity, "Pratinjau gagal: ${e.message ?: "tidak diketahui"}")
                        }
                    }
                }
            }.apply { isDaemon = true }.start()
        }

        private fun previewSheet(entry: ArchiveCore.Entry, path: String): Ui.Sheet =
            Ui.sheet(activity, p, path.substringAfterLast('/'),
                "$path • ${sizeLabel(entry.size, false)}")

        private fun infoPreview(entry: ArchiveCore.Entry, path: String, note: String) {
            val sheet = previewSheet(entry, path)
            sheet.view(Ui.text(activity, note, 15f, p.onSurfaceVariant).apply {
                setPadding(Ui.dp(activity, 28), Ui.dp(activity, 12),
                    Ui.dp(activity, 28), Ui.dp(activity, 4))
            })
            sheet.buttons("Ekstrak file ini", "Tutup",
                onPrimary = { extract(setOf(path)) })
            sheet.show()
        }

        private fun imagePreview(entry: ArchiveCore.Entry, path: String, bytes: ByteArray) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                infoPreview(entry, path, "Gambar tidak bisa dibaca untuk pratinjau.")
                return
            }
            var sample = 1
            while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) {
                sample *= 2
            }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample })
            if (bitmap == null) {
                infoPreview(entry, path, "Gambar tidak bisa dibaca untuk pratinjau.")
                return
            }
            val sheet = previewSheet(entry, path)
            sheet.view(ImageView(activity).apply {
                setImageBitmap(bitmap)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                maxHeight = Ui.dp(activity, 420)
                setPadding(Ui.dp(activity, 20), Ui.dp(activity, 10),
                    Ui.dp(activity, 20), Ui.dp(activity, 4))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            sheet.buttons("Ekstrak file ini", "Tutup",
                onPrimary = { extract(setOf(path)) })
            sheet.show()
        }

        private fun textPreview(entry: ArchiveCore.Entry, path: String, bytes: ByteArray) {
            val truncated = bytes.size > TEXT_PREVIEW_BYTES
            val shown = if (truncated) bytes.copyOf(TEXT_PREVIEW_BYTES) else bytes
            val text = String(shown, Charsets.UTF_8)
            val sheet = previewSheet(entry, path)
            sheet.view(Ui.text(activity,
                text + if (truncated) "\n\n…(dipotong, pratinjau maks 64 KB)" else "",
                13f, p.onSurface).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                setPadding(Ui.dp(activity, 24), Ui.dp(activity, 12),
                    Ui.dp(activity, 24), Ui.dp(activity, 4))
            })
            sheet.buttons("Ekstrak file ini", "Tutup",
                onPrimary = { extract(setOf(path)) })
            sheet.show()
        }

        // ---------------------------------------------------------- ekstrak

        /** [selectedFiles] null = ekstrak semua file di arsip. */
        private fun extract(selectedFiles: Set<String>?) {
            val base = Util.sanitize(ArchiveCore.baseName(item.savedName ?: item.name))
            val totalFiles = selectedFiles?.size
                ?: entries.count { !it.isDir && ArchiveCore.isSafePath(it.name) }
            val cancelled = AtomicBoolean(false)
            val progress = ProgressUi(activity, p,
                "Mengekstrak ke Download/ApexDM/$base") { cancelled.set(true) }
            progress.show()
            Thread {
                var firstUri: Uri? = null
                var firstName: String? = null
                try {
                    val result = openArchiveStream(activity, item, kind).use { input ->
                        ArchiveCore.extract(kind, input, selectedFiles, totalFiles,
                            { cancelled.get() },
                            { done, total, name ->
                                progress.update(done, total, "Mengekstrak $name")
                            }) { entry, stream ->
                            val parent = entry.name.substringBeforeLast('/', "")
                            val relPath = buildString {
                                append(Environment.DIRECTORY_DOWNLOADS)
                                append("/ApexDM/").append(base)
                                if (parent.isNotEmpty()) {
                                    for (seg in parent.split('/')) {
                                        append('/').append(Util.sanitize(seg))
                                    }
                                }
                            }
                            val display = Util.sanitize(
                                entry.name.substringAfterLast('/'))
                            val uri = insertDownload(activity, relPath, display,
                                mimeOf(display))
                                ?: throw IllegalStateException(
                                    "MediaStore menolak membuat $display")
                            try {
                                val out = activity.contentResolver.openOutputStream(uri)
                                    ?: throw IllegalStateException(
                                        "Tidak bisa menulis $display")
                                out.use { dst ->
                                    copyWithCancel(stream, dst, cancelled) { bytes ->
                                        progress.status("${entry.name} • " +
                                            Util.formatBytes(bytes))
                                    }
                                }
                                finishPending(activity, uri)
                                if (firstUri == null) {
                                    firstUri = uri
                                    firstName = displayNameOf(activity, uri) ?: display
                                }
                            } catch (e: Exception) {
                                runCatching {
                                    activity.contentResolver.delete(uri, null, null)
                                }
                                throw e
                            }
                        }
                    }
                    activity.runOnUiThread {
                        progress.dismiss()
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        showExtractResult(base, result, firstUri, firstName)
                    }
                } catch (e: Exception) {
                    activity.runOnUiThread {
                        progress.dismiss()
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        when {
                            cancelled.get() || e is CancelledException ->
                                toast(activity, "Ekstrak dibatalkan")
                            isEncryptedError(e) -> messageSheet(activity, p,
                                item.savedName ?: item.name,
                                "ZIP ini berpassword/terenkripsi dan belum didukung " +
                                    "di ApexDM. Ekstrak pakai aplikasi lain.",
                                "Buka aplikasi lain") { openOtherApp(activity, item) }
                            else -> messageSheet(activity, p, "Ekstrak gagal",
                                "Ekstrak berhenti: ${e.message ?: "kesalahan tidak diketahui"}",
                                null, null)
                        }
                    }
                }
            }.apply { isDaemon = true }.start()
        }

        private fun showExtractResult(base: String,
                                      result: ArchiveCore.ExtractResult,
                                      firstUri: Uri?, firstName: String?) {
            val title = when {
                result.cancelled -> "Ekstrak dibatalkan"
                result.extracted.isEmpty() -> "Tidak ada yang terekstrak"
                else -> "Ekstrak selesai"
            }
            toast(activity,
                "$title: ${result.extracted.size} file di Download/ApexDM/$base")
            val lines = StringBuilder()
            lines.append("${result.extracted.size} file terekstrak ke ")
                .append("Download/ApexDM/$base/")
            if (result.rejected.isNotEmpty()) {
                lines.append("\n\nDitolak demi keamanan (path keluar folder tujuan):")
                for (r in result.rejected.take(10)) lines.append("\n• ").append(r)
                if (result.rejected.size > 10) {
                    lines.append("\n• …dan ${result.rejected.size - 10} lagi")
                }
            }
            if (result.failed.isNotEmpty()) {
                lines.append("\n\nGagal:")
                for (f in result.failed.take(10)) lines.append("\n• ").append(f)
                if (result.failed.size > 10) {
                    lines.append("\n• …dan ${result.failed.size - 10} lagi")
                }
            }
            if (result.cancelled) {
                lines.append("\n\nDibatalkan di tengah jalan; file yang sudah " +
                    "selesai tetap tersimpan.")
            }
            val sheet = Ui.sheet(activity, p, title)
            sheet.view(Ui.text(activity, lines.toString(), 15f, p.onSurfaceVariant).apply {
                setPadding(Ui.dp(activity, 28), Ui.dp(activity, 12),
                    Ui.dp(activity, 28), Ui.dp(activity, 4))
            })
            if (firstUri != null) {
                sheet.buttons("Buka file hasil", "Tutup", onPrimary = {
                    openUri(activity, firstUri, mimeOf(firstName ?: ""))
                })
            } else {
                sheet.buttons(null, "Tutup")
            }
            sheet.show()
        }
    }

    // ------------------------------------------------------------ stream entri

    private fun openArchiveStream(activity: Activity, item: Item,
                                  kind: ArchiveCore.Kind): InputStream {
        val uri = item.savedUri?.let { Uri.parse(it) }
            ?: throw IllegalStateException("File arsip belum tersimpan")
        val raw = activity.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("File arsip tidak bisa dibaca")
        return if (kind == ArchiveCore.Kind.TAR_GZ) GZIPInputStream(raw.buffered())
               else raw
    }

    /** Baca satu entri (maks [limit] byte) tanpa mengekstrak arsip penuh. */
    private fun readEntryBytes(activity: Activity, item: Item,
                               kind: ArchiveCore.Kind, path: String,
                               limit: Int): ByteArray? {
        var found: ByteArray? = null
        openArchiveStream(activity, item, kind).use { input ->
            val handler: (ArchiveCore.Entry, InputStream) -> Boolean = { entry, stream ->
                if (!entry.isDir && ArchiveCore.normalizePath(entry.name) == path) {
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(16 * 1024)
                    var left = limit
                    while (left > 0) {
                        val r = stream.read(chunk, 0, minOf(chunk.size, left))
                        if (r < 0) break
                        buf.write(chunk, 0, r)
                        left -= r
                    }
                    found = buf.toByteArray()
                    false
                } else true
            }
            when (kind) {
                ArchiveCore.Kind.ZIP -> ArchiveCore.forEachZipEntry(input, handler)
                else -> ArchiveCore.forEachTarEntry(input, handler)
            }
        }
        return found
    }

    private fun isEncryptedError(e: Throwable): Boolean {
        var cur: Throwable? = e
        while (cur != null) {
            val msg = (cur.message ?: "").lowercase(Locale.US)
            if ("encrypt" in msg || "password" in msg ||
                "unsupported compression method" in msg ||
                "compression method: 99" in msg || "method 99" in msg) return true
            cur = cur.cause
        }
        return false
    }

    // -------------------------------------------------------------- MediaStore

    private fun insertDownload(activity: Activity, relPath: String,
                               displayName: String, mime: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, relPath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        return activity.contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    }

    private fun finishPending(activity: Activity, uri: Uri) {
        val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
        activity.contentResolver.update(uri, done, null, null)
    }

    private fun displayNameOf(activity: Activity, uri: Uri): String? = try {
        activity.contentResolver.query(uri,
            arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: Exception) { null }

    private fun copyWithCancel(input: InputStream, out: java.io.OutputStream,
                               cancelled: AtomicBoolean,
                               onBytes: (Long) -> Unit) {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        var lastReport = 0L
        while (true) {
            if (cancelled.get()) throw CancelledException()
            val r = input.read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
            total += r
            if (total - lastReport >= 256 * 1024) {
                lastReport = total
                onBytes(total)
            }
        }
        out.flush()
    }

    // ------------------------------------------------------------------- UI

    private fun palette(activity: Activity): Ui.Palette {
        val prefs = Prefs(activity)
        return Ui.palette(activity, prefs.themeMode, prefs.accent)
    }

    private fun toast(activity: Activity, msg: String) {
        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
    }

    private fun messageSheet(activity: Activity, p: Ui.Palette, title: String,
                             message: String, primaryLabel: String?,
                             onPrimary: (() -> Unit)?) {
        val sheet = Ui.sheet(activity, p, title)
        sheet.view(Ui.text(activity, message, 15f, p.onSurfaceVariant).apply {
            setPadding(Ui.dp(activity, 28), Ui.dp(activity, 12),
                Ui.dp(activity, 28), Ui.dp(activity, 4))
        })
        sheet.buttons(primaryLabel, "Tutup", onPrimary = onPrimary)
        sheet.show()
    }

    private fun openOtherApp(activity: Activity, item: Item) {
        val uri = item.savedUri?.let { Uri.parse(it) }
        if (uri == null) {
            toast(activity, "File belum tersimpan")
            return
        }
        openUri(activity, uri, item.mime ?: mimeOf(item.savedName ?: item.name))
    }

    private fun openUri(activity: Activity, uri: Uri, mime: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Buka dengan"))
        } catch (e: Exception) {
            toast(activity, "Tidak ada aplikasi yang bisa membuka file ini")
        }
    }

    private fun iconFor(name: String, isDir: Boolean): Int {
        if (isDir) return R.drawable.ic_layers
        return when (Util.extensionOf(name)) {
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "mp4", "mkv", "webm",
            "mp3", "m4a", "ogg", "flac", "wav" -> R.drawable.ic_media
            "txt", "md", "json", "xml", "csv", "log", "kt", "java", "py",
            "js", "ts", "html", "css", "sh" -> R.drawable.ic_code
            "zip", "tar", "gz", "tgz", "rar", "7z" -> R.drawable.ic_layers
            "apk" -> R.drawable.ic_download
            else -> R.drawable.ic_info
        }
    }

    private fun mimeOf(name: String): String = when (Util.extensionOf(name)) {
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"
        "webp" -> "image/webp"; "gif" -> "image/gif"; "bmp" -> "image/bmp"
        "mp4", "m4v" -> "video/mp4"; "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"; "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"; "flac" -> "audio/flac"; "wav" -> "audio/wav"
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"; "rar" -> "application/x-rar-compressed"
        "7z" -> "application/x-7z-compressed"; "tar" -> "application/x-tar"
        "gz", "tgz" -> "application/gzip"; "pdf" -> "application/pdf"
        "txt", "md", "log", "csv", "json", "xml" -> "text/plain"
        "epub" -> "application/epub+zip"
        else -> "application/octet-stream"
    }

    /** Dialog progres dengan tombol Batal (gaya M3 programmatic seperti Ui). */
    private class ProgressUi(
        private val activity: Activity,
        private val p: Ui.Palette,
        title: String,
        private val onCancel: () -> Unit
    ) {
        private val dialog = Dialog(activity)
        private val bar = Ui.Progress(activity, p)
        private val statusText = Ui.text(activity, "Menyiapkan…", 14f,
            p.onSurfaceVariant)
        private val countText = Ui.text(activity, "", 13f, p.onSurfaceVariant)

        init {
            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.rounded(p.surface, 28, activity)
                setPadding(Ui.dp(activity, 24), Ui.dp(activity, 22),
                    Ui.dp(activity, 24), Ui.dp(activity, 16))
            }
            root.addView(Ui.text(activity, title, 18f, p.onSurface, bold = true))
            statusText.setPadding(0, Ui.dp(activity, 10), 0, Ui.dp(activity, 10))
            statusText.maxLines = 2
            root.addView(statusText)
            root.addView(bar, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            countText.setPadding(0, Ui.dp(activity, 8), 0, 0)
            root.addView(countText)
            val cancel = Ui.outlinedButton(activity, p, "Batal") {
                statusText.text = "Membatalkan…"
                onCancel()
            }
            val barRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, Ui.dp(activity, 14), 0, 0)
            }
            barRow.addView(cancel)
            root.addView(barRow)
            dialog.setContentView(root)
            dialog.setCancelable(false)
            dialog.window?.apply {
                setBackgroundDrawableResource(android.R.color.transparent)
                setLayout((activity.resources.displayMetrics.widthPixels * 0.88).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT)
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                attributes = attributes.apply { dimAmount = 0.45f }
            }
        }

        fun show() {
            if (!activity.isFinishing && !activity.isDestroyed) dialog.show()
        }

        fun dismiss() {
            runCatching { dialog.dismiss() }
        }

        fun status(text: String) {
            activity.runOnUiThread { statusText.text = text }
        }

        fun update(done: Int, total: Int, text: String) {
            activity.runOnUiThread {
                statusText.text = text
                if (total > 0) {
                    bar.fraction = done.toFloat() / total
                    countText.text = "$done dari $total file"
                } else {
                    countText.text = "$done file"
                }
            }
        }
    }
}

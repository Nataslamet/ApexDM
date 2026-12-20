package com.apexdm.app

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Pemutar media bawaan ApexDM (video + audio) di atas MediaPlayer framework.
 *
 * Ditampilkan sebagai dialog layar penuh di atas activity pemanggil, jadi
 * tidak butuh activity/entri manifest baru. File diputar dari
 * [Item.savedUri] (content:// MediaStore). Format/codec yang bisa diputar
 * tergantung codec perangkat — kegagalan ditampilkan apa adanya dengan
 * pilihan membuka aplikasi lain.
 */
object Player {

    private val VIDEO_EXT = setOf(
        "mp4", "mkv", "webm", "mov", "m4v", "3gp", "3gpp", "avi", "ts",
        "m2ts", "mpg", "mpeg", "wmv", "flv")
    private val AUDIO_EXT = setOf(
        "mp3", "m4a", "ogg", "opus", "flac", "wav", "aac", "amr", "awb",
        "mid", "midi", "wma", "aif", "aiff")

    private fun displayName(item: Item): String =
        item.savedName?.takeIf { it.isNotBlank() } ?: item.name

    fun isVideo(item: Item): Boolean {
        val mime = item.mime?.substringBefore(';')?.trim()?.lowercase(Locale.US)
        if (mime != null && mime.startsWith("video/")) return true
        if (mime != null && mime.startsWith("audio/")) return false
        return Util.extensionOf(displayName(item)) in VIDEO_EXT
    }

    fun isMedia(item: Item): Boolean {
        if (isVideo(item)) return true
        val mime = item.mime?.substringBefore(';')?.trim()?.lowercase(Locale.US)
        if (mime != null && mime.startsWith("audio/")) return true
        return Util.extensionOf(displayName(item)) in AUDIO_EXT
    }

    private var session: Session? = null

    /**
     * Buka pemutar. [items] adalah playlist (item selesai sejenis),
     * [startIndex] item yang diketuk pengguna.
     */
    fun show(activity: Activity, items: List<Item>, startIndex: Int) {
        if (items.isEmpty() || activity.isFinishing) return
        session?.close()
        val s = Session(activity, items, startIndex.coerceIn(0, items.size - 1))
        session = s
        s.open()
    }

    private fun fmtTime(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000)
        val h = total / 3600; val m = (total % 3600) / 60; val sec = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    private fun speedLabel(speed: Float): String =
        (if (speed == speed.toInt().toFloat()) speed.toInt().toString()
        else speed.toString().replace('.', ',')) + "×"

    // ================================================================= sesi

    private class Session(
        private val activity: Activity,
        private val items: List<Item>,
        startIndex: Int
    ) {
        private var index = startIndex
        private val item: Item get() = items[index]
        private val video: Boolean get() = isVideo(item)

        private val prefs = Prefs(activity)
        private val p: Ui.Palette = Ui.palette(activity, prefs.themeMode, prefs.accent)
        private val posPrefs = activity.getSharedPreferences(
            "apexdm_player", Context.MODE_PRIVATE)
        private val handler = Handler(Looper.getMainLooper())
        private val audioManager =
            activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        private val notifManager =
            activity.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        private val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar)
        private var mp: MediaPlayer? = null
        private var prepared = false
        private var wantPlay = true
        private var closed = false
        private var durationMs = 0L
        private var loop = false
        private var speed = 1f
        private var locked = false
        private var controlsVisible = true
        private var scrubbing = false
        private var ended = false
        private var loadToken = 0
        private var lastSaveAt = 0L
        private var resumeOfferedFor = -1
        private var inBackground = false
        private var focusPaused = false

        private var cues: List<Subtitle.Cue> = emptyList()
        private var ccOn = false
        private var ccSearched = false

        private val savedOrientation = activity.requestedOrientation
        private var savedBrightness = -1f

        // ---- view
        private lateinit var root: FrameLayout
        private lateinit var surface: SurfaceView
        private lateinit var coverBox: LinearLayout
        private lateinit var coverTitle: TextView
        private lateinit var coverSub: TextView
        private lateinit var topBar: LinearLayout
        private lateinit var bottomBar: LinearLayout
        private lateinit var titleText: TextView
        private lateinit var countText: TextView
        private lateinit var playIcon: ImageView
        private lateinit var prevBtn: FrameLayout
        private lateinit var nextBtn: FrameLayout
        private lateinit var speedChip: TextView
        private lateinit var loopIcon: ImageView
        private lateinit var ccIcon: ImageView
        private lateinit var lockIcon: ImageView
        private lateinit var unlockBtn: FrameLayout
        private lateinit var seekBar: SeekBar
        private lateinit var curText: TextView
        private lateinit var remainText: TextView
        private lateinit var subtitleText: TextView
        private lateinit var indicator: TextView
        private lateinit var loading: ProgressBar
        private lateinit var overlayBox: FrameLayout

        private fun dp(v: Int) = Ui.dp(activity, v)
        private fun toast(msg: String) =
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()

        // ------------------------------------------------------------ buka

        fun open() {
            buildUi()
            dialog.setContentView(root)
            dialog.setCanceledOnTouchOutside(false)
            dialog.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK &&
                    event.action == KeyEvent.ACTION_UP) {
                    if (!locked) close()
                    true
                } else false
            }
            dialog.setOnDismissListener { if (!closed) close() }
            dialog.show()
            dialog.window?.apply {
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT)
                setBackgroundDrawableResource(android.R.color.black)
                savedBrightness = attributes.screenBrightness
            }
            registerLifecycle()
            registerReceiver()
            loadItem(autoplay = true)
            handler.post(ticker)
        }

        private fun iconBtn(res: Int, sizeDp: Int = 44, iconDp: Int = 24,
                            tint: Int = Color.WHITE,
                            onClick: () -> Unit): Pair<FrameLayout, ImageView> {
            val frame = FrameLayout(activity).apply {
                background = Ui.ripple(activity,
                    Ui.rounded(Color.TRANSPARENT, sizeDp / 2, activity), p)
                isClickable = true
                setOnClickListener { onClick() }
            }
            val iv = ImageView(activity).apply {
                setImageResource(res)
                setColorFilter(tint)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            val pad = dp((sizeDp - iconDp) / 2)
            iv.setPadding(pad, pad, pad, pad)
            frame.addView(iv, FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp)))
            return frame to iv
        }

        private fun gradient(top: Boolean): GradientDrawable {
            val colors = if (top) intArrayOf(0xB3000000.toInt(), Color.TRANSPARENT)
            else intArrayOf(Color.TRANSPARENT, 0xB3000000.toInt())
            return GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, colors)
        }

        private fun buildUi() {
            root = FrameLayout(activity).apply {
                setBackgroundColor(0xFF101014.toInt())
                isClickable = false
            }

            surface = SurfaceView(activity)
            surface.holder.addCallback(surfaceCallback)
            root.addView(surface, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
            root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                fitSurface()
            }

            // Sampul audio generik.
            coverBox = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(32), 0, dp(32), dp(48))
            }
            val cover = FrameLayout(activity).apply {
                background = Ui.rounded(p.primaryContainer, 28, activity)
            }
            val coverIcon = ImageView(activity).apply {
                setImageResource(R.drawable.ic_music)
                setColorFilter(p.onPrimaryContainer)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            cover.addView(coverIcon, FrameLayout.LayoutParams(dp(96), dp(96),
                Gravity.CENTER))
            coverBox.addView(cover, LinearLayout.LayoutParams(dp(208), dp(208)))
            coverTitle = Ui.text(activity, "", 20f, Color.WHITE, bold = true).apply {
                gravity = Gravity.CENTER
                maxLines = 2
                setPadding(0, dp(24), 0, 0)
            }
            coverBox.addView(coverTitle)
            coverSub = Ui.text(activity, "", 14f, 0xFFB8BDC9.toInt()).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            }
            coverBox.addView(coverSub)
            root.addView(coverBox, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

            // Subtitle di atas kontrol bawah.
            subtitleText = Ui.text(activity, "", 16f, Color.WHITE, medium = true).apply {
                gravity = Gravity.CENTER
                background = Ui.rounded(0x8C000000.toInt(), 8, activity)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                visibility = View.GONE
                setShadowLayer(3f, 0f, 1f, Color.BLACK)
            }
            root.addView(subtitleText, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(118); leftMargin = dp(24); rightMargin = dp(24)
            })

            loading = ProgressBar(activity).apply {
                isIndeterminate = true
                indeterminateTintList =
                    android.content.res.ColorStateList.valueOf(p.primary)
                visibility = View.GONE
            }
            root.addView(loading, FrameLayout.LayoutParams(dp(48), dp(48),
                Gravity.CENTER))

            // Indikator gesture (kecerahan/volume/seek/±10 dtk).
            indicator = Ui.text(activity, "", 17f, Color.WHITE, bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.rounded(0xA6000000.toInt(), 24, activity)
                setPadding(dp(20), dp(12), dp(20), dp(12))
                visibility = View.GONE
            }
            root.addView(indicator, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

            buildTopBar()
            buildBottomBar()

            // Tombol buka kunci (satu-satunya kontrol saat terkunci).
            val (unlockFrame, _) = iconBtn(R.drawable.ic_unlock, 48, 26) {
                setLocked(false)
            }
            unlockBtn = unlockFrame.apply {
                background = Ui.rounded(0x66000000, 24, activity)
                visibility = View.GONE
            }
            root.addView(unlockBtn, FrameLayout.LayoutParams(dp(48), dp(48),
                Gravity.TOP or Gravity.END).apply {
                topMargin = dp(16); rightMargin = dp(16)
            })

            // Lapisan dialog dalam pemutar (lanjut posisi / error).
            overlayBox = FrameLayout(activity).apply {
                setBackgroundColor(0x99000000.toInt())
                isClickable = true
                visibility = View.GONE
            }
            root.addView(overlayBox, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT))

            root.setOnTouchListener { _, e -> onGesture(e) }
        }

        private fun buildTopBar() {
            topBar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = gradient(top = true)
                setPadding(dp(8), dp(10), dp(16), dp(28))
            }
            topBar.addView(iconBtn(R.drawable.ic_back) { close() }.first)
            titleText = Ui.text(activity, "", 17f, Color.WHITE, medium = true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(4), 0, dp(8), 0)
            }
            topBar.addView(titleText, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            countText = Ui.text(activity, "", 13f, 0xFFB8BDC9.toInt())
            topBar.addView(countText)
            root.addView(topBar, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        }

        private fun buildBottomBar() {
            bottomBar = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = gradient(top = false)
                setPadding(dp(16), dp(28), dp(16), dp(14))
            }
            // Baris seek: berjalan — seekbar — sisa.
            val seekRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            curText = Ui.text(activity, "00:00", 13f, Color.WHITE)
            remainText = Ui.text(activity, "-00:00", 13f, 0xFFB8BDC9.toInt())
            seekBar = SeekBar(activity).apply {
                max = 1000
                progress = 0
                progressTintList =
                    android.content.res.ColorStateList.valueOf(p.primary)
                thumbTintList =
                    android.content.res.ColorStateList.valueOf(p.primary)
                setOnSeekBarChangeListener(seekListener)
            }
            seekRow.addView(curText)
            seekRow.addView(seekBar, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(8); rightMargin = dp(8)
            })
            seekRow.addView(remainText)
            bottomBar.addView(seekRow)

            // Baris kontrol utama.
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, 0)
            }
            val (prevFrame, _) = iconBtn(R.drawable.ic_prev, 44, 26) { playPrevious() }
            prevBtn = prevFrame
            row.addView(prevBtn)

            val (playFrame, playIv) = iconBtn(
                R.drawable.ic_play, 56, 30, p.onPrimary) { togglePlay() }
            playIcon = playIv
            playFrame.background = Ui.ripple(activity,
                Ui.rounded(p.primary, 28, activity), p)
            row.addView(playFrame, LinearLayout.LayoutParams(
                dp(56), dp(56)).apply {
                leftMargin = dp(6); rightMargin = dp(6)
            })

            val (nextFrame, _) = iconBtn(R.drawable.ic_next, 44, 26) { playNext() }
            nextBtn = nextFrame
            row.addView(nextBtn)

            row.addView(View(activity), LinearLayout.LayoutParams(
                0, 1, 1f))

            speedChip = Ui.text(activity, "1×", 14f, Color.WHITE, bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.ripple(activity,
                    Ui.rounded(0x33FFFFFF, 18, activity), p)
                setPadding(dp(11), dp(8), dp(11), dp(8))
                isClickable = true
                setOnClickListener { showSpeedSheet() }
            }
            row.addView(speedChip)

            val (loopFrame, loopIv) = iconBtn(R.drawable.ic_loop, 40, 22) {
                loop = !loop
                try { mp?.isLooping = loop } catch (e: Exception) { }
                refreshControlStates()
                toast(if (loop) "Putar ulang nyala" else "Putar ulang mati")
            }
            loopIcon = loopIv
            row.addView(loopFrame)

            val (ccFrame, ccIv) = iconBtn(R.drawable.ic_cc, 40, 22) { toggleCc() }
            ccIcon = ccIv
            row.addView(ccFrame)

            val (lockFrame, lockIv) = iconBtn(R.drawable.ic_lock, 40, 22) { setLocked(true) }
            lockIcon = lockIv
            row.addView(lockFrame)

            bottomBar.addView(row)
            root.addView(bottomBar, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }

        // -------------------------------------------------------- pemutaran

        private val surfaceCallback = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                try { mp?.setSurface(holder.surface) } catch (e: Exception) { }
                fitSurface()
            }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hgt: Int) {
                fitSurface()
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                try { mp?.setSurface(null) } catch (e: Exception) { }
            }
        }

        /** Sesuaikan SurfaceView ke rasio video di dalam root (letterbox). */
        private fun fitSurface() {
            if (!::root.isInitialized || !::surface.isInitialized) return
            val vw = try { mp?.videoWidth ?: 0 } catch (e: Exception) { 0 }
            val vh = try { mp?.videoHeight ?: 0 } catch (e: Exception) { 0 }
            val rw = root.width; val rh = root.height
            if (rw <= 0 || rh <= 0) return
            val lp = surface.layoutParams as FrameLayout.LayoutParams
            if (vw <= 0 || vh <= 0) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            } else {
                val scale = minOf(rw.toFloat() / vw, rh.toFloat() / vh)
                lp.width = (vw * scale).toInt().coerceAtLeast(1)
                lp.height = (vh * scale).toInt().coerceAtLeast(1)
            }
            lp.gravity = Gravity.CENTER
            surface.layoutParams = lp
        }

        private fun loadItem(autoplay: Boolean) {
            loadToken++
            val token = loadToken
            releasePlayer()
            prepared = false
            ended = false
            durationMs = 0
            cues = emptyList()
            ccOn = false
            ccSearched = false
            subtitleText.visibility = View.GONE
            hideOverlay()
            wantPlay = autoplay

            val name = displayName(item)
            val title = name.substringBeforeLast('.', name)
            titleText.text = title
            countText.text = if (items.size > 1) "${index + 1}/${items.size}" else ""
            coverTitle.text = title
            val ext = Util.extensionOf(name).uppercase(Locale.US)
            coverSub.text = listOf(ext, "Audio").filter { it.isNotEmpty() }
                .joinToString(" • ") +
                if (items.size > 1) " • ${index + 1} dari ${items.size}" else ""
            surface.visibility = if (video) View.VISIBLE else View.GONE
            coverBox.visibility = if (video) View.GONE else View.VISIBLE
            applyOrientationAndBars()
            refreshControlStates()
            updateTimes(0)

            val uriStr = item.savedUri
            if (uriStr.isNullOrBlank()) {
                loading.visibility = View.GONE
                showError(
                    "File belum tersimpan di penyimpanan, jadi belum bisa " +
                        "diputar di sini. Selesaikan unduhannya dulu.",
                    canOpenExternal = false)
                return
            }
            loading.visibility = View.VISIBLE
            val player = MediaPlayer()
            mp = player
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(
                            if (video) AudioAttributes.CONTENT_TYPE_MOVIE
                            else AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                player.setDataSource(activity, Uri.parse(uriStr))
                if (video && surface.holder.surface?.isValid == true) {
                    player.setSurface(surface.holder.surface)
                }
                player.isLooping = loop
                player.setOnPreparedListener { pl ->
                    if (closed || token != loadToken) return@setOnPreparedListener
                    prepared = true
                    durationMs = try { pl.duration.toLong().coerceAtLeast(0) }
                    catch (e: Exception) { 0 }
                    loading.visibility = View.GONE
                    fitSurface()
                    applySpeed()
                    maybeOfferResume(token)
                    refreshControlStates()
                    updateMediaSession()
                }
                player.setOnCompletionListener {
                    if (closed || token != loadToken) return@setOnCompletionListener
                    onCompleted()
                }
                player.setOnErrorListener { _, what, extra ->
                    if (closed || token != loadToken) return@setOnErrorListener true
                    loading.visibility = View.GONE
                    prepared = false
                    showError(errorMessage(what, extra), canOpenExternal = true)
                    refreshControlStates()
                    true
                }
                player.setOnInfoListener { _, what, _ ->
                    when (what) {
                        MediaPlayer.MEDIA_INFO_BUFFERING_START ->
                            loading.visibility = View.VISIBLE
                        MediaPlayer.MEDIA_INFO_BUFFERING_END,
                        MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START ->
                            loading.visibility = View.GONE
                    }
                    true
                }
                player.setOnVideoSizeChangedListener { _, _, _ -> fitSurface() }
                player.prepareAsync()
            } catch (e: Exception) {
                loading.visibility = View.GONE
                showError(
                    "File tidak bisa dibuka untuk diputar (${e.javaClass.simpleName}). " +
                        "Mungkin file sudah dipindah/dihapus atau formatnya " +
                        "tidak didukung perangkat ini.",
                    canOpenExternal = true)
            }
            searchSubtitle(token)
        }

        private fun errorMessage(what: Int, extra: Int): String = when (extra) {
            MediaPlayer.MEDIA_ERROR_UNSUPPORTED, MediaPlayer.MEDIA_ERROR_MALFORMED ->
                "Format atau codec file ini tidak didukung pemutar bawaan " +
                    "perangkat ini. Coba buka dengan aplikasi pemutar lain."
            MediaPlayer.MEDIA_ERROR_IO ->
                "File tidak bisa dibaca. Mungkin file sudah dipindah, " +
                    "dihapus, atau belum selesai diunduh."
            MediaPlayer.MEDIA_ERROR_TIMED_OUT ->
                "Pemutaran kehabisan waktu saat membaca file. Coba lagi " +
                    "atau buka dengan aplikasi lain."
            else -> when (what) {
                MediaPlayer.MEDIA_ERROR_SERVER_DIED ->
                    "Layanan media perangkat berhenti. Tutup lalu buka lagi " +
                        "pemutarnya, atau pakai aplikasi lain."
                else ->
                    "File ini tidak bisa diputar di sini (codec/format " +
                        "perangkat terbatas). Coba buka dengan aplikasi pemutar lain."
            }
        }

        private fun releasePlayer() {
            val old = mp ?: return
            mp = null
            try { old.setSurface(null) } catch (e: Exception) { }
            try { old.reset() } catch (e: Exception) { }
            try { old.release() } catch (e: Exception) { }
        }

        private fun maybeOfferResume(token: Int) {
            val saved = posPrefs.getLong("pos_${item.id}", 0L)
            val nearEnd = durationMs > 0 && durationMs - saved < 20_000
            if (saved > 10_000 && !nearEnd && inBackground) {
                seekToMs(saved)
                if (wantPlay) startPlayback()
            } else if (saved > 10_000 && !nearEnd && resumeOfferedFor != index) {
                resumeOfferedFor = index
                showResumeOffer(saved) { fromSaved ->
                    if (closed || token != loadToken) return@showResumeOffer
                    if (fromSaved) seekToMs(saved)
                    if (wantPlay) startPlayback()
                    refreshControlStates()
                }
            } else if (wantPlay) {
                startPlayback()
            }
        }

        private fun startPlayback() {
            val player = mp ?: return
            if (!prepared) { wantPlay = true; return }
            if (!requestAudioFocus()) {
                // Fokus ditolak aplikasi lain; tetap coba putar.
            }
            try {
                if (ended) { player.seekTo(0); ended = false }
                player.start()
                wantPlay = true
            } catch (e: Exception) { }
            refreshControlStates()
            scheduleAutoHide()
            updateMediaSession()
            if (inBackground && !video) postNotification()
        }

        private fun pausePlayback(user: Boolean = true) {
            if (user) wantPlay = false
            try { if (mp?.isPlaying == true) mp?.pause() } catch (e: Exception) { }
            savePosition()
            refreshControlStates()
            updateMediaSession()
            if (inBackground && !video && prepared) postNotification()
        }

        private fun togglePlay() {
            if (!prepared) return
            val playing = try { mp?.isPlaying == true } catch (e: Exception) { false }
            if (playing) pausePlayback() else startPlayback()
        }

        private fun seekToMs(pos: Long) {
            val target = pos.coerceIn(0, maxOf(0, durationMs))
            try { mp?.seekTo(target.toInt()) } catch (e: Exception) { }
            if (target < durationMs) ended = false
            updateTimes(target)
        }

        private fun currentPos(): Long = try {
            if (prepared) (mp?.currentPosition ?: 0).toLong() else 0L
        } catch (e: Exception) { 0L }

        private fun onCompleted() {
            ended = true
            posPrefs.edit().remove("pos_${item.id}").apply()
            if (!loop && index < items.size - 1) {
                index++ // posisi item selesai sudah dihapus di atas
                resumeOfferedFor = -1
                loadItem(autoplay = true)
            } else {
                wantPlay = false
                showControls()
                refreshControlStates()
                updateTimes(durationMs)
                updateMediaSession()
                if (inBackground && !video) postNotification()
            }
        }

        private fun playNext() {
            if (index >= items.size - 1) { toast("Sudah lagu/video terakhir"); return }
            savePosition()
            index++
            resumeOfferedFor = -1
            loadItem(autoplay = true)
        }

        private fun playPrevious() {
            if (index <= 0) { seekToMs(0); return }
            savePosition()
            index--
            resumeOfferedFor = -1
            loadItem(autoplay = true)
        }

        private fun applySpeed() {
            val player = mp ?: return
            if (!prepared) return
            val wasPlaying = try { player.isPlaying } catch (e: Exception) { false }
            try {
                player.playbackParams = PlaybackParams().setSpeed(speed)
            } catch (e: Exception) { }
            // Sebagian perangkat mulai memutar saat kecepatan diubah dari jeda.
            if (!wasPlaying) {
                try { if (player.isPlaying) player.pause() } catch (e: Exception) { }
            }
            speedChip.text = speedLabel(speed)
        }

        private fun showSpeedSheet() {
            val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
            val sheet = Ui.sheet(activity, p, "Kecepatan putar")
            for (s in speeds) {
                sheet.item(null, speedLabel(s), checked = s == speed) {
                    speed = s
                    applySpeed()
                }
            }
            sheet.show()
        }

        private val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser && durationMs > 0) {
                    updateTimes(progress.toLong() * durationMs / 1000)
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar) {
                scrubbing = true
                cancelAutoHide()
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                scrubbing = false
                if (durationMs > 0) {
                    seekToMs(bar.progress.toLong() * durationMs / 1000)
                }
                scheduleAutoHide()
            }
        }

        // ---------------------------------------------------------- ticker

        private val ticker = object : Runnable {
            override fun run() {
                if (closed) return
                if (prepared && !scrubbing) {
                    val pos = currentPos()
                    updateTimes(pos)
                    updateSubtitle(pos)
                    val now = System.currentTimeMillis()
                    val playing = try { mp?.isPlaying == true }
                    catch (e: Exception) { false }
                    if (playing && now - lastSaveAt > 5_000) {
                        lastSaveAt = now
                        savePosition()
                    }
                }
                handler.postDelayed(this, 250)
            }
        }

        private fun updateTimes(pos: Long) {
            curText.text = fmtTime(pos)
            remainText.text = "-" + fmtTime(maxOf(0, durationMs - pos))
            if (!scrubbing && durationMs > 0) {
                seekBar.progress = (pos * 1000 / durationMs).toInt().coerceIn(0, 1000)
            }
        }

        private fun savePosition() {
            if (!prepared || closed) return
            val pos = currentPos()
            val editor = posPrefs.edit()
            if (pos > 3_000 && (durationMs <= 0 || durationMs - pos > 10_000)) {
                editor.putLong("pos_${item.id}", pos)
            } else if (durationMs > 0 && durationMs - pos <= 10_000) {
                editor.remove("pos_${item.id}")
            }
            editor.apply()
        }

        // ------------------------------------------------------- kontrol UI

        private fun refreshControlStates() {
            val playing = try { mp?.isPlaying == true } catch (e: Exception) { false }
            playIcon.setImageResource(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            prevBtn.alpha = if (index > 0) 1f else 0.4f
            nextBtn.alpha = if (index < items.size - 1) 1f else 0.4f
            loopIcon.setColorFilter(if (loop) p.primary else Color.WHITE)
            ccIcon.setColorFilter(when {
                ccOn -> p.primary
                cues.isNotEmpty() -> Color.WHITE
                else -> 0x66FFFFFF
            })
            speedChip.text = speedLabel(speed)
        }

        private fun showControls() {
            if (locked) return
            controlsVisible = true
            topBar.visibility = View.VISIBLE
            bottomBar.visibility = View.VISIBLE
            scheduleAutoHide()
        }

        private fun hideControls() {
            controlsVisible = false
            topBar.visibility = View.GONE
            bottomBar.visibility = View.GONE
            cancelAutoHide()
        }

        private val autoHideRunnable = Runnable {
            val playing = try { mp?.isPlaying == true } catch (e: Exception) { false }
            if (video && playing && !locked && overlayBox.visibility != View.VISIBLE) {
                hideControls()
            }
        }

        private fun scheduleAutoHide() {
            cancelAutoHide()
            if (video && controlsVisible && !locked) {
                handler.postDelayed(autoHideRunnable, 3_500)
            }
        }

        private fun cancelAutoHide() = handler.removeCallbacks(autoHideRunnable)

        private fun setLocked(value: Boolean) {
            locked = value
            if (locked) {
                hideControls()
                unlockBtn.visibility = View.VISIBLE
                toast("Layar terkunci — ketuk ikon kunci untuk membuka")
                scheduleUnlockFade()
            } else {
                unlockBtn.visibility = View.GONE
                showControls()
            }
        }

        private val unlockFadeRunnable = Runnable {
            if (locked) unlockBtn.visibility = View.GONE
        }

        private fun scheduleUnlockFade() {
            handler.removeCallbacks(unlockFadeRunnable)
            handler.postDelayed(unlockFadeRunnable, 3_000)
        }

        private fun showIndicator(text: String, sticky: Boolean = false) {
            indicator.text = text
            indicator.visibility = View.VISIBLE
            handler.removeCallbacks(indicatorHideRunnable)
            if (!sticky) handler.postDelayed(indicatorHideRunnable, 700)
        }

        private val indicatorHideRunnable = Runnable {
            indicator.visibility = View.GONE
        }

        // ---------------------------------------------- orientasi & bar sistem

        private fun applyOrientationAndBars() {
            activity.requestedOrientation = if (video)
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else savedOrientation
            val window = dialog.window ?: return
            if (video) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= 30) {
                window.insetsController?.let { c ->
                    c.systemBarsBehavior =
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    if (video) c.hide(WindowInsets.Type.systemBars())
                    else c.show(WindowInsets.Type.systemBars())
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = if (video)
                    (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                        View.SYSTEM_UI_FLAG_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
                else View.SYSTEM_UI_FLAG_VISIBLE
            }
        }

        // ---------------------------------------------------------- gesture

        private var downX = 0f
        private var downY = 0f
        private var downAt = 0L
        private var gestureMode = 0 // 0 belum, 1 horizontal (seek), 2 vertikal
        private var gestureStartPos = 0L
        private var gestureTargetPos = 0L
        private var startBrightness = 0.5f
        private var startVolume = 0
        private var lastTapAt = 0L
        private var lastTapX = 0f
        private val singleTapRunnable = Runnable {
            if (locked) {
                unlockBtn.visibility =
                    if (unlockBtn.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                if (unlockBtn.visibility == View.VISIBLE) scheduleUnlockFade()
            } else if (controlsVisible) hideControls() else showControls()
        }

        private fun onGesture(e: MotionEvent): Boolean {
            if (overlayBox.visibility == View.VISIBLE) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y
                    downAt = System.currentTimeMillis()
                    gestureMode = 0
                    gestureStartPos = currentPos()
                    gestureTargetPos = gestureStartPos
                    val b = dialog.window?.attributes?.screenBrightness ?: -1f
                    startBrightness = if (b < 0f) 0.5f else b
                    startVolume = audioManager.getStreamVolume(
                        AudioManager.STREAM_MUSIC)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (locked) return true
                    val dx = e.x - downX
                    val dy = e.y - downY
                    if (gestureMode == 0) {
                        val slop = dp(24).toFloat()
                        if (kotlin.math.abs(dx) > slop &&
                            kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.4f) {
                            gestureMode = 1
                        } else if (kotlin.math.abs(dy) > slop &&
                            kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.4f) {
                            gestureMode = 2
                        } else return true
                    }
                    val w = root.width.coerceAtLeast(1)
                    val h = root.height.coerceAtLeast(1)
                    if (gestureMode == 1) {
                        if (durationMs <= 0) return true
                        val range = minOf(durationMs, 180_000L)
                        val delta = (dx / w * range).toLong()
                        gestureTargetPos = (gestureStartPos + delta)
                            .coerceIn(0, durationMs)
                        val sign = if (delta >= 0) "+" else "−"
                        showIndicator(
                            "$sign${kotlin.math.abs(delta) / 1000} dtk • " +
                                fmtTime(gestureTargetPos), sticky = true)
                        updateTimes(gestureTargetPos)
                    } else {
                        val fraction = -dy / (h * 0.6f)
                        val leftSide = downX < w / 2f
                        if (video && leftSide) {
                            val value = (startBrightness + fraction)
                                .coerceIn(0.01f, 1f)
                            dialog.window?.let { win ->
                                win.attributes = win.attributes.apply {
                                    screenBrightness = value
                                }
                            }
                            showIndicator(
                                "Kecerahan ${(value * 100).toInt()}%", sticky = true)
                        } else {
                            val max = audioManager.getStreamMaxVolume(
                                AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val value = (startVolume + fraction * max).toInt()
                                .coerceIn(0, max)
                            try {
                                audioManager.setStreamVolume(
                                    AudioManager.STREAM_MUSIC, value, 0)
                            } catch (ex: Exception) { }
                            showIndicator(
                                "Volume ${value * 100 / max}%", sticky = true)
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(indicatorHideRunnable)
                    handler.postDelayed(indicatorHideRunnable, 500)
                    if (gestureMode == 1 &&
                        e.actionMasked == MotionEvent.ACTION_UP) {
                        seekToMs(gestureTargetPos)
                        gestureMode = 0
                        return true
                    }
                    val moved = kotlin.math.abs(e.x - downX) > dp(24) ||
                        kotlin.math.abs(e.y - downY) > dp(24)
                    val quick = System.currentTimeMillis() - downAt < 400
                    gestureMode = 0
                    if (moved || !quick ||
                        e.actionMasked != MotionEvent.ACTION_UP) return true
                    if (locked) {
                        unlockBtn.visibility =
                            if (unlockBtn.visibility == View.VISIBLE)
                                View.GONE else View.VISIBLE
                        if (unlockBtn.visibility == View.VISIBLE) scheduleUnlockFade()
                        return true
                    }
                    // Ketuk: tunggal tampil/sembunyi kontrol, ganda ±10 dtk.
                    val now = System.currentTimeMillis()
                    if (!locked && now - lastTapAt < 300) {
                        handler.removeCallbacks(singleTapRunnable)
                        lastTapAt = 0
                        val forward = e.x >= root.width / 2f
                        val delta = if (forward) 10_000L else -10_000L
                        seekToMs(currentPos() + delta)
                        showIndicator(if (forward) "+10 dtk" else "−10 dtk")
                    } else {
                        lastTapAt = now
                        lastTapX = e.x
                        handler.postDelayed(singleTapRunnable, 300)
                    }
                    return true
                }
            }
            return false
        }

        // ------------------------------------------- kartu dialog dalam pemutar

        private fun showCard(title: String, message: String,
                             buttons: List<Pair<String, () -> Unit>>) {
            overlayBox.removeAllViews()
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.rounded(p.surface, 24, activity)
                setPadding(dp(24), dp(22), dp(24), dp(18))
                elevation = dp(8).toFloat()
            }
            card.addView(Ui.text(activity, title, 18f, p.onSurface, bold = true))
            card.addView(Ui.text(activity, message, 14f, p.onSurfaceVariant).apply {
                setPadding(0, dp(8), 0, dp(16))
            })
            for ((label, action) in buttons) {
                val btn = if (label == buttons.first().first)
                    Ui.filledButton(activity, p, label) { hideOverlay(); action() }
                else Ui.outlinedButton(activity, p, label) { hideOverlay(); action() }
                card.addView(btn, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                })
            }
            val maxW = minOf(dp(420), (root.width * 0.9f).toInt().coerceAtLeast(dp(280)))
            overlayBox.addView(card, FrameLayout.LayoutParams(
                maxW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            overlayBox.visibility = View.VISIBLE
            cancelAutoHide()
        }

        private fun hideOverlay() {
            overlayBox.visibility = View.GONE
            overlayBox.removeAllViews()
        }

        private fun showResumeOffer(savedMs: Long, decide: (Boolean) -> Unit) {
            showCard(
                "Lanjut menonton?",
                "Terakhir diputar sampai ${fmtTime(savedMs)}.",
                listOf(
                    "Lanjut dari ${fmtTime(savedMs)}" to { decide(true) },
                    "Dari awal" to { decide(false) }
                ))
        }

        private fun showError(message: String, canOpenExternal: Boolean) {
            val buttons = mutableListOf<Pair<String, () -> Unit>>()
            if (canOpenExternal && !item.savedUri.isNullOrBlank()) {
                buttons.add("Buka aplikasi lain" to { openExternal() })
            }
            if (index < items.size - 1) {
                buttons.add("Putar berikutnya" to { playNext() })
            }
            buttons.add("Tutup" to { close() })
            showCard("Tidak bisa diputar", message, buttons)
            showControls()
        }

        private fun openExternal() {
            val uri = item.savedUri ?: return
            try {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(uri),
                        item.mime?.substringBefore(';')?.trim()
                            ?: if (video) "video/*" else "audio/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                activity.startActivity(
                    Intent.createChooser(intent, "Buka dengan"))
            } catch (e: Exception) {
                toast("Tidak ada aplikasi lain yang bisa membuka file ini")
            }
        }

        // --------------------------------------------------------- subtitle

        private fun toggleCc() {
            if (cues.isEmpty()) {
                toast(if (ccSearched)
                    "Subtitle (.srt/.vtt nama sama) tidak ditemukan di folder yang sama"
                else "Mencari subtitle…")
                return
            }
            ccOn = !ccOn
            if (!ccOn) subtitleText.visibility = View.GONE
            else updateSubtitle(currentPos())
            toast(if (ccOn) "Subtitle nyala" else "Subtitle mati")
            refreshControlStates()
        }

        private fun updateSubtitle(posMs: Long) {
            if (!ccOn || cues.isEmpty()) {
                if (subtitleText.visibility == View.VISIBLE) {
                    subtitleText.visibility = View.GONE
                }
                return
            }
            val text = Subtitle.cueAt(cues, posMs)
            if (text.isNullOrEmpty()) {
                subtitleText.visibility = View.GONE
            } else {
                if (subtitleText.text.toString() != text) subtitleText.text = text
                subtitleText.visibility = View.VISIBLE
            }
        }

        /**
         * Cari .srt/.vtt bernama sama (boleh akhiran bahasa, mis.
         * film.id.srt) di folder MediaStore yang sama dengan file media.
         */
        private fun searchSubtitle(token: Int) {
            val uriStr = item.savedUri ?: run { ccSearched = true; return }
            val name = displayName(item)
            val base = name.substringBeforeLast('.', name).lowercase(Locale.US)
            Thread {
                var found: List<Subtitle.Cue> = emptyList()
                try {
                    val resolver = activity.contentResolver
                    var relativePath: String? = null
                    resolver.query(Uri.parse(uriStr),
                        arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
                        null, null, null)?.use { c ->
                        if (c.moveToFirst()) relativePath = c.getString(0)
                    }
                    val filesUri = MediaStore.Files.getContentUri("external")
                    if (relativePath.isNullOrEmpty()) {
                        resolver.query(filesUri,
                            arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
                            "${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                            arrayOf(name), null)?.use { c ->
                            if (c.moveToFirst()) relativePath = c.getString(0)
                        }
                    }
                    if (relativePath.isNullOrEmpty()) {
                        handler.post {
                            if (!closed && token == loadToken) {
                                ccSearched = true
                                refreshControlStates()
                            }
                        }
                        return@Thread
                    }
                    val projection = arrayOf(
                        MediaStore.MediaColumns._ID,
                        MediaStore.MediaColumns.DISPLAY_NAME)
                    val selection = "${MediaStore.MediaColumns.RELATIVE_PATH}=?"
                    val args = arrayOf(relativePath!!)
                    var bestId = -1L
                    var bestScore = -1
                    resolver.query(filesUri, projection, selection, args,
                        null)?.use { c ->
                        while (c.moveToNext()) {
                            val display = c.getString(1) ?: continue
                            val lower = display.lowercase(Locale.US)
                            val isSub = lower.endsWith(".srt") ||
                                lower.endsWith(".vtt")
                            if (!isSub) continue
                            val stem = lower.substringBeforeLast('.')
                            val score = when {
                                stem == base -> 3
                                stem.startsWith("$base.") -> 2
                                else -> -1
                            }
                            if (score > bestScore) {
                                bestScore = score
                                bestId = c.getLong(0)
                            }
                        }
                    }
                    if (bestId >= 0) {
                        val subUri = Uri.withAppendedPath(
                            filesUri, bestId.toString())
                        resolver.openInputStream(subUri)?.use { input ->
                            val bytes = input.readBytes()
                            var text = String(bytes, Charsets.UTF_8)
                            if (text.count { it == '\uFFFD' } > 8) {
                                text = String(bytes, charset("windows-1252"))
                            }
                            found = Subtitle.parse(text)
                        }
                    }
                } catch (e: Exception) {
                    found = emptyList()
                }
                handler.post {
                    if (closed || token != loadToken) return@post
                    ccSearched = true
                    cues = found
                    if (cues.isNotEmpty()) {
                        ccOn = true
                        updateSubtitle(currentPos())
                    }
                    refreshControlStates()
                }
            }.start()
        }

        // ------------------------------------- background, fokus, notifikasi

        private var lifecycleCallbacks: Application.ActivityLifecycleCallbacks? = null
        private var receiver: BroadcastReceiver? = null
        private var mediaSession: MediaSession? = null
        private var focusRequest: AudioFocusRequest? = null

        private fun registerLifecycle() {
            val callbacks = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(a: Activity, b: Bundle?) { }
                override fun onActivityStarted(a: Activity) { }
                override fun onActivityResumed(a: Activity) {
                    if (a !== activity || closed) return
                    inBackground = false
                    notifManager.cancel(NOTIF_ID)
                    refreshControlStates()
                }
                override fun onActivityPaused(a: Activity) { }
                override fun onActivityStopped(a: Activity) {
                    if (a !== activity || closed) return
                    inBackground = true
                    if (video) {
                        // Video jeda saat ke background.
                        val playing = try { mp?.isPlaying == true }
                        catch (e: Exception) { false }
                        if (playing) pausePlayback(user = false)
                        else savePosition()
                    } else if (prepared) {
                        // Audio tetap jalan + notifikasi media.
                        postNotification()
                    }
                }
                override fun onActivitySaveInstanceState(a: Activity, b: Bundle) { }
                override fun onActivityDestroyed(a: Activity) {
                    if (a === activity && !closed) close()
                }
            }
            lifecycleCallbacks = callbacks
            activity.application.registerActivityLifecycleCallbacks(callbacks)
        }

        private fun requestAudioFocus(): Boolean {
            val listener = AudioManager.OnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        val playing = try { mp?.isPlaying == true }
                        catch (e: Exception) { false }
                        if (playing) {
                            focusPaused = true
                            pausePlayback(user = false)
                        }
                    }
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        if (focusPaused && wantPlay) {
                            focusPaused = false
                            startPlayback()
                        }
                    }
                }
            }
            val request = AudioFocusRequest.Builder(
                AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build())
                .setOnAudioFocusChangeListener(listener, handler)
                .build()
            focusRequest = request
            return try {
                audioManager.requestAudioFocus(request) ==
                    AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } catch (e: Exception) { false }
        }

        private fun ensureMediaSession(): MediaSession {
            mediaSession?.let { return it }
            val session = MediaSession(activity, "ApexDMPlayer")
            session.setCallback(object : MediaSession.Callback() {
                override fun onPlay() { startPlayback() }
                override fun onPause() { pausePlayback() }
                override fun onSkipToNext() { playNext() }
                override fun onSkipToPrevious() { playPrevious() }
                override fun onSeekTo(pos: Long) { seekToMs(pos) }
                override fun onStop() { close() }
            }, handler)
            session.isActive = true
            mediaSession = session
            return session
        }

        private fun updateMediaSession() {
            if (video || closed) return
            val session = ensureMediaSession()
            val name = displayName(item)
            session.setMetadata(MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE,
                    name.substringBeforeLast('.', name))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "ApexDM")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                .build())
            val playing = try { mp?.isPlaying == true } catch (e: Exception) { false }
            session.setPlaybackState(PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_SEEK_TO or
                        PlaybackState.ACTION_STOP)
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING
                    else PlaybackState.STATE_PAUSED,
                    currentPos(), if (playing) speed else 0f)
                .build())
        }

        private fun registerReceiver() {
            val r = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (closed) return
                    when (intent.action) {
                        ACTION_PLAY_PAUSE -> togglePlay()
                        ACTION_NEXT -> playNext()
                        ACTION_PREV -> playPrevious()
                        ACTION_CLOSE -> close()
                    }
                }
            }
            receiver = r
            val filter = IntentFilter().apply {
                addAction(ACTION_PLAY_PAUSE)
                addAction(ACTION_NEXT)
                addAction(ACTION_PREV)
                addAction(ACTION_CLOSE)
            }
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    activity.registerReceiver(
                        r, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    activity.registerReceiver(r, filter)
                }
            } catch (e: Exception) { }
        }

        private fun actionIntent(action: String, requestCode: Int): PendingIntent {
            val intent = Intent(action).setPackage(activity.packageName)
            return PendingIntent.getBroadcast(
                activity, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        private fun postNotification() {
            if (video || closed || !prepared) return
            try {
                if (notifManager.getNotificationChannel(CHANNEL_ID) == null) {
                    notifManager.createNotificationChannel(NotificationChannel(
                        CHANNEL_ID, "Pemutar media",
                        NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Kontrol putar audio ApexDM"
                        setShowBadge(false)
                    })
                }
                updateMediaSession()
                val playing = try { mp?.isPlaying == true }
                catch (e: Exception) { false }
                val name = displayName(item)
                val launch = activity.packageManager
                    .getLaunchIntentForPackage(activity.packageName)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                val contentIntent = if (launch != null) PendingIntent.getActivity(
                    activity, 40, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE) else null
                val builder = Notification.Builder(activity, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_play)
                    .setContentTitle(name.substringBeforeLast('.', name))
                    .setContentText(
                        if (playing) "Sedang diputar • ApexDM"
                        else "Dijeda • ApexDM")
                    .setOngoing(playing)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setDeleteIntent(actionIntent(ACTION_CLOSE, 44))
                    .addAction(Notification.Action.Builder(
                        R.drawable.ic_prev, "Sebelumnya",
                        actionIntent(ACTION_PREV, 41)).build())
                    .addAction(Notification.Action.Builder(
                        if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                        if (playing) "Jeda" else "Putar",
                        actionIntent(ACTION_PLAY_PAUSE, 42)).build())
                    .addAction(Notification.Action.Builder(
                        R.drawable.ic_next, "Berikutnya",
                        actionIntent(ACTION_NEXT, 43)).build())
                    .setStyle(Notification.MediaStyle()
                        .setMediaSession(ensureMediaSession().sessionToken)
                        .setShowActionsInCompactView(0, 1, 2))
                if (contentIntent != null) builder.setContentIntent(contentIntent)
                notifManager.notify(NOTIF_ID, builder.build())
            } catch (e: Exception) {
                // Notifikasi gagal (izin ditolak dll): audio tetap jalan.
            }
        }

        // ------------------------------------------------------------ tutup

        fun close() {
            if (closed) return
            closed = true
            savePosition()
            handler.removeCallbacks(ticker)
            handler.removeCallbacks(autoHideRunnable)
            handler.removeCallbacks(singleTapRunnable)
            handler.removeCallbacks(indicatorHideRunnable)
            handler.removeCallbacks(unlockFadeRunnable)
            releasePlayer()
            try { notifManager.cancel(NOTIF_ID) } catch (e: Exception) { }
            receiver?.let {
                try { activity.unregisterReceiver(it) } catch (e: Exception) { }
            }
            receiver = null
            lifecycleCallbacks?.let {
                try {
                    activity.application.unregisterActivityLifecycleCallbacks(it)
                } catch (e: Exception) { }
            }
            lifecycleCallbacks = null
            mediaSession?.let {
                try { it.isActive = false; it.release() } catch (e: Exception) { }
            }
            mediaSession = null
            focusRequest?.let {
                try { audioManager.abandonAudioFocusRequest(it) }
                catch (e: Exception) { }
            }
            focusRequest = null
            // Kembalikan orientasi & kecerahan seperti sebelum pemutar dibuka.
            try { activity.requestedOrientation = savedOrientation }
            catch (e: Exception) { }
            dialog.window?.let { win ->
                win.attributes = win.attributes.apply {
                    screenBrightness = savedBrightness
                }
            }
            if (session === this) session = null
            try { if (dialog.isShowing) dialog.dismiss() } catch (e: Exception) { }
        }

        companion object {
            private const val CHANNEL_ID = "apexdm_player"
            private const val NOTIF_ID = 9101
            private const val ACTION_PLAY_PAUSE = "com.apexdm.app.PLAYER_PLAY_PAUSE"
            private const val ACTION_NEXT = "com.apexdm.app.PLAYER_NEXT"
            private const val ACTION_PREV = "com.apexdm.app.PLAYER_PREV"
            private const val ACTION_CLOSE = "com.apexdm.app.PLAYER_CLOSE"
        }
    }
}

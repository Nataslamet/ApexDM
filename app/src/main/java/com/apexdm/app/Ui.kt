package com.apexdm.app

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.provider.Settings
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * Sistem desain Material 3 ApexDM (warna, bentuk, komponen) digambar
 * programmatic agar APK tetap ringan tanpa pohon dependensi AndroidX.
 */
object Ui {

    class Palette(
        val dark: Boolean,
        val background: Int, val surface: Int, val surfaceVariant: Int,
        val onSurface: Int, val onSurfaceVariant: Int, val outline: Int,
        val primary: Int, val onPrimary: Int, val primaryContainer: Int,
        val onPrimaryContainer: Int, val error: Int, val success: Int,
        val warning: Int
    )

    // Aksen: 0 biru, 1 ungu, 2 hijau, 3 oranye
    private val ACCENTS_LIGHT = intArrayOf(0xFF0B57D0.toInt(), 0xFF6750A4.toInt(), 0xFF146C2E.toInt(), 0xFFB3261E.toInt())
    private val ACCENTS_DARK = intArrayOf(0xFFA8C7FA.toInt(), 0xFFD0BCFF.toInt(), 0xFF7BD88F.toInt(), 0xFFFFB4A8.toInt())
    private val CONTAINER_LIGHT = intArrayOf(0xFFD3E3FD.toInt(), 0xFFEADDFF.toInt(), 0xFFC4EED0.toInt(), 0xFFF9DEDC.toInt())
    private val CONTAINER_DARK = intArrayOf(0xFF0842A0.toInt(), 0xFF4F378B.toInt(), 0xFF0F5223.toInt(), 0xFF8C1D18.toInt())

    fun palette(context: Context, themeMode: Int, accent: Int): Palette {
        val systemDark = (context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = when (themeMode) { 1 -> false; 2 -> true; else -> systemDark }
        val a = accent.coerceIn(0, 3)
        return if (dark) Palette(
            dark = true,
            background = 0xFF111318.toInt(), surface = 0xFF1B1E26.toInt(),
            surfaceVariant = 0xFF262B36.toInt(), onSurface = 0xFFE3E6EE.toInt(),
            onSurfaceVariant = 0xFFAAB2C5.toInt(), outline = 0xFF3A4152.toInt(),
            primary = ACCENTS_DARK[a], onPrimary = 0xFF10233F.toInt(),
            primaryContainer = CONTAINER_DARK[a], onPrimaryContainer = 0xFFE3E6EE.toInt(),
            error = 0xFFFFB4A8.toInt(), success = 0xFF7BD88F.toInt(), warning = 0xFFF5C86B.toInt()
        ) else Palette(
            dark = false,
            background = 0xFFF7F8FC.toInt(), surface = 0xFFFFFFFF.toInt(),
            surfaceVariant = 0xFFE9ECF3.toInt(), onSurface = 0xFF171B24.toInt(),
            onSurfaceVariant = 0xFF5A6274.toInt(), outline = 0xFFC9CFDC.toInt(),
            primary = ACCENTS_LIGHT[a], onPrimary = Color.WHITE,
            primaryContainer = CONTAINER_LIGHT[a], onPrimaryContainer = 0xFF171B24.toInt(),
            error = 0xFFB3261E.toInt(), success = 0xFF146C2E.toInt(), warning = 0xFF8A6100.toInt()
        )
    }

    fun dp(context: Context, v: Int): Int =
        (v * context.resources.displayMetrics.density + 0.5f).toInt()

    // ------------------------------------------------------------- animasi
    /** Skala durasi animator sistem; 0 = kurangi gerak, animasi dimatikan. */
    fun motionScale(context: Context): Float = try {
        Settings.Global.getFloat(context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    } catch (e: Exception) { 1f }

    fun dur(context: Context, ms: Long): Long {
        val scale = motionScale(context)
        return if (scale <= 0f) 0 else (ms * scale).toLong().coerceAtLeast(1)
    }

    /** Reset total keadaan transformasi; dipanggil sebelum/sesudah animasi. */
    fun resetTransform(view: View) {
        view.animate().cancel()
        view.alpha = 1f; view.scaleX = 1f; view.scaleY = 1f
        view.translationX = 0f; view.translationY = 0f
    }

    /** Batalkan animator view dan semua anaknya, lalu reset transformasi. */
    fun cancelTree(view: View) {
        resetTransform(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) cancelTree(view.getChildAt(i))
        }
    }

    /**
     * Masuk halus: HANYA fade, tanpa translation/scale. Menggeser/menskala
     * view berlatar transparan di atas halaman lain meninggalkan jejak
     * ghosting teks di sebagian perangkat (terbukti di A56 v1.2.0), jadi
     * gerak posisi dilarang di permukaan daftar/halaman.
     */
    fun enter(view: View, index: Int = 0, riseDp: Int = 14) {
        resetTransform(view)
        val d = dur(view.context, 200)
        if (d == 0L) return
        view.alpha = 0f
        view.animate().alpha(1f)
            .setStartDelay(dur(view.context, (index.coerceAtMost(10) * 30).toLong()))
            .setDuration(d).setInterpolator(DecelerateInterpolator())
            .withEndAction { view.alpha = 1f }
            .start()
    }

    /**
     * Transisi halaman DIMATIKAN sejak v1.2.1: fade+scale seluruh layar
     * menyebabkan ghosting (judul tab lama menimpa tab baru). Halaman baru
     * tampil seketika di atas latar buram; animasi aman lain tetap jalan.
     */
    fun screenIn(view: View) = resetTransform(view)

    /** Tombol membal saat ditekan; tidak mengganggu klik/ripple. */
    fun pressBounce(view: View) {
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val d = dur(v.context, 90)
                    if (d > 0) v.animate().scaleX(0.96f).scaleY(0.96f)
                        .setDuration(d).start()
                }
                MotionEvent.ACTION_UP -> {
                    val d = dur(v.context, 180)
                    if (d > 0) v.animate().scaleX(1f).scaleY(1f).setDuration(d)
                        .setInterpolator(OvershootInterpolator(2.2f))
                        .withEndAction { v.scaleX = 1f; v.scaleY = 1f }.start()
                    else { v.scaleX = 1f; v.scaleY = 1f }
                }
                MotionEvent.ACTION_CANCEL -> resetTransform(v)
            }
            false
        }
    }

    /** Shimmer sederhana untuk status memeriksa/memuat. */
    class Shimmer(context: Context, private val p: Palette) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var phase = 0f
        private val tick = object : Runnable {
            override fun run() {
                phase = (phase + 0.035f) % 1.6f
                invalidate()
                if (isAttachedToWindow) postDelayed(this, 16)
            }
        }
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (motionScale(context) > 0f) post(tick)
        }
        override fun onDetachedFromWindow() {
            removeCallbacks(tick); super.onDetachedFromWindow()
        }
        override fun onMeasure(w: Int, h: Int) {
            setMeasuredDimension(MeasureSpec.getSize(w), dp(context, 14))
        }
        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            paint.color = p.surfaceVariant
            canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, paint)
            val cx = (phase - 0.3f) * width
            val grad = android.graphics.LinearGradient(
                cx - width * 0.25f, 0f, cx + width * 0.25f, 0f,
                intArrayOf(Color.TRANSPARENT, p.primaryContainer, Color.TRANSPARENT),
                null, android.graphics.Shader.TileMode.CLAMP)
            paint.shader = grad
            canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, paint)
            paint.shader = null
        }
    }

    /** Centang yang menggambar dirinya (download selesai). */
    class CheckDraw(context: Context, private val p: Palette) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private var t = 0f
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            val d = dur(context, 520)
            if (d == 0L) { t = 1f; invalidate(); return }
            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = d; interpolator = DecelerateInterpolator()
                addUpdateListener { t = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        override fun onMeasure(w: Int, h: Int) {
            val size = dp(context, 44); setMeasuredDimension(size, size)
        }
        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f; val cy = height / 2f
            val r = minOf(cx, cy) - dp(context, 3)
            paint.color = p.success; paint.strokeWidth = dp(context, 3).toFloat()
            canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r),
                -90f, 360f * minOf(t * 1.4f, 1f), false, paint)
            if (t > 0.35f) {
                val k = ((t - 0.35f) / 0.65f).coerceIn(0f, 1f)
                val x1 = cx - r * 0.45f; val y1 = cy + r * 0.02f
                val x2 = cx - r * 0.12f; val y2 = cy + r * 0.38f
                val x3 = cx + r * 0.5f; val y3 = cy - r * 0.34f
                if (k < 0.45f) {
                    val f = k / 0.45f
                    canvas.drawLine(x1, y1, x1 + (x2 - x1) * f, y1 + (y2 - y1) * f, paint)
                } else {
                    canvas.drawLine(x1, y1, x2, y2, paint)
                    val f = (k - 0.45f) / 0.55f
                    canvas.drawLine(x2, y2, x2 + (x3 - x2) * f, y2 + (y3 - y2) * f, paint)
                }
            }
        }
    }

    fun rounded(color: Int, radiusDp: Int, context: Context,
                strokeColor: Int? = null, strokeDp: Int = 1): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) setStroke(dp(context, strokeDp), strokeColor)
        }
    }

    fun ripple(context: Context, content: GradientDrawable, p: Palette): RippleDrawable {
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = content.cornerRadius
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(p.primary and 0x33FFFFFF), content, mask)
    }

    fun text(context: Context, s: String, sizeSp: Float, color: Int,
             bold: Boolean = false, medium: Boolean = false): TextView {
        return TextView(context).apply {
            text = s
            textSize = sizeSp
            setTextColor(color)
            typeface = when {
                bold -> Typeface.create("sans-serif", Typeface.BOLD)
                medium -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                else -> Typeface.create("sans-serif", Typeface.NORMAL)
            }
            includeFontPadding = false
        }
    }

    fun filledButton(context: Context, p: Palette, label: String,
                     onClick: () -> Unit): TextView {
        return text(context, label, 15f, p.onPrimary, bold = true).apply {
            gravity = Gravity.CENTER
            background = ripple(context, rounded(p.primary, 24, context), p)
            setPadding(dp(context, 20), dp(context, 13), dp(context, 20), dp(context, 13))
            isClickable = true
            setOnClickListener { onClick() }
            pressBounce(this)
        }
    }

    fun tonalButton(context: Context, p: Palette, label: String,
                    onClick: () -> Unit): TextView {
        return text(context, label, 15f, p.onPrimaryContainer, bold = true).apply {
            gravity = Gravity.CENTER
            background = ripple(context, rounded(p.primaryContainer, 24, context), p)
            setPadding(dp(context, 20), dp(context, 13), dp(context, 20), dp(context, 13))
            isClickable = true
            setOnClickListener { onClick() }
            pressBounce(this)
        }
    }

    fun outlinedButton(context: Context, p: Palette, label: String,
                       color: Int = p.primary, onClick: () -> Unit): TextView {
        return text(context, label, 15f, color, bold = true).apply {
            gravity = Gravity.CENTER
            background = ripple(context, rounded(Color.TRANSPARENT, 24, context, p.outline), p)
            setPadding(dp(context, 20), dp(context, 12), dp(context, 20), dp(context, 12))
            isClickable = true
            setOnClickListener { onClick() }
            pressBounce(this)
        }
    }

    fun chip(context: Context, p: Palette, label: String, selected: Boolean,
             onClick: () -> Unit): TextView {
        return text(context, label, 14f,
            if (selected) p.onPrimaryContainer else p.onSurfaceVariant,
            bold = selected, medium = !selected).apply {
            gravity = Gravity.CENTER
            background = ripple(context,
                if (selected) rounded(p.primaryContainer, 20, context)
                else rounded(Color.TRANSPARENT, 20, context, p.outline), p)
            setPadding(dp(context, 16), dp(context, 9), dp(context, 16), dp(context, 9))
            isClickable = true
            setOnClickListener { onClick() }
            pressBounce(this)
        }
    }

    fun badge(context: Context, p: Palette, label: String, bg: Int, fg: Int): TextView {
        return text(context, label, 11f, fg, bold = true).apply {
            gravity = Gravity.CENTER
            background = rounded(bg, 10, context)
            setPadding(dp(context, 8), dp(context, 3), dp(context, 8), dp(context, 3))
        }
    }

    fun input(context: Context, p: Palette, hint: String, singleLine: Boolean = true): EditText {
        return EditText(context).apply {
            this.hint = hint
            textSize = 15f
            setTextColor(p.onSurface)
            setHintTextColor(p.onSurfaceVariant)
            background = rounded(p.surfaceVariant, 16, context)
            setPadding(dp(context, 16), dp(context, 13), dp(context, 16), dp(context, 13))
            this.isSingleLine = singleLine
            if (!singleLine) { minLines = 3; gravity = Gravity.TOP }
        }
    }

    fun switchRow(context: Context, p: Palette, title: String, subtitle: String?,
                  checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 16), dp(context, 12), dp(context, 12), dp(context, 12))
        }
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(context, title, 16f, p.onSurface, medium = true))
        if (subtitle != null) {
            texts.addView(text(context, subtitle, 13f, p.onSurfaceVariant).apply {
                setPadding(0, dp(context, 3), 0, 0)
            })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Switch(context).apply {
            isChecked = checked
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(p.onPrimary, p.onSurfaceVariant)
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(p.primary, p.surfaceVariant)
            )
            setOnCheckedChangeListener { _, v -> onChange(v) }
            jumpDrawablesToCurrentState()
        }
        row.addView(sw)
        row.setOnClickListener { sw.isChecked = !sw.isChecked }
        return row
    }

    fun iconButton(context: Context, p: Palette, drawableRes: Int,
                   tint: Int = p.onSurfaceVariant, sizeDp: Int = 44,
                   onClick: () -> Unit): FrameLayout {
        val frame = FrameLayout(context).apply {
            background = ripple(context, rounded(Color.TRANSPARENT, sizeDp / 2, context), p)
            isClickable = true
            setOnClickListener { onClick() }
            pressBounce(this)
        }
        val iv = ImageView(context).apply {
            setImageResource(drawableRes)
            setColorFilter(tint)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        val pad = dp(context, 10)
        iv.setPadding(pad, pad, pad, pad)
        frame.addView(iv, FrameLayout.LayoutParams(dp(context, sizeDp), dp(context, sizeDp)))
        return frame
    }

    fun divider(context: Context, p: Palette): View = View(context).apply {
        setBackgroundColor(p.outline and 0x55FFFFFF)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, dp(context, 1) / 2))
    }

    /** Progress bar membulat gaya M3. fraction<0 = tak tentu (animasi sederhana). */
    class Progress(context: Context, private val p: Palette) : View(context) {
        var fraction: Float = 0f
            set(v) {
                val target = v.coerceIn(0f, 1f)
                val d = dur(context, 300)
                if (d == 0L || !isAttachedToWindow) { field = target; invalidate(); return }
                val from = field
                android.animation.ValueAnimator.ofFloat(from, target).apply {
                    duration = d; interpolator = DecelerateInterpolator()
                    addUpdateListener { field = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
        var barColor: Int = p.primary
            set(v) { field = v; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onMeasure(w: Int, h: Int) {
            setMeasuredDimension(MeasureSpec.getSize(w), dp(context, 6))
        }
        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            paint.color = p.surfaceVariant
            canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, paint)
            val f = fraction.coerceIn(0f, 1f)
            if (f > 0) {
                paint.color = barColor
                val w = maxOf(height.toFloat(), width * f)
                canvas.drawRoundRect(RectF(0f, 0f, w, height.toFloat()), r, r, paint)
            }
        }
    }

    /** Ring progress untuk detail download. */
    class Ring(context: Context, private val p: Palette) : View(context) {
        var fraction: Float = 0f
            set(v) {
                val target = v.coerceIn(0f, 1f)
                val d = dur(context, 420)
                if (d == 0L || !isAttachedToWindow) { field = target; invalidate(); return }
                val from = field
                android.animation.ValueAnimator.ofFloat(from, target).apply {
                    duration = d; interpolator = DecelerateInterpolator()
                    addUpdateListener { field = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        override fun onMeasure(w: Int, h: Int) {
            val size = dp(context, 190)
            setMeasuredDimension(size, size)
        }
        override fun onDraw(canvas: Canvas) {
            val stroke = dp(context, 16).toFloat()
            paint.strokeWidth = stroke
            val inset = stroke / 2 + dp(context, 4)
            val rect = RectF(inset, inset, width - inset, height - inset)
            paint.color = p.surfaceVariant
            canvas.drawArc(rect, 0f, 360f, false, paint)
            paint.color = p.primary
            canvas.drawArc(rect, -90f, 360f * fraction.coerceIn(0f, 1f), false, paint)
        }
    }

    /** Grafik kecepatan garis sederhana. */
    class SpeedGraph(context: Context, private val p: Palette) : View(context) {
        var samples: List<Double> = emptyList()
            set(v) { field = v; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        override fun onMeasure(w: Int, h: Int) {
            setMeasuredDimension(MeasureSpec.getSize(w), dp(context, 72))
        }
        override fun onDraw(canvas: Canvas) {
            if (samples.size < 2) return
            val max = maxOf(samples.maxOrNull() ?: 1.0, 1.0)
            paint.color = p.success
            paint.strokeWidth = dp(context, 3).toFloat()
            val stepX = width.toFloat() / (samples.size - 1)
            var prevX = 0f
            var prevY = height - (samples[0] / max * (height - dp(context, 10))).toFloat() - dp(context, 5)
            for (i in 1 until samples.size) {
                val x = i * stepX
                val y = height - (samples[i] / max * (height - dp(context, 10))).toFloat() - dp(context, 5)
                canvas.drawLine(prevX, prevY, x, y, paint)
                prevX = x; prevY = y
            }
        }
    }

    // ---------------------------------------------------------- bottom sheet

    /** ScrollView dengan tinggi maksimum (untuk bottom sheet ±70% layar). */
    class MaxScroll(context: Context, private val maxHeightPx: Int) : ScrollView(context) {
        override fun onMeasure(w: Int, h: Int) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST))
        }
    }

    fun switch(context: Context, p: Palette, checked: Boolean,
               onChange: (Boolean) -> Unit): Switch {
        return Switch(context).apply {
            isChecked = checked
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(p.onPrimary, p.onSurfaceVariant))
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(p.primary, p.surfaceVariant))
            setOnCheckedChangeListener { _, v -> onChange(v) }
            jumpDrawablesToCurrentState()
        }
    }

    /**
     * Bottom sheet Material 3: muncul dari bawah, sudut atas membulat,
     * drag handle (geser turun untuk tutup), tinggi maks ±70% layar,
     * isi bisa di-scroll, ketuk area redup di atasnya untuk tutup.
     */
    class Sheet(private val activity: Activity, private val p: Palette,
                title: String, subtitle: String? = null) {
        private val dialog = Dialog(activity)
        var onDismissListener: (() -> Unit)? = null
        val isShowing: Boolean get() = dialog.isShowing
        private val titleIconBox = FrameLayout(activity).apply {
            visibility = View.GONE
        }
        private val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(activity, 14))
        }
        private val sheetRoot: LinearLayout

        init {
            sheetRoot = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                val r = dp(activity, 28).toFloat()
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                    setColor(p.surface)
                }
                elevation = dp(activity, 10).toFloat()
            }
            // Drag handle + judul (area geser untuk menutup)
            val header = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(activity, 24), dp(activity, 10), dp(activity, 24), dp(activity, 4))
            }
            header.addView(View(activity).apply {
                background = rounded(p.outline, 3, activity)
            }, LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 4)))
            val titleRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(activity, 14), 0, 0)
            }
            titleRow.addView(titleIconBox)
            titleRow.addView(text(activity, title, 19f, p.onSurface, bold = true).apply {
                gravity = Gravity.CENTER
                maxLines = 2
            })
            header.addView(titleRow)
            if (!subtitle.isNullOrBlank()) {
                header.addView(text(activity, subtitle, 13f, p.onSurfaceVariant).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(activity, 4), 0, 0)
                    maxLines = 2
                })
            }
            sheetRoot.addView(header)

            val screenH = activity.resources.displayMetrics.heightPixels
            val scroll = MaxScroll(activity, (screenH * 0.70).toInt() - dp(activity, 76)).apply {
                isFillViewport = false
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(content)
            }
            sheetRoot.addView(scroll)

            dialog.setContentView(sheetRoot)
            dialog.setCanceledOnTouchOutside(true)
            dialog.setOnDismissListener { onDismissListener?.invoke() }
            dialog.window?.apply {
                setBackgroundDrawableResource(android.R.color.transparent)
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT)
                setGravity(Gravity.BOTTOM)
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                attributes = attributes.apply { dimAmount = 0.45f }
            }
            // Geser header ke bawah untuk menutup.
            var downY = 0f
            header.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downY = e.rawY; true }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = (e.rawY - downY).coerceAtLeast(0f)
                        sheetRoot.translationY = dy
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (sheetRoot.translationY > dp(activity, 110)) {
                            sheetRoot.animate().translationY(sheetRoot.height.toFloat())
                                .setDuration(180).withEndAction { dialog.dismiss() }.start()
                        } else {
                            sheetRoot.animate().translationY(0f).setDuration(160).start()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        fun section(label: String): Sheet {
            content.addView(text(activity, label.uppercase(), 12f, p.primary, bold = true)
                .apply { setPadding(dp(activity, 28), dp(activity, 16), dp(activity, 28), dp(activity, 4)) })
            return this
        }

        fun divider(): Sheet {
            content.addView(divider(activity, p).apply {
                (layoutParams as LinearLayout.LayoutParams).apply {
                    leftMargin = dp(activity, 28); rightMargin = dp(activity, 28)
                    topMargin = dp(activity, 6); bottomMargin = dp(activity, 6)
                }
            })
            return this
        }

        private fun iconView(iconRes: Int?, danger: Boolean): View {
            if (iconRes == null) {
                return View(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(activity, 24), dp(activity, 24))
                }
            }
            return ImageView(activity).apply {
                setImageResource(iconRes)
                setColorFilter(if (danger) p.error else p.onSurfaceVariant)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                layoutParams = LinearLayout.LayoutParams(dp(activity, 24), dp(activity, 24))
            }
        }

        private fun row(iconRes: Int?, title: String, subtitle: String?,
                        danger: Boolean, trailing: View?,
                        onClick: (() -> Unit)?): LinearLayout {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(activity, 52)
                setPadding(dp(activity, 16), dp(activity, 6), dp(activity, 16), dp(activity, 6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = dp(activity, 12); rightMargin = dp(activity, 12)
                }
                if (onClick != null) {
                    background = ripple(activity,
                        rounded(Color.TRANSPARENT, 16, activity), p)
                    isClickable = true
                    setOnClickListener { onClick() }
                }
            }
            row.addView(iconView(iconRes, danger))
            val texts = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(activity, 16), 0, dp(activity, 8), 0)
            }
            texts.addView(text(activity, title, 16f,
                if (danger) p.error else p.onSurface, medium = true).apply { maxLines = 2 })
            if (!subtitle.isNullOrBlank()) {
                texts.addView(text(activity, subtitle, 13f, p.onSurfaceVariant).apply {
                    setPadding(0, dp(activity, 2), 0, 0)
                    maxLines = 2
                })
            }
            row.addView(texts, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (trailing != null) row.addView(trailing)
            content.addView(row)
            return row
        }

        /** Item menu; [checked] menampilkan centang pilihan, [trailingText] chip nilai. */
        fun item(iconRes: Int?, title: String, subtitle: String? = null,
                 trailingText: String? = null, checked: Boolean? = null,
                 danger: Boolean = false, dismissOnClick: Boolean = true,
                 onClick: () -> Unit): Sheet {
            val trailing: View? = when {
                checked == true -> ImageView(activity).apply {
                    setImageResource(R.drawable.ic_check)
                    setColorFilter(p.primary)
                    layoutParams = LinearLayout.LayoutParams(dp(activity, 24), dp(activity, 24))
                }
                checked == false -> View(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(activity, 24), dp(activity, 24))
                }
                trailingText != null -> badge(activity, p, trailingText,
                    p.primaryContainer, p.onPrimaryContainer)
                else -> null
            }
            row(iconRes, title, subtitle, danger, trailing) {
                if (dismissOnClick) dialog.dismiss()
                onClick()
            }
            return this
        }

        /** Baris toggle dengan switch; sheet tetap terbuka. */
        fun toggle(iconRes: Int?, title: String, subtitle: String? = null,
                   checked: Boolean, onChange: (Boolean) -> Unit): Sheet {
            val sw = switch(activity, p, checked, onChange)
            row(iconRes, title, subtitle, false, sw) { sw.isChecked = !sw.isChecked }
            return this
        }

        /** Baris checkbox (pilihan ganda), sheet tetap terbuka. */
        fun checkItem(title: String, subtitle: String? = null, checked: Boolean,
                      onChange: (Boolean) -> Unit): Sheet {
            val cb = CheckBox(activity).apply {
                isChecked = checked
                buttonTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(p.primary, p.onSurfaceVariant))
                setOnCheckedChangeListener { _, v -> onChange(v) }
            }
            row(null, title, subtitle, false, cb) { cb.isChecked = !cb.isChecked }
            return this
        }

        fun view(v: View): Sheet {
            content.addView(v)
            return this
        }

        /** Baris tombol di bawah isi (mis. Batal / Simpan). */
        fun buttons(primaryLabel: String?, secondaryLabel: String?,
                    onPrimary: (() -> Unit)? = null,
                    onSecondary: (() -> Unit)? = null): Sheet {
            val bar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(dp(activity, 20), dp(activity, 14), dp(activity, 20), dp(activity, 4))
            }
            if (secondaryLabel != null) {
                bar.addView(outlinedButton(activity, p, secondaryLabel) {
                    dialog.dismiss(); onSecondary?.invoke()
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(activity, 10) })
            }
            if (primaryLabel != null) {
                bar.addView(filledButton(activity, p, primaryLabel) {
                    dialog.dismiss(); onPrimary?.invoke()
                })
            }
            content.addView(bar)
            return this
        }

        /** Ikon di kiri judul sheet (mis. ikon tipe file). */
        fun titleIcon(v: View): Sheet {
            titleIconBox.removeAllViews()
            titleIconBox.addView(v)
            titleIconBox.visibility = View.VISIBLE
            (titleIconBox.layoutParams as? LinearLayout.LayoutParams)?.rightMargin =
                dp(activity, 12)
            return this
        }

        /** Footer lengket di bawah area scroll (tombol aksi utama). */
        fun footer(v: View): Sheet {
            sheetRoot.addView(v)
            return this
        }

        fun dismiss() = dialog.dismiss()

        fun show(): Sheet {
            dialog.show()
            // Animasi naik dari bawah.
            sheetRoot.post {
                val d = dur(activity, 260)
                if (d > 0) {
                    sheetRoot.translationY = sheetRoot.height.toFloat()
                    sheetRoot.animate().translationY(0f).setDuration(d)
                        .setInterpolator(DecelerateInterpolator()).start()
                    for (i in 0 until minOf(content.childCount, 12)) {
                        enter(content.getChildAt(i), i, riseDp = 8)
                    }
                }
            }
            return this
        }
    }

    fun sheet(activity: Activity, p: Palette, title: String,
              subtitle: String? = null): Sheet = Sheet(activity, p, title, subtitle)
}

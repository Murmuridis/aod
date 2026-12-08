package nl.mikem.aod

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Циферблат AOD: умеет показать время и перекраситься. */
interface ClockFace {
    val view: View
    fun setTime(hour: Int, minute: Int, is24: Boolean, animate: Boolean)
    fun setColor(color: Int)
}

object ClockFaces {
    val STYLES = listOf(
        "thin" to "Тонкие",
        "bold" to "Крупные",
        "serif" to "Классика",
        "stack" to "Столбиком",
        "flip" to "Перекидные",
        "segment" to "Сегменты (ЖК)",
        "segment_i" to "Электроника",
        "dots" to "Точечные (VFD)",
        "analog" to "Стрелочные",
    )

    /** [scale] — размер часов: 1.0 — обычный, 0.5…1.5. */
    fun create(ctx: Context, style: String, scale: Float = 1f): ClockFace = when (style) {
        "flip" -> FlipClockView(ctx, scale)
        "segment" -> SegmentClockView(ctx, italic = false, scale = scale)
        "segment_i" -> SegmentClockView(ctx, italic = true, scale = scale)
        "dots" -> DotMatrixClockView(ctx, scale)
        "analog" -> AnalogClockView(ctx, scale)
        else -> TextFace(ctx, style, scale)
    }

    internal fun hourText(hour: Int, is24: Boolean, pad: Boolean): String {
        val h = if (is24) hour else (hour % 12).let { if (it == 0) 12 else it }
        return if (is24 || pad) "%02d".format(h) else h.toString()
    }

    internal fun withAlpha(c: Int, a: Float) =
        Color.argb((a * 255).toInt().coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))
}

private fun View.dp(v: Float) = v * resources.displayMetrics.density

// ---------------------------------------------------------------- обычные цифры

private class TextFace(ctx: Context, private val style: String, private val scale: Float) : TextView(ctx), ClockFace {
    override val view: View get() = this

    init {
        includeFontPadding = false
        gravity = Gravity.CENTER
        setShadowLayer(dp(6f), 0f, 0f, Color.BLACK)
        // пропорциональные цифры: узкая «1» без пустого места, часы ровно по центру
        fontFeatureSettings = "pnum"
        when (style) {
            "bold" -> {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 76f * scale)
                letterSpacing = -0.02f
            }
            "serif" -> {
                typeface = Typeface.create("serif", Typeface.NORMAL)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 80f * scale)
            }
            "stack" -> {
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 96f * scale)
                setLineSpacing(0f, 0.82f)
                letterSpacing = 0.02f
            }
            else -> {
                typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 88f * scale)
                letterSpacing = -0.02f
            }
        }
    }

    override fun setTime(hour: Int, minute: Int, is24: Boolean, animate: Boolean) {
        val h = ClockFaces.hourText(hour, is24, pad = style == "stack")
        val m = "%02d".format(minute)
        text = if (style == "stack") "$h\n$m" else "$h:$m"
    }

    override fun setColor(color: Int) = setTextColor(color)
}

// ---------------------------------------------------------------- перекидные

/**
 * Старые перекидные часы: две карточки (часы и минуты) с линией сгиба.
 * Когда цифры меняются, верхняя половина опрокидывается вниз.
 */
private class FlipClockView(ctx: Context, private val scale: Float) : View(ctx), ClockFace {
    override val view: View get() = this

    private var color = Color.WHITE
    private var cur = arrayOf("00", "00")
    private var old = arrayOf("00", "00")
    private var progress = floatArrayOf(1f, 1f)
    private var animator: ValueAnimator? = null

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val hingePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avail = MeasureSpec.getSize(widthMeasureSpec)
        val w = min(avail.toFloat(), dp(330f) * scale)
        setMeasuredDimension(avail, (w * 0.56f).toInt())
    }

    override fun setTime(hour: Int, minute: Int, is24: Boolean, animate: Boolean) {
        val next = arrayOf(ClockFaces.hourText(hour, is24, pad = true), "%02d".format(minute))
        val changed = BooleanArray(2) { next[it] != cur[it] }
        if (!changed[0] && !changed[1]) return
        animator?.end()
        old = cur
        cur = next
        if (!animate || !isAttachedToWindow) {
            progress = floatArrayOf(1f, 1f)
            invalidate()
            return
        }
        for (i in 0..1) progress[i] = if (changed[i]) 0f else 1f
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700
            interpolator = AccelerateInterpolator(0.8f)
            addUpdateListener { a ->
                val v = a.animatedValue as Float
                for (i in 0..1) if (changed[i]) progress[i] = v
                invalidate()
            }
            start()
        }
    }

    override fun setColor(color: Int) {
        this.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val total = min(width.toFloat(), dp(330f) * scale)
        val gap = total * 0.05f
        val cw = (total - gap) / 2f
        val ch = height.toFloat()
        val left = (width - total) / 2f
        val radius = cw * 0.09f

        textPaint.textSize = ch * 0.74f
        val wide = textPaint.measureText("00")
        if (wide > cw * 0.86f) textPaint.textSize *= cw * 0.86f / wide
        textPaint.color = color

        cardPaint.shader = LinearGradient(
            0f, 0f, 0f, ch,
            intArrayOf(0xFF262626.toInt(), 0xFF1A1A1A.toInt(), 0xFF141414.toInt(), 0xFF0E0E0E.toInt()),
            floatArrayOf(0f, 0.5f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )

        for (i in 0..1) {
            val x = left + i * (cw + gap)
            rect.set(x, 0f, x + cw, ch)
            val p = progress[i]
            // неподвижные половинки: сверху уже новая цифра, снизу пока старая
            drawHalf(canvas, cur[i], top = true, scale = 1f, radius)
            drawHalf(canvas, if (p < 1f) old[i] else cur[i], top = false, scale = 1f, radius)
            if (p < 0.5f) {
                drawHalf(canvas, old[i], top = true, scale = 1f - p * 2f, radius)
            } else if (p < 1f) {
                drawHalf(canvas, cur[i], top = false, scale = (p - 0.5f) * 2f, radius)
            }
            // линия сгиба и «заклёпки» по бокам
            val mid = ch / 2f
            canvas.drawRect(x, mid - dp(1.2f), x + cw, mid + dp(1.2f), hingePaint)
            hingePaint.color = 0xFF050505.toInt()
            canvas.drawRoundRect(x - dp(2f), mid - dp(5f), x + dp(3f), mid + dp(5f), dp(1.5f), dp(1.5f), hingePaint)
            canvas.drawRoundRect(x + cw - dp(3f), mid - dp(5f), x + cw + dp(2f), mid + dp(5f), dp(1.5f), dp(1.5f), hingePaint)
            hingePaint.color = Color.BLACK
        }
    }

    private fun drawHalf(canvas: Canvas, text: String, top: Boolean, scale: Float, radius: Float) {
        if (scale <= 0.001f) return
        val mid = rect.centerY()
        canvas.save()
        if (top) canvas.clipRect(rect.left, rect.top, rect.right, mid)
        else canvas.clipRect(rect.left, mid, rect.right, rect.bottom)
        if (scale < 1f) canvas.scale(1f, scale, rect.centerX(), mid)
        canvas.drawRoundRect(rect, radius, radius, cardPaint)
        val baseline = mid - (textPaint.ascent() + textPaint.descent()) / 2f
        canvas.drawText(text, rect.centerX(), baseline, textPaint)
        if (scale < 1f) {
            // опрокидывающаяся створка темнеет, когда встаёт «на ребро»
            shadePaint.color = Color.argb(((1f - scale) * 170).toInt(), 0, 0, 0)
            canvas.drawRect(rect, shadePaint)
        }
        canvas.restore()
    }
}

// ---------------------------------------------------------------- электронные (сегменты)

/**
 * Семисегментные цифры, как на ЖК-часах: у внешних сегментов скошенные углы,
 * средний — заострённый, между сегментами узкие щели, погасшие сегменты чуть видны.
 * [italic] — с наклоном, как у «Электроники».
 */
private class SegmentClockView(
    ctx: Context,
    private val italic: Boolean,
    private val scale: Float,
) : View(ctx), ClockFace {
    override val view: View get() = this

    private var color = Color.WHITE
    private var digits = intArrayOf(0, 0, 0, 0)
    private var leadingBlank = false
    private val on = Paint(Paint.ANTI_ALIAS_FLAG)
    private val off = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
    }
    private val path = Path()

    // сегменты a b c d e f g
    private val map = arrayOf(
        intArrayOf(1, 1, 1, 1, 1, 1, 0), intArrayOf(0, 1, 1, 0, 0, 0, 0),
        intArrayOf(1, 1, 0, 1, 1, 0, 1), intArrayOf(1, 1, 1, 1, 0, 0, 1),
        intArrayOf(0, 1, 1, 0, 0, 1, 1), intArrayOf(1, 0, 1, 1, 0, 1, 1),
        intArrayOf(1, 0, 1, 1, 1, 1, 1), intArrayOf(1, 1, 1, 0, 0, 0, 0),
        intArrayOf(1, 1, 1, 1, 1, 1, 1), intArrayOf(1, 1, 1, 1, 0, 1, 1),
    )

    private fun maxW() = dp(300f) * scale

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avail = MeasureSpec.getSize(widthMeasureSpec)
        val total = min(avail.toFloat(), maxW())
        setMeasuredDimension(avail, (total * 0.44f).toInt())
    }

    override fun setTime(hour: Int, minute: Int, is24: Boolean, animate: Boolean) {
        val h = if (is24) hour else (hour % 12).let { if (it == 0) 12 else it }
        digits = intArrayOf(h / 10, h % 10, minute / 10, minute % 10)
        leadingBlank = !is24 && h < 10
        invalidate()
    }

    override fun setColor(color: Int) {
        this.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val total = min(width.toFloat(), maxW())
        // ширина: 4 цифры + 2 промежутка + двоеточие
        val dw = total / (4f + 2 * 0.28f + 0.55f)
        val gapD = dw * 0.28f
        val colonW = dw * 0.55f
        val dh = dw * 1.75f
        val t = dw * 0.17f
        on.color = color
        off.color = ClockFaces.withAlpha(color, 0.11f)
        cut.strokeWidth = t * 0.28f

        // Оптическое выравнивание: у «1» горят только правые сегменты, а пустая
        // первая цифра (12-часовой формат) не горит совсем, — иначе часы кажутся
        // сдвинутыми вправо. Центрируем по тому, что светится.
        val optical = when (if (leadingBlank) -1 else digits[0]) {
            -1 -> (dw + gapD) / 2f
            1 -> (dw - t) / 2f
            else -> 0f
        }
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        canvas.translate((width - total) / 2f - optical, (height - dh) / 2f)
        if (italic) {
            canvas.skew(-0.1f, 0f)
            canvas.translate(dh * 0.05f, 0f)
        }
        var x = 0f
        for (i in 0..3) {
            if (i == 2) {
                val cx = x + colonW / 2f
                val s = t * 0.9f
                canvas.drawRect(cx - s / 2, dh * 0.32f - s / 2, cx + s / 2, dh * 0.32f + s / 2, on)
                canvas.drawRect(cx - s / 2, dh * 0.68f - s / 2, cx + s / 2, dh * 0.68f + s / 2, on)
                x += colonW
            }
            val blank = i == 0 && leadingBlank
            drawDigit(canvas, x, 0f, dw, dh, t, if (blank) -1 else digits[i])
            x += dw + if (i == 1) 0f else gapD
        }
        canvas.restoreToCount(layer)
    }

    private fun drawDigit(c: Canvas, l: Float, top: Float, w: Float, h: Float, t: Float, d: Int) {
        val segs = if (d in 0..9) map[d] else IntArray(7)
        val r = l + w
        val b = top + h
        val m = top + h / 2
        val ht = t / 2
        fun poly(lit: Boolean, vararg p: Float) {
            path.reset()
            path.moveTo(p[0], p[1])
            var i = 2
            while (i < p.size) {
                path.lineTo(p[i], p[i + 1]); i += 2
            }
            path.close()
            c.drawPath(path, if (lit) on else off)
        }
        // a — верхний
        poly(segs[0] == 1, l, top, r, top, r - t, top + t, l + t, top + t)
        // b — правый верхний
        poly(segs[1] == 1, r, top, r, m - ht, r - ht, m, r - t, m - ht, r - t, top + t)
        // c — правый нижний
        poly(segs[2] == 1, r - ht, m, r, m + ht, r, b, r - t, b - t, r - t, m + ht)
        // d — нижний
        poly(segs[3] == 1, l + t, b - t, r - t, b - t, r, b, l, b)
        // e — левый нижний
        poly(segs[4] == 1, l, m + ht, l + ht, m, l + t, m + ht, l + t, b - t, l, b)
        // f — левый верхний
        poly(segs[5] == 1, l, top, l + t, top + t, l + t, m - ht, l + ht, m, l, m - ht)
        // g — средний
        poly(segs[6] == 1, l + ht, m, l + t, m - ht, r - t, m - ht, r - ht, m, r - t, m + ht, l + t, m + ht)

        // щели между сегментами
        val e = t * 0.25f
        c.drawLine(l - e, top - e, l + t + e, top + t + e, cut)
        c.drawLine(r + e, top - e, r - t - e, top + t + e, cut)
        c.drawLine(l - e, b + e, l + t + e, b - t - e, cut)
        c.drawLine(r + e, b + e, r - t - e, b - t - e, cut)
        c.drawLine(l + ht, m, l + t + e, m - ht - e, cut)
        c.drawLine(l + ht, m, l + t + e, m + ht + e, cut)
        c.drawLine(r - ht, m, r - t - e, m - ht - e, cut)
        c.drawLine(r - ht, m, r - t - e, m + ht + e, cut)
    }
}

// ---------------------------------------------------------------- точечные (VFD)

/**
 * Светящиеся точки, как на старых вакуумно-люминесцентных часах:
 * каждая цифра — сетка 4×7, погасшие точки еле видны, горящие — с ореолом.
 */
private class DotMatrixClockView(ctx: Context, private val scale: Float) : View(ctx), ClockFace {
    override val view: View get() = this

    private var color = Color.WHITE
    private var digits = intArrayOf(0, 0, 0, 0)
    private var leadingBlank = false
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ghost = Paint(Paint.ANTI_ALIAS_FLAG)
    private var glowFor = -1f

    private val font = arrayOf(
        arrayOf("####", "#..#", "#..#", "#..#", "#..#", "#..#", "####"),
        arrayOf("...#", "...#", "...#", "...#", "...#", "...#", "...#"),
        arrayOf("####", "...#", "...#", "####", "#...", "#...", "####"),
        arrayOf("####", "...#", "...#", ".###", "...#", "...#", "####"),
        arrayOf("#..#", "#..#", "#..#", "####", "...#", "...#", "...#"),
        arrayOf("####", "#...", "#...", "####", "...#", "...#", "####"),
        arrayOf("####", "#...", "#...", "####", "#..#", "#..#", "####"),
        arrayOf("####", "...#", "...#", "...#", "...#", "...#", "...#"),
        arrayOf("####", "#..#", "#..#", "####", "#..#", "#..#", "####"),
        arrayOf("####", "#..#", "#..#", "####", "...#", "...#", "####"),
    )

    init {
        // размытый ореол рисуется только программно
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    private fun maxW() = dp(320f) * scale
    private val units = 4 * 4f + 2 * 1.5f + 3.2f // ширина в шагах сетки

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avail = MeasureSpec.getSize(widthMeasureSpec)
        val pitch = min(avail.toFloat(), maxW()) / units
        setMeasuredDimension(avail, (pitch * 7.6f).toInt())
    }

    override fun setTime(hour: Int, minute: Int, is24: Boolean, animate: Boolean) {
        val h = if (is24) hour else (hour % 12).let { if (it == 0) 12 else it }
        digits = intArrayOf(h / 10, h % 10, minute / 10, minute % 10)
        leadingBlank = !is24 && h < 10
        invalidate()
    }

    override fun setColor(color: Int) {
        this.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val total = min(width.toFloat(), maxW())
        val p = total / units
        val r = p * 0.38f
        if (glowFor != p) {
            glow.maskFilter = android.graphics.BlurMaskFilter(p * 0.45f, android.graphics.BlurMaskFilter.Blur.NORMAL)
            glowFor = p
        }
        glow.color = ClockFaces.withAlpha(color, 0.75f)
        // середина точки светлее — как у настоящих ламп
        core.color = blend(color, Color.WHITE, 0.35f)
        ghost.color = ClockFaces.withAlpha(color, 0.08f)

        // оптическое выравнивание, как у сегментных часов
        val optical = when {
            leadingBlank -> p * 5.5f / 2f
            digits[0] == 1 -> p * 3f / 2f
            else -> 0f
        }
        val left = (width - total) / 2f - optical
        val top = (height - p * 7f) / 2f
        var x = left
        for (i in 0..3) {
            if (i == 2) {
                val cx = x - p * 1.5f + p * 1.6f
                dot(canvas, cx, top + p * 2.5f, r, true)
                dot(canvas, cx, top + p * 4.5f, r, true)
                x += p * 3.2f - p * 1.5f
            }
            val glyph = if (i == 0 && leadingBlank) null else font[digits[i]]
            for (row in 0 until 7) for (col in 0 until 4) {
                val lit = glyph != null && glyph[row][col] == '#'
                dot(canvas, x + p * (col + 0.5f), top + p * (row + 0.5f), r, lit)
            }
            x += p * 4f + p * 1.5f
        }
    }

    private fun dot(c: Canvas, cx: Float, cy: Float, r: Float, lit: Boolean) {
        if (lit) {
            c.drawCircle(cx, cy, r * 1.35f, glow)
            c.drawCircle(cx, cy, r, core)
        } else {
            c.drawCircle(cx, cy, r, ghost)
        }
    }

    private fun blend(a: Int, b: Int, k: Float) = Color.rgb(
        (Color.red(a) * (1 - k) + Color.red(b) * k).toInt(),
        (Color.green(a) * (1 - k) + Color.green(b) * k).toInt(),
        (Color.blue(a) * (1 - k) + Color.blue(b) * k).toInt(),
    )
}

// ---------------------------------------------------------------- стрелочные

private class AnalogClockView(ctx: Context, private val scale: Float) : View(ctx), ClockFace {
    override val view: View get() = this

    private var color = Color.WHITE
    private var hour = 10
    private var minute = 10
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avail = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(avail, min(avail.toFloat(), dp(220f) * scale).toInt())
    }

    override fun setTime(hour: Int, minute: Int, is24: Boolean, animate: Boolean) {
        this.hour = hour
        this.minute = minute
        invalidate()
    }

    override fun setColor(color: Int) {
        this.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val r = size / 2f - dp(4f)

        paint.style = Paint.Style.STROKE
        paint.color = ClockFaces.withAlpha(color, 0.35f)
        paint.strokeWidth = dp(1.2f)
        canvas.drawCircle(cx, cy, r, paint)

        for (i in 0 until 60) {
            val big = i % 5 == 0
            if (!big) continue
            val a = Math.toRadians(i * 6.0 - 90)
            val main = i % 15 == 0
            val inner = r - if (main) dp(16f) else dp(9f)
            paint.color = ClockFaces.withAlpha(color, if (main) 1f else 0.6f)
            paint.strokeWidth = if (main) dp(3f) else dp(2f)
            canvas.drawLine(
                cx + (cos(a) * inner).toFloat(), cy + (sin(a) * inner).toFloat(),
                cx + (cos(a) * (r - dp(3f))).toFloat(), cy + (sin(a) * (r - dp(3f))).toFloat(),
                paint,
            )
        }

        paint.color = color
        val ha = Math.toRadians(((hour % 12) + minute / 60.0) * 30.0 - 90)
        paint.strokeWidth = dp(6f)
        canvas.drawLine(cx, cy, cx + (cos(ha) * r * 0.5).toFloat(), cy + (sin(ha) * r * 0.5).toFloat(), paint)
        val ma = Math.toRadians(minute * 6.0 - 90)
        paint.strokeWidth = dp(3.5f)
        canvas.drawLine(cx, cy, cx + (cos(ma) * r * 0.8).toFloat(), cy + (sin(ma) * r * 0.8).toFloat(), paint)

        paint.style = Paint.Style.FILL
        canvas.drawCircle(cx, cy, dp(5f), paint)
        paint.color = Color.BLACK
        canvas.drawCircle(cx, cy, dp(2f), paint)
    }
}

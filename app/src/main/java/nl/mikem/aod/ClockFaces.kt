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
        "segment" to "Электронные",
        "analog" to "Стрелочные",
    )

    fun create(ctx: Context, style: String): ClockFace = when (style) {
        "flip" -> FlipClockView(ctx)
        "segment" -> SegmentClockView(ctx)
        "analog" -> AnalogClockView(ctx)
        else -> TextFace(ctx, style)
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

private class TextFace(ctx: Context, private val style: String) : TextView(ctx), ClockFace {
    override val view: View get() = this

    init {
        includeFontPadding = false
        gravity = Gravity.CENTER
        setShadowLayer(dp(6f), 0f, 0f, Color.BLACK)
        when (style) {
            "bold" -> {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 76f)
                letterSpacing = -0.02f
            }
            "serif" -> {
                typeface = Typeface.create("serif", Typeface.NORMAL)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 80f)
            }
            "stack" -> {
                typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 96f)
                setLineSpacing(0f, 0.82f)
                letterSpacing = 0.02f
            }
            else -> {
                typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 88f)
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
private class FlipClockView(ctx: Context) : View(ctx), ClockFace {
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
        val w = min(avail.toFloat(), dp(330f))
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
        val total = min(width.toFloat(), dp(330f))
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

// ---------------------------------------------------------------- электронные

/**
 * Семисегментные цифры, как у старых электронных часов «Электроника»:
 * погасшие сегменты чуть видны, цифры слегка наклонены.
 */
private class SegmentClockView(ctx: Context) : View(ctx), ClockFace {
    override val view: View get() = this

    private var color = Color.WHITE
    private var digits = intArrayOf(0, 0, 0, 0)
    private var leadingBlank = false
    private val on = Paint(Paint.ANTI_ALIAS_FLAG)
    private val off = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    // a b c d e f g
    private val map = arrayOf(
        intArrayOf(1, 1, 1, 1, 1, 1, 0), intArrayOf(0, 1, 1, 0, 0, 0, 0),
        intArrayOf(1, 1, 0, 1, 1, 0, 1), intArrayOf(1, 1, 1, 1, 0, 0, 1),
        intArrayOf(0, 1, 1, 0, 0, 1, 1), intArrayOf(1, 0, 1, 1, 0, 1, 1),
        intArrayOf(1, 0, 1, 1, 1, 1, 1), intArrayOf(1, 1, 1, 0, 0, 0, 0),
        intArrayOf(1, 1, 1, 1, 1, 1, 1), intArrayOf(1, 1, 1, 1, 0, 1, 1),
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avail = MeasureSpec.getSize(widthMeasureSpec)
        val w = min(avail.toFloat(), dp(310f))
        setMeasuredDimension(avail, (w * 0.42f).toInt())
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
        val total = min(width.toFloat(), dp(310f))
        val h = height.toFloat() * 0.92f
        val colonW = total * 0.09f
        val gapD = total * 0.035f
        val dw = (total - colonW - gapD * 2) / 4f
        val t = dw * 0.17f
        on.color = color
        off.color = ClockFaces.withAlpha(color, 0.07f)

        canvas.save()
        canvas.translate((width - total) / 2f, (height - h) / 2f)
        canvas.skew(-0.08f, 0f)
        canvas.translate(h * 0.04f, 0f)

        var x = 0f
        for (i in 0..3) {
            if (i == 2) {
                // двоеточие
                val cx = x + colonW / 2f - gapD / 2f
                canvas.drawRoundRect(cx - t / 2, h * 0.30f - t / 2, cx + t / 2, h * 0.30f + t / 2, t * 0.2f, t * 0.2f, on)
                canvas.drawRoundRect(cx - t / 2, h * 0.70f - t / 2, cx + t / 2, h * 0.70f + t / 2, t * 0.2f, t * 0.2f, on)
                x += colonW
            }
            val blank = i == 0 && leadingBlank
            drawDigit(canvas, x, 0f, dw, h, t, if (blank) -1 else digits[i])
            x += dw + gapD
        }
        canvas.restore()
    }

    private fun drawDigit(c: Canvas, l: Float, top: Float, w: Float, h: Float, t: Float, d: Int) {
        val segs = if (d in 0..9) map[d] else IntArray(7)
        val x0 = l + t / 2; val x1 = l + w - t / 2
        val y0 = top + t / 2; val ym = top + h / 2; val y1 = top + h - t / 2
        val g = t * 0.18f
        seg(c, x0, y0, x1, y0, t, g, segs[0] == 1) // a
        seg(c, x1, y0, x1, ym, t, g, segs[1] == 1) // b
        seg(c, x1, ym, x1, y1, t, g, segs[2] == 1) // c
        seg(c, x0, y1, x1, y1, t, g, segs[3] == 1) // d
        seg(c, x0, ym, x0, y1, t, g, segs[4] == 1) // e
        seg(c, x0, y0, x0, ym, t, g, segs[5] == 1) // f
        seg(c, x0, ym, x1, ym, t, g, segs[6] == 1) // g
    }

    /** Шестиугольный сегмент от (ax, ay) до (bx, by). */
    private fun seg(c: Canvas, ax: Float, ay: Float, bx: Float, by: Float, t: Float, g: Float, lit: Boolean) {
        val h = t / 2
        path.reset()
        if (ay == by) {
            path.moveTo(ax + g, ay)
            path.lineTo(ax + g + h, ay - h); path.lineTo(bx - g - h, ay - h)
            path.lineTo(bx - g, ay)
            path.lineTo(bx - g - h, ay + h); path.lineTo(ax + g + h, ay + h)
        } else {
            path.moveTo(ax, ay + g)
            path.lineTo(ax + h, ay + g + h); path.lineTo(ax + h, by - g - h)
            path.lineTo(ax, by - g)
            path.lineTo(ax - h, by - g - h); path.lineTo(ax - h, ay + g + h)
        }
        path.close()
        c.drawPath(path, if (lit) on else off)
    }
}

// ---------------------------------------------------------------- стрелочные

private class AnalogClockView(ctx: Context) : View(ctx), ClockFace {
    override val view: View get() = this

    private var color = Color.WHITE
    private var hour = 10
    private var minute = 10
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avail = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(avail, min(avail.toFloat(), dp(220f)).toInt())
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

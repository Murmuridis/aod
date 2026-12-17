package nl.mikem.aod

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Рисует прогноз на ближайшие 3 часа — для всех дизайнов. Размеры в условных единицах (≈ dp). */
object ForecastDraw {
    const val GRID_H = 74f
    private val RAIN = Color.rgb(127, 182, 201)
    private val icon = WeatherDrawable()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    private fun hh(t: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))

    private fun text(c: Canvas, t: String, x: Float, y: Float, size: Float, col: Int, tf: Typeface,
                     align: Paint.Align = Paint.Align.CENTER) {
        paint.typeface = tf; paint.textSize = size; paint.color = col; paint.textAlign = align
        c.drawText(t, x, y, paint)
    }

    private fun drawIcon(c: Canvas, h: Weather.Hour, x: Float, y: Float, size: Float, col: Int) {
        // WeatherDrawable работает в целых пикселях: рисуем крупно и уменьшаем
        c.save()
        c.translate(x, y)
        c.scale(size / 96f, size / 96f)
        icon.setBounds(0, 0, 96, 96)
        icon.set(h.code, h.isDay, col)
        icon.draw(c)
        c.restore()
    }

    /** Три столбика: время, значок, температура, вероятность осадков. [top] — верх блока. */
    fun grid(c: Canvas, hours: List<Weather.Hour>, cx: Float, top: Float, col: Int, dim: Int, tf: Typeface) {
        if (hours.isEmpty()) return
        val colW = 58f
        var x = cx - colW * (hours.size - 1) / 2f
        hours.forEach { h ->
            text(c, hh(h.time), x, top + 12f, 12f, dim, tf)
            drawIcon(c, h, x - 12f, top + 18f, 24f, col)
            text(c, Weather.temp(h.temp), x, top + 58f, 16f, col, tf)
            if (h.prob >= 20) text(c, "${h.prob}%", x, top + 73f, 11f, RAIN, tf)
            x += colW
        }
    }

    /** Одна строка: «17:00 ☁ +3°   18:00 …». [baseline] — линия текста. */
    fun row(c: Canvas, hours: List<Weather.Hour>, cx: Float, baseline: Float, col: Int, dim: Int, tf: Typeface, size: Float = 15f) {
        if (hours.isEmpty()) return
        paint.typeface = tf; paint.textSize = size
        val gap = size * 1.6f
        val iconS = size * 1.25f
        val widths = hours.map { h ->
            paint.measureText(hh(h.time) + " ") + iconS + paint.measureText(" " + Weather.temp(h.temp))
        }
        var x = cx - (widths.sum() + gap * (hours.size - 1)) / 2f
        hours.forEachIndexed { i, h ->
            val t1 = hh(h.time) + " "
            text(c, t1, x, baseline, size, dim, tf, Paint.Align.LEFT)
            x += paint.measureText(t1)
            drawIcon(c, h, x, baseline - iconS * 0.85f, iconS, col)
            x += iconS
            val t2 = " " + Weather.temp(h.temp)
            text(c, t2, x, baseline, size, col, tf, Paint.Align.LEFT)
            paint.typeface = tf; paint.textSize = size
            x += paint.measureText(t2) + if (i < hours.size - 1) gap else 0f
        }
    }
}

/** Прогноз на 3 часа для стандартного экрана и табло. */
class ForecastView(ctx: Context) : View(ctx) {
    private var hours: List<Weather.Hour> = emptyList()
    private var color = Color.WHITE

    fun set(h: List<Weather.Hour>, col: Int) {
        hours = h; color = col
        invalidate()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val d = resources.displayMetrics.density
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (ForecastDraw.GRID_H * d).toInt() + 2)
    }

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        c.save()
        c.scale(d, d)
        val dim = Color.argb(150, Color.red(color), Color.green(color), Color.blue(color))
        ForecastDraw.grid(c, hours, width / d / 2f, 0f, color, dim, Typeface.create("sans-serif-light", Typeface.NORMAL))
        c.restore()
    }
}

package nl.mikem.aod

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.format.DateFormat
import android.view.View
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Calendar
import java.util.Locale
import kotlin.math.min

/**
 * Новогодние и рождественские экраны AOD. Всё рисуется на холсте в координатах макета 390×844
 * и масштабируется под экран.
 *
 *  - xmas_toys   — «Ёлочные игрушки» (советский Новый год)
 *  - xmas_market — «Рождественский рынок» (Европа, адвентский венок)
 *  - xmas_two    — «Два праздника» (отсчёт до 25.12, 01.01 и 07.01)
 *  - xmas_auto   — сам выбирает по дате
 */
class XmasView(ctx: Context) : View(ctx) {

    companion object {
        const val W = 390f
        const val H = 844f

        val DESIGNS = listOf(
            "xmas_auto" to "Новый год: авто по датам",
            "xmas_toys" to "Новый год: ёлочные игрушки",
            "xmas_market" to "Рождество: рынок и адвент",
            "xmas_two" to "Новый год и Рождество: отсчёт",
            "xmas_moscow" to "Ночная Москва",
            "xmas_dvor" to "Новогодний двор",
            "xmas_amsterdam" to "Каналы Амстердама (NL)",
            "xmas_molens" to "Мельницы в снегу (NL)",
        )

        /** Для «авто»: до 25.12 — рынок, с 26.12 по 2.01 — игрушки, дальше — два праздника. */
        fun resolve(design: String, d: LocalDate = LocalDate.now()): String {
            if (design != "xmas_auto") return design
            return when {
                d.monthValue == 12 && d.dayOfMonth <= 25 -> "xmas_market"
                d.monthValue == 12 -> "xmas_toys"
                d.monthValue == 1 && d.dayOfMonth <= 2 -> "xmas_toys"
                d.monthValue == 11 && d.dayOfMonth >= 20 -> "xmas_market"
                else -> "xmas_two"
            }
        }

        private val faces = HashMap<String, Typeface>()

        fun font(ctx: Context, file: String, weight: Int = 0): Typeface = faces.getOrPut("$file/$weight") {
            try {
                val b = Typeface.Builder(ctx.assets, "fonts/$file")
                if (weight > 0) b.setFontVariationSettings("'wght' $weight")
                b.build() ?: Typeface.DEFAULT
            } catch (e: Exception) {
                Typeface.DEFAULT
            }
        }

        fun plural(n: Long, one: String, few: String, many: String): String {
            val m100 = n % 100
            val m10 = n % 10
            return when {
                m100 in 11..14 -> many
                m10 == 1L -> one
                m10 in 2..4 -> few
                else -> many
            }
        }

        fun days(n: Long) = "$n " + plural(n, "день", "дня", "дней")
    }

    private val ru = Locale("ru")
    private var design = "xmas_toys"
    private var batLevel = -1
    private var showBattery = true
    private var notifIcons: List<Drawable> = emptyList()
    private var quote: Quote? = null
    private var quoteDay = -1L
    private var quoteSource = "mysli"
    private var hours: List<Weather.Hour> = emptyList()
    private var weatherNow: Weather.Now? = null

    fun setForecast(h: List<Weather.Hour>) {
        hours = h; invalidate()
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val path = Path()

    fun setDesign(d: String) {
        if (d != design) { design = d; invalidate() }
    }

    fun setBattery(level: Int, show: Boolean) {
        if (level != batLevel || show != showBattery) {
            batLevel = level; showBattery = show; invalidate()
        }
    }

    fun setNotifs(items: List<NotifItem>) {
        notifIcons = items.distinctBy { it.pkg }.take(6).mapNotNull {
            it.icon?.constantState?.newDrawable()?.mutate() ?: it.icon?.mutate()
        }
        invalidate()
    }

    /** "mysli", "slovo" или "both" — откуда брать мысль дня. */
    fun setQuoteSource(src: String) {
        if (src != quoteSource) { quoteSource = src; quoteDay = -1 }
    }

    fun tick() {
        val pw = Prefs(context)
        weatherNow = Weather.cached(context)?.takeIf { pw.weatherOn && System.currentTimeMillis() - it.at < 3 * 3600_000L }
        val day = LocalDate.now().toEpochDay()
        if (day != quoteDay) {
            quoteDay = day
            val p = Prefs(context)
            val src = when (quoteSource) {
                "both" -> if (day % 2 == 0L) "mysli" else "slovo"
                else -> quoteSource
            }
            quote = Quotes.pick(context, p, src) ?: Quotes.pick(context, p, "mysli")
        }
        invalidate()
    }

    // ---------------------------------------------------------------- рисование

    override fun onDraw(c: Canvas) {
        val land = width > height
        val lw = if (land) H else W
        val lh = if (land) W else H
        val s = min(width / lw, height / lh)
        if (s <= 0f) return
        c.save()
        c.translate((width - lw * s) / 2f, (height - lh * s) / 2f)
        c.scale(s, s)
        when (resolve(design)) {
            "xmas_market" -> if (land) drawMarketL(c) else drawMarket(c)
            "xmas_two" -> if (land) drawTwoL(c) else drawTwo(c)
            "xmas_moscow", "xmas_dvor", "xmas_amsterdam", "xmas_molens" -> drawCity(c, resolve(design), land)
            else -> if (land) drawToysL(c) else drawToys(c)
        }
        c.restore()
    }

    private fun timeText(): String {
        val cal = Calendar.getInstance()
        var h = cal.get(Calendar.HOUR_OF_DAY)
        if (!DateFormat.is24HourFormat(context)) h = (h % 12).let { if (it == 0) 12 else it }
        return "%02d:%02d".format(h, cal.get(Calendar.MINUTE))
    }

    private fun batOn(): Boolean = showBattery && batLevel >= 0

    /** Ёлка-индикатор заряда: зелёная заливка поднимается снизу по уровню батареи. [base] — базовая линия текста. */
    private fun drawBatTree(c: Canvas, cx: Float, base: Float, h: Float) {
        val w = h * 0.78f
        val top = base - h * 0.92f
        val bottom = base + h * 0.08f
        val trunkH = h * 0.12f
        val bodyBottom = bottom - trunkH
        fill.color = Color.parseColor("#5A3D24")
        c.drawRect(cx - w * 0.07f, bodyBottom, cx + w * 0.07f, bottom, fill)
        val tree = Path()
        listOf(0.0f to 0.52f, 0.28f to 0.76f, 0.54f to 1.0f).forEach { (t0, half) ->
            val y0 = top + (bodyBottom - top) * t0
            val y1 = top + (bodyBottom - top) * (t0 + 0.46f).coerceAtMost(1f)
            tree.moveTo(cx, y0)
            tree.lineTo(cx - w * half / 2f, y1)
            tree.lineTo(cx + w * half / 2f, y1)
            tree.close()
        }
        c.save()
        c.clipPath(tree)
        fill.color = Color.parseColor("#1F3D2A")
        c.drawRect(cx - w / 2f, top, cx + w / 2f, bodyBottom, fill)
        val frac = (batLevel / 100f).coerceIn(0f, 1f)
        fill.color = Color.parseColor("#2ECC71")
        c.drawRect(cx - w / 2f, bodyBottom - (bodyBottom - top) * frac, cx + w / 2f, bodyBottom, fill)
        c.restore()
        circle(c, cx, top, h * 0.07f, Color.parseColor("#FFD24A"))
    }

    /** Как txtFit, но в конце строки — ёлка-индикатор заряда и проценты (если показ заряда включён). */
    private fun txtFitBat(c: Canvas, t: String, cx: Float, y: Float, size: Float, color: Int, tf: Typeface,
                          spacingPx: Float, maxW: Float) {
        if (!batOn()) { txtFit(c, t, cx, y, size, color, tf, spacingPx, maxW); return }
        val pct = "$batLevel%"
        var sz = size
        var tw = 0f; var pw = 0f; var th = 0f; var gap = 0f; var tot = 0f
        text.typeface = tf
        while (true) {
            text.textSize = sz
            text.letterSpacing = spacingPx / sz
            th = sz * 1.15f; tw = th * 0.78f; gap = if (t.isEmpty()) 0f else sz * 0.6f
            pw = text.measureText(pct)
            tot = (if (t.isEmpty()) 0f else text.measureText(t)) + gap + tw + 4f + pw
            if (tot <= maxW || sz <= 8f) break
            sz -= 0.5f
        }
        text.letterSpacing = 0f
        val start = cx - tot / 2f
        var x = start
        if (t.isNotEmpty()) {
            txt(c, t, x, y, sz, color, tf, spacingPx, Paint.Align.LEFT)
            text.textSize = sz; text.letterSpacing = spacingPx / sz
            x += text.measureText(t) + gap
            text.letterSpacing = 0f
        }
        drawBatTree(c, x + tw / 2f, y, th)
        txt(c, pct, x + tw + 4f, y, sz, color, tf, spacingPx, Paint.Align.LEFT)
    }

    private fun dateLine(pattern: String, sep: String, upper: Boolean): String {
        var d = java.text.SimpleDateFormat(pattern, ru).format(java.util.Date())
        d = if (upper) d.uppercase(ru) else d
        return d
    }

    private fun txt(c: Canvas, t: String, x: Float, y: Float, size: Float, color: Int, tf: Typeface,
                    spacingPx: Float = 0f, align: Paint.Align = Paint.Align.CENTER) {
        text.typeface = tf
        text.textSize = size
        text.color = color
        text.letterSpacing = if (size > 0) spacingPx / size else 0f
        text.textAlign = align
        c.drawText(t, x, y, text)
        text.letterSpacing = 0f
        text.textAlign = Paint.Align.CENTER
    }

    /** Текст, который не влезает по ширине, уменьшается. */
    private fun txtFit(c: Canvas, t: String, x: Float, y: Float, size: Float, color: Int, tf: Typeface,
                       spacingPx: Float, maxW: Float) {
        var sz = size
        text.typeface = tf
        while (sz > 8f) {
            text.textSize = sz
            text.letterSpacing = spacingPx / sz
            if (text.measureText(t) <= maxW) break
            sz -= 0.5f
        }
        txt(c, t, x, y, sz, color, tf, spacingPx)
    }

    /** Мысль дня и подпись. [anchorBottom] — нижний край блока, иначе [top] — верхний. */
    private fun drawQuote(c: Canvas, tf: Typeface, color: Int, authorColor: Int, authorTf: Typeface,
                          size: Float, width: Float, maxH: Float, top: Float? = null, anchorBottom: Float? = null, skew: Boolean = false) {
        val q = quote ?: return
        val body = "«" + q.text.trim().trim('«', '»', '"') + "»"
        var sz = size
        var lay: StaticLayout
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = tf; this.color = color; if (skew) textSkewX = -0.18f }
        while (true) {
            tp.textSize = sz
            lay = StaticLayout.Builder.obtain(body, 0, body.length, tp, width.toInt())
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.18f)
                .build()
            if (lay.height + 24f <= maxH || sz <= 11f) break
            sz -= 1f
        }
        val authorH = if (q.author.isNotBlank()) 20f else 0f
        val y0 = top ?: ((anchorBottom ?: H) - lay.height - authorH)
        c.save()
        c.translate((W - width) / 2f, y0)
        lay.draw(c)
        c.restore()
        if (q.author.isNotBlank()) {
            txtFit(c, q.author.uppercase(ru), W / 2f, y0 + lay.height + 16f, 12f, authorColor, authorTf, 2f, width)
        }
    }

    private fun drawNotifs(c: Canvas, cy: Float, colors: IntArray) {
        if (notifIcons.isEmpty()) return
        val size = 16f
        val gap = 12f
        val total = notifIcons.size * size + (notifIcons.size - 1) * gap
        var x = (W - total) / 2f
        notifIcons.forEachIndexed { i, d ->
            d.setTint(colors[i % colors.size])
            d.setBounds(0, 0, 64, 64)
            c.save()
            c.translate(x, cy - size / 2f)
            c.scale(size / 64f, size / 64f)
            d.draw(c)
            c.restore()
            x += size + gap
        }
    }

    // ---- мелкие фигуры

    private fun circle(c: Canvas, x: Float, y: Float, r: Float, col: Int) {
        fill.color = col; c.drawCircle(x, y, r, fill)
    }

    private fun rect(c: Canvas, l: Float, t: Float, w: Float, h: Float, col: Int) {
        fill.color = col; c.drawRect(l, t, l + w, t + h, fill)
    }

    private fun oval(c: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, col: Int) {
        fill.color = col; c.drawOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), fill)
    }

    private fun line(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, col: Int, w: Float) {
        stroke.color = col; stroke.strokeWidth = w; c.drawLine(x1, y1, x2, y2, stroke)
    }

    private fun poly(pts: FloatArray): Path = Path().apply {
        moveTo(pts[0], pts[1])
        var i = 2
        while (i < pts.size) { lineTo(pts[i], pts[i + 1]); i += 2 }
        close()
    }

    private fun star(cx: Float, top: Float, k: Float = 1f): Path {
        // пятиконечная звезда по макету: вершина (cx, top), высота ≈ 54·k
        val p = floatArrayOf(0f, 0f, 8f, 20f, 30f, 20f, 12f, 33f, 19f, 54f, 0f, 41f, -19f, 54f, -12f, 33f, -30f, 20f, -8f, 20f)
        for (i in p.indices) p[i] = if (i % 2 == 0) cx + p[i] * k else top + p[i] * k
        return poly(p)
    }

    private fun alpha(col: Int, a: Float) = Color.argb((a * 255).toInt(), Color.red(col), Color.green(col), Color.blue(col))

    // ================================================================ 1. Ёлочные игрушки

    private fun drawToys(c: Canvas) {
        val gold = Color.parseColor("#E0B04A")
        val red = Color.parseColor("#C4302B")
        val oswald = font(context, "oswald.ttf", 200)
        val oswaldR = font(context, "oswald.ttf", 400)

        // ветка с игрушками
        path.reset(); path.moveTo(0f, 6f); path.quadTo(195f, 40f, 390f, 6f)
        stroke.color = Color.parseColor("#2F5A33"); stroke.strokeWidth = 7f; c.drawPath(path, stroke)
        path.reset(); path.moveTo(0f, 10f); path.quadTo(195f, 44f, 390f, 10f)
        stroke.color = Color.parseColor("#1D3A20"); stroke.strokeWidth = 3f; c.drawPath(path, stroke)
        val thread = Color.parseColor("#555555")
        line(c, 42f, 16f, 42f, 70f, thread, 1f)
        line(c, 102f, 26f, 102f, 118f, thread, 1f)
        line(c, 160f, 34f, 160f, 60f, thread, 1f)
        line(c, 230f, 33f, 230f, 82f, thread, 1f)
        line(c, 292f, 26f, 292f, 96f, thread, 1f)
        line(c, 352f, 16f, 352f, 56f, thread, 1f)
        // красный шар
        circle(c, 42f, 86f, 17f, Color.parseColor("#B3261E"))
        rect(c, 37f, 66f, 10f, 6f, Color.parseColor("#C9A24A"))
        path.reset(); path.moveTo(30f, 82f); path.rQuadTo(12f, -10f, 24f, 0f)
        stroke.color = alpha(Color.parseColor("#F0D9A0"), 0.8f); stroke.strokeWidth = 1.5f; c.drawPath(path, stroke)
        oval(c, 36f, 80f, 4f, 3f, alpha(Color.WHITE, 0.35f))
        // сосулька
        fill.color = Color.parseColor("#7FB6C9"); c.drawPath(poly(floatArrayOf(96f, 118f, 108f, 118f, 102f, 188f)), fill)
        line(c, 99f, 122f, 102f, 174f, Color.parseColor("#D9F0F7"), 1.2f)
        // шишка
        path.reset(); path.moveTo(160f, 62f)
        path.rCubicTo(-14f, 10f, -14f, 44f, 0f, 56f)
        path.rCubicTo(14f, -12f, 14f, -46f, 0f, -56f)
        path.close()
        fill.color = Color.parseColor("#8A5A2B"); c.drawPath(path, fill)
        val cg = Color.parseColor("#C9A24A")
        line(c, 150f, 74f, 170f, 74f, cg, 1.4f); line(c, 148f, 86f, 172f, 86f, cg, 1.4f)
        line(c, 149f, 98f, 171f, 98f, cg, 1.4f); line(c, 152f, 110f, 168f, 110f, cg, 1.4f)
        // звезда
        val st = star(230f, 84f)
        fill.color = red; c.drawPath(st, fill)
        stroke.color = gold; stroke.strokeWidth = 1.5f; c.drawPath(st, stroke)
        // синий шар
        circle(c, 292f, 114f, 20f, Color.parseColor("#1F5F8B"))
        rect(c, 286f, 92f, 12f, 7f, cg)
        stroke.color = Color.parseColor("#E8E4DC"); stroke.strokeWidth = 1.2f
        stroke.pathEffect = DashPathEffect(floatArrayOf(2f, 3f), 0f)
        stroke.strokeCap = Paint.Cap.BUTT
        c.drawCircle(292f, 114f, 9f, stroke)
        stroke.pathEffect = null; stroke.strokeCap = Paint.Cap.ROUND
        oval(c, 285f, 106f, 5f, 3f, alpha(Color.WHITE, 0.3f))
        // золотой шар
        circle(c, 352f, 70f, 14f, cg)
        rect(c, 347f, 53f, 10f, 5f, Color.parseColor("#8F7A3A"))

        // часы и дата
        txt(c, timeText(), 195f, 365f, 112f, Color.parseColor("#E8E4DC"), oswald, -2f)
        txtFitBat(c, dateLine("EE · d MMMM", " · ", true), 195f, 407f, 17f, Color.parseColor("#9A9488"), oswaldR, 2f, 340f)
        drawNotifs(c, 436f, intArrayOf(gold, Color.parseColor("#7FB6C9"), red))

        // поздравление и отсчёт
        val today = LocalDate.now()
        val sub = when {
            today.monthValue == 12 && today.dayOfMonth == 31 -> "СЕГОДНЯ В ПОЛНОЧЬ!"
            today.monthValue == 1 && today.dayOfMonth <= 2 -> "${today.year} НАСТУПИЛ!"
            today.monthValue == 1 && today.dayOfMonth <= 13 ->
                "ДО СТАРОГО НОВОГО ГОДА " + days(ChronoUnit.DAYS.between(today, LocalDate.of(today.year, 1, 14))).uppercase(ru)
            today.monthValue == 1 && today.dayOfMonth == 14 -> "СТАРЫЙ НОВЫЙ ГОД"
            else -> "ОСТАЛОСЬ " + days(ChronoUnit.DAYS.between(today, LocalDate.of(today.year + 1, 1, 1))).uppercase(ru)
        }
        txt(c, "С Новым годом!", 195f, 520f, 40f, red, font(context, "lobster.ttf"))
        txtFit(c, sub, 195f, 547f, 15f, gold, oswaldR, 3f, 340f)

        // прогноз и мысль дня
        if (hours.isNotEmpty()) ForecastDraw.grid(c, hours, 195f, 570f, Color.parseColor("#E8E4DC"), Color.parseColor("#8A8478"), oswaldR)
        drawQuote(c, oswald, Color.parseColor("#C8C2B6"), Color.parseColor("#6F6A5E"), oswaldR,
            18f, 310f, if (hours.isEmpty()) 175f else 100f, anchorBottom = 752f)

        // гирлянда «огоньки» внизу
        c.save(); c.translate(0f, 784f)
        path.reset(); path.moveTo(-10f, 20f); path.quadTo(100f, 50f, 195f, 22f); path.quadTo(290f, -6f, 400f, 24f)
        stroke.color = Color.parseColor("#333333"); stroke.strokeWidth = 1.2f; c.drawPath(path, stroke)
        val bulbs = intArrayOf(red, gold, Color.parseColor("#2E8B57"), Color.parseColor("#1F6FB2"))
        val bx = floatArrayOf(20f, 62f, 104f, 146f, 188f, 230f, 272f, 314f, 356f)
        val by = floatArrayOf(27f, 36f, 40f, 35f, 25f, 20f, 22f, 27f, 27f)
        for (i in bx.indices) oval(c, bx[i], by[i], 4f, 7f, bulbs[i % 4])
        c.restore()
    }

    // ================================================================ 2. Рождественский рынок

    private fun drawMarket(c: Canvas) {
        val cream = Color.parseColor("#EFE6D2")
        val gold = Color.parseColor("#E6B867")
        val dim = Color.parseColor("#8C8067")
        val corm = font(context, "cormorantgaramond.ttf", 300)
        val cormM = font(context, "cormorantgaramond.ttf", 500)
        val cormI = font(context, "cormorantgaramond-italic.ttf", 400)

        // звезда‑фонарь сверху
        c.save(); c.translate(155f, 0f)
        line(c, 40f, 0f, 40f, 56f, Color.parseColor("#4A4234"), 1f)
        val rays = listOf(
            floatArrayOf(40f, 58f, 46f, 80f, 40f, 86f, 34f, 80f), floatArrayOf(40f, 138f, 46f, 116f, 40f, 110f, 34f, 116f),
            floatArrayOf(0f, 98f, 22f, 92f, 28f, 98f, 22f, 104f), floatArrayOf(80f, 98f, 58f, 92f, 52f, 98f, 58f, 104f),
            floatArrayOf(12f, 70f, 30f, 82f, 32f, 90f, 24f, 88f), floatArrayOf(68f, 70f, 50f, 82f, 48f, 90f, 56f, 88f),
            floatArrayOf(12f, 126f, 30f, 114f, 32f, 106f, 24f, 108f), floatArrayOf(68f, 126f, 50f, 114f, 48f, 106f, 56f, 108f),
        )
        rays.forEach {
            val pth = poly(it)
            fill.color = Color.parseColor("#F3D27A"); c.drawPath(pth, fill)
            stroke.color = Color.parseColor("#B8862E"); stroke.strokeWidth = 1f; c.drawPath(pth, stroke)
        }
        circle(c, 40f, 98f, 12f, Color.parseColor("#FFE7A6"))
        c.restore()

        txt(c, timeText(), 195f, 252f, 104f, cream, corm)
        txtFitBat(c, dateLine("EEEE, d MMMM", " · ", false), 195f, 296f, 20f, Color.parseColor("#B5A888"), cormI, 0f, 340f)
        drawNotifs(c, 320f, intArrayOf(gold, Color.parseColor("#C94A4A"), cream))

        // адвентский венок
        val today = LocalDate.now()
        val xmas = LocalDate.of(if (today.monthValue == 1) today.year - 1 else today.year, 12, 25)
        val advent4 = xmas.minusDays(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        val advent1 = advent4.minusWeeks(3)
        val season = (today.monthValue == 12 && today.dayOfMonth >= 25) || (today.monthValue == 1 && today.dayOfMonth <= 6)
        val lit = if (season) 4 else (0..3).count { !advent1.plusWeeks(it.toLong()).isAfter(today) }
        val heights = floatArrayOf(34f, 30f, 26f, 38f)
        var x = 142f
        val base = 404f
        for (i in 0..3) {
            val col = if (i < lit) Color.parseColor("#7A1F2B") else Color.parseColor("#4A1520")
            fill.color = col
            c.drawRoundRect(RectF(x, base - heights[i], x + 10f, base), 2f, 2f, fill)
            if (i < lit) {
                path.reset()
                val fy = base - heights[i] - 15f
                path.moveTo(x + 5f, fy)
                path.cubicTo(x + 9f, fy + 6f, x + 8f, fy + 11f, x + 5f, fy + 12f)
                path.cubicTo(x + 2f, fy + 11f, x + 1f, fy + 6f, x + 5f, fy)
                path.close()
                fill.color = Color.parseColor("#FFC861"); c.drawPath(path, fill)
            }
            x += 32f
        }
        fill.color = Color.parseColor("#23452A")
        c.drawRoundRect(RectF(120f, 402f, 270f, 408f), 3f, 3f, fill)

        val toXmas = ChronoUnit.DAYS.between(today, xmas)
        val sub = when {
            today.monthValue == 12 && today.dayOfMonth == 24 -> "СОЧЕЛЬНИК"
            today.monthValue == 12 && today.dayOfMonth == 25 -> "ПЕРВЫЙ ДЕНЬ РОЖДЕСТВА"
            today.monthValue == 12 && today.dayOfMonth == 26 -> "ВТОРОЙ ДЕНЬ РОЖДЕСТВА"
            season -> "РОЖДЕСТВЕНСКИЕ ДНИ"
            lit > 0 -> "$lit-Й АДВЕНТ · ДО РОЖДЕСТВА " + days(toXmas).uppercase(ru)
            else -> "ДО РОЖДЕСТВА " + days(toXmas).uppercase(ru)
        }
        txtFit(c, sub, 195f, 432f, 14f, dim, cormM, 2f, 340f)
        txtFit(c, "Счастливого Рождества", 195f, 482f, 38f, gold, font(context, "marckscript.ttf"), 0f, 350f)
        txtFit(c, "Vrolijk Kerstfeest · Frohe Weihnachten · Joyeux Noël", 195f, 506f, 15f, dim, cormI, 0f, 340f)

        if (hours.isNotEmpty()) ForecastDraw.grid(c, hours, 195f, 522f, cream, dim, cormM)
        drawQuote(c, cormI, Color.parseColor("#CFC4A8"), Color.parseColor("#6E6450"), cormM,
            18f, 300f, if (hours.isEmpty()) 165f else 92f, top = if (hours.isEmpty()) 530f else 604f)

        // домики рынка и кирха
        c.save(); c.translate(0f, 704f)
        val houses = listOf(
            floatArrayOf(0f, 140f, 0f, 96f, 24f, 78f, 48f, 96f, 48f, 140f),
            floatArrayOf(52f, 140f, 52f, 88f, 82f, 66f, 112f, 88f, 112f, 140f),
            floatArrayOf(150f, 140f, 150f, 70f, 166f, 70f, 166f, 30f, 176f, 8f, 186f, 30f, 186f, 70f, 202f, 70f, 202f, 140f),
            floatArrayOf(232f, 140f, 232f, 90f, 262f, 68f, 292f, 90f, 292f, 140f),
            floatArrayOf(298f, 140f, 298f, 100f, 322f, 82f, 346f, 100f, 346f, 140f),
            floatArrayOf(350f, 140f, 350f, 92f, 372f, 76f, 394f, 92f, 394f, 140f),
        )
        houses.forEach {
            val pth = poly(it)
            fill.color = Color.parseColor("#14110C"); c.drawPath(pth, fill)
            stroke.color = Color.parseColor("#3A3226"); stroke.strokeWidth = 1f; c.drawPath(pth, stroke)
        }
        val win = alpha(Color.parseColor("#E6A94A"), 0.85f)
        rect(c, 18f, 106f, 12f, 9f, win); rect(c, 66f, 100f, 12f, 10f, win); rect(c, 86f, 100f, 12f, 10f, win)
        circle(c, 176f, 48f, 4f, win); rect(c, 170f, 96f, 12f, 16f, win)
        rect(c, 246f, 102f, 10f, 9f, win); rect(c, 268f, 102f, 10f, 9f, win)
        rect(c, 315f, 110f, 12f, 9f, win); rect(c, 364f, 104f, 12f, 9f, win)
        path.reset(); path.moveTo(0f, 74f)
        path.quadTo(60f, 90f, 120f, 76f); path.quadTo(180f, 62f, 240f, 78f); path.quadTo(300f, 94f, 390f, 72f)
        stroke.color = Color.parseColor("#3A3226"); stroke.strokeWidth = 0.8f; c.drawPath(path, stroke)
        val lx = floatArrayOf(20f, 60f, 100f, 140f, 220f, 260f, 300f, 340f, 380f)
        val ly = floatArrayOf(80f, 86f, 80f, 76f, 79f, 78f, 76f, 74f, 72f)
        for (i in lx.indices) circle(c, lx[i], ly[i], 1.6f, Color.parseColor("#FFD27A"))
        c.restore()
    }

    // ================================================================ 3. Два праздника

    private fun drawTwo(c: Canvas) {
        val ink = Color.parseColor("#E6E1D6")
        val gold = Color.parseColor("#D4A64A")
        val red = Color.parseColor("#C4302B")
        val green = Color.parseColor("#9AB89F")
        val dim = Color.parseColor("#8E887C")
        val narrow = font(context, "ptsansnarrow.ttf")
        val unb = font(context, "unbounded.ttf", 300)
        val unbM = font(context, "unbounded.ttf", 500)

        // ёлка из огоньков со звездой
        c.save(); c.translate(120f, 60f)
        fill.color = red; c.drawPath(star(75f, 2f, 0.7f), fill)
        val greenDot = Color.parseColor("#3F7A4A")
        val goldSet = setOf(1 to 0, 3 to 3, 4 to 1, 6 to 5, 7 to 2)
        val redSet = setOf(2 to 1, 5 to 2, 5 to 4, 7 to 4)
        for (row in 0..7) {
            for (k in 0..row) {
                val cx = 75f - 7f * row + 14f * k
                val cy = 52f + 13f * row
                when (row to k) {
                    in goldSet -> circle(c, cx, cy, 2.8f, gold)
                    in redSet -> circle(c, cx, cy, 2.8f, red)
                    else -> circle(c, cx, cy, 2.4f, greenDot)
                }
            }
        }
        rect(c, 69f, 150f, 12f, 14f, Color.parseColor("#5A3D24"))
        path.reset(); path.moveTo(10f, 180f); path.rQuadTo(65f, -12f, 130f, 0f)
        stroke.color = Color.parseColor("#3A3A3A"); stroke.strokeWidth = 1f; c.drawPath(path, stroke)
        c.restore()

        txtFit(c, timeText(), 195f, 334f, 84f, ink, unb, 0f, 330f)
        txtFitBat(c, dateLine("EE, d MMMM", " · ", true), 195f, 370f, 17f, dim, narrow, 2f, 330f)
        drawNotifs(c, 394f, intArrayOf(gold, red, green))

        txt(c, "С Новым годом", 195f, 432f, 16f, ink, unbM)
        txt(c, "и Рождеством!", 195f, 456f, 16f, ink, unbM)

        // отсчёт до трёх праздников
        val today = LocalDate.now()
        fun next(m: Int, d: Int): LocalDate {
            val t = LocalDate.of(today.year, m, d)
            return if (t.isBefore(today)) t.plusYears(1) else t
        }
        val rows = listOf(
            Triple("Рождество · 25.12", next(12, 25), gold),
            Triple("Новый год · 01.01", next(1, 1), red),
            Triple("Рождество · 07.01", next(1, 7), green),
        ).sortedBy { it.second }
        var y = 500f
        rows.forEachIndexed { i, (label, date, col) ->
            val n = ChronoUnit.DAYS.between(today, date)
            txt(c, label, 36f, y, 17f, col, narrow, 0f, Paint.Align.LEFT)
            txt(c, if (n == 0L) "сегодня!" else days(n), 354f, y, 17f, if (n == 0L) col else dim, narrow, 0f, Paint.Align.RIGHT)
            if (i < rows.size - 1) line(c, 36f, y + 12f, 354f, y + 12f, Color.parseColor("#262626"), 1f)
            y += 39f
        }

        if (hours.isNotEmpty()) ForecastDraw.grid(c, hours, 195f, 602f, ink, dim, narrow)
        drawQuote(c, font(context, "ptsansnarrow.ttf"), Color.parseColor("#B8B2A4"), Color.parseColor("#6B665C"), narrow,
            17f, 310f, if (hours.isEmpty()) 190f else 112f, anchorBottom = 800f, skew = true)
    }

    // ================================================================ альбомная развёртка (844×390)

    private val LW = H
    private val LH = W

    /** Редкий снег: неподвижные точки, кроме прямоугольника с часами. */
    private fun snow(c: Canvas, l: Float, t: Float, r: Float, b: Float, col: Int) {
        val rnd = java.util.Random(2026)
        repeat(90) {
            val x = rnd.nextFloat() * LW
            val y = rnd.nextFloat() * LH
            val rad = 0.7f + rnd.nextFloat() * 1.2f
            if (x in l..r && y in t..b) return@repeat
            circle(c, x, y, rad, alpha(col, 0.25f + rnd.nextFloat() * 0.35f))
        }
    }

    /** Одна игрушка на нитке: [x] — нитка, [top] — где нитка начинается, [len] — длина нитки. */
    private fun toy(c: Canvas, kind: Int, x: Float, top: Float, len: Float) {
        val y = top + len
        line(c, x, top, x, y, Color.parseColor("#555555"), 1f)
        val cg = Color.parseColor("#C9A24A")
        when (kind) {
            0 -> {
                rect(c, x - 5f, y, 10f, 6f, cg)
                circle(c, x, y + 22f, 17f, Color.parseColor("#B3261E"))
                path.reset(); path.moveTo(x - 12f, y + 18f); path.rQuadTo(12f, -10f, 24f, 0f)
                stroke.color = alpha(Color.parseColor("#F0D9A0"), 0.8f); stroke.strokeWidth = 1.5f; c.drawPath(path, stroke)
                oval(c, x - 6f, y + 16f, 4f, 3f, alpha(Color.WHITE, 0.35f))
            }
            1 -> {
                fill.color = Color.parseColor("#7FB6C9"); c.drawPath(poly(floatArrayOf(x - 6f, y, x + 6f, y, x, y + 62f)), fill)
                line(c, x - 3f, y + 4f, x, y + 48f, Color.parseColor("#D9F0F7"), 1.2f)
            }
            2 -> {
                path.reset(); path.moveTo(x, y)
                path.rCubicTo(-14f, 10f, -14f, 44f, 0f, 56f)
                path.rCubicTo(14f, -12f, 14f, -46f, 0f, -56f)
                path.close()
                fill.color = Color.parseColor("#8A5A2B"); c.drawPath(path, fill)
                line(c, x - 10f, y + 12f, x + 10f, y + 12f, cg, 1.4f); line(c, x - 12f, y + 24f, x + 12f, y + 24f, cg, 1.4f)
                line(c, x - 11f, y + 36f, x + 11f, y + 36f, cg, 1.4f); line(c, x - 8f, y + 48f, x + 8f, y + 48f, cg, 1.4f)
            }
            3 -> {
                val st = star(x, y, 0.85f)
                fill.color = Color.parseColor("#C4302B"); c.drawPath(st, fill)
                stroke.color = Color.parseColor("#E0B04A"); stroke.strokeWidth = 1.5f; c.drawPath(st, stroke)
            }
            4 -> {
                rect(c, x - 6f, y, 12f, 7f, cg)
                circle(c, x, y + 26f, 20f, Color.parseColor("#1F5F8B"))
                stroke.color = Color.parseColor("#E8E4DC"); stroke.strokeWidth = 1.2f
                stroke.pathEffect = DashPathEffect(floatArrayOf(2f, 3f), 0f); stroke.strokeCap = Paint.Cap.BUTT
                c.drawCircle(x, y + 26f, 9f, stroke)
                stroke.pathEffect = null; stroke.strokeCap = Paint.Cap.ROUND
                oval(c, x - 7f, y + 18f, 5f, 3f, alpha(Color.WHITE, 0.3f))
            }
            5 -> {
                rect(c, x - 5f, y, 10f, 5f, Color.parseColor("#8F7A3A"))
                circle(c, x, y + 18f, 14f, cg)
                oval(c, x - 5f, y + 13f, 4f, 2.5f, alpha(Color.WHITE, 0.3f))
            }
            else -> {
                rect(c, x - 5f, y, 10f, 5f, cg)
                circle(c, x, y + 19f, 15f, Color.parseColor("#2E7D4F"))
                stroke.color = alpha(Color.parseColor("#F0D9A0"), 0.7f); stroke.strokeWidth = 1.2f
                c.drawLine(x - 15f, y + 19f, x + 15f, y + 19f, stroke)
                oval(c, x - 5f, y + 13f, 4f, 2.5f, alpha(Color.WHITE, 0.3f))
            }
        }
    }

    private fun countdownToys(today: LocalDate): String = when {
        today.monthValue == 12 && today.dayOfMonth == 31 -> "СЕГОДНЯ В ПОЛНОЧЬ!"
        today.monthValue == 1 && today.dayOfMonth <= 2 -> "${today.year} НАСТУПИЛ!"
        today.monthValue == 1 && today.dayOfMonth <= 13 ->
            "ДО СТАРОГО НОВОГО ГОДА " + days(ChronoUnit.DAYS.between(today, LocalDate.of(today.year, 1, 14))).uppercase(ru)
        today.monthValue == 1 && today.dayOfMonth == 14 -> "СТАРЫЙ НОВЫЙ ГОД"
        else -> "ОСТАЛОСЬ " + days(ChronoUnit.DAYS.between(today, LocalDate.of(today.year + 1, 1, 1))).uppercase(ru)
    }

    private fun drawToysL(c: Canvas) {
        val gold = Color.parseColor("#E0B04A")
        val red = Color.parseColor("#C4302B")
        val oswald = font(context, "oswald.ttf", 200)
        val oswaldR = font(context, "oswald.ttf", 400)
        snow(c, 150f, 100f, 694f, 360f, Color.parseColor("#8A8578"))

        // еловая ветка через весь верх
        path.reset(); path.moveTo(0f, 6f); path.quadTo(422f, 46f, 844f, 6f)
        stroke.color = Color.parseColor("#2F5A33"); stroke.strokeWidth = 8f; c.drawPath(path, stroke)
        path.reset(); path.moveTo(0f, 11f); path.quadTo(422f, 51f, 844f, 11f)
        stroke.color = Color.parseColor("#1D3A20"); stroke.strokeWidth = 3f; c.drawPath(path, stroke)
        // хвоинки
        stroke.color = Color.parseColor("#2F5A33"); stroke.strokeWidth = 1.6f
        var nx = 8f
        while (nx < 844f) {
            val t = nx / 844f
            val ny = 6f + 80f * t * (1 - t)
            c.drawLine(nx, ny, nx - 6f, ny + 9f, stroke)
            c.drawLine(nx + 5f, ny, nx + 11f, ny + 8f, stroke)
            nx += 14f
        }
        val kinds = intArrayOf(0, 3, 1, 5, 2, 4, 6, 3, 0, 1, 5, 4, 2)
        val lens = floatArrayOf(40f, 22f, 34f, 18f, 14f, 10f, 12f, 10f, 14f, 18f, 30f, 24f, 40f)
        for (i in kinds.indices) {
            val x = 36f + i * 64f
            val t = x / 844f
            val top = 10f + 80f * t * (1 - t)
            toy(c, kinds[i], x, top, lens[i])
        }

        // часы на весь экран
        txtFit(c, timeText(), 422f, 258f, 176f, Color.parseColor("#E8E4DC"), oswald, -3f, 640f)
        txtFitBat(c, dateLine("EE · d MMMM", " · ", true), 422f, 292f, 17f, Color.parseColor("#9A9488"), oswaldR, 2f, 600f)
        txt(c, "С Новым годом!", 422f, 330f, 30f, red, font(context, "lobster.ttf"))
        txtFit(c, countdownToys(LocalDate.now()), 422f, 350f, 13f, gold, oswaldR, 3f, 600f)

        ForecastDraw.grid(c, hours, 764f, 168f, Color.parseColor("#E8E4DC"), Color.parseColor("#8A8478"), oswaldR)

        // гирлянда «огоньки» внизу
        c.save(); c.translate(0f, 358f)
        path.reset(); path.moveTo(-10f, 14f)
        var px = -10f
        var up = true
        while (px < 854f) { path.quadTo(px + 50f, if (up) 30f else -2f, px + 100f, 14f); px += 100f; up = !up }
        stroke.color = Color.parseColor("#333333"); stroke.strokeWidth = 1.2f; c.drawPath(path, stroke)
        val bulbs = intArrayOf(red, gold, Color.parseColor("#2E8B57"), Color.parseColor("#1F6FB2"))
        var bx = 20f
        var k = 0
        while (bx < 844f) {
            val seg = ((bx + 10f) / 100f).toInt()
            val f = ((bx + 10f) % 100f) / 100f
            val ctrl = if (seg % 2 == 0) 30f else -2f
            val by = (1 - f) * (1 - f) * 14f + 2 * f * (1 - f) * ctrl + f * f * 14f
            oval(c, bx, by + 7f, 4f, 7f, bulbs[k % 4])
            bx += 42f; k++
        }
        c.restore()
    }

    private fun herrnhut(c: Canvas, cx: Float, stringLen: Float, k: Float) {
        line(c, cx, 0f, cx, stringLen, Color.parseColor("#4A4234"), 1f)
        c.save()
        c.translate(cx - 40f * k, stringLen - 58f * k)
        c.scale(k, k)
        val rays = listOf(
            floatArrayOf(40f, 58f, 46f, 80f, 40f, 86f, 34f, 80f), floatArrayOf(40f, 138f, 46f, 116f, 40f, 110f, 34f, 116f),
            floatArrayOf(0f, 98f, 22f, 92f, 28f, 98f, 22f, 104f), floatArrayOf(80f, 98f, 58f, 92f, 52f, 98f, 58f, 104f),
            floatArrayOf(12f, 70f, 30f, 82f, 32f, 90f, 24f, 88f), floatArrayOf(68f, 70f, 50f, 82f, 48f, 90f, 56f, 88f),
            floatArrayOf(12f, 126f, 30f, 114f, 32f, 106f, 24f, 108f), floatArrayOf(68f, 126f, 50f, 114f, 48f, 106f, 56f, 108f),
        )
        rays.forEach {
            val pth = poly(it)
            fill.color = Color.parseColor("#F3D27A"); c.drawPath(pth, fill)
            stroke.color = Color.parseColor("#B8862E"); stroke.strokeWidth = 1f; c.drawPath(pth, stroke)
        }
        circle(c, 40f, 98f, 12f, Color.parseColor("#FFE7A6"))
        c.restore()
    }

    private fun drawMarketL(c: Canvas) {
        val cream = Color.parseColor("#EFE6D2")
        val gold = Color.parseColor("#E6B867")
        val dim = Color.parseColor("#8C8067")
        val corm = font(context, "cormorantgaramond.ttf", 300)
        val cormM = font(context, "cormorantgaramond.ttf", 500)
        val cormI = font(context, "cormorantgaramond-italic.ttf", 400)
        snow(c, 170f, 40f, 674f, 300f, Color.parseColor("#8C8067"))

        // гирлянда лампочек поверху
        path.reset(); path.moveTo(0f, 10f); path.quadTo(211f, 40f, 422f, 14f); path.quadTo(633f, -12f, 844f, 18f)
        stroke.color = Color.parseColor("#3A3226"); stroke.strokeWidth = 0.9f; c.drawPath(path, stroke)
        var gx = 14f
        while (gx < 844f) {
            val y = if (gx < 422f) {
                val t = gx / 422f; (1 - t) * (1 - t) * 10f + 2 * t * (1 - t) * 40f + t * t * 14f
            } else {
                val t = (gx - 422f) / 422f; (1 - t) * (1 - t) * 14f + 2 * t * (1 - t) * -12f + t * t * 18f
            }
            circle(c, gx, y + 2f, 2f, Color.parseColor("#FFD27A"))
            gx += 30f
        }
        // две звезды‑фонаря по краям
        herrnhut(c, 82f, 120f, 0.9f)
        herrnhut(c, 762f, 96f, 0.75f)

        txtFit(c, timeText(), 422f, 196f, 176f, cream, corm, 0f, 520f)

        val today = LocalDate.now()
        val xmas = LocalDate.of(if (today.monthValue == 1) today.year - 1 else today.year, 12, 25)
        val advent4 = xmas.minusDays(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        val advent1 = advent4.minusWeeks(3)
        val season = (today.monthValue == 12 && today.dayOfMonth >= 25) || (today.monthValue == 1 && today.dayOfMonth <= 6)
        val lit = if (season) 4 else (0..3).count { !advent1.plusWeeks(it.toLong()).isAfter(today) }
        val toXmas = ChronoUnit.DAYS.between(today, xmas)
        val sub = when {
            today.monthValue == 12 && today.dayOfMonth == 24 -> "сочельник"
            today.monthValue == 12 && today.dayOfMonth == 25 -> "первый день Рождества"
            today.monthValue == 12 && today.dayOfMonth == 26 -> "второй день Рождества"
            season -> "рождественские дни"
            lit > 0 -> "$lit-й адвент · до Рождества " + days(toXmas)
            else -> "до Рождества " + days(toXmas)
        }
        txtFitBat(c, dateLine("EEEE, d MMMM", " · ", false) + "   ·   " + sub, 422f, 232f, 19f,
            Color.parseColor("#B5A888"), cormI, 0f, 640f)

        // адвентский венок в центре
        val heights = floatArrayOf(30f, 27f, 24f, 34f)
        var x = 375f
        val base = 286f
        for (i in 0..3) {
            fill.color = if (i < lit) Color.parseColor("#7A1F2B") else Color.parseColor("#4A1520")
            c.drawRoundRect(RectF(x, base - heights[i], x + 10f, base), 2f, 2f, fill)
            if (i < lit) {
                val fy = base - heights[i] - 15f
                path.reset(); path.moveTo(x + 5f, fy)
                path.cubicTo(x + 9f, fy + 6f, x + 8f, fy + 11f, x + 5f, fy + 12f)
                path.cubicTo(x + 2f, fy + 11f, x + 1f, fy + 6f, x + 5f, fy)
                path.close()
                fill.color = Color.parseColor("#FFC861"); c.drawPath(path, fill)
            }
            x += 26f
        }
        fill.color = Color.parseColor("#23452A")
        c.drawRoundRect(RectF(355f, 284f, 489f, 290f), 3f, 3f, fill)
        txtFit(c, "Счастливого Рождества", 190f, 282f, 28f, gold, font(context, "marckscript.ttf"), 0f, 300f)
        txtFit(c, "Vrolijk Kerstfeest · Frohe Weihnachten", 654f, 279f, 14f, dim, cormM, 1f, 300f)

        ForecastDraw.grid(c, hours, 754f, 170f, cream, dim, cormM)

        // домики рынка вдоль низа
        val houses = listOf(
            floatArrayOf(0f, 140f, 0f, 96f, 24f, 78f, 48f, 96f, 48f, 140f),
            floatArrayOf(52f, 140f, 52f, 88f, 82f, 66f, 112f, 88f, 112f, 140f),
            floatArrayOf(150f, 140f, 150f, 70f, 166f, 70f, 166f, 30f, 176f, 8f, 186f, 30f, 186f, 70f, 202f, 70f, 202f, 140f),
            floatArrayOf(232f, 140f, 232f, 90f, 262f, 68f, 292f, 90f, 292f, 140f),
            floatArrayOf(298f, 140f, 298f, 100f, 322f, 82f, 346f, 100f, 346f, 140f),
            floatArrayOf(350f, 140f, 350f, 92f, 372f, 76f, 394f, 92f, 394f, 140f),
        )
        val win = alpha(Color.parseColor("#E6A94A"), 0.85f)
        for (tile in 0..3) {
            c.save()
            c.translate(-60f + tile * 254f, 390f - 140f * 0.62f)
            c.scale(0.65f, 0.62f)
            houses.forEach {
                val pth = poly(it)
                fill.color = Color.parseColor("#14110C"); c.drawPath(pth, fill)
                stroke.color = Color.parseColor("#3A3226"); stroke.strokeWidth = 1.4f; c.drawPath(pth, stroke)
            }
            rect(c, 18f, 106f, 12f, 9f, win); rect(c, 66f, 100f, 12f, 10f, win); rect(c, 86f, 100f, 12f, 10f, win)
            circle(c, 176f, 48f, 4f, win); rect(c, 170f, 96f, 12f, 16f, win)
            rect(c, 246f, 102f, 10f, 9f, win); rect(c, 268f, 102f, 10f, 9f, win)
            rect(c, 315f, 110f, 12f, 9f, win); rect(c, 364f, 104f, 12f, 9f, win)
            c.restore()
        }
    }

    private fun dotTree(c: Canvas, x: Float, y: Float, k: Float) {
        val gold = Color.parseColor("#D4A64A")
        val red = Color.parseColor("#C4302B")
        c.save(); c.translate(x, y); c.scale(k, k)
        fill.color = red; c.drawPath(star(75f, 2f, 0.7f), fill)
        val goldSet = setOf(1 to 0, 3 to 3, 4 to 1, 6 to 5, 7 to 2)
        val redSet = setOf(2 to 1, 5 to 2, 5 to 4, 7 to 4)
        for (row in 0..7) for (kk in 0..row) {
            val cx = 75f - 7f * row + 14f * kk
            val cy = 52f + 13f * row
            when (row to kk) {
                in goldSet -> circle(c, cx, cy, 2.8f, gold)
                in redSet -> circle(c, cx, cy, 2.8f, red)
                else -> circle(c, cx, cy, 2.4f, Color.parseColor("#3F7A4A"))
            }
        }
        rect(c, 69f, 150f, 12f, 14f, Color.parseColor("#5A3D24"))
        c.restore()
    }

    private fun drawTwoL(c: Canvas) {
        val ink = Color.parseColor("#E6E1D6")
        val gold = Color.parseColor("#D4A64A")
        val red = Color.parseColor("#C4302B")
        val green = Color.parseColor("#9AB89F")
        val dim = Color.parseColor("#8E887C")
        val narrow = font(context, "ptsansnarrow.ttf")
        snow(c, 180f, 60f, 664f, 370f, Color.parseColor("#8E887C"))

        // две ёлки по бокам и сугроб
        dotTree(c, 14f, 92f, 1.15f)
        dotTree(c, 658f, 92f, 1.15f)
        stroke.color = Color.parseColor("#3A3A3A"); stroke.strokeWidth = 1f
        path.reset(); path.moveTo(20f, 300f); path.quadTo(100f, 286f, 180f, 300f); c.drawPath(path, stroke)
        path.reset(); path.moveTo(664f, 300f); path.quadTo(744f, 286f, 824f, 300f); c.drawPath(path, stroke)

        txtFit(c, timeText(), 422f, 212f, 128f, ink, font(context, "unbounded.ttf", 300), 0f, 450f)
        txtFitBat(c, dateLine("EE, d MMMM", " · ", true), 422f, 252f, 17f, dim, narrow, 2f, 440f)
        txtFit(c, "С Новым годом и Рождеством!", 422f, 292f, 15f, ink, font(context, "unbounded.ttf", 500), 0f, 440f)

        // отсчёт одной строкой
        val today = LocalDate.now()
        fun next(m: Int, d: Int): LocalDate {
            val t = LocalDate.of(today.year, m, d)
            return if (t.isBefore(today)) t.plusYears(1) else t
        }
        val parts = listOf(
            Triple("25.12", next(12, 25), gold), Triple("01.01", next(1, 1), red), Triple("07.01", next(1, 7), green),
        ).sortedBy { it.second }.map { (lbl, d, col) ->
            val n = ChronoUnit.DAYS.between(today, d)
            Pair("$lbl — " + if (n == 0L) "сегодня!" else days(n), col)
        }
        text.typeface = narrow; text.textSize = 17f; text.letterSpacing = 0f
        val sep = "     "
        val total = parts.sumOf { text.measureText(it.first).toDouble() }.toFloat() + text.measureText(sep) * (parts.size - 1)
        var x = 422f - total / 2f
        parts.forEachIndexed { i, (t, col) ->
            txt(c, t, x, 332f, 17f, col, narrow, 0f, Paint.Align.LEFT)
            text.typeface = narrow; text.textSize = 17f
            x += text.measureText(t) + if (i < parts.size - 1) text.measureText(sep) else 0f
        }
        ForecastDraw.row(c, hours, 422f, 370f, ink, dim, narrow, 15f)
    }

    // ================================================================ ночные города (крупный текст)

    private class Win(val x: Float, val y: Float, val w: Float, val h: Float, val color: Int)

    private val winCache = HashMap<String, List<Win>>()

    /** Окна домов: неподвижный узор, одинаковый каждый день. */
    private fun windows(key: String, seed: Long, rects: List<FloatArray>, base: Int, p: Double,
                        w: Float, h: Float, gx: Float, gy: Float): List<Win> = winCache.getOrPut(key) {
        val r = java.util.Random(seed)
        val extra = intArrayOf(Color.parseColor("#C4302B"), Color.parseColor("#7FE0A0"), Color.parseColor("#7FB6C9"))
        val out = ArrayList<Win>()
        for (b in rects) {
            var yy = b[1] + 10f
            while (yy + h < b[1] + b[3] - 4f) {
                var xx = b[0] + 6f
                while (xx + w < b[0] + b[2] - 4f) {
                    if (r.nextDouble() < p) {
                        val col = if (r.nextDouble() > 0.12) base else extra[r.nextInt(3)]
                        out.add(Win(xx, yy, w, h, alpha(col, 0.55f + r.nextFloat() * 0.4f)))
                    }
                    xx += gx
                }
                yy += gy
            }
        }
        out
    }

    private fun drawWins(c: Canvas, list: List<Win>) {
        list.forEach { fill.color = it.color; c.drawRect(it.x, it.y, it.x + it.w, it.y + it.h, fill) }
    }

    private fun bldg(c: Canvas, pts: FloatArray, body: Int, edge: Int) {
        val pth = poly(pts)
        fill.color = body; c.drawPath(pth, fill)
        stroke.color = edge; stroke.strokeWidth = 1f; c.drawPath(pth, stroke)
    }

    private fun snowField(c: Canvas, seed: Long, w: Float, h: Float, n: Int, col: Int, skip: RectF?) {
        val r = java.util.Random(seed)
        repeat(n) {
            val x = r.nextFloat() * w
            val y = r.nextFloat() * h
            val rad = 0.7f + r.nextFloat() * 1.1f
            val a = 0.25f + r.nextFloat() * 0.35f
            if (skip != null && skip.contains(x, y)) return@repeat
            circle(c, x, y, rad, alpha(col, a))
        }
    }

    private fun firework(c: Canvas, cx: Float, cy: Float, rad: Float, col: Int, n: Int) {
        stroke.color = alpha(col, 0.9f); stroke.strokeWidth = 1.4f
        for (i in 0 until n) {
            val a = 2 * Math.PI * i / n
            val cs = Math.cos(a).toFloat(); val sn = Math.sin(a).toFloat()
            c.drawLine(cx + cs * rad * 0.35f, cy + sn * rad * 0.35f, cx + cs * rad, cy + sn * rad, stroke)
            circle(c, cx + cs * rad, cy + sn * rad, 1.6f, col)
        }
    }

    // ---- силуэты в координатах макета 390×844, земля на y = 844

    private fun moscowGround(c: Canvas) {
        val body = Color.parseColor("#0D0C0B"); val edge = Color.parseColor("#2A2621")
        bldg(c, floatArrayOf(0f, 844f, 0f, 700f, 40f, 700f, 40f, 660f, 70f, 660f, 70f, 700f, 90f, 700f, 90f, 844f), body, edge)
        bldg(c, floatArrayOf(88f, 844f, 88f, 600f, 98f, 600f, 98f, 560f, 110f, 520f, 122f, 560f, 122f, 600f, 132f, 600f, 132f, 844f), body, edge)
        bldg(c, floatArrayOf(140f, 844f, 140f, 640f, 154f, 640f, 154f, 600f, 174f, 600f, 174f, 560f, 183f, 510f, 192f, 560f, 192f, 600f, 212f, 600f, 212f, 640f, 226f, 640f, 226f, 844f), body, edge)
        bldg(c, floatArrayOf(232f, 844f, 232f, 690f, 282f, 690f, 282f, 844f), body, edge)
        bldg(c, floatArrayOf(282f, 844f, 282f, 620f, 310f, 620f, 310f, 844f), body, edge)
        bldg(c, floatArrayOf(290f, 620f, 290f, 470f, 296f, 440f, 302f, 470f, 302f, 620f), body, edge)
        bldg(c, floatArrayOf(318f, 844f, 318f, 670f, 390f, 670f, 390f, 844f), body, edge)
        val red = Color.parseColor("#C4302B")
        fill.color = red
        c.drawPath(star(110f, 505f, 0.41f), fill)
        c.drawPath(star(183f, 494f, 0.41f), fill)
        circle(c, 296f, 520f, 2f, red); circle(c, 296f, 580f, 2f, red)
        drawWins(c, windows("moscow", 91, listOf(
            floatArrayOf(0f, 700f, 40f, 144f), floatArrayOf(40f, 660f, 30f, 184f), floatArrayOf(88f, 600f, 44f, 244f),
            floatArrayOf(140f, 640f, 86f, 204f), floatArrayOf(232f, 690f, 50f, 154f), floatArrayOf(318f, 670f, 72f, 174f),
        ), Color.parseColor("#E6A94A"), 0.45, 5f, 7f, 10f, 13f))
    }

    private fun dvorGround(c: Canvas) {
        val blocks = listOf(floatArrayOf(0f, 560f, 120f, 284f), floatArrayOf(140f, 600f, 110f, 244f), floatArrayOf(268f, 540f, 122f, 304f))
        blocks.forEach {
            fill.color = Color.parseColor("#0D0D0F"); c.drawRect(it[0], it[1], it[0] + it[2], it[1] + it[3], fill)
            stroke.color = Color.parseColor("#26262B"); stroke.strokeWidth = 1f; c.drawRect(it[0], it[1], it[0] + it[2], it[1] + it[3], stroke)
        }
        drawWins(c, windows("dvor", 101, blocks, Color.parseColor("#FFCF7A"), 0.5, 7f, 8f, 13f, 16f))
        // ёлка во дворе
        fill.color = Color.parseColor("#163A20"); c.drawPath(poly(floatArrayOf(150f, 780f, 194f, 670f, 238f, 780f)), fill)
        fill.color = Color.parseColor("#C4302B"); c.drawPath(star(194f, 654f, 0.41f), fill)
        val balls = listOf(184f to 700f, 204f to 712f, 176f to 730f, 214f to 744f, 190f to 756f, 168f to 766f, 222f to 770f)
        val bc = intArrayOf(Color.parseColor("#E0B04A"), Color.parseColor("#C4302B"), Color.parseColor("#7FB6C9"), Color.parseColor("#7FE0A0"))
        balls.forEachIndexed { i, (x, y) -> circle(c, x, y, 2.6f, bc[i % 4]) }
        rect(c, 0f, 790f, 390f, 54f, Color.parseColor("#121214"))
        line(c, 0f, 790f, 390f, 789f, Color.parseColor("#3A3A42"), 1f)
        line(c, 330f, 790f, 330f, 700f, Color.parseColor("#3A3A42"), 2f)
        circle(c, 330f, 698f, 6f, alpha(Color.parseColor("#FFCF7A"), 0.85f))
    }

    private var amsHouses: List<Pair<Path, FloatArray>>? = null

    private fun amsterdamGround(c: Canvas) {
        val houses = amsHouses ?: run {
            val r = java.util.Random(11)
            val list = ArrayList<Pair<Path, FloatArray>>()
            var x = 0f
            while (x < 390f) {
                val w = floatArrayOf(44f, 50f, 56f)[r.nextInt(3)]
                val h = 150f + r.nextInt(61)
                val y = 760f - h
                val pth = Path()
                pth.moveTo(x, 760f); pth.lineTo(x, y)
                when (r.nextInt(3)) {
                    0 -> { // трапы
                        pth.rLineTo(6f, 0f); pth.rLineTo(0f, -10f); pth.rLineTo(8f, 0f); pth.rLineTo(0f, -10f)
                        pth.rLineTo(w - 28f, 0f); pth.rLineTo(0f, 10f); pth.rLineTo(8f, 0f); pth.rLineTo(0f, 10f); pth.rLineTo(6f, 0f)
                    }
                    1 -> { // колокол
                        pth.quadTo(x + 4f, y - 26f, x + w / 2f, y - 34f); pth.quadTo(x + w - 4f, y - 26f, x + w, y)
                    }
                    else -> { // шейка
                        pth.rLineTo(10f, 0f); pth.rLineTo(6f, -12f); pth.rLineTo(0f, -14f); pth.rLineTo(w - 32f, 0f)
                        pth.rLineTo(0f, 14f); pth.rLineTo(6f, 12f); pth.rLineTo(10f, 0f)
                    }
                }
                pth.lineTo(x + w, 760f); pth.close()
                list.add(pth to floatArrayOf(x, y, w, h))
                x += w
            }
            amsHouses = list
            list
        }
        houses.forEach { (pth, _) ->
            fill.color = Color.parseColor("#0E0D0C"); c.drawPath(pth, fill)
            stroke.color = Color.parseColor("#2C2822"); stroke.strokeWidth = 1f; c.drawPath(pth, stroke)
        }
        drawWins(c, windows("ams", 111, houses.map { it.second }, Color.parseColor("#F0B95A"), 0.55, 8f, 11f, 14f, 22f))
        // гирлянда вдоль набережной
        for (i in 0..16) circle(c, i * 24f + 8f, 751f + if (i % 2 == 1) 3f else 0f, 1.8f, Color.parseColor("#FFD27A"))
        // канал и отражения
        rect(c, 0f, 760f, 390f, 84f, Color.parseColor("#05070A"))
        houses.forEachIndexed { i, (_, b) ->
            line(c, b[0] + b[2] / 2f - 8f, 772f + (i % 3) * 10f, b[0] + b[2] / 2f + 8f, 772f + (i % 3) * 10f, alpha(Color.parseColor("#F0B95A"), 0.35f), 2f)
        }
        // мостик с огоньками
        path.reset(); path.moveTo(120f, 760f); path.quadTo(195f, 720f, 270f, 760f)
        stroke.color = Color.parseColor("#3A3226"); stroke.strokeWidth = 3f; c.drawPath(path, stroke)
        for (i in 0..10) {
            val x = 130f + i * 14f
            val t = (x - 120f) / 150f
            val y = (1 - t) * (1 - t) * 760f + 2 * t * (1 - t) * 720f + t * t * 760f
            circle(c, x, y - 3f, 1.6f, Color.parseColor("#FFD27A"))
        }
    }

    private fun molen(c: Canvas, x: Float, base: Float, k: Float, ang: Float, lit: Boolean) {
        c.save(); c.translate(x, base); c.scale(k, k)
        bldg(c, floatArrayOf(-22f, 0f, -14f, -120f, 14f, -120f, 22f, 0f), Color.parseColor("#0F0E0D"), Color.parseColor("#3A3530"))
        path.reset(); path.moveTo(-18f, -120f); path.quadTo(0f, -146f, 18f, -120f); path.close()
        fill.color = Color.parseColor("#0F0E0D"); c.drawPath(path, fill)
        stroke.color = Color.parseColor("#3A3530"); stroke.strokeWidth = 1.2f; c.drawPath(path, stroke)
        rect(c, -30f, -52f, 60f, 5f, Color.parseColor("#2A2621"))
        if (lit) {
            rect(c, -5f, -95f, 8f, 11f, Color.parseColor("#F0B95A"))
            rect(c, -6f, -20f, 12f, 20f, alpha(Color.parseColor("#F0B95A"), 0.8f))
        }
        c.save(); c.translate(0f, -128f); c.rotate(ang)
        for (i in 0..3) {
            c.save(); c.rotate(i * 90f)
            line(c, 0f, 0f, 0f, -96f, Color.parseColor("#5A5246"), 2.5f)
            stroke.color = Color.parseColor("#5A5246"); stroke.strokeWidth = 1f
            c.drawRect(1f, -92f, 15f, -18f, stroke)
            for (j in 1..6) line(c, 1f, -92f + j * 12f, 15f, -92f + j * 12f, Color.parseColor("#4A4338"), 0.7f)
            c.restore()
        }
        circle(c, 0f, 0f, 4f, Color.parseColor("#3A3530"))
        c.restore()
        c.restore()
    }

    private fun molensGround(c: Canvas) {
        path.reset(); path.moveTo(0f, 700f)
        path.quadTo(100f, 680f, 200f, 694f); path.quadTo(300f, 708f, 390f, 688f)
        path.lineTo(390f, 844f); path.lineTo(0f, 844f); path.close()
        fill.color = Color.parseColor("#0B0C0E"); c.drawPath(path, fill)
        path.reset(); path.moveTo(0f, 700f); path.quadTo(100f, 680f, 200f, 694f); path.quadTo(300f, 708f, 390f, 688f)
        stroke.color = alpha(Color.parseColor("#CFD6E0"), 0.6f); stroke.strokeWidth = 1.6f; c.drawPath(path, stroke)
        molen(c, 90f, 700f, 1f, 20f, true)
        molen(c, 260f, 694f, 0.8f, 55f, true)
        molen(c, 360f, 690f, 0.5f, 5f, false)
        rect(c, 0f, 760f, 390f, 84f, Color.parseColor("#05070A"))
        line(c, 80f, 776f, 100f, 776f, alpha(Color.parseColor("#F0B95A"), 0.3f), 2f)
        line(c, 250f, 784f, 268f, 784f, alpha(Color.parseColor("#F0B95A"), 0.3f), 2f)
    }

    // ---- тексты

    private fun daysNl(n: Long) = if (n == 1L) "nog 1 dag" else "nog $n dagen"

    private fun ruCountdown(t: LocalDate): String = when {
        t.monthValue == 12 && t.dayOfMonth == 31 -> "сегодня в полночь!"
        t.monthValue == 1 && t.dayOfMonth <= 2 -> "${t.year} наступил!"
        t.monthValue == 1 && t.dayOfMonth <= 13 -> "до Старого Нового года " + days(ChronoUnit.DAYS.between(t, LocalDate.of(t.year, 1, 14)))
        t.monthValue == 1 && t.dayOfMonth == 14 -> "Старый Новый год"
        else -> "осталось " + days(ChronoUnit.DAYS.between(t, LocalDate.of(t.year + 1, 1, 1)))
    }

    /** Поздравление (нидерл.), перевод и строка отсчёта. */
    private fun nlTexts(t: LocalDate, xmasGreet: String): Triple<String, String, String> {
        val m = t.monthValue; val d = t.dayOfMonth
        val newYear = Triple("Gelukkig Nieuwjaar!", "С Новым годом!", "")
        return when {
            m == 12 && d == 24 -> Triple(xmasGreet, "Счастливого Рождества", "Kerstavond")
            m == 12 && d == 25 -> Triple(xmasGreet, "Счастливого Рождества", "Eerste Kerstdag")
            m == 12 && d == 26 -> Triple(xmasGreet, "Счастливого Рождества", "Tweede Kerstdag")
            m == 12 && d in 27..30 -> newYear.copy(third = daysNl(ChronoUnit.DAYS.between(t, LocalDate.of(t.year + 1, 1, 1))) + " tot Nieuwjaar")
            m == 12 && d == 31 -> newYear.copy(third = "Oudejaarsavond")
            m == 1 && d == 1 -> newYear.copy(third = "Nieuwjaarsdag")
            m == 1 && d <= 14 -> newYear.copy(third = "het jaar ${t.year}")
            else -> {
                val x = LocalDate.of(t.year, 12, 25)
                Triple(xmasGreet, "Счастливого Рождества", daysNl(ChronoUnit.DAYS.between(t, x)) + " tot Kerst")
            }
        }
    }

    private fun nlWeather(code: Int): String = when (code) {
        0 -> "helder"; 1 -> "licht bewolkt"; 2 -> "half bewolkt"; 3 -> "bewolkt"
        45, 48 -> "mist"
        51, 53, 55, 56, 57 -> "motregen"
        61, 63, 65, 66, 67, 80, 81, 82 -> "regen"
        71, 73, 75, 77, 85, 86 -> "sneeuw"
        95, 96, 99 -> "onweer"
        else -> ""
    }

    private fun infoLine(nl: Boolean): String {
        val parts = ArrayList<String>()
        weatherNow?.let { parts.add((Weather.temp(it) + " " + if (nl) nlWeather(it.code) else Weather.describe(it.code)).trim()) }
        return parts.joinToString("   ")
    }

    private class CityStyle(
        val clock: Typeface, val clockSize: Float, val clockCol: Int,
        val body: Typeface, val dateCol: Int, val infoCol: Int,
        val greetTf: Typeface, val greetCol: Int, val subCol: Int, val nl: Boolean,
    )

    private fun cityStyle(d: String): CityStyle {
        val narrow = font(context, "ptsansnarrow.ttf")
        val marck = font(context, "marckscript.ttf")
        return when (d) {
            "xmas_moscow" -> CityStyle(font(context, "russoone.ttf"), 112f, Color.parseColor("#E0B04A"), narrow,
                Color.parseColor("#C9BFA8"), Color.parseColor("#9A9282"), font(context, "lobster.ttf"), Color.parseColor("#C4302B"), Color.parseColor("#E0B04A"), false)
            "xmas_dvor" -> CityStyle(font(context, "oswald.ttf", 300), 130f, Color.parseColor("#ECE6DA"), narrow,
                Color.parseColor("#C9BFA8"), Color.parseColor("#9A9282"), font(context, "lobster.ttf"), Color.parseColor("#E0B04A"), Color.parseColor("#FFCF7A"), false)
            "xmas_amsterdam" -> CityStyle(font(context, "cormorantgaramond.ttf", 600), 128f, Color.parseColor("#F1E9D8"), font(context, "cormorantgaramond.ttf", 500),
                Color.parseColor("#D8CDB2"), Color.parseColor("#B5A888"), marck, Color.parseColor("#E6B867"), Color.parseColor("#D8CDB2"), true)
            else -> CityStyle(font(context, "oswald.ttf", 300), 124f, Color.parseColor("#EEF1F5"), font(context, "nunito.ttf", 400),
                Color.parseColor("#D7DDE6"), Color.parseColor("#9AA3B0"), marck, Color.parseColor("#F0B95A"), Color.parseColor("#CFD6E0"), true)
        }
    }

    private fun cityGround(c: Canvas, d: String) = when (d) {
        "xmas_moscow" -> moscowGround(c)
        "xmas_dvor" -> dvorGround(c)
        "xmas_amsterdam" -> amsterdamGround(c)
        else -> molensGround(c)
    }

    private fun drawCity(c: Canvas, d: String, land: Boolean) {
        val st = cityStyle(d)
        val today = LocalDate.now()
        val nlLoc = Locale("nl")
        val dateNl = java.text.SimpleDateFormat("EEEE d MMMM", nlLoc).format(java.util.Date())
        val dateRu = java.text.SimpleDateFormat("EEEE, d MMMM", ru).format(java.util.Date())
        val (greet, greetRu, sub) = if (st.nl) nlTexts(today, if (d == "xmas_amsterdam") "Vrolijk Kerstfeest" else "Fijne kerstdagen")
            else Triple("С Новым годом!", "", ruCountdown(today))
        val snowCol = if (st.nl && d == "xmas_molens") Color.parseColor("#9AA3B0") else Color.parseColor("#8A8578")
        val dim = alpha(st.infoCol, 0.9f)

        if (!land) {
            // небо
            snowField(c, 9, W, 560f, 70, snowCol, null)
            when (d) {
                "xmas_moscow" -> {
                    firework(c, 70f, 510f, 34f, Color.parseColor("#C4302B"), 14)
                    firework(c, 340f, 480f, 26f, Color.parseColor("#E0B04A"), 14)
                    firework(c, 230f, 540f, 18f, Color.parseColor("#7FE0A0"), 12)
                }
                "xmas_amsterdam" -> {
                    circle(c, 350f, 60f, 18f, alpha(Color.parseColor("#E9E2C8"), 0.85f)); circle(c, 358f, 54f, 17f, Color.BLACK)
                }
                "xmas_molens" -> circle(c, 345f, 520f, 18f, alpha(Color.parseColor("#E9E2C8"), 0.8f))
            }
            cityGround(c, d)

            // текст
            val top = when (d) { "xmas_moscow" -> 60f; "xmas_dvor" -> 70f; "xmas_amsterdam" -> 96f; else -> 54f }
            var y = top + st.clockSize * 0.86f
            txtFit(c, timeText(), 195f, y, st.clockSize, st.clockCol, st.clock, 0f, 360f)
            if (st.nl) {
                y += 42f; txtFit(c, dateNl, 195f, y, 30f, st.dateCol, st.body, 0f, 360f)
                y += 24f; txtFit(c, dateRu, 195f, y, 19f, dim, st.body, 0f, 360f)
            } else {
                y += 42f; txtFit(c, dateRu, 195f, y, 30f, st.dateCol, st.body, 0f, 360f)
            }
            val info = infoLine(st.nl)
            if (info.isNotEmpty() || batOn()) { y += 36f; txtFitBat(c, info, 195f, y, 28f, st.infoCol, st.body, 0f, 360f) }
            y += 56f; txtFit(c, greet, 195f, y, 40f, st.greetCol, st.greetTf, 0f, 360f)
            if (greetRu.isNotEmpty()) { y += 24f; txtFit(c, greetRu, 195f, y, 19f, dim, st.body, 0f, 360f) }
            y += 32f; txtFit(c, sub, 195f, y, 26f, st.subCol, st.body, 0f, 360f)
            if (notifIcons.isNotEmpty()) { y += 28f; drawNotifs(c, y, intArrayOf(st.subCol, st.greetCol, st.dateCol)); y += 8f }
            if (hours.isNotEmpty()) { y += 34f; ForecastDraw.row(c, hours, 195f, y, st.dateCol, st.infoCol, st.body, 18f) }
            return
        }

        // ---- альбомная: часы на весь экран, город вдоль низа
        val k = 0.33f
        snowField(c, 19, LW, 260f, 80, snowCol, RectF(200f, 40f, 644f, 300f))
        when (d) {
            "xmas_moscow" -> {
                firework(c, 90f, 80f, 40f, Color.parseColor("#C4302B"), 16)
                firework(c, 760f, 70f, 32f, Color.parseColor("#E0B04A"), 14)
                firework(c, 160f, 170f, 18f, Color.parseColor("#7FE0A0"), 12)
            }
            "xmas_amsterdam", "xmas_molens" -> {
                circle(c, 770f, 60f, 20f, alpha(Color.parseColor("#E9E2C8"), 0.85f))
                if (d == "xmas_amsterdam") circle(c, 779f, 53f, 19f, Color.BLACK)
            }
        }
        var tile = 0
        var ox = 0f
        while (ox < LW) {
            c.save()
            if (tile % 2 == 0) {
                c.translate(ox, LH - 844f * k); c.scale(k, k)
            } else {
                c.translate(ox + W * k, LH - 844f * k); c.scale(-k, k)
            }
            cityGround(c, d)
            c.restore()
            ox += W * k; tile++
        }
        val ruDate = java.text.SimpleDateFormat("EEEE, d MMMM", ru).format(java.util.Date())
        txtFit(c, timeText(), 422f, 176f, st.clockSize * 1.35f, st.clockCol, st.clock, 0f, 560f)
        val info = infoLine(st.nl)
        val line2 = listOf(if (st.nl) dateNl else ruDate, info).filter { it.isNotEmpty() }.joinToString("   ·   ")
        txtFitBat(c, line2, 422f, 214f, 22f, st.dateCol, st.body, 0f, 600f)
        txtFit(c, greet + "   " + sub, 422f, 250f, 26f, st.greetCol, st.greetTf, 0f, 640f)
        if (hours.isNotEmpty()) ForecastDraw.row(c, hours, 422f, 30f, st.dateCol, st.infoCol, st.body, 16f)
    }
}

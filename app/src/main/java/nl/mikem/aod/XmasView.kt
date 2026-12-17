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
        val s = min(width / W, height / H)
        if (s <= 0f) return
        c.save()
        c.translate((width - W * s) / 2f, (height - H * s) / 2f)
        c.scale(s, s)
        when (resolve(design)) {
            "xmas_market" -> drawMarket(c)
            "xmas_two" -> drawTwo(c)
            else -> drawToys(c)
        }
        c.restore()
    }

    private fun timeText(): String {
        val cal = Calendar.getInstance()
        var h = cal.get(Calendar.HOUR_OF_DAY)
        if (!DateFormat.is24HourFormat(context)) h = (h % 12).let { if (it == 0) 12 else it }
        return "%02d:%02d".format(h, cal.get(Calendar.MINUTE))
    }

    private fun bat(): String = if (showBattery && batLevel >= 0) "$batLevel%" else ""

    private fun dateLine(pattern: String, sep: String, upper: Boolean): String {
        var d = java.text.SimpleDateFormat(pattern, ru).format(java.util.Date())
        d = if (upper) d.uppercase(ru) else d
        val b = bat()
        return if (b.isEmpty()) d else "$d$sep$b"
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
        txtFit(c, dateLine("EE · d MMMM", " · ", true), 195f, 407f, 17f, Color.parseColor("#9A9488"), oswaldR, 2f, 340f)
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

        // мысль дня
        drawQuote(c, oswald, Color.parseColor("#C8C2B6"), Color.parseColor("#6F6A5E"), oswaldR,
            18f, 310f, 175f, anchorBottom = 752f)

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
        txtFit(c, dateLine("EEEE, d MMMM", " · ", false), 195f, 296f, 20f, Color.parseColor("#B5A888"), cormI, 0f, 340f)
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

        drawQuote(c, cormI, Color.parseColor("#CFC4A8"), Color.parseColor("#6E6450"), cormM,
            18f, 300f, 165f, top = 530f)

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
        txtFit(c, dateLine("EE, d MMMM", " · ", true), 195f, 370f, 17f, dim, narrow, 2f, 330f)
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

        drawQuote(c, font(context, "ptsansnarrow.ttf"), Color.parseColor("#B8B2A4"), Color.parseColor("#6B665C"), narrow,
            17f, 310f, 190f, anchorBottom = 800f, skew = true)
    }
}

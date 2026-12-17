package nl.mikem.aod

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.PathParser
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Погода с Open-Meteo (бесплатно, без ключа): температура, явления, давление в мм рт. ст. */
object Weather {

    data class Now(val temp: Double, val code: Int, val pressureMm: Int, val isDay: Boolean, val at: Long)
    data class Place(val name: String, val lat: Double, val lon: Double)
    /** Один час прогноза: [time] — начало часа, мс. [prob] — вероятность осадков, %. */
    data class Hour(val time: Long, val temp: Double, val code: Int, val isDay: Boolean, val prob: Int)

    private const val TTL = 30 * 60_000L

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("aod_weather", Context.MODE_PRIVATE)

    fun cached(ctx: Context): Now? {
        val s = sp(ctx)
        if (!s.contains("at")) return null
        return Now(
            s.getFloat("temp", 0f).toDouble(), s.getInt("code", 0), s.getInt("pmm", 0),
            s.getBoolean("day", true), s.getLong("at", 0L),
        )
    }

    private fun placeKey(p: Prefs) = "%.2f,%.2f".format(Locale.US, p.lat, p.lon)

    fun isStale(ctx: Context, p: Prefs): Boolean {
        val s = sp(ctx)
        return System.currentTimeMillis() - s.getLong("at", 0L) > TTL || s.getString("key", "") != placeKey(p) ||
            (p.forecastOn && !s.contains("hours"))
    }

    /** Ближайшие 3 часа прогноза (пусто, если данных нет или они старше 3 часов). */
    fun forecast(ctx: Context): List<Hour> {
        val s = sp(ctx)
        val now = System.currentTimeMillis()
        if (now - s.getLong("at", 0L) > 3 * 3600_000L) return emptyList()
        return try {
            val arr = org.json.JSONArray(s.getString("hours", "[]"))
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Hour(o.getLong("t"), o.getDouble("v"), o.optInt("c"), o.optInt("d", 1) == 1, o.optInt("p", 0))
            }.filter { it.time > now }.take(3)
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun temp(t: Double): String {
        val r = t.roundToInt()
        return when {
            r > 0 -> "+$r°"
            r < 0 -> "−${-r}°"
            else -> "0°"
        }
    }

    /** Загрузить и сохранить. Вызывать не из главного потока. */
    fun load(ctx: Context, p: Prefs) {
        if (p.placeMode == "auto") updateFromPhone(ctx, p)
        if (!p.hasPlace) throw IllegalStateException("место не задано")
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${fmt(p.lat)}&longitude=${fmt(p.lon)}" +
            "&current=temperature_2m,weather_code,surface_pressure,is_day&timezone=auto" +
            "&hourly=temperature_2m,weather_code,precipitation_probability,is_day&forecast_hours=8&timeformat=unixtime"
        val root = JSONObject(get(url))
        val cur = root.getJSONObject("current")
        val hours = org.json.JSONArray()
        root.optJSONObject("hourly")?.let { h ->
            val t = h.getJSONArray("time")
            val v = h.getJSONArray("temperature_2m")
            val c = h.optJSONArray("weather_code")
            val pr = h.optJSONArray("precipitation_probability")
            val d = h.optJSONArray("is_day")
            for (i in 0 until t.length()) {
                hours.put(JSONObject()
                    .put("t", t.getLong(i) * 1000L)
                    .put("v", v.optDouble(i, 0.0))
                    .put("c", c?.optInt(i, 0) ?: 0)
                    .put("p", pr?.optInt(i, 0) ?: 0)
                    .put("d", d?.optInt(i, 1) ?: 1))
            }
        }
        val hpa = cur.getDouble("surface_pressure")
        sp(ctx).edit()
            .putFloat("temp", cur.getDouble("temperature_2m").toFloat())
            .putInt("code", cur.optInt("weather_code", 0))
            .putInt("pmm", (hpa * 0.750062).roundToInt())
            .putBoolean("day", cur.optInt("is_day", 1) == 1)
            .putLong("at", System.currentTimeMillis())
            .putString("key", placeKey(p))
            .putString("hours", hours.toString())
            .apply()
    }

    /** «+3°» и «758 мм рт. ст.» */
    fun temp(n: Now): String {
        val t = n.temp.roundToInt()
        return when {
            t > 0 -> "+$t°"
            t < 0 -> "−${-t}°"
            else -> "0°"
        }
    }

    fun line(n: Now) = "${temp(n)}  ·  ${n.pressureMm} мм рт. ст."

    fun describe(code: Int): String = when (code) {
        0 -> "ясно"
        1 -> "преимущественно ясно"
        2 -> "переменная облачность"
        3 -> "пасмурно"
        45, 48 -> "туман"
        51, 53, 55, 56, 57 -> "морось"
        61, 63, 65, 66, 67, 80, 81, 82 -> "дождь"
        71, 73, 75, 77, 85, 86 -> "снег"
        95, 96, 99 -> "гроза"
        else -> ""
    }

    // ---------------------------------------------------------------- место

    fun hasLocationPermission(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun lastKnown(ctx: Context): Location? {
        if (!hasLocationPermission(ctx)) return null
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        return listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER)
            .mapNotNull {
                try {
                    lm.getLastKnownLocation(it)
                } catch (e: Exception) {
                    null
                }
            }
            .maxByOrNull { it.time }
    }

    /** Взять последнее известное место телефона (если сдвинулись больше чем на ~5 км). */
    fun updateFromPhone(ctx: Context, p: Prefs) {
        val loc = lastKnown(ctx) ?: return
        setFromLocation(ctx, p, loc)
    }

    fun setFromLocation(ctx: Context, p: Prefs, loc: Location) {
        val moved = !p.hasPlace || kotlin.math.abs(p.lat - loc.latitude) > 0.05 ||
            kotlin.math.abs(p.lon - loc.longitude) > 0.05
        if (!moved) return
        p.lat = loc.latitude
        p.lon = loc.longitude
        p.placeName = cityName(ctx, loc.latitude, loc.longitude) ?: "по телефону"
    }

    @Suppress("DEPRECATION")
    private fun cityName(ctx: Context, lat: Double, lon: Double): String? = try {
        val a = Geocoder(ctx, Locale("ru")).getFromLocation(lat, lon, 1)?.firstOrNull()
        a?.locality ?: a?.subAdminArea ?: a?.adminArea
    } catch (e: Exception) {
        null
    }

    /** Поиск города по названию (геокодер Open-Meteo). Не из главного потока. */
    fun search(name: String): List<Place> {
        val q = URLEncoder.encode(name.trim(), "UTF-8")
        val json = JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=8&language=ru&format=json"))
        val arr = json.optJSONArray("results") ?: return emptyList()
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val parts = listOf(o.optString("name"), o.optString("admin1"), o.optString("country"))
                .filter { it.isNotBlank() }.distinct()
            Place(parts.joinToString(", "), o.getDouble("latitude"), o.getDouble("longitude"))
        }
    }

    private fun fmt(v: Double) = "%.4f".format(Locale.US, v)

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "MurAOD")
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}

/** Значок погоды тонкими линиями, в цвет часов (рисунок на сетке 24×24). */
class WeatherDrawable : android.graphics.drawable.Drawable() {

    private var code = 0
    private var day = true
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.7f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }
    private val erase = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    companion object {
        private val CLOUD_BIG = PathParser.createPathFromPathData(
            "M6.5,19 H17 A4,4 0 0,0 17.4,11.03 A5.5,5.5 0 0,0 6.9,9.9 A4.6,4.6 0 0,0 6.5,19 Z"
        )
        private val CLOUD_UP = PathParser.createPathFromPathData(
            "M6.5,15 H17 A4,4 0 0,0 17.4,7.03 A5.5,5.5 0 0,0 6.9,5.9 A4.6,4.6 0 0,0 6.5,15 Z"
        )
        private val CLOUD_SMALL = PathParser.createPathFromPathData(
            "M9,20.5 H18.5 A3.5,3.5 0 0,0 18.9,13.53 A4.8,4.8 0 0,0 9.7,12.5 A4,4 0 0,0 9,20.5 Z"
        )
        private val MOON = PathParser.createPathFromPathData(
            "M20,14.5 A8,8 0 1,1 9.5,4 A6.5,6.5 0 0,0 20,14.5 Z"
        )
        private val BOLT = PathParser.createPathFromPathData("M12.5,15.5 L10,19.5 H13 L11,23")
    }

    fun set(code: Int, isDay: Boolean, color: Int): WeatherDrawable {
        this.code = code
        this.day = isDay
        stroke.color = color
        invalidateSelf()
        return this
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()) / 24f
        if (s <= 0f) return
        val layer = canvas.saveLayer(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), null)
        canvas.translate(b.left + (b.width() - 24 * s) / 2f, b.top + (b.height() - 24 * s) / 2f)
        canvas.scale(s, s)
        when (code) {
            0, 1 -> if (day) sun(canvas, 12f, 12f, 4f, 6.5f, 9f) else canvas.drawPath(MOON, stroke)
            2 -> {
                if (day) {
                    sun(canvas, 8.5f, 8.5f, 3.2f, 4.9f, 6.6f)
                } else {
                    canvas.save(); canvas.translate(1f, 1f); canvas.scale(0.55f, 0.55f)
                    canvas.drawPath(MOON, stroke)
                    canvas.restore()
                }
                canvas.drawPath(CLOUD_SMALL, erase)
                canvas.drawPath(CLOUD_SMALL, stroke)
            }
            3 -> canvas.drawPath(CLOUD_BIG, stroke)
            45, 48 -> {
                canvas.drawLine(4f, 8f, 20f, 8f, stroke)
                canvas.drawLine(6f, 12f, 18f, 12f, stroke)
                canvas.drawLine(4f, 16f, 20f, 16f, stroke)
            }
            51, 53, 55, 56, 57 -> {
                canvas.drawPath(CLOUD_UP, stroke)
                for ((x, y) in listOf(8f to 18.5f, 12f to 20.5f, 16f to 18.5f)) canvas.drawCircle(x, y, 0.4f, stroke)
            }
            61, 63, 65, 66, 67, 80, 81, 82 -> {
                canvas.drawPath(CLOUD_UP, stroke)
                for (x in listOf(8f, 12f, 16f)) canvas.drawLine(x, 17.5f, x - 1f, 21f, stroke)
            }
            71, 73, 75, 77, 85, 86 -> {
                canvas.drawPath(CLOUD_UP, stroke)
                for ((x, y) in listOf(8f to 19f, 12f to 21f, 16f to 19f)) {
                    canvas.drawLine(x - 1.4f, y, x + 1.4f, y, stroke)
                    canvas.drawLine(x - 0.7f, y - 1.2f, x + 0.7f, y + 1.2f, stroke)
                    canvas.drawLine(x - 0.7f, y + 1.2f, x + 0.7f, y - 1.2f, stroke)
                }
            }
            95, 96, 99 -> {
                canvas.drawPath(CLOUD_UP, stroke)
                canvas.drawPath(BOLT, stroke)
            }
            else -> canvas.drawPath(CLOUD_BIG, stroke)
        }
        canvas.restoreToCount(layer)
    }

    private fun sun(c: Canvas, cx: Float, cy: Float, r: Float, r1: Float, r2: Float) {
        c.drawCircle(cx, cy, r, stroke)
        for (i in 0 until 8) {
            val a = Math.PI / 4 * i
            c.drawLine(
                cx + (cos(a) * r1).toFloat(), cy + (sin(a) * r1).toFloat(),
                cx + (cos(a) * r2).toFloat(), cy + (sin(a) * r2).toFloat(), stroke,
            )
        }
    }

    override fun setAlpha(alpha: Int) {
        stroke.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        stroke.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** Значок батареи: контур, заливка по уровню заряда, молния при зарядке. */
class BatteryDrawable : android.graphics.drawable.Drawable() {
    private var level = 100
    private var charging = false
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val erase = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE
        strokeWidth = 1.6f
        strokeJoin = Paint.Join.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val bolt = PathParser.createPathFromPathData("M12.8,7.6 L9.6,12.4 H12.4 L11.2,16.4 L14.4,11.6 H11.6 Z")

    fun set(level: Int, charging: Boolean, color: Int): BatteryDrawable {
        this.level = level.coerceIn(0, 100)
        this.charging = charging
        stroke.color = color
        fill.color = color
        invalidateSelf()
        return this
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()) / 24f
        if (s <= 0f) return
        val layer = canvas.saveLayer(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), null)
        canvas.translate(b.left + (b.width() - 24 * s) / 2f, b.top + (b.height() - 24 * s) / 2f)
        canvas.scale(s, s)
        // лёжа: корпус 3..19.5 × 7..17, носик справа
        canvas.drawRoundRect(3f, 7f, 19.5f, 17f, 2f, 2f, stroke)
        canvas.drawRoundRect(20.3f, 10f, 21.8f, 14f, 0.6f, 0.6f, fill)
        val w = 13.3f * level / 100f
        if (w > 0.3f) canvas.drawRoundRect(4.6f, 8.6f, 4.6f + w, 15.4f, 0.8f, 0.8f, fill)
        if (charging) {
            canvas.drawPath(bolt, erase)
            canvas.drawPath(bolt, fill)
        }
        canvas.restoreToCount(layer)
    }

    override fun setAlpha(alpha: Int) {
        stroke.alpha = alpha; fill.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        stroke.colorFilter = colorFilter; fill.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** Рисует значок внутри строки текста, размером со шрифт (подстраивается под автоуменьшение). */
class IconSpan(private val d: android.graphics.drawable.Drawable, private val k: Float = 1.25f) :
    android.text.style.ReplacementSpan() {

    override fun getSize(
        paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?,
    ): Int = (paint.textSize * k).toInt()

    override fun draw(
        canvas: Canvas, text: CharSequence?, start: Int, end: Int,
        x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        val size = (paint.textSize * k).toInt()
        val fm = paint.fontMetrics
        val centerY = y + (fm.ascent + fm.descent) / 2f
        val t = (centerY - size / 2f).toInt()
        d.setBounds(x.toInt(), t, x.toInt() + size, t + size)
        d.draw(canvas)
    }
}

/** Отдельный значок погоды (для строки погоды в обычном виде). */
class WeatherIconView(ctx: Context) : View(ctx) {
    private val d = WeatherDrawable()

    fun set(code: Int, isDay: Boolean, color: Int) {
        d.set(code, isDay, color)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        d.setBounds(0, 0, width, height)
        d.draw(canvas)
    }
}

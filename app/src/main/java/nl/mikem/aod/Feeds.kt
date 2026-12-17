package nl.mikem.aod

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.util.Xml
import org.json.JSONArray
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.time.LocalDate

/**
 * Всё, что приходит из интернета: праздники дня (calend.ru), святые дня
 * (holytrinityorthodox.com) и заголовки новостей (RSS). Хранится в кэше,
 * чтобы AOD сразу показывал последнее загруженное, а без сети — то, что есть.
 */
object Feeds {

    val NEWS = listOf(
        Triple("rbc", "РБК", "https://rssexport.rbc.ru/rbcnews/news/30/full.rss"),
        Triple("tass", "ТАСС", "https://tass.ru/rss/v2.xml"),
        Triple("ria", "РИА Новости", "https://ria.ru/export/rss2/archive/index.xml"),
        Triple("interfax", "Интерфакс", "https://www.interfax.ru/rss.asp"),
        Triple("bbc", "Би-би-си", "https://feeds.bbci.co.uk/russian/rss.xml"),
        Triple("meduza", "Медуза", "https://meduza.io/rss/all"),
        Triple("nos", "NOS (Нидерланды)", "https://feeds.nos.nl/nosnieuwsalgemeen"),
    )

    private const val NEWS_TTL = 30 * 60_000L
    private const val RETRY_TTL = 10 * 60_000L
    private const val UA = "Mozilla/5.0 (Linux; Android) MurAOD/1.2"

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("aod_feeds", Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- кэш

    fun cached(ctx: Context, key: String): List<String> {
        val raw = sp(ctx).getString("$key.lines", null) ?: return emptyList()
        return try {
            val a = JSONArray(raw)
            List(a.length()) { a.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun cachedDay(ctx: Context, key: String) = sp(ctx).getString("$key.day", "")
    private fun cachedAt(ctx: Context, key: String) = sp(ctx).getLong("$key.at", 0L)
    private fun triedAt(ctx: Context, key: String) = sp(ctx).getLong("$key.tried", 0L)

    private fun store(ctx: Context, key: String, lines: List<String>) {
        sp(ctx).edit()
            .putString("$key.lines", JSONArray(lines).toString())
            .putString("$key.day", LocalDate.now().toString())
            .putLong("$key.at", System.currentTimeMillis())
            .apply()
    }

    private fun markTried(ctx: Context, key: String) =
        sp(ctx).edit().putLong("$key.tried", System.currentTimeMillis()).apply()

    /** Праздники на сегодня: из интернета, если загружены сегодня, иначе запасной список. */
    fun holidays(ctx: Context): List<String> {
        val online = if (cachedDay(ctx, "holidays") == LocalDate.now().toString()) cached(ctx, "holidays") else emptyList()
        val offline = Holidays.today()
        return (online + offline).distinctBy { it.lowercase().take(24) }.take(3)
    }

    /** Святые дня из интернета (только если загружены сегодня). */
    fun saints(ctx: Context): List<String> =
        if (cachedDay(ctx, "saints") == LocalDate.now().toString()) cached(ctx, "saints") else emptyList()

    fun news(ctx: Context, p: Prefs): List<String> =
        if (sp(ctx).getString("news.src", "") == p.newsSource) cached(ctx, "news") else emptyList()

    // ---------------------------------------------------------------- загрузка

    /** Подгрузить устаревшее в фоне. [force] — не смотреть на сроки. */
    fun refresh(ctx: Context, p: Prefs, force: Boolean = false, onDone: (() -> Unit)? = null) {
        if (running) {
            if (onDone != null) main.postDelayed(onDone, 4000)
            return
        }
        val app = ctx.applicationContext
        val today = LocalDate.now().toString()
        val now = System.currentTimeMillis()
        fun due(key: String, fresh: Boolean) =
            force || (!fresh && now - triedAt(app, key) > RETRY_TTL)

        val wantHolidays = Prefs.CHURCH in p.blocks &&
            due("holidays", cachedDay(app, "holidays") == today)
        val wantSaints = Prefs.CHURCH in p.blocks && p.churchOnline &&
            due("saints", cachedDay(app, "saints") == today)
        val wantNews = Prefs.NEWS in p.blocks && due(
            "news",
            sp(app).getString("news.src", "") == p.newsSource && now - cachedAt(app, "news") < NEWS_TTL
        )
        val wantWeather = (p.weatherOn || p.forecastOn) && (p.hasPlace || p.placeMode == "auto") &&
            (force || (Weather.isStale(app, p) && now - triedAt(app, "weather") > 5 * 60_000L))
        if (!wantHolidays && !wantSaints && !wantNews && !wantWeather) {
            if (onDone != null) main.post(onDone)
            return
        }

        running = true
        Thread {
            try {
                if (wantWeather) {
                    markTried(app, "weather")
                    try {
                        Weather.load(app, p)
                    } catch (e: Exception) {
                        EventLog.add(app, "погода: не загрузилась (${e.message ?: e.javaClass.simpleName})")
                    }
                }
                if (wantHolidays) load(app, "holidays", "праздники") { fetchHolidays() }
                if (wantSaints) load(app, "saints", "святые дня") { fetchSaints() }
                if (wantNews) {
                    val src = p.newsSource
                    val url = NEWS.firstOrNull { it.first == src }?.third ?: NEWS[0].third
                    load(app, "news", "новости") { fetchRss(url).map { it.title }.distinct().take(3) }
                    sp(app).edit().putString("news.src", src).apply()
                }
            } finally {
                running = false
                if (onDone != null) main.post(onDone)
            }
        }.start()
    }

    private fun load(ctx: Context, key: String, name: String, block: () -> List<String>) {
        markTried(ctx, key)
        try {
            val lines = block().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isNotEmpty()) store(ctx, key, lines)
            else EventLog.add(ctx, "$name: ничего не нашлось")
        } catch (e: Exception) {
            EventLog.add(ctx, "$name: не загрузились (${e.javaClass.simpleName})")
        }
    }

    private fun get(url: String): Pair<ByteArray, String?> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept-Language", "ru,en;q=0.8")
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            val bytes = c.inputStream.use { it.readBytes() }
            val charset = c.contentType?.substringAfter("charset=", "")?.trim()?.trim('"')?.takeIf { it.isNotEmpty() }
            return bytes to charset
        } finally {
            c.disconnect()
        }
    }

    // ---------------------------------------------------------------- RSS

    data class RssItem(val title: String, val category: String)

    fun fetchRss(url: String): List<RssItem> {
        val (bytes, _) = get(url)
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(bytes), null)
        val out = ArrayList<RssItem>()
        var inItem = false
        var title = ""
        var category = ""
        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            val name = parser.name?.substringAfter(':')
            if (ev == XmlPullParser.START_TAG) {
                when (name) {
                    "item", "entry" -> {
                        inItem = true; title = ""; category = ""
                    }
                    "title" -> if (inItem) title = clean(parser.nextText())
                    "category" -> if (inItem && category.isEmpty()) category = clean(parser.nextText())
                }
            } else if (ev == XmlPullParser.END_TAG && (name == "item" || name == "entry")) {
                inItem = false
                if (title.isNotEmpty()) out.add(RssItem(title, category))
            }
            ev = parser.next()
        }
        return out
    }

    private fun clean(s: String): String =
        Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().replace(Regex("\\s+"), " ").trim()

    /**
     * calend.ru: заголовки вида «6  - День Пермского края». Берём только сегодняшние
     * и ставим вперёд международные, российские и церковные праздники.
     */
    private fun fetchHolidays(): List<String> {
        val day = LocalDate.now().dayOfMonth
        val re = Regex("^(\\d{1,2})\\s*-\\s*(.+)$")
        fun rank(cat: String): Int = when {
            cat.contains("Международн") -> 0
            cat.contains("Праздники России") -> 1
            cat.contains("Церковн") || cat.contains("Православн") -> 2
            cat.contains("Народн") -> 3
            cat.contains("Профессиональн") -> 5
            else -> 4
        }
        return fetchRss("https://www.calend.ru/img/export/calend.rss")
            .mapNotNull { item ->
                val m = re.find(item.title) ?: return@mapNotNull null
                if (m.groupValues[1].toInt() != day) return@mapNotNull null
                m.groupValues[2].trim() to rank(item.category)
            }
            .sortedBy { it.second }
            .map { it.first }
            .distinct()
            .take(3)
    }

    /** Святые дня с holytrinityorthodox.com (виджет календаря, обычный HTML). */
    private fun fetchSaints(): List<String> {
        val d = LocalDate.now()
        val url = "https://www.holytrinityorthodox.com/ru/calendar/calendar.php?" +
            "month=${d.monthValue}&today=${d.dayOfMonth}&year=${d.year}&dt=1&header=1&lives=1&trp=0&scripture=0"
        val (bytes, charset) = get(url)
        var html = decode(bytes, charset)
        html = html.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</li>|</h\\d>"), "\n")
        val text = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString()
        val skip = Regex("(?i)(тропар|кондак|чтени|календар|ст\\. ?ст|20\\d\\d|^\\d+ [а-я]+$|глас)")
        return text.split('\n')
            .map { it.replace(Regex("\\s+"), " ").trim().trimEnd('.') }
            .filter { it.length in 6..160 && !skip.containsMatchIn(it) }
            .distinct()
            .take(3)
    }

    private fun decode(bytes: ByteArray, charset: String?): String {
        val cs = try {
            charset?.let { Charset.forName(it) }
        } catch (e: Exception) {
            null
        }
        if (cs != null) return String(bytes, cs)
        val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        val meta = Regex("(?i)charset=[\"']?([a-z0-9-]+)").find(head)?.groupValues?.get(1)
        val metaCs = try {
            meta?.let { Charset.forName(it) }
        } catch (e: Exception) {
            null
        }
        return String(bytes, metaCs ?: Charsets.UTF_8)
    }
}

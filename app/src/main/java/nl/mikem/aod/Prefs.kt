package nl.mikem.aod

import android.content.Context
import android.content.SharedPreferences

/** Все настройки приложения в одном месте. */
class Prefs(ctx: Context) {
    private val sp: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("aod", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** Яркость экрана AOD, проценты 1..40. */
    var brightness: Int
        get() = sp.getInt("brightness", 6)
        set(v) = sp.edit().putInt("brightness", v).apply()

    /** "thin" или "bold". */
    var clockStyle: String
        get() = sp.getString("clockStyle", "thin") ?: "thin"
        set(v) = sp.edit().putString("clockStyle", v).apply()

    var colorIndex: Int
        get() = sp.getInt("color", 0)
        set(v) = sp.edit().putInt("color", v).apply()

    /** Через сколько минут гасить экран AOD. 0 — не гасить. */
    var timeoutMin: Int
        get() = sp.getInt("timeout", 0)
        set(v) = sp.edit().putInt("timeout", v).apply()

    var showBattery: Boolean
        get() = sp.getBoolean("battery", true)
        set(v) = sp.edit().putBoolean("battery", v).apply()

    var swipeUnlock: Boolean
        get() = sp.getBoolean("swipeUnlock", true)
        set(v) = sp.edit().putBoolean("swipeUnlock", v).apply()

    var doubleTap: Boolean
        get() = sp.getBoolean("doubleTap", true)
        set(v) = sp.edit().putBoolean("doubleTap", v).apply()

    var showNotifIcons: Boolean
        get() = sp.getBoolean("notifIcons", true)
        set(v) = sp.edit().putBoolean("notifIcons", v).apply()

    var showNotifText: Boolean
        get() = sp.getBoolean("notifText", false)
        set(v) = sp.edit().putBoolean("notifText", v).apply()

    /** "off", "bg" (фоном на весь экран) или "frame" (в рамке). */
    var photoStyle: String
        get() = sp.getString("photoStyle", "frame") ?: "frame"
        set(v) = sp.edit().putString("photoStyle", v).apply()

    var photos: List<String>
        get() = (sp.getString("photos", "") ?: "").split('\n').filter { it.isNotBlank() }
        set(v) = sp.edit().putString("photos", v.joinToString("\n")).apply()

    var photoIndex: Int
        get() = sp.getInt("photoIndex", 0)
        set(v) = sp.edit().putInt("photoIndex", v).apply()

    /** "off", "mysli", "slovo" или "both". */
    var quoteSource: String
        get() = sp.getString("quoteSource", "both") ?: "both"
        set(v) = sp.edit().putString("quoteSource", v).apply()

    /** "day" — одна мысль на весь день, "each" — новая при каждом показе. */
    var quoteMode: String
        get() = sp.getString("quoteMode", "day") ?: "day"
        set(v) = sp.edit().putString("quoteMode", v).apply()

    var minBattery: Int
        get() = sp.getInt("minBattery", 10)
        set(v) = sp.edit().putInt("minBattery", v).apply()

    var onlyCharging: Boolean
        get() = sp.getBoolean("onlyCharging", false)
        set(v) = sp.edit().putBoolean("onlyCharging", v).apply()

    var nightOff: Boolean
        get() = sp.getBoolean("nightOff", true)
        set(v) = sp.edit().putBoolean("nightOff", v).apply()

    /** Минуты от полуночи. */
    var nightFrom: Int
        get() = sp.getInt("nightFrom", 23 * 60)
        set(v) = sp.edit().putInt("nightFrom", v).apply()

    var nightTo: Int
        get() = sp.getInt("nightTo", 7 * 60)
        set(v) = sp.edit().putInt("nightTo", v).apply()

    var pocket: Boolean
        get() = sp.getBoolean("pocket2", false)
        set(v) = sp.edit().putBoolean("pocket2", v).apply()

    /** Что показывать под часами (несколько сразу). */
    var blocks: Set<String>
        get() {
            val raw = sp.getString("blocks", null)
            if (raw != null) {
                // «Праздник сегодня» объединён с церковным календарём
                return raw.split(',').filter { it.isNotBlank() }
                    .map { if (it == HOLIDAY) CHURCH else it }.toSet()
            }
            // перенос старой настройки «Мысль дня»
            return when (quoteSource) {
                "off" -> setOf(HOLIDAY, CHURCH)
                "mysli" -> setOf(HOLIDAY, CHURCH, MYSLI)
                "slovo" -> setOf(HOLIDAY, CHURCH, SLOVO)
                else -> setOf(HOLIDAY, CHURCH, SLOVO)
            }
        }
        set(v) = sp.edit().putString("blocks", BLOCKS.map { it.first }.filter { it in v }.joinToString(",")).apply()

    /** "all" — всё выбранное сразу, "rotate" — по одному, по очереди. */
    var blocksMode: String
        get() = sp.getString("blocksMode", "all") ?: "all"
        set(v) = sp.edit().putString("blocksMode", v).apply()

    var blockIndex: Int
        get() = sp.getInt("blockIndex", 0)
        set(v) = sp.edit().putInt("blockIndex", v).apply()

    var newsSource: String
        get() = sp.getString("newsSource", "rbc") ?: "rbc"
        set(v) = sp.edit().putString("newsSource", v).apply()

    /** Подгружать святых дня из интернета. */
    var churchOnline: Boolean
        get() = sp.getBoolean("churchOnline", true)
        set(v) = sp.edit().putBoolean("churchOnline", v).apply()

    /** Размер часов в процентах, 50…150. */
    /** Размер часов в альбомном режиме (поверх обычного увеличения). */
    var clockScaleLand: Int
        get() = sp.getInt("clockScaleLand", 100)
        set(v) = sp.edit().putInt("clockScaleLand", v).apply()

    var clockScale: Int
        get() = sp.getInt("clockScale", 100)
        set(v) = sp.edit().putInt("clockScale", v).apply()

    /** "center" — по центру экрана, "top" — выше. */
    var position: String
        get() = sp.getString("position", "center") ?: "center"
        set(v) = sp.edit().putString("position", v).apply()

    /** День, дата, погода и заряд — одной строкой над часами. */
    /** Сдвиг картинки против выгорания: off / small / normal. */
    var shiftMode: String
        get() = sp.getString("shiftMode", "small") ?: "small"
        set(v) = sp.edit().putString("shiftMode", v).apply()

    // --- календарь: тонкая настройка
    var calCount: Int
        get() = sp.getInt("calCount", 3)
        set(v) = sp.edit().putInt("calCount", v).apply()

    var calDays: Int
        get() = sp.getInt("calDays", 14)
        set(v) = sp.edit().putInt("calDays", v).apply()

    var calSize: Int
        get() = sp.getInt("calSize", 18)
        set(v) = sp.edit().putInt("calSize", v).apply()

    var calAllDay: Boolean
        get() = sp.getBoolean("calAllDay", true)
        set(v) = sp.edit().putBoolean("calAllDay", v).apply()

    var bentoNext: Boolean
        get() = sp.getBoolean("bentoNext", true)
        set(v) = sp.edit().putBoolean("bentoNext", v).apply()

    var calHideEnded: Boolean
        get() = sp.getBoolean("calHideEnded", true)
        set(v) = sp.edit().putBoolean("calHideEnded", v).apply()

    /** Какие календари показывать (id через запятую); пусто — все. */
    var calIds: Set<String>
        get() = (sp.getString("calIds", "") ?: "").split(',').filter { it.isNotBlank() }.toSet()
        set(v) = sp.edit().putString("calIds", v.joinToString(",")).apply()

    /** Дизайн экрана: standard, board_c (Schiphol), board_d (современные полосы). */
    var design: String
        get() = sp.getString("design", "standard") ?: "standard"
        set(v) = sp.edit().putString("design", v).apply()

    var autoBrightness: Boolean
        get() = sp.getBoolean("autoBrightness", true)
        set(v) = sp.edit().putBoolean("autoBrightness", v).apply()

    var landscapeClockOnly: Boolean
        get() = sp.getBoolean("landscapeClockOnly", false)
        set(v) = sp.edit().putBoolean("landscapeClockOnly", v).apply()

    var compactTop: Boolean
        get() = sp.getBoolean("compactTop", true)
        set(v) = sp.edit().putBoolean("compactTop", v).apply()

    /** Прогноз на ближайшие 3 часа — во всех дизайнах. */
    var forecastOn: Boolean
        get() = sp.getBoolean("forecastOn", false)
        set(v) = sp.edit().putBoolean("forecastOn", v).apply()

    var weatherOn: Boolean
        get() = sp.getBoolean("weatherOn", true)
        set(v) = sp.edit().putBoolean("weatherOn", v).apply()

    /** "auto" — место по телефону, "city" — выбранный город, "" — не задано. */
    var placeMode: String
        get() = sp.getString("placeMode", "") ?: ""
        set(v) = sp.edit().putString("placeMode", v).apply()

    var lat: Double
        get() = sp.getString("lat", "")?.toDoubleOrNull() ?: Double.NaN
        set(v) = sp.edit().putString("lat", v.toString()).apply()

    var lon: Double
        get() = sp.getString("lon", "")?.toDoubleOrNull() ?: Double.NaN
        set(v) = sp.edit().putString("lon", v.toString()).apply()

    var placeName: String
        get() = sp.getString("placeName", "") ?: ""
        set(v) = sp.edit().putString("placeName", v).apply()

    val hasPlace: Boolean get() = !lat.isNaN() && !lon.isNaN()

    var lastQuote: Int
        get() = sp.getInt("lastQuote", -1)
        set(v) = sp.edit().putInt("lastQuote", v).apply()

    companion object {
        const val CALENDAR = "calendar"
        const val HOLIDAY = "holiday"
        const val CHURCH = "church"
        const val NEWS = "news"
        const val SLOVO = "slovo"
        const val MYSLI = "mysli"

        /** Порядок блоков на экране и их подписи. */
        val BLOCKS = listOf(
            CALENDAR to "События на день (календарь)",
            CHURCH to "Праздники и церковный календарь",
            NEWS to "Новости",
            SLOVO to "Цитаты старцев",
            MYSLI to "Мудрые мысли",
        )

        val COLORS = listOf(
            "Белый" to 0xFFFFFFFF.toInt(),
            "Тёплый" to 0xFFFFD9A8.toInt(),
            "Голубой" to 0xFF8AB4F8.toInt(),
            "Мятный" to 0xFF8CE0C0.toInt(),
            "Розовый" to 0xFFF6A5C0.toInt(),
            "Лавандовый" to 0xFFC3A6FF.toInt(),
            "Бирюзовый" to 0xFF3FE6C4.toInt(),
            "Янтарный" to 0xFFFFB347.toInt(),
        )

        fun hm(min: Int): String = "%02d:%02d".format(min / 60, min % 60)
    }

    fun color(): Int = COLORS[colorIndex.coerceIn(0, COLORS.size - 1)].second

    /** Цвет отдельного элемента: info, clock, calendar, blocks. -1 — как общий цвет. */
    fun colorIdxFor(key: String): Int = sp.getInt("color_$key", -1)

    fun setColorIdxFor(key: String, v: Int) = sp.edit().putInt("color_$key", v).apply()

    fun colorFor(key: String): Int {
        val i = colorIdxFor(key)
        return if (i in COLORS.indices) COLORS[i].second else color()
    }
}

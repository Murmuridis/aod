package nl.mikem.aod

import android.content.Context
import org.json.JSONArray
import java.time.LocalDate

data class Quote(val text: String, val author: String)

/**
 * Короткие мысли (до 220 знаков) из «Мудрых мыслей» и «Слова старца».
 * Файлы лежат в assets: mysli.json и slovo.json.
 */
object Quotes {
    private val cache = HashMap<String, List<Quote>>()

    private fun load(ctx: Context, name: String): List<Quote> = cache.getOrPut(name) {
        try {
            val json = ctx.assets.open("$name.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONArray(json)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Quote(o.optString("t"), o.optString("a"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** [source] — "slovo" (цитаты старцев) или "mysli" (мудрые мысли). */
    fun pick(ctx: Context, p: Prefs, source: String): Quote? {
        val list = load(ctx, source)
        if (list.isEmpty()) return null
        val index = if (p.quoteMode == "each") {
            var i = (list.indices).random()
            if (i == p.lastQuote && list.size > 1) i = (i + 1) % list.size
            p.lastQuote = i
            i
        } else {
            // Одна и та же мысль весь день, на следующий день — другая.
            val day = LocalDate.now().toEpochDay()
            val salt = if (source == "slovo") 13L else 101L
            (((day * 7919L) + salt) % list.size).toInt()
        }
        return list[index]
    }
}

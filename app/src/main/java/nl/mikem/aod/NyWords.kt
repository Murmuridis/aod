package nl.mikem.aod

import android.content.Context
import org.json.JSONArray

/** Слово дня (нидерландский, B1) и поговорка. Новое выбирается при каждом показе экрана. */
object NyWords {
    class Word(val w: String, val tr: String, val ex: String, val exr: String)
    class Saying(val t: String, val tr: String)

    private var words: List<Word>? = null
    private var sayings: List<Saying>? = null
    private var facts: List<Saying>? = null

    private fun read(ctx: Context, name: String): JSONArray = try {
        JSONArray(ctx.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() })
    } catch (e: Exception) {
        JSONArray()
    }

    fun word(ctx: Context): Word? {
        val l = words ?: read(ctx, "nl_words.json").let { a ->
            List(a.length()) { a.getJSONObject(it).let { o -> Word(o.optString("w"), o.optString("tr"), o.optString("ex"), o.optString("exr")) } }
        }.also { words = it }
        if (l.isEmpty()) return null
        val sp = ctx.getSharedPreferences("aod_ny", Context.MODE_PRIVATE)
        var i = l.indices.random()
        val last = sp.getInt("w", -1)
        if (i == last && l.size > 1) i = (i + 1) % l.size
        sp.edit().putInt("w", i).apply()
        return l[i]
    }

    fun saying(ctx: Context): Saying? {
        val l = sayings ?: read(ctx, "nl_sayings.json").let { a ->
            List(a.length()) { a.getJSONObject(it).let { o -> Saying(o.optString("t"), o.optString("tr")) } }
        }.also { sayings = it }
        if (l.isEmpty()) return null
        val sp = ctx.getSharedPreferences("aod_ny", Context.MODE_PRIVATE)
        var i = l.indices.random()
        val last = sp.getInt("s", -1)
        if (i == last && l.size > 1) i = (i + 1) % l.size
        sp.edit().putInt("s", i).apply()
        return l[i]
    }

    fun fact(ctx: Context): Saying? {
        val l = facts ?: read(ctx, "nl_facts.json").let { a ->
            List(a.length()) { a.getJSONObject(it).let { o -> Saying(o.optString("t"), o.optString("tr")) } }
        }.also { facts = it }
        if (l.isEmpty()) return null
        val sp = ctx.getSharedPreferences("aod_ny", Context.MODE_PRIVATE)
        var i = l.indices.random()
        val last = sp.getInt("f", -1)
        if (i == last && l.size > 1) i = (i + 1) % l.size
        sp.edit().putInt("f", i).apply()
        return l[i]
    }
}

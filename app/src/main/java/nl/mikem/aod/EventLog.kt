package nl.mikem.aod

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Короткий журнал последних событий — чтобы понять, почему AOD закрылся. */
object EventLog {
    private const val MAX = 60

    fun add(ctx: Context, msg: String) {
        val sp = ctx.applicationContext.getSharedPreferences("aod_log", Context.MODE_PRIVATE)
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val lines = (sp.getString("log", "") ?: "").split('\n').filter { it.isNotBlank() }
        val next = (listOf("$time  $msg") + lines).take(MAX)
        sp.edit().putString("log", next.joinToString("\n")).apply()
    }

    fun read(ctx: Context): String =
        ctx.applicationContext.getSharedPreferences("aod_log", Context.MODE_PRIVATE)
            .getString("log", "") ?: ""

    fun clear(ctx: Context) {
        ctx.applicationContext.getSharedPreferences("aod_log", Context.MODE_PRIVATE)
            .edit().remove("log").apply()
    }
}

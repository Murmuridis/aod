package nl.mikem.aod

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.util.Calendar
import java.util.TimeZone

/** События на сегодня из календаря телефона (в том числе Google Календарь, если аккаунт синхронизирован). */
object CalendarEvents {
    data class Ev(val title: String, val begin: Long, val end: Long, val allDay: Boolean)

    fun allowed(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Ближайший день с событиями (сегодня или один из следующих 14 дней) и до трёх событий этого дня. */
    fun next(ctx: Context): Pair<Int, List<Ev>>? {
        if (!allowed(ctx)) return null
        val now = System.currentTimeMillis()
        val c0 = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val all = ArrayList<Ev>()
        try {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
                ContentUris.appendId(it, c0.timeInMillis - 86_400_000L)
                ContentUris.appendId(it, c0.timeInMillis + 16 * 86_400_000L)
            }.build()
            val cols = arrayOf("title", "begin", "end", "allDay", "selfAttendeeStatus")
            ctx.contentResolver.query(uri, cols, null, null, "begin ASC")?.use { cur ->
                while (cur.moveToNext()) {
                    if (cur.getInt(4) == 2) continue // отказался от участия
                    all.add(
                        Ev(
                            cur.getString(0)?.trim().orEmpty().ifBlank { "Без названия" },
                            cur.getLong(1), cur.getLong(2), cur.getInt(3) == 1
                        )
                    )
                }
            }
        } catch (e: Exception) {
            EventLog.add(ctx, "календарь: ${e.javaClass.simpleName}")
            return null
        }
        for (d in 0..14) {
            val day = Calendar.getInstance().apply { timeInMillis = c0.timeInMillis; add(Calendar.DAY_OF_YEAR, d) }
            val dayStart = day.timeInMillis
            day.add(Calendar.DAY_OF_YEAR, 1)
            val dayEnd = day.timeInMillis
            val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                val l = Calendar.getInstance().apply { timeInMillis = dayStart }
                set(l.get(Calendar.YEAR), l.get(Calendar.MONTH), l.get(Calendar.DAY_OF_MONTH))
            }.timeInMillis
            val list = all.filter {
                if (it.allDay) it.begin <= utc && it.end > utc
                else it.begin < dayEnd && it.end > dayStart && (d > 0 || it.end > now)
            }.sortedWith(compareBy({ !it.allDay }, { it.begin })).distinctBy { it.title + it.begin }
            if (list.isNotEmpty()) return d to list.take(3)
        }
        return null
    }
}

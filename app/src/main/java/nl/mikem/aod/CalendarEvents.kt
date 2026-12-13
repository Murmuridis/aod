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

    fun today(ctx: Context): List<Ev> {
        if (!allowed(ctx)) return emptyList()
        val now = System.currentTimeMillis()
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val dayStart = c.timeInMillis
        // «сегодня» в формате целодневных событий: полночь UTC с той же календарной датой
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear(); set(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH))
        }.timeInMillis
        c.add(Calendar.DAY_OF_YEAR, 1)
        val dayEnd = c.timeInMillis

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, dayStart - 86_400_000L)
            ContentUris.appendId(it, dayEnd + 86_400_000L)
        }.build()
        val out = ArrayList<Ev>()
        try {
            val cols = arrayOf("title", "begin", "end", "allDay", "selfAttendeeStatus")
            ctx.contentResolver.query(uri, cols, null, null, "begin ASC")?.use { cur ->
                while (cur.moveToNext()) {
                    val title = cur.getString(0)?.trim().orEmpty().ifBlank { "Без названия" }
                    val begin = cur.getLong(1)
                    val end = cur.getLong(2)
                    val allDay = cur.getInt(3) == 1
                    if (cur.getInt(4) == 2) continue // отказался от участия
                    val today = if (allDay) begin <= utc && end > utc
                    else begin < dayEnd && end > dayStart && end > now
                    if (today) out.add(Ev(title, begin, end, allDay))
                }
            }
        } catch (e: Exception) {
            EventLog.add(ctx, "календарь: ${e.javaClass.simpleName}")
        }
        return out.sortedWith(compareBy({ !it.allDay }, { it.begin })).distinctBy { it.title + it.begin }
    }
}

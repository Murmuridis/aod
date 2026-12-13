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

    data class Item(val offset: Int, val ev: Ev)

    /** Список календарей телефона: id, название, аккаунт. */
    fun calendars(ctx: Context): List<Triple<String, String, String>> {
        if (!allowed(ctx)) return emptyList()
        val out = ArrayList<Triple<String, String, String>>()
        try {
            ctx.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf("_id", "calendar_displayName", "account_name"), null, null, "account_name ASC"
            )?.use { c ->
                while (c.moveToNext()) out.add(Triple(c.getLong(0).toString(), c.getString(1) ?: "", c.getString(2) ?: ""))
            }
        } catch (e: Exception) {
            EventLog.add(ctx, "календари: ${e.javaClass.simpleName}")
        }
        return out
    }

    /**
     * Ближайшие события подряд: сегодняшние, потом завтрашние и так далее, не больше [Prefs.calCount].
     * offset — через сколько дней событие (0 — сегодня).
     */
    fun upcoming(ctx: Context, p: Prefs): List<Item> {
        if (!allowed(ctx)) return emptyList()
        val now = System.currentTimeMillis()
        val c0 = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val today0 = c0.timeInMillis
        val horizon = today0 + (p.calDays.coerceIn(1, 60) + 1) * 86_400_000L
        val ids = p.calIds
        val localToday = Calendar.getInstance().get(Calendar.YEAR) * 400 + Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
        val out = ArrayList<Item>()
        try {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
                ContentUris.appendId(it, today0 - 86_400_000L)
                ContentUris.appendId(it, horizon)
            }.build()
            val cols = arrayOf("title", "begin", "end", "allDay", "selfAttendeeStatus", "calendar_id")
            ctx.contentResolver.query(uri, cols, null, null, "begin ASC")?.use { cur ->
                while (cur.moveToNext()) {
                    if (cur.getInt(4) == 2) continue // отказался от участия
                    if (ids.isNotEmpty() && cur.getLong(5).toString() !in ids) continue
                    val title = cur.getString(0)?.trim().orEmpty().ifBlank { "Без названия" }
                    val begin = cur.getLong(1)
                    val end = cur.getLong(2)
                    val allDay = cur.getInt(3) == 1
                    val ev = Ev(title, begin, end, allDay)
                    val offset: Int
                    if (allDay) {
                        if (!p.calAllDay) continue
                        // целодневные хранятся как полночь UTC: берём календарную дату оттуда
                        val b = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = begin }
                        val e = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = end - 1 }
                        val bKey = b.get(Calendar.YEAR) * 400 + b.get(Calendar.DAY_OF_YEAR)
                        val eKey = e.get(Calendar.YEAR) * 400 + e.get(Calendar.DAY_OF_YEAR)
                        if (eKey < localToday) continue
                        offset = if (bKey <= localToday) 0 else daysBetween(today0, b)
                    } else {
                        if (end <= (if (p.calHideEnded) now else today0)) continue
                        offset = if (begin < today0 + 86_400_000L) 0
                        else Math.round((begin - today0) / 86_400_000.0 - 0.5).toInt().coerceAtLeast(1)
                    }
                    if (offset > p.calDays) continue
                    out.add(Item(offset, ev))
                }
            }
        } catch (e: Exception) {
            EventLog.add(ctx, "календарь: ${e.javaClass.simpleName}")
        }
        return out.sortedWith(compareBy({ it.offset }, { !it.ev.allDay }, { it.ev.begin }))
            .distinctBy { it.ev.title + it.ev.begin }
            .take(p.calCount.coerceIn(1, 8))
    }

    private fun daysBetween(today0: Long, utcDay: Calendar): Int {
        val local = Calendar.getInstance().apply {
            clear(); set(utcDay.get(Calendar.YEAR), utcDay.get(Calendar.MONTH), utcDay.get(Calendar.DAY_OF_MONTH))
        }.timeInMillis
        return Math.round((local - today0) / 86_400_000.0).toInt().coerceAtLeast(0)
    }
}

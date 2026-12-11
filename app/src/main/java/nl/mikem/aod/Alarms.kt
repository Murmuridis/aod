package nl.mikem.aod

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** Один будильник. days — маска дней: бит 0 = Пн … бит 6 = Вс; 0 = один раз. */
data class AlarmItem(
    val id: Int,
    val hour: Int,
    val minute: Int,
    val days: Int = 0,
    val enabled: Boolean = true,
    val label: String = "",
    /** "" — стандартная мелодия; content://… — файл; http(s)://… — радио или плейлист */
    val sound: String = "",
    val soundName: String = "",
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("h", hour); put("m", minute); put("d", days)
        put("on", enabled); put("label", label); put("sound", sound); put("sname", soundName)
    }

    fun timeText() = "%02d:%02d".format(hour, minute)

    fun daysText(): String {
        if (days == 0) return "Один раз"
        if (days == 127) return "Каждый день"
        if (days == 31) return "По будням"
        if (days == 96) return "По выходным"
        return Alarms.DAY_NAMES.filterIndexed { i, _ -> days and (1 shl i) != 0 }.joinToString(" ")
    }

    companion object {
        fun fromJson(o: JSONObject) = AlarmItem(
            id = o.getInt("id"), hour = o.getInt("h"), minute = o.getInt("m"), days = o.optInt("d", 0),
            enabled = o.optBoolean("on", true), label = o.optString("label", ""),
            sound = o.optString("sound", ""), soundName = o.optString("sname", ""),
        )
    }
}

object Alarms {
    val DAY_NAMES = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
    const val SNOOZE_MIN = 10
    private const val SNOOZE_BASE = 100_000

    private fun sp(ctx: Context) = ctx.getSharedPreferences("alarms", Context.MODE_PRIVATE)

    fun load(ctx: Context): List<AlarmItem> = try {
        val a = JSONArray(sp(ctx).getString("list", "[]"))
        (0 until a.length()).map { AlarmItem.fromJson(a.getJSONObject(it)) }
            .sortedWith(compareBy({ it.hour }, { it.minute }))
    } catch (e: Exception) {
        emptyList()
    }

    private fun write(ctx: Context, list: List<AlarmItem>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        sp(ctx).edit().putString("list", a.toString()).apply()
    }

    fun get(ctx: Context, id: Int) = load(ctx).firstOrNull { it.id == id }

    fun nextId(ctx: Context) = (load(ctx).maxOfOrNull { it.id } ?: 0) + 1

    /** Сохраняет будильник и ставит (или снимает) системный сигнал. */
    fun save(ctx: Context, item: AlarmItem) {
        val list = load(ctx).filter { it.id != item.id } + item
        write(ctx, list)
        schedule(ctx, item)
    }

    fun delete(ctx: Context, id: Int) {
        cancel(ctx, id)
        write(ctx, load(ctx).filter { it.id != id })
    }

    /** Ближайшее срабатывание строго после [from]. */
    fun nextTrigger(item: AlarmItem, from: Long): Long {
        for (offset in 0..7) {
            val c = Calendar.getInstance().apply {
                timeInMillis = from
                add(Calendar.DAY_OF_YEAR, offset)
                set(Calendar.HOUR_OF_DAY, item.hour)
                set(Calendar.MINUTE, item.minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (c.timeInMillis <= from) continue
            val dayIdx = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7 // Пн = 0
            if (item.days == 0 || item.days and (1 shl dayIdx) != 0) return c.timeInMillis
        }
        return from + 24 * 3600_000L
    }

    private fun am(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)

    private fun fire(ctx: Context, id: Int, snooze: Boolean): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java)
            .setAction("nl.mikem.aod.ALARM")
            .putExtra("id", id).putExtra("snooze", snooze)
        return PendingIntent.getBroadcast(
            ctx, if (snooze) SNOOZE_BASE + id else id, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun show(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun schedule(ctx: Context, item: AlarmItem) {
        if (!item.enabled) {
            cancel(ctx, item.id)
            return
        }
        val at = nextTrigger(item, System.currentTimeMillis())
        // setAlarmClock — точный сигнал, который не режет режим сна; он же показывает колокольчик.
        am(ctx).setAlarmClock(AlarmManager.AlarmClockInfo(at, show(ctx)), fire(ctx, item.id, false))
    }

    fun snooze(ctx: Context, id: Int) {
        val at = System.currentTimeMillis() + SNOOZE_MIN * 60_000L
        am(ctx).setAlarmClock(AlarmManager.AlarmClockInfo(at, show(ctx)), fire(ctx, id, true))
    }

    fun cancel(ctx: Context, id: Int) {
        am(ctx).cancel(fire(ctx, id, false))
        am(ctx).cancel(fire(ctx, id, true))
    }

    fun rescheduleAll(ctx: Context) {
        load(ctx).forEach { schedule(ctx, it) }
    }
}

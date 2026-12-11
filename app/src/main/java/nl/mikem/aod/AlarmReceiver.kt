package nl.mikem.aod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Срабатывает в назначенное время: запускает звонок и переставляет будильник на следующий раз. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("id", -1)
        val snooze = intent.getBooleanExtra("snooze", false)
        val item = Alarms.get(context, id) ?: return
        if (!snooze) {
            // повторяющийся — ставим следующий, разовый — выключаем
            if (item.days == 0) Alarms.save(context, item.copy(enabled = false)) else Alarms.schedule(context, item)
        }
        AlarmService.ring(context, item)
    }
}

package nl.mikem.aod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** После перезагрузки и после обновления приложения снова запускает AOD. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AodService.start(context)
        Alarms.rescheduleAll(context)
    }
}

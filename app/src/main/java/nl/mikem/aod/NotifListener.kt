package nl.mikem.aod

import android.app.Notification
import android.content.Context
import android.graphics.drawable.Drawable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat

data class NotifItem(
    val pkg: String,
    val icon: Drawable?,
    val title: String,
    val text: String,
    val time: Long,
)

/** Следит за уведомлениями, чтобы показать их значки на экране AOD. */
class NotifListener : NotificationListenerService() {

    companion object {
        @Volatile
        var items: List<NotifItem> = emptyList()
            private set

        /** Экран AOD подписывается сюда, чтобы обновлять значки на лету. */
        var onChange: (() -> Unit)? = null

        fun isAllowed(ctx: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
    }

    override fun onListenerConnected() = refresh()

    override fun onListenerDisconnected() {
        items = emptyList()
        onChange?.invoke()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) = refresh()

    override fun onNotificationRemoved(sbn: StatusBarNotification?) = refresh()

    private fun refresh() {
        val all = try {
            activeNotifications
        } catch (e: Exception) {
            null
        } ?: return

        items = all
            .filter { sbn ->
                val n = sbn.notification
                sbn.packageName != packageName &&
                    !sbn.isOngoing &&
                    (n.flags and Notification.FLAG_GROUP_SUMMARY) == 0 &&
                    n.category != Notification.CATEGORY_TRANSPORT &&
                    n.category != Notification.CATEGORY_SERVICE
            }
            .sortedByDescending { it.postTime }
            .map { sbn ->
                val n = sbn.notification
                val extras = n.extras
                val icon = try {
                    n.smallIcon?.loadDrawable(this)
                } catch (e: Exception) {
                    null
                } ?: try {
                    packageManager.getApplicationIcon(sbn.packageName)
                } catch (e: Exception) {
                    null
                }
                NotifItem(
                    pkg = sbn.packageName,
                    icon = icon,
                    title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
                    text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty(),
                    time = sbn.postTime,
                )
            }
        onChange?.invoke()
    }
}

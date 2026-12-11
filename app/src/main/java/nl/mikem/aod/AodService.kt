package nl.mikem.aod

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.lang.ref.WeakReference
import java.util.Calendar

/** Что сейчас происходит с экраном AOD. */
object AodState {
    @Volatile var active = false
    /** Человек сам разблокирует (двойное касание) — не возвращать AOD. */
    @Volatile var userUnlocking = false
    /** Когда последний раз касались экрана AOD. */
    @Volatile var lastTouchAt = 0L
    @Volatile var lastClosedAt = 0L
    var activity: WeakReference<AodActivity>? = null
}

/**
 * Работает в фоне, ждёт, когда погаснет экран, и показывает вместо него экран AOD.
 */
class AodService : Service() {

    companion object {
        const val CH_SERVICE = "aod_service"
        const val CH_SCREEN = "aod_screen"
        const val CH_UPDATE = "aod_update"
        const val ID_SERVICE = 1
        const val ID_SCREEN = 2

        fun start(ctx: Context) {
            if (!Prefs(ctx).enabled) return
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, AodService::class.java))
            } catch (e: Exception) {
                // Android не разрешил запуск из фона — запустится при следующем открытии приложения.
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, AodService::class.java))
        }

        fun createChannels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CH_SERVICE, "AOD работает", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "Постоянное уведомление: без него Android выключит AOD"
                    setShowBadge(false)
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CH_SCREEN, "Показ экрана AOD", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Запасной способ открыть экран AOD, если нет разрешения «Поверх других приложений»"
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CH_UPDATE, "Обновления", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Когда вышла новая версия МурAOD"
                }
            )
        }

        /** Почему сейчас AOD показывать не надо (null — показывать можно). */
        fun blockReason(ctx: Context): String? {
            val p = Prefs(ctx)
            if (!p.enabled) return "AOD выключен"
            if (AlarmService.running) return "звонит будильник"

            val bm = ctx.getSystemService(BatteryManager::class.java)
            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val charging = bm.isCharging
            if (p.onlyCharging && !charging) return "показывается только на зарядке"
            if (!charging && level in 0 until p.minBattery) return "заряд ниже ${p.minBattery}%"

            if (p.nightOff) {
                val c = Calendar.getInstance()
                val now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
                val from = p.nightFrom
                val to = p.nightTo
                val night = if (from <= to) now in from until to else now >= from || now < to
                if (night) return "ночное время ${Prefs.hm(from)}–${Prefs.hm(to)}"
            }

            val am = ctx.getSystemService(AudioManager::class.java)
            if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) {
                return "идёт звонок"
            }
            return null
        }

        fun launchScreen(ctx: Context, preview: Boolean) {
            val i = Intent(ctx, AodActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(AodActivity.EXTRA_PREVIEW, preview)

            if (preview || Settings.canDrawOverlays(ctx)) {
                try {
                    ctx.startActivity(i)
                    return
                } catch (e: Exception) {
                    EventLog.add(ctx, "не удалось открыть напрямую: ${e.javaClass.simpleName}")
                }
            }
            EventLog.add(ctx, "открываем через полноэкранное уведомление")

            val pi = PendingIntent.getActivity(
                ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = NotificationCompat.Builder(ctx, CH_SCREEN)
                .setSmallIcon(R.drawable.ic_stat_aod)
                .setContentTitle("Экран AOD")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setFullScreenIntent(pi, true)
                .setAutoCancel(true)
                .setSilent(true)
                .setTimeoutAfter(10_000)
                .build()
            try {
                ctx.getSystemService(NotificationManager::class.java).notify(ID_SCREEN, n)
            } catch (e: SecurityException) {
                // нет разрешения на уведомления
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> onScreenOff()
                Intent.ACTION_USER_PRESENT -> onUserPresent()
            }
        }
    }

    /**
     * Телефон разблокирован. Закрываем AOD, только если человек сам что-то делал
     * (двойное касание, отпечаток на экране). Разблокировка по лицу срабатывает сама,
     * как только AOD включил экран, — её пропускаем, иначе AOD сразу пропадает.
     */
    private fun onUserPresent() {
        val act = AodState.activity?.get() ?: return
        val now = SystemClock.elapsedRealtime()
        val touched = now - AodState.lastTouchAt < 6000
        if (AodState.userUnlocking || touched) {
            EventLog.add(this, "разблокирован после касания — AOD закрыт")
            act.closeQuietly()
        } else {
            EventLog.add(this, "разблокирован без касания (лицо?) — AOD остаётся")
        }
    }

    private fun onScreenOff() {
        val now = SystemClock.elapsedRealtime()
        val act = AodState.activity?.get()
        if (AodState.active && act != null && !act.isPreview) {
            // Экран погас, пока был показан AOD (кнопка питания или тайм-аут) —
            // значит, человек хочет полностью тёмный экран. Не возвращаем AOD.
            EventLog.add(this, "экран погас при открытом AOD — гасим полностью")
            act.closeQuietly()
            return
        }
        if (now - AodState.lastClosedAt < 1500) {
            EventLog.add(this, "экран погас сразу после закрытия AOD — не показываем")
            return
        }
        val reason = blockReason(this)
        if (reason != null) {
            EventLog.add(this, "экран погас, AOD не показан: $reason")
            return
        }
        EventLog.add(this, "экран погас — открываем AOD")
        Updater.checkInBackground(this)
        AodState.userUnlocking = false
        handler.postDelayed({ launchScreen(this, false) }, 250)
    }

    override fun onCreate() {
        super.onCreate()
        createChannels(this)
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        EventLog.add(this, "сервис запущен")
        ContextCompat.registerReceiver(this, receiver, f, ContextCompat.RECEIVER_EXPORTED) // системные сообщения об экране
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(this, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_aod)
            .setContentTitle("AOD включён")
            .setContentText("Часы появятся, когда погаснет экран")
            .setContentIntent(open)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, ID_SERVICE, n, type)
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Prefs(this).enabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(receiver)
        } catch (e: Exception) {
        }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

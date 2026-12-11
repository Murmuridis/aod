package nl.mikem.aod

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Играет мелодию будильника, пока его не выключат или не отложат. */
class AlarmService : Service() {
    private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var item: AlarmItem? = null
    private var triedFallback = false
    private var generation = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAll()
                return START_NOT_STICKY
            }
            ACTION_SNOOZE -> {
                item?.let { if (it.id > 0) Alarms.snooze(this, it.id) }
                stopAll()
                return START_NOT_STICKY
            }
        }
        val it = try {
            AlarmItem.fromJson(JSONObject(intent?.getStringExtra("item") ?: ""))
        } catch (e: Exception) {
            stopSelf(); return START_NOT_STICKY
        }
        item = it
        startForegroundNow(it)
        startRinging(it)
        // сам выключится через 10 минут, если никто не отреагировал
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ stopAll() }, 10 * 60_000L)
        return START_NOT_STICKY
    }

    private fun startForegroundNow(it: AlarmItem) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "Будильник", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                    enableVibration(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
        }
        val ring = PendingIntent.getActivity(
            this, 1, Intent(this, AlarmRingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        fun act(a: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, AlarmService::class.java).setAction(a),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(it.label.ifBlank { "Будильник" })
            .setContentText(it.timeText())
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setContentIntent(ring)
            .setFullScreenIntent(ring, true)
            .addAction(Notification.Action.Builder(null, "Отложить", act(ACTION_SNOOZE, 2)).build())
            .addAction(Notification.Action.Builder(null, "Выключить", act(ACTION_STOP, 3)).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(ID, n)
        }
        // если полноэкранное уведомление не разрешено — пробуем открыть экран напрямую
        try {
            startActivity(Intent(this, AlarmRingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
        }
    }

    // ------------------------------------------------------------ звук

    private fun startRinging(it: AlarmItem) {
        vibrate()
        val gen = ++generation
        triedFallback = false
        when {
            it.sound.startsWith("http://") || it.sound.startsWith("https://") -> {
                Thread {
                    val url = try { resolveStream(it.sound) } catch (e: Exception) { null }
                    handler.post {
                        if (gen != generation) return@post
                        if (url != null) play(Uri.parse(url)) else fallback()
                    }
                }.start()
            }
            it.sound.isNotBlank() -> play(Uri.parse(it.sound))
            else -> fallback()
        }
    }

    private fun defaultUri(): Uri =
        RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

    private fun fallback() {
        if (triedFallback) return
        triedFallback = true
        play(defaultUri())
    }

    private fun play(uri: Uri) {
        releasePlayer()
        try {
            val mp = MediaPlayer()
            player = mp
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.setWakeMode(this, android.os.PowerManager.PARTIAL_WAKE_LOCK)
            mp.setDataSource(this, uri)
            mp.isLooping = true
            mp.setOnPreparedListener { it.start() }
            mp.setOnErrorListener { _, _, _ ->
                // ссылка или файл не заиграли — включаем стандартную мелодию
                releasePlayer()
                fallback()
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            releasePlayer()
            fallback()
        }
    }

    /**
     * Ссылка может быть прямым потоком радио или плейлистом (.m3u / .pls).
     * Смотрим заголовки: если это плейлист — берём из него первый адрес потока.
     */
    private fun resolveStream(link: String): String {
        val lower = link.substringBefore('?').lowercase()
        if (lower.endsWith(".m3u8")) return link // HLS проигрывает сам Android
        var conn = open(link)
        try {
            val type = (conn.contentType ?: "").lowercase()
            val isList = lower.endsWith(".m3u") || lower.endsWith(".pls") ||
                type.contains("mpegurl") || type.contains("scpls") || type.contains("x-scpls") ||
                type.startsWith("text/")
            if (!isList) return link // прямой аудиопоток
            val text = conn.inputStream.use { s ->
                val buf = ByteArray(64 * 1024)
                val n = s.read(buf)
                if (n > 0) String(buf, 0, n, Charsets.UTF_8) else ""
            }
            for (raw in text.lines()) {
                val line = raw.trim()
                val candidate = when {
                    line.startsWith("#") || line.isEmpty() -> null
                    line.startsWith("File", ignoreCase = true) && line.contains("=") -> line.substringAfter("=").trim()
                    else -> line
                }
                if (candidate != null && (candidate.startsWith("http://") || candidate.startsWith("https://"))) {
                    return candidate
                }
            }
        } finally {
            conn.disconnect()
        }
        throw IllegalStateException("в плейлисте нет адреса потока")
    }

    private fun open(link: String): HttpURLConnection {
        val c = URL(link).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "MurAOD/1.0")
        return c
    }

    private fun vibrate() {
        try {
            val pattern = longArrayOf(0, 700, 700)
            if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java).defaultVibrator
                    .vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
                    .vibrate(VibrationEffect.createWaveform(pattern, 0))
            }
        } catch (e: Exception) {
        }
    }

    private fun releasePlayer() {
        try {
            player?.stop()
        } catch (e: Exception) {
        }
        try {
            player?.release()
        } catch (e: Exception) {
        }
        player = null
    }

    private fun stopAll() {
        generation++
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java).defaultVibrator.cancel()
            } else {
                @Suppress("DEPRECATION")
                (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).cancel()
            }
        } catch (e: Exception) {
        }
        running = false
        sendBroadcast(Intent(ACTION_CLOSED).setPackage(packageName))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        generation++
        releasePlayer()
        super.onDestroy()
    }

    companion object {
        const val CH = "alarm"
        const val ID = 7001
        const val ACTION_STOP = "nl.mikem.aod.ALARM_STOP"
        const val ACTION_SNOOZE = "nl.mikem.aod.ALARM_SNOOZE"
        const val ACTION_CLOSED = "nl.mikem.aod.ALARM_CLOSED"

        @Volatile var running = false
        @Volatile var current: AlarmItem? = null

        fun ring(ctx: Context, item: AlarmItem) {
            running = true
            current = item
            val i = Intent(ctx, AlarmService::class.java).putExtra("item", item.toJson().toString())
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun action(ctx: Context, action: String) {
            ctx.startService(Intent(ctx, AlarmService::class.java).setAction(action))
        }
    }
}

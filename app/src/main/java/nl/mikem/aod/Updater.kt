package nl.mikem.aod

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Обновление прямо из приложения: смотрит последнюю сборку на GitHub,
 * скачивает APK и ставит его через системный установщик.
 */
object Updater {
    private const val API = "https://api.github.com/repos/Murmuridis/aod/releases/latest"
    private const val APK = "https://github.com/Murmuridis/aod/releases/latest/download/muraod.apk"
    private const val CHECK_EVERY = 12 * 3600_000L
    const val ID_UPDATE = 3

    data class Release(val versionName: String, val versionCode: Long, val notes: String)

    private val main = Handler(Looper.getMainLooper())
    @Volatile var busy = false
        private set

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("aod_update", Context.MODE_PRIVATE)

    fun currentCode(ctx: Context): Long =
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0))

    fun currentName(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    /** Последняя сборка на GitHub. Не из главного потока. */
    fun fetchLatest(): Release {
        val c = URL(API).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "MurAOD")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        val text = try {
            if (c.responseCode !in 200..299) throw java.io.IOException("GitHub ответил ${c.responseCode}")
            c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
        val o = JSONObject(text)
        val name = o.optString("name")
        val body = o.optString("body")
        val vName = Regex("(\\d+\\.\\d+\\.\\d+)").find(name)?.value ?: "?"
        val vCode = Regex("versionCode[=: ]+(\\d+)").find(body)?.groupValues?.get(1)?.toLongOrNull()
            ?: codeFromName(vName)
        return Release(vName, vCode, body)
    }

    /** Запасной вариант для старых сборок без versionCode в описании. */
    private fun codeFromName(v: String): Long = when (v) {
        "1.0.0" -> 1; "1.0.1" -> 2; "1.1.0" -> 3; "1.2.0" -> 4
        "1.3.0" -> 5; "1.3.1" -> 6; "1.3.2" -> 7; "1.4.0" -> 8
        else -> 0
    }

    fun isNewer(ctx: Context, r: Release) = r.versionCode > currentCode(ctx)

    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /**
     * Раз в 12 часов тихо проверить, нет ли новой версии, и если есть —
     * показать уведомление «Доступно обновление».
     */
    fun checkInBackground(ctx: Context) {
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        if (now - sp(app).getLong("checked", 0L) < CHECK_EVERY) return
        sp(app).edit().putLong("checked", now).apply()
        Thread {
            try {
                val r = fetchLatest()
                if (isNewer(app, r)) notifyAvailable(app, r)
            } catch (e: Exception) {
                // нет сети — проверим в другой раз
            }
        }.start()
    }

    private fun notifyAvailable(ctx: Context, r: Release) {
        val open = PendingIntent.getActivity(
            ctx, 3,
            Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_UPDATE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, AodService.CH_UPDATE)
            .setSmallIcon(R.drawable.ic_stat_aod)
            .setContentTitle("МурAOD ${r.versionName} — есть обновление")
            .setContentText("Нажми, чтобы установить")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(ID_UPDATE, n)
        } catch (e: SecurityException) {
        }
    }

    /**
     * Скачать и установить. [progress] получает проценты (или -1, если размер неизвестен),
     * [done] — текст ошибки или null, если установщик запущен.
     */
    fun downloadAndInstall(ctx: Context, progress: (Int) -> Unit, done: (String?) -> Unit) {
        if (busy) return
        busy = true
        val app = ctx.applicationContext
        Thread {
            var error: String? = null
            try {
                val file = File(app.cacheDir, "update.apk")
                download(file) { pct -> main.post { progress(pct) } }
                install(app, file)
                EventLog.add(app, "обновление скачано, запускаю установку")
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
                EventLog.add(app, "обновление не удалось: $error")
            } finally {
                busy = false
            }
            main.post { done(error) }
        }.start()
    }

    private fun download(file: File, progress: (Int) -> Unit) {
        var url = URL(APK)
        var c: HttpURLConnection
        var hops = 0
        // GitHub отдаёт файл через переадресацию на другой адрес — идём по ней сами
        while (true) {
            c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "MurAOD")
            val code = c.responseCode
            if (code in 300..399 && hops < 5) {
                val loc = c.getHeaderField("Location") ?: break
                url = URL(url, loc)
                c.disconnect()
                hops++
                continue
            }
            if (code !in 200..299) throw java.io.IOException("не скачалось (ответ $code)")
            break
        }
        val total = c.contentLengthLong
        try {
            c.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    var last = -2
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        val pct = if (total > 0) (read * 100 / total).toInt() else -1
                        if (pct != last) {
                            last = pct
                            progress(pct)
                        }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        if (file.length() < 100_000) throw java.io.IOException("файл слишком маленький — не APK")
    }

    private fun install(ctx: Context, file: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) {
            // если приложение само себя ставило раньше, Android 12+ обновит без вопросов
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            file.inputStream().use { input ->
                session.openWrite("muraod.apk", 0, file.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val flags = if (Build.VERSION.SDK_INT >= 31) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), flags)
            session.commit(pi.intentSender)
        }
    }
}

/** Ответ системного установщика: попросить подтверждение или записать результат. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(confirm)
                } catch (e: Exception) {
                    EventLog.add(context, "не открылось окно установки: ${e.javaClass.simpleName}")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> EventLog.add(context, "обновление установлено")
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "код $status"
                EventLog.add(context, "установка не прошла: $msg")
            }
        }
    }
}

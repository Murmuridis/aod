package nl.mikem.aod

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Outline
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** Сам экран AOD: чёрный фон, часы, дата, заряд, уведомления, фото и мысль дня. */
class AodActivity : AppCompatActivity(), SensorEventListener {

    companion object {
        const val EXTRA_PREVIEW = "preview"
        const val EXTRA_RESTORE = "restore"
        private const val SHIFT_MS = 60_000L

        // Защита от бесконечной борьбы с системой: не больше 3 возвратов за 30 секунд.
        private var restoreWindowStart = 0L
        private var restores = 0
    }

    var isPreview = false
        private set

    private lateinit var p: Prefs
    private val handler = Handler(Looper.getMainLooper())
    private var accent = Color.WHITE
    private var accentInfo = Color.WHITE
    private var accentClock = Color.WHITE
    private var accentCal = Color.WHITE
    private var accentBlk = Color.WHITE
    private var tint = 0

    private lateinit var root: FrameLayout
    private lateinit var bg: ImageView
    private lateinit var content: LinearLayout
    private lateinit var frame: ImageView
    private lateinit var clockBox: FrameLayout
    private var face: ClockFace? = null
    private var faceStyle = ""
    private var faceScale = 0
    private var faceLandscape = false
    private var faceBig = false
    private var faceScaleLand = 0

    private val landscape: Boolean
        get() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    private lateinit var date: TextView
    private lateinit var battery: TextView
    private lateinit var icons: LinearLayout
    private lateinit var notifText: LinearLayout
    private lateinit var blocksBox: LinearLayout
    private lateinit var weatherRow: LinearLayout
    private lateinit var infoLine: TextView
    private val weatherDrawable = WeatherDrawable()
    private val batteryDrawable = BatteryDrawable()
    private var batLevel = -1
    private var batCharging = false
    private lateinit var weatherIcon: WeatherIconView
    private lateinit var weatherText: TextView
    private var currentBlock = 0

    private var sensors: SensorManager? = null
    private lateinit var alarmRow: LinearLayout
    private lateinit var calendarBox: LinearLayout
    private var lastAlarmKey = ""
    private lateinit var alarmBell: BellView
    private lateinit var alarmText: TextView
    private var inPocket = false
    private var timedOut = false
    private var wasShownAwake = false
    private var bgAlpha = 0.45f
    private var shownAt = 0L

    private val ru = Locale("ru")

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> updateBattery(intent)
                android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> renderAlarm()
                else -> updateClock(animate = true)
            }
        }
    }

    private val shiftRunnable = object : Runnable {
        override fun run() {
            shiftAgainstBurnIn()
            handler.postDelayed(this, SHIFT_MS)
        }
    }

    private val timeoutRunnable = Runnable {
        // Время вышло: даём экрану погаснуть по обычному тайм-ауту телефона.
        timedOut = true
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        content.animate().alpha(0f).setDuration(1500).start()
        bg.animate().alpha(0f).setDuration(1500).start()
    }

    private val pocketRunnable = Runnable {
        EventLog.add(this, "датчик приближения: в кармане — гасим")
        inPocket = true
        content.alpha = 0f
        bg.alpha = 0f
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ---------------------------------------------------------------- жизнь экрана

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isPreview = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        p = Prefs(this)
        accent = p.color()
        loadAccents()

        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            screenBrightness = p.brightness.coerceIn(1, 100) / 100f
        }

        buildUi()
        setContentView(root)
        hideSystemBars()

        getSystemService(NotificationManager::class.java)?.cancel(AodService.ID_SCREEN)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isPreview) finish()
            }
        })

        markActive()
        EventLog.add(this, if (isPreview) "предпросмотр открыт" else "AOD открыт")
        fill()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        hideSystemBars()
        fill()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_RESTORE, false)) {
            EventLog.add(this, "AOD возвращён наверх")
            hideSystemBars()
            return
        }
        isPreview = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        timedOut = false
        wasShownAwake = false
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        content.alpha = 1f
        markActive()
        fill()
    }

    private fun markActive() {
        AodState.activity = java.lang.ref.WeakReference(this)
        AodState.active = !isPreview
    }

    override fun onStart() {
        super.onStart()
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
        }
        ContextCompat.registerReceiver(this, systemReceiver, f, ContextCompat.RECEIVER_EXPORTED)
        updateClock()

        NotifListener.onChange = { runOnUiThread { renderNotifs() } }
        renderNotifs()

        shownAt = SystemClock.elapsedRealtime()
        sensors = getSystemService(SensorManager::class.java)
        if (p.pocket && !isPreview) {
            sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let {
                sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
        if (p.autoBrightness) {
            sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)?.let {
                sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
        handler.removeCallbacks(shiftRunnable)
        handler.postDelayed(shiftRunnable, SHIFT_MS)
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        if (getSystemService(PowerManager::class.java).isInteractive) wasShownAwake = true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && !isFinishing && !isPreview) EventLog.add(this, "AOD потерял фокус")
        if (hasFocus) {
            hideSystemBars()
            if (getSystemService(PowerManager::class.java).isInteractive) wasShownAwake = true
        }
    }

    override fun onPause() {
        super.onPause()
        // В предпросмотре кнопка питания просто закрывает экран.
        // Настоящий AOD закрывает сервис по сигналу «экран погас».
        if (isPreview && wasShownAwake && !getSystemService(PowerManager::class.java).isInteractive) finish()
    }

    override fun onStop() {
        super.onStop()
        maybeRestore()
        try {
            unregisterReceiver(systemReceiver)
        } catch (e: Exception) {
        }
        sensors?.unregisterListener(this)
        sensors = null
        handler.removeCallbacks(pocketRunnable)
        handler.removeCallbacks(shiftRunnable)
    }

    override fun onDestroy() {
        if (!isPreview) EventLog.add(this, "AOD закрыт")
        handler.removeCallbacksAndMessages(null)
        if (AodState.activity?.get() === this) {
            AodState.activity = null
            AodState.active = false
            NotifListener.onChange = null
        }
        super.onDestroy()
    }

    /**
     * Что-то (экран блокировки Samsung, встроенный AOD) перекрыло наш экран, а экран
     * телефона всё ещё горит и человек AOD не закрывал, — поднимаем AOD обратно.
     */
    private fun maybeRestore() {
        if (isPreview || isFinishing || !AodState.active || AodState.userUnlocking) return
        if (AlarmService.running) return // звонит будильник — не перекрываем его кнопки
        if (AodState.activity?.get() !== this) return
        if (!getSystemService(PowerManager::class.java).isInteractive) return
        val now = SystemClock.elapsedRealtime()
        if (now - restoreWindowStart > 30_000) {
            restoreWindowStart = now
            restores = 0
        }
        if (restores >= 3) {
            EventLog.add(this, "AOD перекрывают снова и снова — больше не возвращаем")
            return
        }
        restores++
        EventLog.add(this, "AOD перекрыт другим окном — возвращаем ($restores)")
        val app = applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            if (AodState.active && !AodState.userUnlocking && AodState.activity?.get() === this && !isFinishing) {
                try {
                    app.startActivity(
                        Intent(app, AodActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                            .putExtra(EXTRA_RESTORE, true)
                    )
                } catch (e: Exception) {
                    EventLog.add(app, "вернуть AOD не удалось: ${e.javaClass.simpleName}")
                }
            }
        }, 300)
    }

    /** Закрыть AOD и не показывать его снова сразу же. */
    fun closeQuietly() {
        AodState.active = false
        AodState.lastClosedAt = SystemClock.elapsedRealtime()
        if (!isFinishing) finish()
    }

    private fun unlock() {
        if (isPreview) {
            finish()
            return
        }
        AodState.lastClosedAt = SystemClock.elapsedRealtime()
        AodState.userUnlocking = true
        EventLog.add(this, "двойное касание — разблокировка")
        val km = getSystemService(KeyguardManager::class.java)
        if (km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = closeQuietly()
                override fun onDismissCancelled() = closeQuietly()
                override fun onDismissError() = closeQuietly()
            })
        } else {
            closeQuietly()
        }
    }

    // ---------------------------------------------------------------- датчик кармана

    private var lastBright = -1f

    /** Адаптивная яркость: в темноте тусклее, на свету ярче относительно выбранной. */
    private fun onLight(lux: Float) {
        val t = (Math.log10(lux.coerceAtLeast(0f) + 1.0) / 3.5).coerceIn(0.0, 1.0)
        val factor = 0.2 + 1.8 * Math.pow(t, 1.5)
        val b = (p.brightness.coerceIn(1, 100) / 100f * factor.toFloat()).coerceIn(0.01f, 1f)
        if (lastBright >= 0 && Math.abs(b - lastBright) < 0.01f) return
        lastBright = b
        window.attributes = window.attributes.apply { screenBrightness = b }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_LIGHT) {
            onLight(event.values[0])
            return
        }
        val range = event.sensor.maximumRange
        val near = event.values[0] < min(range, 5f)
        // Первые 3 секунды датчик часто врёт сразу после включения экрана.
        if (SystemClock.elapsedRealtime() - shownAt < 3000) return
        if (near) {
            if (!inPocket) {
                handler.removeCallbacks(pocketRunnable)
                handler.postDelayed(pocketRunnable, 3000)
            }
        } else {
            handler.removeCallbacks(pocketRunnable)
            if (inPocket) {
                inPocket = false
                if (!timedOut) {
                    content.alpha = 1f
                    bg.alpha = bgAlpha
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---------------------------------------------------------------- содержимое

    private fun loadAccents() {
        accentInfo = p.colorFor("info")
        accentClock = p.colorFor("clock")
        accentCal = p.colorFor("calendar")
        accentBlk = p.colorFor("blocks")
    }

    private fun fill() {
        accent = p.color()
        loadAccents()
        applyClockStyle()
        updateClock()
        registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { updateBattery(it) }
        renderNotifs()
        if (p.blocksMode == "rotate") {
            currentBlock = p.blockIndex
            if (!isPreview) p.blockIndex = currentBlock + 1
        }
        renderBlocks()
        renderWeather()
        Feeds.refresh(this, p) {
            if (!isDestroyed) {
                renderBlocks()
                renderWeather()
            }
        }
        loadPhoto()

        content.translationX = 0f
        content.translationY = 0f
        content.alpha = 1f
        handler.removeCallbacks(timeoutRunnable)
        if (!isPreview && p.timeoutMin > 0) {
            handler.postDelayed(timeoutRunnable, p.timeoutMin * 60_000L)
        }
    }

    private fun applyClockStyle() {
        if (face == null || faceStyle != p.clockStyle || faceScale != p.clockScale || faceLandscape != landscape || faceBig != (landscape && p.landscapeClockOnly) || faceScaleLand != p.clockScaleLand) {
            faceStyle = p.clockStyle
            faceScale = p.clockScale
            faceLandscape = landscape
            faceBig = landscape && p.landscapeClockOnly
            faceScaleLand = p.clockScaleLand
            clockBox.removeAllViews()
            val f = ClockFaces.create(this, faceStyle, faceScale / 100f * (if (faceLandscape) (if (p.landscapeClockOnly) 3f else 1.5f) * p.clockScaleLand / 100f else 1f))
            clockBox.addView(f.view, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            face = f
        }
        face?.setColor(accentClock)
        date.setTextColor(accentInfo)
        battery.setTextColor(withAlpha(accentInfo, 0.7f))
    }

    private fun updateClock(animate: Boolean = false) {
        val now = Date()
        val cal = java.util.Calendar.getInstance()
        face?.setTime(
            cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE),
            DateFormat.is24HourFormat(this), animate,
        )
        date.text = SimpleDateFormat("EEEE, d MMMM", ru).format(now)
            .replaceFirstChar { it.titlecase(ru) }
        renderInfoLine()
        renderAlarm()
        if (Prefs.CALENDAR in p.blocks && cal.get(java.util.Calendar.MINUTE) % 5 == 0 && !landscape) renderCalendar()
    }

    /** Маленький колокольчик и время ближайшего будильника под часами. */
    private fun renderAlarm() {
        if (!::alarmRow.isInitialized) return
        val next = try {
            getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock
        } catch (e: Exception) { null }
        val pkg = try { next?.showIntent?.creatorPackage } catch (e: Exception) { null }
        // колокольчик — только для будильников МурAOD и приложений «Часы»; служебные сигналы других программ не считаем
        val mine = pkg != null && (pkg == packageName || pkg.contains("clock", true) || pkg.contains("alarm", true))
        val key = "${pkg}|${next?.triggerTime}|$mine"
        if (next != null && key != lastAlarmKey) {
            lastAlarmKey = key
            EventLog.add(this, "Системный будильник: ${pkg ?: "?"}, " +
                SimpleDateFormat("d MMM HH:mm", ru).format(Date(next.triggerTime)) +
                if (mine) " — колокольчик показан" else " — пропущен")
        }
        if (next == null || !mine || next.triggerTime < System.currentTimeMillis()) {
            alarmRow.visibility = View.GONE
            return
        }
        val fmt = if (DateFormat.is24HourFormat(this)) "H:mm" else "h:mm a"
        alarmText.text = SimpleDateFormat(fmt, ru).format(Date(next.triggerTime))
        alarmText.setTextColor(withAlpha(accentClock, 0.85f))
        alarmBell.color = withAlpha(accentClock, 0.9f)
        alarmRow.visibility = View.VISIBLE
    }

    private fun updateBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        if (level >= 0) {
            batLevel = level * 100 / max(scale, 1)
            batCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        }
        if (!p.showBattery || p.compactTop || landscape || batLevel < 0) {
            battery.visibility = View.GONE
        } else {
            battery.text = if (batCharging) "Заряжается · $batLevel%" else "Заряд $batLevel%"
            battery.visibility = View.VISIBLE
        }
        renderInfoLine()
    }

    /** Одна строка над часами: день, дата, погода, заряд. */
    private fun renderInfoLine() {
        if (!::infoLine.isInitialized) return
        if (landscape && p.landscapeClockOnly) {
            infoLine.visibility = View.GONE
            date.visibility = View.GONE
            return
        }
        if (!p.compactTop && !landscape) {
            infoLine.visibility = View.GONE
            date.visibility = View.VISIBLE
            return
        }
        date.visibility = View.GONE
        battery.visibility = View.GONE
        weatherRow.visibility = View.GONE

        val sep = "   ·   "
        val sb = android.text.SpannableStringBuilder()
        sb.append(SimpleDateFormat("EE, d MMM", ru).format(Date()).replaceFirstChar { it.titlecase(ru) })

        val n = Weather.cached(this)
        if (p.weatherOn && n != null && System.currentTimeMillis() - n.at < 3 * 3600_000L) {
            sb.append(sep)
            icon(sb, weatherDrawable.set(n.code, n.isDay, accentInfo))
            sb.append(" ").append(Weather.temp(n)).append(sep).append("${n.pressureMm} мм рт. ст.")
        }
        if (p.showBattery && batLevel >= 0) {
            sb.append(sep)
            icon(sb, batteryDrawable.set(batLevel, batCharging, accentInfo))
            sb.append(" $batLevel%")
        }
        infoLine.setTextColor(withAlpha(accentInfo, 0.9f))
        infoLine.text = sb
        infoLine.visibility = View.VISIBLE
        infoLine.post { fitInfoLine() }
    }

    private fun icon(sb: android.text.SpannableStringBuilder, d: android.graphics.drawable.Drawable) {
        val start = sb.length
        sb.append("\uFFFC")
        sb.setSpan(IconSpan(d), start, sb.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** Если строка не влезает в ширину экрана — уменьшаем шрифт. */
    private fun fitInfoLine() {
        val avail = infoLine.width - infoLine.paddingLeft - infoLine.paddingRight
        if (avail <= 0) return
        var sp = 17f
        infoLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        while (sp > 10f && android.text.Layout.getDesiredWidth(infoLine.text, infoLine.paint) > avail) {
            sp -= 0.5f
            infoLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        }
    }

    private fun renderNotifs() {
        if (!::icons.isInitialized) return
        icons.removeAllViews()
        notifText.removeAllViews()
        val items = NotifListener.items
        if (landscape || !p.showNotifIcons || items.isEmpty()) {
            icons.visibility = View.GONE
            notifText.visibility = View.GONE
            return
        }
        val pkgs = items.distinctBy { it.pkg }
        val size = dp(20f).toInt()
        pkgs.take(8).forEach { item ->
            val iv = ImageView(this)
            val d = item.icon?.constantState?.newDrawable()?.mutate() ?: item.icon?.mutate()
            if (d != null) {
                d.setTint(accent)
                iv.setImageDrawable(d)
            }
            iv.alpha = 0.9f
            icons.addView(iv, LinearLayout.LayoutParams(size, size).apply {
                marginStart = dp(6f).toInt()
                marginEnd = dp(6f).toInt()
            })
        }
        if (pkgs.size > 8) {
            icons.addView(smallText("+${pkgs.size - 8}", 13f, 0.8f))
        }
        icons.visibility = View.VISIBLE

        if (p.showNotifText) {
            items.take(3).forEach { item ->
                val line = listOf(item.title, item.text).filter { it.isNotBlank() }.joinToString(" — ")
                if (line.isNotBlank()) {
                    val tv = smallText(line, 13f, 0.7f)
                    tv.maxLines = 1
                    tv.ellipsize = TextUtils.TruncateAt.END
                    tv.gravity = Gravity.CENTER
                    notifText.addView(tv, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(4f).toInt() })
                }
            }
            notifText.visibility = if (notifText.childCount > 0) View.VISIBLE else View.GONE
        } else {
            notifText.visibility = View.GONE
        }
    }

    /** Одна строка над часами: значок, температура, давление. */
    private fun renderWeather() {
        if (p.compactTop || landscape) {
            weatherRow.visibility = View.GONE
            renderInfoLine()
            return
        }
        val n = Weather.cached(this)
        val fresh = n != null && System.currentTimeMillis() - n.at < 3 * 3600_000L
        if (!p.weatherOn || n == null || !fresh) {
            weatherRow.visibility = View.GONE
            return
        }
        weatherIcon.set(n.code, n.isDay, accentInfo)
        weatherText.text = Weather.line(n)
        weatherText.setTextColor(withAlpha(accentInfo, 0.85f))
        weatherRow.visibility = View.VISIBLE
    }

    /** Блоки под часами: праздник, церковный календарь, новости, цитаты. */
    private fun renderBlocks() {
        blocksBox.removeAllViews()
        renderCalendar()
        if (landscape) {
            blocksBox.visibility = View.GONE
            applyPosition(0)
            return
        }
        val selected = Prefs.BLOCKS.map { it.first }.filter { it in p.blocks && it != Prefs.CALENDAR }
        val show = if (p.blocksMode == "rotate" && selected.isNotEmpty()) {
            listOf(selected[currentBlock.mod(selected.size)])
        } else selected
        val single = show.size == 1
        show.forEach { addBlock(it, single) }
        blocksBox.visibility = if (blocksBox.childCount > 0) View.VISIBLE else View.GONE

        applyPosition(show.size)
    }

    /**
     * По центру экрана — или выше, если так выбрано. Если всё вместе выше экрана,
     * начинаем от верхнего края, чтобы ничего не обрезалось.
     */
    private fun applyPosition(blocks: Int) {
        val lp = content.layoutParams as? FrameLayout.LayoutParams ?: return
        val screenH = resources.displayMetrics.heightPixels
        fun top(fraction: Float) {
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            lp.topMargin = (screenH * fraction).toInt()
            content.layoutParams = lp
        }
        if (p.position == "top" && !landscape) {
            // чем больше текста, тем выше начинаем, чтобы всё влезло
            top(
                when {
                    blocks >= 4 -> 0.06f
                    blocks == 3 -> 0.09f
                    blocks == 2 -> 0.12f
                    else -> 0.16f
                }
            )
            return
        }
        lp.gravity = Gravity.CENTER
        lp.topMargin = 0
        content.layoutParams = lp
        content.scaleX = 1f
        content.scaleY = 1f
        content.post {
            if (landscape) {
                // в альбомной ориентации всё по центру; если не влезает по высоте — слегка уменьшаем
                val k = root.height * 0.88f / max(content.height, 1)
                if (k < 1f) { content.scaleX = k; content.scaleY = k }
            } else if (content.height > root.height * 0.94f) top(0.03f)
        }
    }

    /** События — просто строки под часами: ближайший день с событиями, до трёх штук, по левому краю. */
    private fun renderCalendar() {
        if (!::calendarBox.isInitialized) return
        calendarBox.removeAllViews()
        if (landscape || Prefs.CALENDAR !in p.blocks) {
            calendarBox.visibility = View.GONE
            return
        }
        tint = accentCal
        try {
            fun tv(t: String, sp: Float, a: Float) = smallText(t, sp, a).apply { gravity = Gravity.START }
            if (!CalendarEvents.allowed(this)) {
                calendarBox.visibility = View.VISIBLE
                calendarBox.addView(tv("Нет доступа к календарю — разреши в настройках МурAOD", 15f, 0.55f))
                return
            }
            val res = CalendarEvents.next(this)
            if (res == null) {
                calendarBox.visibility = View.GONE
                return
            }
            calendarBox.visibility = View.VISIBLE
            val (offset, list) = res
            if (offset > 0) {
                val day = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, offset) }
                val name = if (offset == 1) "Завтра" else
                    SimpleDateFormat("EEEE, d MMMM", ru).format(day.time).replaceFirstChar { it.titlecase(ru) }
                calendarBox.addView(tv(name, 14f, 0.6f))
            }
            val fmt = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
            list.forEach { e ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(tv(if (e.allDay) "Весь день" else fmt.format(Date(e.begin)), 18f, 1f).apply {
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    minWidth = dp(84f).toInt()
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                row.addView(tv(e.title, 18f, 0.92f).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                calendarBox.addView(row, lineLp(if (calendarBox.childCount == 0) 0 else 6))
            }
        } finally {
            tint = 0
        }
    }

    private fun addBlock(key: String, single: Boolean) {
        tint = accentBlk
        try {
            addBlockInner(key, single)
        } finally {
            tint = 0
        }
    }

    private fun addBlockInner(key: String, single: Boolean) {
        val title = Prefs.BLOCKS.firstOrNull { it.first == key }?.second ?: return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        fun label(t: String) = smallText(t.uppercase(ru), 10f, 0.45f).apply { letterSpacing = 0.15f }
        fun body(t: String, alpha: Float = 0.85f, size: Float = if (single) 15f else 14f) =
            smallText(t, size, alpha).apply { setLineSpacing(0f, 1.1f) }

        when (key) {
            Prefs.HOLIDAY -> {
                val list = Feeds.holidays(this)
                if (list.isEmpty()) return
                box.addView(label(title))
                list.take(if (single) 3 else 2).forEach { box.addView(body(it), lineLp(3)) }
            }
            Prefs.CHURCH -> {
                val offline = Church.lines()
                val online = if (p.churchOnline) Feeds.saints(this) else emptyList()
                val feasts = (offline.drop(1) + online).distinctBy { it.lowercase().take(20) }
                box.addView(label(title))
                box.addView(body(offline.first()), lineLp(3))
                feasts.take(if (single) 5 else 3).forEach { box.addView(body(it), lineLp(3)) }
            }
            Prefs.CALENDAR -> return // календарь — отдельный блок, см. renderCalendar
            Prefs.NEWS -> {
                val src = Feeds.NEWS.firstOrNull { it.first == p.newsSource }?.second ?: ""
                val list = Feeds.news(this, p)
                box.addView(label("$title · $src"))
                if (list.isEmpty()) {
                    box.addView(body("Загружаются…", 0.5f), lineLp(3))
                } else {
                    list.take(if (single) 3 else 2).forEach { box.addView(body(it), lineLp(4)) }
                }
            }
            Prefs.SLOVO, Prefs.MYSLI -> {
                val q = Quotes.pick(this, p, key) ?: return
                box.addView(label(title))
                box.addView(TextView(this).apply {
                    text = "«${q.text}»"
                    typeface = Typeface.create("serif", Typeface.ITALIC)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (single) 16f else 15f)
                    gravity = Gravity.CENTER
                    setLineSpacing(0f, 1.15f)
                    setTextColor(withAlpha(accentBlk, 0.85f))
                    shadow()
                }, lineLp(4))
                if (q.author.isNotBlank()) box.addView(body("— ${q.author}", 0.55f, 12f), lineLp(4))
            }
            else -> return
        }
        blocksBox.addView(box, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = if (blocksBox.childCount == 0) 0 else dp(18f).toInt() })
    }

    private fun lineLp(top: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top.toFloat()).toInt() }

    private fun loadPhoto() {
        bg.setImageDrawable(null)
        frame.setImageDrawable(null)
        bg.visibility = View.GONE
        frame.visibility = View.GONE
        val style = p.photoStyle
        val list = p.photos
        if (landscape || style == "off" || list.isEmpty()) return

        val idx = p.photoIndex.mod(list.size)
        if (!isPreview) p.photoIndex = idx + 1
        val uri = Uri.parse(list[idx])
        val target = if (style == "bg") 1440 else 600
        Thread {
            val bmp = decode(uri, target)
            runOnUiThread {
                if (isDestroyed || bmp == null) return@runOnUiThread
                if (style == "bg") {
                    bg.setImageBitmap(bmp)
                    bg.alpha = if (inPocket) 0f else bgAlpha
                    bg.visibility = View.VISIBLE
                } else {
                    frame.setImageBitmap(bmp)
                    frame.visibility = View.VISIBLE
                }
            }
        }.start()
    }

    private fun decode(uri: Uri, target: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            val src = ImageDecoder.createSource(contentResolver, uri)
            ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val s = max(1f, max(w, h) / target.toFloat())
                dec.setTargetSize((w / s).toInt().coerceAtLeast(1), (h / s).toInt().coerceAtLeast(1))
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /** Каждую минуту чуть сдвигаем всё содержимое, чтобы не выгорали пиксели. */
    private fun shiftAgainstBurnIn() {
        // небольшой сдвиг: по горизонтали почти незаметно, чтобы часы оставались по центру
        val mode = p.shiftMode
        if (mode == "off") return
        val dx = if (mode == "small") dp(3f) else dp(6f)
        val dy = if (mode == "small") dp(8f) else dp(24f)
        content.animate()
            .translationX(Random.nextFloat() * 2 * dx - dx)
            .translationY(Random.nextFloat() * 2 * dy - dy)
            .setDuration(2000)
            .start()
        if (bg.visibility == View.VISIBLE) {
            bg.animate()
                .translationX(Random.nextFloat() * dx - dx / 2)
                .translationY(Random.nextFloat() * dx - dx / 2)
                .setDuration(2000)
                .start()
        }
    }

    // ---------------------------------------------------------------- разметка

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        bg = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = bgAlpha
            visibility = View.GONE
            scaleX = 1.06f
            scaleY = 1.06f
        }
        root.addView(bg, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = dp(20f).toInt()
            setPadding(pad, 0, pad, 0)
        }
        val screenH = resources.displayMetrics.heightPixels
        root.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = (screenH * 0.16f).toInt() })

        weatherRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        weatherIcon = WeatherIconView(this)
        val ws = dp(24f).toInt()
        weatherRow.addView(weatherIcon, LinearLayout.LayoutParams(ws, ws).apply { marginEnd = dp(8f).toInt() })
        weatherText = smallText("", 16f, 0.85f)
        weatherRow.addView(weatherText, wrap())
        content.addView(weatherRow, wrap().apply { bottomMargin = dp(12f).toInt() })

        frame = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.85f
            visibility = View.GONE
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(28f))
                }
            }
            clipToOutline = true
        }
        val fs = dp(150f).toInt()
        content.addView(frame, LinearLayout.LayoutParams(fs, fs).apply { bottomMargin = dp(20f).toInt() })

        infoLine = smallText("", 17f, 0.9f).apply {
            maxLines = 1
            visibility = View.GONE
        }
        content.addView(infoLine, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14f).toInt() })

        clockBox = FrameLayout(this)
        content.addView(clockBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        alarmRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        alarmBell = BellView(this)
        val bs = dp(16f).toInt()
        alarmRow.addView(alarmBell, LinearLayout.LayoutParams(bs, bs).apply { marginEnd = dp(5f).toInt() })
        alarmText = smallText("", 14f, 0.85f)
        alarmRow.addView(alarmText, wrap())
        content.addView(alarmRow, wrap().apply { topMargin = dp(6f).toInt() })

        date = smallText("", 17f, 1f)
        content.addView(date, wrap().apply { topMargin = dp(10f).toInt() })

        battery = smallText("", 13f, 0.7f)
        content.addView(battery, wrap().apply { topMargin = dp(4f).toInt() })

        icons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        content.addView(icons, wrap().apply { topMargin = dp(18f).toInt() })

        notifText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        content.addView(notifText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6f).toInt() })

        calendarBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        content.addView(calendarBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(26f).toInt() })

        blocksBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        content.addView(blocksBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(28f).toInt() })

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (p.doubleTap || isPreview) unlock()
                return true
            }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (p.blocksMode == "rotate") {
                    // по очереди: касание — следующий блок
                    currentBlock++
                    if (!isPreview) p.blockIndex = currentBlock + 1
                    renderBlocks()
                } else if (isPreview) {
                    finish()
                }
                return true
            }
        })
        root.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_DOWN) AodState.lastTouchAt = SystemClock.elapsedRealtime()
            detector.onTouchEvent(e)
            if (e.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun smallText(text: String, sp: Float, alpha: Float) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(withAlpha(if (tint != 0) tint else accent, alpha))
        gravity = Gravity.CENTER
        shadow()
    }

    private fun TextView.shadow() = setShadowLayer(dp(6f), 0f, 0f, Color.BLACK)

    private fun wrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun dp(v: Float) = v * resources.displayMetrics.density

    private fun withAlpha(c: Int, a: Float) =
        Color.argb((a * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))
}


/** Маленький колокольчик будильника. */
class BellView(ctx: Context) : View(ctx) {
    var color: Int = Color.WHITE
        set(v) { field = v; invalidate() }
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()

    override fun onDraw(canvas: android.graphics.Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        paint.color = color
        paint.style = android.graphics.Paint.Style.FILL
        path.reset()
        // купол и расширяющийся низ
        path.moveTo(w * 0.18f, h * 0.76f)
        path.cubicTo(w * 0.26f, h * 0.66f, w * 0.26f, h * 0.55f, w * 0.26f, h * 0.45f)
        path.cubicTo(w * 0.26f, h * 0.27f, w * 0.38f, h * 0.18f, w * 0.5f, h * 0.18f)
        path.cubicTo(w * 0.62f, h * 0.18f, w * 0.74f, h * 0.27f, w * 0.74f, h * 0.45f)
        path.cubicTo(w * 0.74f, h * 0.55f, w * 0.74f, h * 0.66f, w * 0.82f, h * 0.76f)
        path.close()
        canvas.drawPath(path, paint)
        canvas.drawCircle(w * 0.5f, h * 0.11f, h * 0.06f, paint)
        canvas.drawCircle(w * 0.5f, h * 0.87f, h * 0.085f, paint)
    }
}

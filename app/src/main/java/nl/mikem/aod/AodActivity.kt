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
        private val YELLOW = Color.rgb(255, 205, 0)
        private val NAVY = Color.rgb(0, 22, 70)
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
    private lateinit var xmas: XmasView
    private lateinit var forecastView: ForecastView
    private val xmasOn: Boolean get() = p.design.startsWith("xmas_")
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
    private lateinit var std: LinearLayout
    private lateinit var boardRoot: LinearLayout
    private lateinit var boardClock: TextView
    private lateinit var boardInfo: TextView
    private lateinit var boardAux: TextView
    private var glyphClock: GlyphClockView? = null
    private lateinit var boardAlarm: LinearLayout
    private lateinit var boardBell: BellView
    private lateinit var boardAlarmText: TextView
    private lateinit var boardRows: LinearLayout
    private lateinit var boardFooter: LinearLayout
    private var builtBoard = ""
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
        xmas.animate().alpha(0f).setDuration(1500).start()
        bg.animate().alpha(0f).setDuration(1500).start()
    }

    private val pocketRunnable = Runnable {
        EventLog.add(this, "датчик приближения: в кармане — гасим")
        inPocket = true
        content.alpha = 0f
        xmas.alpha = 0f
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
        xmas.alpha = 1f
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
                    xmas.alpha = 1f
        xmas.alpha = 1f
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
        applyDesign()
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
        renderForecast()
        Feeds.refresh(this, p) {
            if (!isDestroyed) {
                renderBlocks()
                renderWeather()
                renderForecast()
            }
        }
        loadPhoto()

        content.translationX = 0f
        content.translationY = 0f
        xmas.translationX = 0f
        xmas.translationY = 0f
        content.alpha = 1f
        xmas.alpha = 1f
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
        updateBoardClock(cal)
        if (::xmas.isInitialized && xmas.visibility == View.VISIBLE) xmas.tick()
        if (cal.get(java.util.Calendar.MINUTE) == 0 || cal.get(java.util.Calendar.MINUTE) == 30) renderForecast()
        if (cal.get(java.util.Calendar.MINUTE) % 5 == 0 && !landscape) {
            if (Prefs.CALENDAR in p.blocks) renderCalendar()
            renderBoardRows()
        }
    }

    // ---------------------------------------------------------------- табло аэропорта

    private val NEW_BOARDS = setOf(
        "board_i", "board_j", "board_k", "board_l", "board_m", "board_n", "board_p",
        "board_q", "board_s", "board_t", "board_u", "board_v", "board_z", "board_sq", "board_orb",
        "board_b1", "board_b3", "board_b4", "board_ny",
    )
    private val SQ_BOARDS = setOf("board_sq", "board_b1", "board_b3", "board_b4")
    private var dayLine: DayLineView? = null
    private val nyWord by lazy { NyWords.word(this) }
    private val nySaying by lazy { NyWords.saying(this) }
    private val nyFact by lazy { NyWords.fact(this) }
    private var nyDays: TextView? = null
    private var nyTree: NyTreeView? = null
    private var nyNextTime: TextView? = null
    private var nyNextTitle: TextView? = null
    private var bentoTemp: TextView? = null
    private var sqTemp: TextView? = null
    private var sqLabel: TextView? = null
    private var sqBar: BarView? = null
    private var sqBarLbl: TextView? = null
    private var sqNextBar: BarView? = null
    private var weekView: WeekStripView? = null
    private var sqWx: TextView? = null
    private var sqCount: TextView? = null
    private var sqTitle: TextView? = null
    private var sqDow: TextView? = null
    private var sqDay: TextView? = null
    private var sqMon: TextView? = null
    private var sqRing: BatteryRingView? = null
    private var orbitView: OrbitView? = null
    private var nextEv: CalendarEvents.Ev? = null
    private var bentoWx: TextView? = null
    private var bentoBat: TextView? = null
    private var bentoDow: TextView? = null
    private var bentoDay: TextView? = null
    private var bentoMon: TextView? = null
    private fun termColor() = if (p.colorIdxFor("clock") >= 0) accentClock else Color.rgb(70, 255, 110)
    private val design: String get() = p.design
    private val boardOn: Boolean get() = design.startsWith("board_")
    private fun infoColor() = when (design) {
        "board_c" -> YELLOW
        "board_f" -> Color.rgb(200, 200, 200)
        "board_g" -> Color.rgb(70, 70, 70)
        "board_v" -> termColor()
        else -> accentInfo
    }
    private fun boardAlarmColor() = when (design) {
        "board_c", "board_f" -> YELLOW
        "board_g" -> Color.rgb(18, 40, 90)
        "board_v" -> termColor()
        else -> accentClock
    }

    private fun fitText(tv: TextView, startSp: Float) {
        val avail = tv.width - tv.paddingLeft - tv.paddingRight
        if (avail <= 0) return
        var sp = startSp
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        while (sp > 10f && android.text.Layout.getDesiredWidth(tv.text, tv.paint) > avail) {
            sp -= 0.5f
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        }
    }

    private fun initBoardViews() {
        boardClock = TextView(this)
        boardInfo = TextView(this)
        boardAux = TextView(this)
        boardAlarm = LinearLayout(this)
        boardBell = BellView(this)
        boardAlarmText = TextView(this)
        boardRows = LinearLayout(this)
        boardFooter = LinearLayout(this)
    }

    /** Переключает стандартный экран и табло; при смене дизайна или ориентации пересобирает табло. */
    private fun applyDesign() {
        if (!::std.isInitialized) return
        if (xmasOn) {
            content.visibility = View.GONE
            xmas.visibility = View.VISIBLE
            xmas.setDesign(p.design)
            xmas.setQuoteSource(when {
                Prefs.MYSLI in p.blocks && Prefs.SLOVO in p.blocks -> "both"
                Prefs.SLOVO in p.blocks -> "slovo"
                Prefs.MYSLI in p.blocks -> "mysli"
                p.quoteSource == "off" -> "both"
                else -> p.quoteSource
            })
            xmas.tick()
            return
        }
        xmas.visibility = View.GONE
        content.visibility = View.VISIBLE
        (content.layoutParams as? FrameLayout.LayoutParams)?.let {
            val top = (resources.displayMetrics.heightPixels * (if (boardOn) 0.04f else 0.16f)).toInt()
            if (it.topMargin != top) { it.topMargin = top; content.requestLayout() }
        }
        if (!boardOn) {
            boardRoot.visibility = View.GONE
            std.visibility = View.VISIBLE
            if (blocksBox.parent !== std) {
                (blocksBox.parent as? ViewGroup)?.removeView(blocksBox)
                std.addView(blocksBox, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(28f).toInt() })
            }
            builtBoard = ""
            return
        }
        std.visibility = View.GONE
        boardRoot.visibility = View.VISIBLE
        val key = design + landscape
        if (builtBoard != key) {
            builtBoard = key
            buildBoard()
        }
        updateBoardClock(java.util.Calendar.getInstance())
    }

    private fun buildBoard() {
        (blocksBox.parent as? ViewGroup)?.removeView(blocksBox)
        glyphClock = null
        dayLine = null
        bentoTemp = null
        sqTemp = null
        sqLabel = null
        sqBar = null
        sqBarLbl = null
        sqNextBar = null
        weekView = null
        nyDays = null
        nyTree = null
        nyNextTime = null
        nyNextTitle = null
        orbitView = null
        initBoardViews()
        boardRoot.removeAllViews()
        val c = design == "board_c"
        val land = landscape
        val scale = p.clockScale / 100f
        val side = dp(20f).toInt()
        val bold = Typeface.create("sans-serif-black", Typeface.NORMAL)

        boardRoot.setBackgroundColor(if (c) NAVY else Color.TRANSPARENT)

        boardClock.apply {
            includeFontPadding = false
            typeface = if (design == "board_i" || design == "board_u" || design == "board_orb") Typeface.create("sans-serif-thin", Typeface.NORMAL) else bold
            fontFeatureSettings = "tnum"
            setTextColor(when {
                land && design in listOf("board_c", "board_f", "board_g") -> YELLOW
                c -> NAVY
                else -> accentClock
            })
            setShadowLayer(dp(6f), 0f, 0f, Color.TRANSPARENT)
        }
        if (land) {
            boardClock.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 120f * p.clockScaleLand / 100f * (if (p.landscapeClockOnly) 1.6f else 1f))
                gravity = Gravity.CENTER
            }
            boardRoot.setPadding(side, dp(14f).toInt(), side, dp(14f).toInt())
            boardRoot.addView(boardClock, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            return
        }

        if (design in NEW_BOARDS) {
            buildBoardNew(scale)
            return
        }
        if (design == "board_f" || design == "board_g") {
            buildBoardFG(side, scale)
            return
        }

        boardInfo.apply {
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(withAlpha(infoColor(), 0.9f))
            gravity = Gravity.START
        }
        boardAlarm.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val bs = dp(16f).toInt()
        boardAlarm.addView(boardBell, LinearLayout.LayoutParams(bs, bs).apply { marginEnd = dp(5f).toInt() })
        boardAlarmText.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(YELLOW)
        }
        boardAlarm.addView(boardAlarmText, wrap())
        boardRows.orientation = LinearLayout.VERTICAL
        boardFooter.orientation = LinearLayout.VERTICAL

        fun tv(t: String, sp: Float, col: Int, b: Boolean = false) = TextView(this).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(col)
            if (b) typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }

        if (c) {
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(YELLOW)
                setPadding(side, dp(14f).toInt(), side, dp(14f).toInt())
            }
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(tv("Vertrek", 24f, NAVY, true))
            left.addView(tv("Вылет · Departures", 13f, NAVY))
            header.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            boardClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 46f * scale)
            header.addView(boardClock, wrap())
            boardRoot.addView(header, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            boardInfo.setPadding(side, dp(12f).toInt(), side, 0)
            boardAlarm.setPadding(side, dp(6f).toInt(), side, 0)
            boardFooter.setPadding(side, dp(14f).toInt(), side, dp(16f).toInt())
        } else {
            boardClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 92f * scale)
            boardClock.gravity = Gravity.START
            boardRoot.setPadding(dp(4f).toInt(), 0, dp(4f).toInt(), 0)
            boardRoot.addView(boardClock, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            boardInfo.setPadding(dp(4f).toInt(), dp(2f).toInt(), 0, 0)
            boardAlarm.setPadding(dp(4f).toInt(), dp(6f).toInt(), 0, 0)
            boardFooter.setPadding(dp(4f).toInt(), dp(14f).toInt(), dp(4f).toInt(), 0)
        }
        boardRoot.addView(boardInfo, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
        if (!c) {
            boardRoot.addView(tv("ВЫЛЕТЫ", 12f, Color.rgb(110, 120, 135), true).apply {
                letterSpacing = 0.15f
                setPadding(dp(4f).toInt(), dp(18f).toInt(), 0, dp(4f).toInt())
            })
        }
        boardRoot.addView(boardRows, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = if (c) dp(12f).toInt() else 0 })
        boardRoot.addView(boardFooter, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        boardFooter.addView(blocksBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        renderInfoLine()
        renderAlarm()
        renderBoardRows()
    }

    private fun textV(t: String, sp: Float, col: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(col)
        if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }

    private fun lpMW() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    /** Табло «Вокзал» (F) и «Посадочный талон» (G). */
    private fun buildBoardFG(side: Int, scale: Float) {
        val g = design == "board_g"
        boardInfo.apply {
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(withAlpha(infoColor(), 0.95f))
            gravity = Gravity.START
        }
        boardAlarm.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val bs = dp(16f).toInt()
        boardAlarm.addView(boardBell, LinearLayout.LayoutParams(bs, bs).apply { marginEnd = dp(5f).toInt() })
        boardAlarmText.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(boardAlarmColor())
        }
        boardAlarm.addView(boardAlarmText, wrap())
        boardRows.orientation = LinearLayout.VERTICAL
        boardFooter.orientation = LinearLayout.VERTICAL

        if (!g) {
            // --- вокзал: синяя шапка, колонки, строки с жёлтым временем
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.rgb(0, 60, 150))
                setPadding(side, dp(12f).toInt(), side, dp(12f).toInt())
            }
            header.addView(textV("Vertrek · Отправление", 18f, Color.WHITE, true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            boardClock.setTextColor(Color.WHITE)
            boardClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 46f * scale)
            header.addView(boardClock, wrap())
            boardRoot.addView(header, lpMW())
            boardInfo.setPadding(side, dp(10f).toInt(), side, 0)
            boardRoot.addView(boardInfo, lpMW())
            boardAlarm.setPadding(side, dp(6f).toInt(), side, 0)
            boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
            val cols = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(side, dp(14f).toInt(), side, dp(6f).toInt())
            }
            val gray = Color.rgb(120, 120, 120)
            cols.addView(textV("Время", 13f, gray), LinearLayout.LayoutParams(dp(108f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
            cols.addView(textV("Куда", 13f, gray), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            cols.addView(textV("Статус", 13f, gray), wrap())
            boardRoot.addView(cols, lpMW())
            boardRoot.addView(boardRows, lpMW())
            boardFooter.setPadding(side, dp(14f).toInt(), side, dp(10f).toInt())
            boardRoot.addView(boardFooter, lpMW())
        } else {
            // --- посадочный талон: светлая карточка с перфорацией и штрихкодом
            val r = dp(26f)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = r
                    setColor(Color.rgb(245, 240, 228))
                }
            }
            val band = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                    setColor(Color.rgb(18, 40, 90))
                }
                setPadding(side, dp(16f).toInt(), side, dp(16f).toInt())
            }
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(textV("BOARDING PASS", 18f, Color.WHITE, true))
            left.addView(textV("Посадочный талон", 12f, Color.rgb(190, 205, 240)))
            band.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            boardClock.setTextColor(YELLOW)
            boardClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f * scale)
            band.addView(boardClock, wrap())
            card.addView(band, lpMW())
            boardInfo.setPadding(side, dp(12f).toInt(), side, 0)
            card.addView(boardInfo, lpMW())
            boardAlarm.setPadding(side, dp(6f).toInt(), side, 0)
            card.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
            boardRows.setPadding(side, dp(6f).toInt(), side, 0)
            card.addView(boardRows, lpMW())
            card.addView(BarcodeView(this), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64f).toInt()
            ).apply { topMargin = dp(8f).toInt() })
            boardRoot.addView(card, lpMW())
            boardFooter.setPadding(dp(4f).toInt(), dp(14f).toInt(), dp(4f).toInt(), 0)
            boardRoot.addView(boardFooter, lpMW())
        }
        boardFooter.addView(blocksBox, lpMW())
        renderInfoLine()
        renderAlarm()
        renderBoardRows()
    }

    private fun hair(): View = View(this).apply { setBackgroundColor(Color.argb(110, 150, 145, 135)) }
    private fun hairLp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f).toInt().coerceAtLeast(1))

    /** Дизайны I (журнал), J (мягкие карточки), K (таймлайн), L (крупная типографика). */
    private fun buildBoardNew(scale: Float) {
        val d = design
        val muted = Color.rgb(150, 145, 135)
        boardInfo.apply {
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(withAlpha(accentInfo, 0.85f))
            gravity = Gravity.START
        }
        boardAlarm.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val bs = dp(16f).toInt()
        boardAlarm.addView(boardBell, LinearLayout.LayoutParams(bs, bs).apply { marginEnd = dp(5f).toInt() })
        boardAlarmText.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(accentClock)
        }
        boardAlarm.addView(boardAlarmText, wrap())
        boardRows.orientation = LinearLayout.VERTICAL
        boardFooter.orientation = LinearLayout.VERTICAL
        val pad = dp(4f).toInt()
        boardRoot.setPadding(pad, 0, pad, 0)
        boardClock.gravity = Gravity.START
        boardClock.setTextColor(accentClock)
        boardFooter.setPadding(pad, dp(16f).toInt(), pad, 0)

        when (d) {
            "board_i" -> {
                boardAux.apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    letterSpacing = 0.15f
                    setTextColor(withAlpha(accentInfo, 0.6f))
                    setPadding(pad, 0, 0, dp(10f).toInt())
                }
                boardRoot.addView(boardAux, lpMW())
                boardRoot.addView(hair(), hairLp())
                boardClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 120f * scale)
                boardClock.setPadding(0, dp(4f).toInt(), 0, dp(4f).toInt())
                boardRoot.addView(boardClock, lpMW())
                boardClock.post { fitText(boardClock, 120f * scale) }
                boardRoot.addView(hair(), hairLp())
                boardInfo.setPadding(pad, dp(10f).toInt(), 0, 0)
                boardRoot.addView(boardInfo, lpMW())
                boardAlarm.setPadding(pad, dp(6f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
                boardRoot.addView(TextView(this).apply {
                    text = "Сегодня"
                    typeface = Typeface.create("serif", Typeface.ITALIC)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                    setTextColor(withAlpha(accentCal, 0.95f))
                    setPadding(pad, dp(22f).toInt(), 0, dp(8f).toInt())
                }, lpMW())
            }
            "board_j" -> {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(28f)
                        setColor(Color.rgb(28, 30, 42))
                    }
                    setPadding(dp(20f).toInt(), dp(12f).toInt(), dp(20f).toInt(), dp(18f).toInt())
                }
                boardClock.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                boardClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 84f * scale)
                card.addView(boardClock, wrap())
                boardAux.apply {
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(Color.rgb(190, 205, 255))
                    setPadding(dp(12f).toInt(), dp(4f).toInt(), dp(12f).toInt(), dp(4f).toInt())
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(14f)
                        setColor(Color.rgb(48, 56, 90))
                    }
                }
                card.addView(boardAux, wrap().apply { topMargin = dp(2f).toInt() })
                boardRoot.addView(card, lpMW())
                boardInfo.setPadding(pad, dp(14f).toInt(), 0, 0)
                boardRoot.addView(boardInfo, lpMW())
                boardAlarm.setPadding(pad, dp(6f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
                boardRows.setPadding(0, dp(4f).toInt(), 0, 0)
            }
            "board_orb" -> {
                val ov = OrbitView(this)
                orbitView = ov
                boardRoot.addView(ov, lpMW().apply { topMargin = dp(4f).toInt() })
                boardClock.apply {
                    gravity = Gravity.CENTER
                    setTextColor(accentClock)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 84f * scale)
                }
                boardRoot.addView(boardClock, lpMW())
                boardClock.post { fitText(boardClock, 84f * scale) }
                boardInfo.apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4f).toInt(), 0, 0)
                }
                boardRoot.addView(boardInfo, lpMW())
                boardAlarm.setPadding(0, dp(6f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.CENTER_HORIZONTAL })
                boardRows.setPadding(pad + dp(18f).toInt(), dp(16f).toInt(), 0, 0)
            }
            "board_ny" -> {
                fun bg(col: Int, r: Float = 30f) = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(r)
                    setColor(col)
                }
                val cream = Color.rgb(244, 236, 220)
                val red = Color.rgb(210, 50, 50)
                val green = Color.rgb(20, 110, 60)
                val top = FrameLayout(this)
                boardClock.apply {
                    gravity = Gravity.START
                    setTextColor(accentClock)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 84f * scale)
                }
                val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                left.addView(boardClock, lpMW())
                boardAux.apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(Color.rgb(150, 154, 170))
                    gravity = Gravity.START
                }
                left.addView(boardAux, lpMW())
                top.addView(left, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = dp(8f).toInt() })
                top.addView(NyTreeView(this).also { nyTree = it; it.setLevel(batLevel, batCharging, p.showBattery) }, FrameLayout.LayoutParams(dp(120f).toInt(), dp(140f).toInt(), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(6f).toInt() })
                boardRoot.addView(top, lpMW().apply { topMargin = dp(4f).toInt() })
                boardAlarm.setPadding(pad + dp(6f).toInt(), dp(4f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })

                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg(cream)
                    clipToOutline = true
                }
                val band = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setBackgroundColor(red)
                    setPadding(dp(20f).toInt(), dp(8f).toInt(), dp(20f).toInt(), dp(8f).toInt())
                }
                band.addView(textV("WOORD VAN DE DAG", 12f, Color.WHITE, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                band.addView(textV("B1", 12f, Color.WHITE, true), wrap())
                card.addView(band, lpMW())
                val body = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20f).toInt(), dp(10f).toInt(), dp(20f).toInt(), dp(14f).toInt())
                }
                val w = nyWord
                val sy = nySaying
                body.addView(textV(w?.w ?: "", 30f, Color.rgb(30, 60, 40), true), lpMW())
                body.addView(textV(w?.tr ?: "", 18f, red, true), lpMW())
                body.addView(textV(w?.ex ?: "", 15f, Color.rgb(50, 50, 45)), lpMW().apply { topMargin = dp(8f).toInt() })
                body.addView(textV(w?.exr ?: "", 12f, Color.rgb(120, 115, 100)), lpMW())
                body.addView(View(this).apply { setBackgroundColor(Color.rgb(205, 195, 175)) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f).toInt()).apply { topMargin = dp(10f).toInt(); bottomMargin = dp(8f).toInt() })
                body.addView(textV("SPREEKWOORD", 11f, green, true), lpMW())
                body.addView(textV(sy?.t ?: "", 16f, Color.rgb(30, 60, 40), true).apply { typeface = Typeface.create("serif", Typeface.BOLD_ITALIC) }, lpMW())
                body.addView(textV(sy?.tr ?: "", 12f, Color.rgb(120, 115, 100)), lpMW())
                val fc = nyFact
                body.addView(View(this).apply { setBackgroundColor(Color.rgb(205, 195, 175)) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f).toInt()).apply { topMargin = dp(8f).toInt(); bottomMargin = dp(8f).toInt() })
                body.addView(textV("WIST JE DAT? · НИДЕРЛАНДЫ", 11f, red, true), lpMW())
                body.addView(textV(fc?.t ?: "", 14f, Color.rgb(50, 50, 45)), lpMW())
                body.addView(textV(fc?.tr ?: "", 12f, Color.rgb(120, 115, 100)), lpMW())
                card.addView(body, lpMW())
                boardRoot.addView(card, lpMW().apply { topMargin = dp(6f).toInt() })

                val tiles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val dc = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg(green, 26f)
                    setPadding(dp(18f).toInt(), dp(10f).toInt(), dp(12f).toInt(), dp(12f).toInt())
                }
                dc.addView(textV("ДО НОВОГО ГОДА", 11f, Color.rgb(200, 235, 210), true), lpMW())
                val dl = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
                nyDays = textV("—", 48f, Color.WHITE, true)
                dl.addView(nyDays, wrap())
                dl.addView(textV("дней", 18f, Color.rgb(200, 235, 210)).apply { setPadding(dp(8f).toInt(), 0, 0, dp(8f).toInt()) }, wrap())
                dc.addView(dl, lpMW())
                val ec = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg(Color.rgb(34, 36, 48), 26f)
                    setPadding(dp(18f).toInt(), dp(10f).toInt(), dp(12f).toInt(), dp(12f).toInt())
                }
                ec.addView(textV("СЛЕДУЮЩЕЕ", 11f, Color.rgb(150, 154, 170), true), lpMW())
                nyNextTime = textV("—", 34f, Color.rgb(255, 205, 90), true)
                nyNextTitle = textV("", 14f, Color.rgb(215, 218, 230)).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
                ec.addView(nyNextTime, lpMW()); ec.addView(nyNextTitle, lpMW())
                tiles.addView(dc, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(4f).toInt() })
                tiles.addView(ec, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(4f).toInt() })
                boardRoot.addView(tiles, lpMW().apply { topMargin = dp(8f).toInt() })
                boardRows.setPadding(0, dp(8f).toInt(), 0, 0)
            }
            "board_b1", "board_b3", "board_b4" -> {
                fun bg(col: Int) = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(28f)
                    setColor(col)
                }
                fun tileCol(col: Int, pad: Int = 18) = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg(col)
                    setPadding(dp(pad.toFloat()).toInt(), dp(12f).toInt(), dp(12f).toInt(), dp(14f).toInt())
                }
                fun sqTile(col: Int, content: View) = SquareFrame(this).apply {
                    background = bg(col)
                    addView(content, android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
                fun spacer() = View(this)
                fun two(a: View, b: View) = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f).toInt() })
                    addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT.let { ViewGroup.LayoutParams.WRAP_CONTENT }, 1f).apply { marginStart = dp(4f).toInt() })
                }
                val gray = Color.rgb(150, 154, 170)
                val tileBg = when (d) { "board_b1" -> Color.rgb(24, 26, 32); "board_b3" -> Color.rgb(34, 36, 48); else -> Color.rgb(26, 28, 38) }
                val clockTile = LinearLayout(this).apply {
                    orientation = if (d == "board_b4") LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                    gravity = if (d == "board_b4") Gravity.BOTTOM else Gravity.NO_GRAVITY
                    background = bg(tileBg)
                    setPadding(dp(18f).toInt(), dp(4f).toInt(), dp(18f).toInt(), dp(10f).toInt())
                }
                boardClock.apply {
                    gravity = if (d == "board_b3") Gravity.CENTER else Gravity.START
                    setTextColor(accentClock)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, (if (d == "board_b4") 80f else 96f) * scale)
                }
                if (d == "board_b4") {
                    clockTile.addView(boardClock, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    boardAux.apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(gray)
                        setPadding(0, 0, 0, dp(14f).toInt())
                    }
                    clockTile.addView(boardAux, wrap())
                } else {
                    clockTile.addView(boardClock, lpMW())
                }
                boardClock.post { fitText(boardClock, (if (d == "board_b4") 80f else 96f) * scale) }
                boardRoot.addView(clockTile, lpMW().apply { topMargin = dp(4f).toInt() })
                boardAlarm.setPadding(pad + dp(6f).toInt(), dp(6f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
                val top8 = lpMW().apply { topMargin = dp(8f).toInt() }
                when (d) {
                    "board_b1" -> {
                        val amber = Color.rgb(255, 170, 60)
                        val wc = tileCol(tileBg)
                        sqTemp = textV("—", 52f, amber, true)
                        sqWx = textV("", 13f, gray)
                        wc.addView(sqTemp, wrap()); wc.addView(sqWx, wrap().apply { topMargin = dp(10f).toInt() })
                        val dc = tileCol(tileBg)
                        sqDay = textV("", 52f, Color.WHITE, true)
                        sqMon = textV("", 16f, gray)
                        dc.addView(sqDay, wrap()); dc.addView(sqMon, wrap().apply { topMargin = dp(10f).toInt() })
                        boardRoot.addView(two(wc, dc), top8)
                        val nc = tileCol(amber, 20)
                        val brown = Color.rgb(60, 35, 0)
                        sqLabel = textV("СЛЕДУЮЩЕЕ", 12f, brown, true)
                        sqCount = textV("—", 54f, Color.rgb(30, 16, 0), true)
                        sqTitle = textV("", 20f, Color.rgb(30, 16, 0), true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
                        nc.addView(sqLabel, lpMW())
                        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                        line.addView(sqCount, wrap())
                        line.addView(sqTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14f).toInt() })
                        nc.addView(line, lpMW())
                        if (p.bentoNext) boardRoot.addView(nc, top8)
                    }
                    "board_b3" -> {
                        val wk = WeekStripView(this)
                        weekView = wk
                        boardRoot.addView(wk, top8)
                        val wc = tileCol(Color.rgb(230, 190, 85))
                        val dark = Color.rgb(40, 30, 5)
                        sqTemp = textV("—", 52f, dark, true)
                        sqWx = textV("", 13f, Color.rgb(80, 62, 18))
                        wc.addView(sqTemp, wrap()); wc.addView(sqWx, wrap().apply { topMargin = dp(14f).toInt() })
                        wc.minimumHeight = dp(140f).toInt()
                        val navy = Color.rgb(10, 30, 60)
                        val cc = tileCol(Color.rgb(125, 180, 235))
                        cc.addView(textV("до события", 14f, navy, true), wrap())
                        sqCount = textV("—", 58f, navy, true)
                        cc.addView(sqCount, wrap())
                        cc.minimumHeight = dp(140f).toInt()
                        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        r.addView(wc, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f).toInt() })
                        r.addView(cc, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4f).toInt() })
                        boardRoot.addView(r, top8)
                    }
                    else -> { // board_b4
                        val ring = BatteryRingView(this)
                        sqRing = ring
                        val tc = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(16f).toInt(), dp(12f).toInt(), dp(14f).toInt(), dp(14f).toInt())
                        }
                        sqTemp = textV("—", 46f, Color.rgb(255, 205, 90), true)
                        sqWx = textV("", 13f, gray)
                        sqBarLbl = textV("", 12f, gray)
                        val bar = BarView(this, Color.rgb(255, 205, 90))
                        sqBar = bar
                        tc.addView(sqTemp, wrap())
                        tc.addView(spacer(), LinearLayout.LayoutParams(1, 0, 1f))
                        tc.addView(sqWx, wrap())
                        tc.addView(sqBarLbl, wrap().apply { topMargin = dp(8f).toInt() })
                        tc.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6f).toInt()).apply { topMargin = dp(3f).toInt() })
                        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        r.addView(sqTile(tileBg, ring), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f).toInt() })
                        r.addView(sqTile(tileBg, tc), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4f).toInt() })
                        boardRoot.addView(r, top8)
                        val nc = tileCol(tileBg, 20)
                        sqLabel = textV("СЛЕДУЮЩЕЕ", 12f, gray, true)
                        sqCount = textV("—", 44f, Color.rgb(120, 200, 255), true)
                        sqTitle = textV("", 20f, Color.rgb(235, 238, 248), true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
                        val nb = BarView(this, Color.rgb(120, 200, 255))
                        sqNextBar = nb
                        nc.addView(sqLabel, lpMW())
                        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                        line.addView(sqCount, wrap())
                        line.addView(sqTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14f).toInt() })
                        nc.addView(line, lpMW())
                        nc.addView(nb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6f).toInt()).apply { topMargin = dp(8f).toInt() })
                        if (p.bentoNext) boardRoot.addView(nc, top8)
                    }
                }
                boardRows.setPadding(0, dp(8f).toInt(), 0, 0)
            }
            "board_sq" -> {
                fun bg(col: Int) = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(28f)
                    setColor(col)
                }
                fun tile(col: Int, content: View) = SquareFrame(this).apply {
                    background = bg(col)
                    addView(content, android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
                fun col(pad: Int = 16) = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(pad.toFloat()).toInt(), dp(12f).toInt(), dp(10f).toInt(), dp(14f).toInt())
                }
                fun spacer() = View(this)
                val clockTile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg(Color.rgb(30, 34, 46))
                    setPadding(dp(16f).toInt(), dp(6f).toInt(), dp(16f).toInt(), dp(10f).toInt())
                }
                boardClock.apply {
                    gravity = Gravity.CENTER
                    setTextColor(accentClock)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 100f * scale)
                }
                clockTile.addView(boardClock, lpMW())
                boardClock.post { fitText(boardClock, 100f * scale) }
                boardRoot.addView(clockTile, lpMW().apply { topMargin = dp(4f).toInt() })
                boardAlarm.setPadding(pad + dp(6f).toInt(), dp(6f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })

                val ring = BatteryRingView(this)
                sqRing = ring
                val wc = col()
                val dark = Color.rgb(40, 30, 5)
                sqTemp = textV("—", 44f, dark, true)
                sqWx = textV("", 13f, Color.rgb(80, 62, 18))
                wc.addView(sqTemp, wrap()); wc.addView(spacer(), LinearLayout.LayoutParams(1, 0, 1f)); wc.addView(sqWx, wrap())
                val navy = Color.rgb(10, 30, 60)
                val cc = col()
                cc.addView(textV("ДО СОБЫТИЯ", 11f, navy, true), wrap())
                sqCount = textV("—", 50f, navy, true)
                cc.addView(sqCount, wrap())
                cc.addView(spacer(), LinearLayout.LayoutParams(1, 0, 1f))
                sqTitle = textV("", 14f, navy, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
                cc.addView(sqTitle, lpMW())
                val brown = Color.rgb(70, 15, 10)
                val dc = col()
                sqDow = textV("", 17f, brown, true)
                sqDay = textV("", 62f, brown, true)
                sqMon = textV("", 15f, brown, true)
                dc.addView(sqDow, wrap()); dc.addView(sqDay, wrap()); dc.addView(spacer(), LinearLayout.LayoutParams(1, 0, 1f)); dc.addView(sqMon, wrap())
                fun trow(a: View, b: View) = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f).toInt() })
                    addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4f).toInt() })
                }
                boardRoot.addView(trow(tile(Color.rgb(30, 34, 46), ring), tile(Color.rgb(255, 205, 90), wc)),
                    lpMW().apply { topMargin = dp(8f).toInt() })
                boardRoot.addView(trow(tile(Color.rgb(120, 180, 255), cc), tile(Color.rgb(255, 130, 110), dc)),
                    lpMW().apply { topMargin = dp(8f).toInt() })
                boardRows.setPadding(pad + dp(6f).toInt(), dp(12f).toInt(), 0, 0)
            }
            "board_u" -> {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val left = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(pad + dp(8f).toInt(), dp(70f).toInt(), 0, 0)
                }
                boardClock.apply {
                    gravity = Gravity.START
                    setTextColor(accentClock)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 64f * scale)
                }
                boardAux.apply {
                    includeFontPadding = false
                    typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
                    fontFeatureSettings = "tnum"
                    setTextColor(accentClock)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 64f * scale)
                }
                left.addView(boardClock, wrap())
                left.addView(boardAux, wrap())
                row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.34f))
                val dl = DayLineView(this, accentCal, accentInfo)
                dayLine = dl
                row.addView(dl, LinearLayout.LayoutParams(0, dp(420f).toInt(), 0.66f))
                boardRoot.addView(row, lpMW())
                boardInfo.setPadding(pad + dp(8f).toInt(), dp(8f).toInt(), 0, 0)
                boardRoot.addView(boardInfo, lpMW())
                boardAlarm.setPadding(pad + dp(8f).toInt(), dp(6f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
                boardRows.setPadding(pad + dp(8f).toInt(), dp(12f).toInt(), 0, 0)
            }
            "board_v" -> {
                val term = termColor()
                val dim = withAlpha(term, 0.55f)
                val glow = Color.argb(150, Color.red(term), Color.green(term), Color.blue(term))
                fun lbl(t: String) = textV(t, 14f, dim).apply {
                    typeface = Typeface.MONOSPACE
                    setPadding(pad, dp(14f).toInt(), 0, 0)
                }
                boardRoot.addView(lbl("МурAOD READY.").apply { setPadding(pad, 0, 0, 0) }, lpMW())
                boardRoot.addView(lbl("> TIME"), lpMW())
                boardClock.apply {
                    typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    gravity = Gravity.START
                    setTextColor(term)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 76f * scale)
                    setShadowLayer(dp(8f), 0f, 0f, glow)
                    setPadding(pad, 0, 0, 0)
                }
                boardRoot.addView(boardClock, lpMW())
                boardClock.post { fitText(boardClock, 76f * scale) }
                boardRoot.addView(lbl("> DATE"), lpMW())
                boardAux.apply {
                    typeface = Typeface.MONOSPACE
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                    setTextColor(term)
                    setShadowLayer(dp(6f), 0f, 0f, glow)
                    setPadding(pad, 0, 0, 0)
                }
                boardRoot.addView(boardAux, lpMW())
                boardRoot.addView(lbl("> STATUS"), lpMW())
                boardInfo.apply {
                    typeface = Typeface.MONOSPACE
                    setPadding(pad, 0, 0, 0)
                    setShadowLayer(dp(5f), 0f, 0f, glow)
                }
                boardRoot.addView(boardInfo, lpMW())
                boardAlarm.setPadding(pad, dp(4f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
                boardRoot.addView(lbl("> EVENTS"), lpMW())
                boardRows.setPadding(0, dp(4f).toInt(), 0, 0)
            }
            "board_z" -> {
                fun bg(col: Int, r: Float = 28f) = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(r)
                    setColor(col)
                }
                val clockTile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg(Color.rgb(34, 36, 48))
                    setPadding(dp(20f).toInt(), dp(8f).toInt(), dp(20f).toInt(), dp(12f).toInt())
                }
                boardClock.apply {
                    gravity = Gravity.START
                    setTextColor(accentClock)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 96f * scale)
                }
                clockTile.addView(boardClock, lpMW())
                boardClock.post { fitText(boardClock, 96f * scale) }
                boardRoot.addView(clockTile, lpMW().apply { topMargin = dp(4f).toInt() })
                boardAlarm.setPadding(pad + dp(6f).toInt(), dp(6f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })

                val dark = Color.rgb(30, 26, 10)
                val wTile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg(Color.rgb(230, 190, 85))
                    setPadding(dp(18f).toInt(), dp(12f).toInt(), dp(14f).toInt(), dp(14f).toInt())
                }
                bentoTemp = textV("—", 46f, dark, true)
                bentoWx = textV("", 14f, Color.rgb(70, 56, 20))
                bentoBat = textV("", 14f, Color.rgb(70, 56, 20))
                wTile.addView(bentoTemp, wrap())
                wTile.addView(bentoWx, wrap().apply { topMargin = dp(8f).toInt() })
                wTile.addView(bentoBat, wrap())
                val dTile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg(Color.rgb(125, 180, 235))
                    setPadding(dp(18f).toInt(), dp(12f).toInt(), dp(14f).toInt(), dp(14f).toInt())
                }
                val navy = Color.rgb(10, 30, 60)
                bentoDow = textV("", 18f, navy, true)
                bentoDay = textV("", 60f, navy, true)
                bentoMon = textV("", 16f, navy, true)
                dTile.addView(bentoDow, wrap())
                dTile.addView(bentoDay, wrap())
                dTile.addView(bentoMon, wrap())
                val tr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                tr.addView(wTile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(4f).toInt() })
                tr.addView(dTile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(4f).toInt() })
                boardRoot.addView(tr, lpMW().apply { topMargin = dp(8f).toInt() })
                boardRows.setPadding(0, dp(8f).toInt(), 0, 0)
            }
            "board_q", "board_t" -> {
                val own = p.colorIdxFor("clock") >= 0
                val gc = GlyphClockView(this, if (d == "board_q") 0 else 1,
                    if (own) accentClock else if (d == "board_q") Color.rgb(210, 70, 70) else Color.rgb(235, 120, 110))
                glyphClock = gc
                boardRoot.addView(gc, lpMW().apply { topMargin = dp(4f).toInt() })
                boardAux.apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    letterSpacing = 0.1f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(Color.rgb(190, 175, 150))
                    setPadding(pad + dp(4f).toInt(), dp(10f).toInt(), 0, 0)
                }
                boardRoot.addView(boardAux, lpMW())
                boardInfo.setPadding(pad + dp(4f).toInt(), dp(8f).toInt(), 0, 0)
                boardRoot.addView(boardInfo, lpMW())
                boardAlarm.setPadding(pad + dp(4f).toInt(), dp(6f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
                boardRows.setPadding(0, dp(16f).toInt(), 0, 0)
            }
            "board_s" -> {
                val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                boardClock.apply {
                    gravity = Gravity.START
                    setTextColor(accentClock)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 84f * scale)
                }
                left.addView(boardClock, lpMW())
                boardClock.post { fitText(boardClock, 84f * scale) }
                boardAux.apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    letterSpacing = 0.1f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(Color.rgb(210, 150, 140))
                    setPadding(pad, dp(2f).toInt(), 0, 0)
                }
                left.addView(boardAux, lpMW())
                top.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                top.addView(YarnBallView(this), LinearLayout.LayoutParams(dp(64f).toInt(), dp(64f).toInt()).apply {
                    marginStart = dp(8f).toInt()
                    topMargin = dp(10f).toInt()
                })
                boardRoot.addView(top, lpMW())
                boardInfo.setPadding(pad, dp(10f).toInt(), 0, 0)
                boardRoot.addView(boardInfo, lpMW())
                boardAlarm.setPadding(pad, dp(6f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
                boardRoot.addView(ThreadView(this), LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(18f).toInt()))
                boardRows.setPadding(0, 0, 0, 0)
            }
            "board_m", "board_n", "board_p" -> {
                val cream = Color.rgb(240, 228, 205)
                val kind = if (d == "board_n") 1 else 0
                val base = when (d) {
                    "board_m" -> Color.rgb(190, 70, 70)
                    "board_p" -> Color.rgb(120, 90, 150)
                    else -> Color.rgb(24, 34, 64)
                }
                val vp = if (d == "board_n") 46f else 20f
                val panel = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = KnitDrawable(kind, base, dp(if (kind == 1) 4f else 32f), resources.displayMetrics.density)
                    setPadding(dp(18f).toInt(), dp(vp).toInt(), dp(18f).toInt(), dp(vp).toInt())
                }
                boardClock.apply {
                    gravity = Gravity.CENTER
                    setTextColor(cream)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 92f * scale)
                    setShadowLayer(dp(2f), dp(1.5f), dp(1.5f), Color.argb(200, 0, 0, 0))
                }
                panel.addView(boardClock, lpMW())
                boardClock.post { fitText(boardClock, 92f * scale) }
                boardAux.apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    letterSpacing = 0.1f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(cream)
                    setShadowLayer(dp(2f), dp(1f), dp(1f), Color.argb(200, 0, 0, 0))
                }
                panel.addView(boardAux, lpMW())
                boardRoot.addView(panel, lpMW().apply { topMargin = dp(4f).toInt() })
                boardInfo.setPadding(pad + dp(6f).toInt(), dp(14f).toInt(), 0, 0)
                boardRoot.addView(boardInfo, lpMW())
                boardAlarm.setPadding(pad + dp(6f).toInt(), dp(6f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
                if (d == "board_m") {
                    boardRoot.addView(View(this).apply {
                        background = KnitDrawable(2, Color.rgb(150, 60, 60), dp(5f), resources.displayMetrics.density)
                    }, lpMW().apply {
                        height = dp(10f).toInt()
                        topMargin = dp(14f).toInt()
                    })
                }
                boardRows.setPadding(0, dp(14f).toInt(), 0, 0)
            }
            "board_k" -> {
                boardClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 96f * scale)
                boardRoot.addView(boardClock, lpMW())
                boardInfo.setPadding(pad, 0, 0, 0)
                boardRoot.addView(boardInfo, lpMW())
                boardAlarm.setPadding(pad, dp(6f).toInt(), 0, 0)
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
                boardRows.setPadding(0, dp(18f).toInt(), 0, 0)
            }
            else -> { // board_l
                val coral = Color.rgb(255, 70, 50)
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(View(this).apply { setBackgroundColor(coral) },
                    LinearLayout.LayoutParams(dp(10f).toInt(), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                        marginEnd = dp(14f).toInt()
                    })
                val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                boardClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 190f * scale)
                boardAux.apply {
                    includeFontPadding = false
                    typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                    fontFeatureSettings = "tnum"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 190f * scale)
                    setTextColor(coral)
                }
                col.addView(boardClock, wrap())
                col.addView(boardAux, wrap().apply { topMargin = -dp(14f).toInt() })
                row.addView(col, wrap())
                boardRoot.addView(row, lpMW())
                boardInfo.setPadding(pad, dp(16f).toInt(), 0, dp(10f).toInt())
                boardRoot.addView(boardInfo, lpMW())
                boardAlarm.setPadding(pad, 0, 0, dp(8f).toInt())
                boardRoot.addView(boardAlarm, wrap().apply { gravity = Gravity.START })
                boardRoot.addView(View(this).apply { setBackgroundColor(accentCal) }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(2f).toInt()
                ))
                boardRows.setPadding(0, dp(8f).toInt(), 0, 0)
            }
        }
        boardRoot.addView(boardRows, lpMW())
        boardRoot.addView(boardFooter, lpMW())
        boardFooter.addView(blocksBox, lpMW())
        renderInfoLine()
        renderAlarm()
        renderBoardRows()
    }

    private fun updateBento() {
        val t = bentoTemp ?: return
        val n = Weather.cached(this)
        val ok = p.weatherOn && n != null && System.currentTimeMillis() - n.at < 3 * 3600_000L
        t.text = if (ok) Weather.temp(n!!) else "—"
        bentoWx?.text = if (ok) "${n!!.pressureMm} мм рт. ст." else "нет данных"
        bentoBat?.text = if (p.showBattery && batLevel >= 0) "заряд $batLevel%" else ""
        val now = Date()
        bentoDow?.text = SimpleDateFormat("EEEE", ru).format(now).replaceFirstChar { it.titlecase(ru) }
        bentoDay?.text = SimpleDateFormat("d", ru).format(now)
        bentoMon?.text = SimpleDateFormat("d MMMM", ru).format(now).substringAfter(' ')
    }

    private fun updateSq() {
        val t = sqTemp ?: return
        val n = Weather.cached(this)
        val ok = p.weatherOn && n != null && System.currentTimeMillis() - n.at < 3 * 3600_000L
        t.text = if (ok) Weather.temp(n!!) else "—"
        sqWx?.text = if (ok) "${n!!.pressureMm} мм рт. ст." else "нет данных"
        sqRing?.set(batLevel, batCharging)
        val now = Date()
        sqDow?.text = SimpleDateFormat("EEEE", ru).format(now).replaceFirstChar { it.titlecase(ru) }
        sqDay?.text = if (design == "board_b1")
            SimpleDateFormat("EE d", ru).format(now).replaceFirstChar { it.titlecase(ru) }
        else SimpleDateFormat("d", ru).format(now)
        sqMon?.text = SimpleDateFormat("d MMMM", ru).format(now).substringAfter(' ')
        val cal = java.util.Calendar.getInstance()
        val dayMin = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        sqBar?.set(dayMin / 1440f)
        sqBarLbl?.text = "день ${dayMin * 100 / 1440}%"
        val ev = nextEv
        val ms = System.currentTimeMillis()
        val tf = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
        val detail = design == "board_b1" || design == "board_b4"
        if (ev == null) {
            sqCount?.text = "—"
            sqTitle?.text = "событий нет"
            sqLabel?.text = "СЛЕДУЮЩЕЕ"
            sqNextBar?.set(0f)
        } else if (ev.begin <= ms) {
            sqCount?.text = if (detail) tf.format(Date(ev.begin)) else "идёт"
            sqTitle?.text = ev.title
            sqLabel?.text = "ИДЁТ СЕЙЧАС"
            sqNextBar?.set(1f)
        } else {
            val mins = (ev.begin - ms) / 60_000L
            val left = if (mins >= 1440) "${mins / 1440} дн" else "${mins / 60}:${"%02d".format(mins % 60)}"
            sqCount?.text = if (detail) tf.format(Date(ev.begin)) else left
            sqTitle?.text = ev.title
            sqLabel?.text = "СЛЕДУЮЩЕЕ · " + untilText(ev.begin - ms)
            val start = cal.apply { set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0) }.timeInMillis
            sqNextBar?.set(((ms - start).toFloat() / (ev.begin - start).coerceAtLeast(1L)).coerceIn(0f, 1f))
        }
    }

    private fun bentoRows(items: List<CalendarEvents.Item>) {
        val fmt = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
        fun bg(col: Int) = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(26f)
            setColor(col)
        }
        val first = items[0]
        val e0 = first.ev
        val dark = Color.rgb(40, 10, 5)
        val big = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(Color.rgb(235, 110, 90))
            setPadding(dp(20f).toInt(), dp(14f).toInt(), dp(16f).toInt(), dp(16f).toInt())
        }
        big.addView(textV("СЛЕДУЮЩЕЕ · " + statusText(first.offset, e0).uppercase(ru), 12f, Color.rgb(80, 22, 12), true), lpMW())
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        line.addView(textV(if (e0.allDay) "день" else fmt.format(Date(e0.begin)), if (e0.allDay) 22f else 40f, dark, true), wrap())
        line.addView(textV(e0.title, 20f, dark, true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14f).toInt() })
        big.addView(line, lpMW().apply { topMargin = dp(4f).toInt() })
        if (p.bentoNext) boardRows.addView(big, lpMW())
        items.drop(if (p.bentoNext) 1 else 0).chunked(2).forEach { pair ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { k, it ->
                val e = it.ev
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg(Color.rgb(40, 44, 56))
                    setPadding(dp(16f).toInt(), dp(12f).toInt(), dp(12f).toInt(), dp(12f).toInt())
                }
                tile.addView(textV(if (e.allDay) "день" else fmt.format(Date(e.begin)), if (e.allDay) 16f else 28f, Color.WHITE, true), wrap())
                tile.addView(textV(e.title, 15f, accentCal).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }, lpMW())
                tile.addView(textV(statusText(it.offset, e), 12f, Color.rgb(150, 156, 175)), lpMW())
                r.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (k == 0) marginEnd = dp(4f).toInt() else marginStart = dp(4f).toInt()
                })
            }
            if (pair.size == 1) r.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            boardRows.addView(r, lpMW().apply { topMargin = dp(8f).toInt() })
        }
    }

    private fun renderRowsNew(items: List<CalendarEvents.Item>) {
        val d = design
        if (d == "board_z") { bentoRows(items); return }
        if (d == "board_b1" || d == "board_b3" || d == "board_b4" || d == "board_ny") {
            val f = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
            val ms = System.currentTimeMillis()
            nextEv = items.map { it.ev }.firstOrNull { !it.allDay && it.end > ms }
            weekView?.setEvents(items.map { it.offset }.toSet())
            updateSq()
            updateNy()
            val tileCol = when (d) { "board_b1" -> Color.rgb(24, 26, 32); "board_b3" -> Color.rgb(34, 36, 48); else -> Color.rgb(26, 28, 38) }
            val first = nextEv
            items.forEach { item ->
                val e = item.ev
                if (d != "board_b3" && (d == "board_ny" || p.bentoNext) && e === first) return@forEach
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(22f)
                        setColor(tileCol)
                    }
                    setPadding(dp(20f).toInt(), dp(12f).toInt(), dp(14f).toInt(), dp(12f).toInt())
                }
                row.addView(TextView(this).apply {
                    text = if (e.allDay) "день" else f.format(Date(e.begin))
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 16f else 32f)
                    setTextColor(Color.WHITE)
                    minWidth = dp(92f).toInt()
                })
                val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                right.addView(textV(e.title, 20f, accentCal).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (item.offset != 0) right.addView(textV(statusText(item.offset, e), 12f, Color.rgb(150, 154, 170)))
                row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                boardRows.addView(row, lpMW().apply { topMargin = dp(8f).toInt() })
            }
            return
        }
        if (d == "board_sq" || d == "board_orb") {
            val f = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
            val ms = System.currentTimeMillis()
            if (d == "board_sq") {
                nextEv = items.map { it.ev }.firstOrNull { !it.allDay && it.end > ms }
                updateSq()
            }
            items.forEach { item ->
                val e = item.ev
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, dp(7f).toInt(), 0, dp(7f).toInt())
                }
                row.addView(TextView(this).apply {
                    text = if (e.allDay) "день" else f.format(Date(e.begin))
                    typeface = Typeface.create(if (d == "board_orb") "sans-serif-light" else "sans-serif-medium", Typeface.NORMAL)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 14f else 24f)
                    setTextColor(if (d == "board_orb") accentCal else Color.rgb(255, 205, 90))
                    minWidth = dp(84f).toInt()
                })
                val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                right.addView(textV(e.title, 20f, accentCal).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                right.addView(textV(statusText(item.offset, e), 12f, Color.rgb(130, 134, 150)))
                row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                boardRows.addView(row, lpMW())
            }
            return
        }
        if (d == "board_u") {
            val f = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
            val cal0 = java.util.Calendar.getInstance()
            val today = ArrayList<Pair<Int, String>>()
            items.forEach { item ->
                val e = item.ev
                if (item.offset == 0 && !e.allDay) {
                    cal0.timeInMillis = e.begin
                    today.add((cal0.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal0.get(java.util.Calendar.MINUTE)) to
                        (f.format(Date(e.begin)) + "  " + e.title))
                } else {
                    val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6f).toInt(), 0, dp(6f).toInt()) }
                    row.addView(textV(e.title, 17f, accentCal), lpMW())
                    row.addView(textV(statusText(item.offset, e), 12f, Color.rgb(120, 120, 120)), lpMW())
                    boardRows.addView(row, lpMW())
                }
            }
            dayLine?.setEvents(today)
            return
        }
        if (d == "board_v") {
            val term = termColor()
            val dim = withAlpha(term, 0.55f)
            val glow = Color.argb(150, Color.red(term), Color.green(term), Color.blue(term))
            val f = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
            val pad = dp(4f).toInt()
            items.forEachIndexed { i, item ->
                val e = item.ev
                val tm = if (e.allDay) "ДЕНЬ" else f.format(Date(e.begin))
                boardRows.addView(TextView(this).apply {
                    text = "[" + tm + "] " + e.title.uppercase(ru)
                    typeface = Typeface.MONOSPACE
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    setTextColor(term)
                    setShadowLayer(dp(5f), 0f, 0f, glow)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(pad, dp(8f).toInt(), 0, 0)
                }, lpMW())
                boardRows.addView(TextView(this).apply {
                    text = statusText(item.offset, e)
                    typeface = Typeface.MONOSPACE
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(dim)
                    setPadding(pad + dp(46f).toInt(), 0, 0, 0)
                }, lpMW())
            }
            boardRows.addView(TextView(this).apply {
                text = "> _"
                typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(term)
                setPadding(pad, dp(14f).toInt(), 0, 0)
            }, lpMW())
            return
        }
        val muted = Color.rgb(150, 145, 135)
        val amber = Color.rgb(255, 170, 60)
        val fmt = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
        val barColors = listOf(Color.rgb(120, 160, 255), Color.rgb(255, 170, 120), Color.rgb(130, 220, 170))
        if (d == "board_k") {
            // верхняя строка «Сейчас» с закрашенной точкой
            val now = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            now.addView(View(this), LinearLayout.LayoutParams(dp(58f).toInt(), 1))
            now.addView(TrackView(this, Color.rgb(70, 70, 76), amber, true, false, items.isNotEmpty()),
                LinearLayout.LayoutParams(dp(28f).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
            now.addView(textV("Сейчас", 18f, amber, true).apply { setPadding(0, dp(3f).toInt(), 0, dp(18f).toInt()) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            boardRows.addView(now, lpMW())
        }
        if (d == "board_i") boardRows.addView(hair(), hairLp())
        items.forEachIndexed { i, item ->
            val e = item.ev
            val time = if (e.allDay) "весь день" else fmt.format(Date(e.begin))
            val status = statusText(item.offset, e)
            when (d) {
                "board_i" -> {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(dp(4f).toInt(), dp(12f).toInt(), 0, dp(12f).toInt())
                    }
                    row.addView(TextView(this).apply {
                        text = time
                        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 14f else 22f)
                        setTextColor(accentCal)
                        minWidth = dp(84f).toInt()
                    })
                    val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    right.addView(TextView(this).apply {
                        text = e.title
                        typeface = Typeface.SERIF
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                        setTextColor(withAlpha(accentCal, 0.95f))
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    right.addView(textV(status, 13f, muted))
                    row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    boardRows.addView(row, lpMW())
                    boardRows.addView(hair(), hairLp())
                }
                "board_j" -> {
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = dp(24f)
                            setColor(Color.rgb(22, 24, 32))
                        }
                        setPadding(dp(16f).toInt(), dp(14f).toInt(), dp(14f).toInt(), dp(14f).toInt())
                    }
                    row.addView(View(this).apply {
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = dp(3f)
                            setColor(barColors[i % barColors.size])
                        }
                    }, LinearLayout.LayoutParams(dp(6f).toInt(), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                        marginEnd = dp(14f).toInt()
                    })
                    val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    mid.addView(TextView(this).apply {
                        text = time
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 16f else 28f)
                        setTextColor(accentCal)
                    })
                    mid.addView(textV(e.title, 17f, Color.rgb(205, 210, 225)).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    row.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    if (status.isNotEmpty() && status != "Сегодня") {
                        row.addView(textV(status, 13f, Color.rgb(170, 190, 255), true).apply {
                            setPadding(dp(10f).toInt(), dp(3f).toInt(), dp(10f).toInt(), dp(3f).toInt())
                            background = android.graphics.drawable.GradientDrawable().apply {
                                cornerRadius = dp(13f)
                                setColor(Color.rgb(40, 46, 70))
                            }
                        }, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginStart = dp(8f).toInt() })
                    }
                    boardRows.addView(row, lpMW().apply { topMargin = dp(10f).toInt() })
                }
                "board_q", "board_t" -> {
                    val own = if (d == "board_q") Color.rgb(210, 70, 70) else Color.rgb(235, 120, 110)
                    val cream = Color.rgb(240, 228, 205)
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(dp(4f).toInt(), dp(9f).toInt(), 0, dp(9f).toInt())
                    }
                    if (d == "board_q") {
                        row.addView(textV("✕", 16f, own, true).apply { setPadding(0, dp(6f).toInt(), dp(10f).toInt(), 0) })
                    } else {
                        val sym = listOf("○", "✕", "▲")[i % 3]
                        row.addView(TextView(this).apply {
                            text = sym
                            gravity = Gravity.CENTER
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                            setTextColor(own)
                            background = android.graphics.drawable.GradientDrawable().apply {
                                setStroke(dp(2f).toInt(), Color.rgb(100, 106, 125))
                                setColor(Color.TRANSPARENT)
                            }
                        }, LinearLayout.LayoutParams(dp(38f).toInt(), dp(38f).toInt()).apply { marginEnd = dp(12f).toInt() })
                    }
                    row.addView(TextView(this).apply {
                        text = time
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 14f else 24f)
                        setTextColor(cream)
                        minWidth = dp(76f).toInt()
                    })
                    val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    right.addView(textV(e.title, 20f, accentCal).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    right.addView(textV(status, 13f, Color.rgb(170, 155, 130)))
                    row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    boardRows.addView(row, lpMW())
                }
                "board_s" -> {
                    val brown = Color.rgb(70, 40, 40)
                    val tag = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = TagDrawable(resources.displayMetrics.density)
                        setPadding(dp(60f).toInt(), dp(12f).toInt(), dp(14f).toInt(), dp(12f).toInt())
                    }
                    val line1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    line1.addView(TextView(this).apply {
                        text = time
                        typeface = Typeface.create("sans-serif", Typeface.BOLD)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 16f else 28f)
                        setTextColor(brown)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    if (status.isNotEmpty() && status != "Сегодня") {
                        line1.addView(textV(status, 13f, Color.rgb(150, 70, 70), true))
                    }
                    tag.addView(line1, lpMW())
                    tag.addView(textV(e.title, 17f, Color.rgb(70, 50, 50), true).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    }, lpMW())
                    boardRows.addView(tag, lpMW().apply { marginStart = dp(4f).toInt(); marginEnd = dp(4f).toInt() })
                    if (i < items.size - 1) boardRows.addView(ThreadView(this), LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(12f).toInt()))
                }
                "board_m", "board_n" -> {
                    val cream = Color.rgb(240, 228, 205)
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(dp(8f).toInt(), dp(9f).toInt(), 0, dp(9f).toInt())
                    }
                    if (d == "board_n") {
                        row.addView(View(this).apply { setBackgroundColor(Color.rgb(200, 70, 80)) },
                            LinearLayout.LayoutParams(dp(7f).toInt(), dp(7f).toInt()).apply {
                                topMargin = dp(13f).toInt()
                                marginEnd = dp(10f).toInt()
                            })
                    }
                    row.addView(TextView(this).apply {
                        text = time
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 14f else 24f)
                        setTextColor(if (d == "board_n") accentCal else cream)
                        minWidth = dp(if (d == "board_n") 74f else 84f).toInt()
                    })
                    val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    right.addView(textV(e.title, 20f, accentCal).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    right.addView(textV(status, 13f, Color.rgb(215, 150, 140)))
                    row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    boardRows.addView(row, lpMW())
                }
                "board_p" -> {
                    val cream = Color.rgb(250, 240, 225)
                    val shades = listOf(Color.rgb(80, 130, 170), Color.rgb(190, 120, 80), Color.rgb(110, 150, 100))
                    val sh = Color.argb(200, 0, 0, 0)
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        background = KnitDrawable(0, shades[i % shades.size], dp(24f), resources.displayMetrics.density)
                        setPadding(dp(20f).toInt(), dp(14f).toInt(), dp(18f).toInt(), dp(14f).toInt())
                    }
                    val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    mid.addView(TextView(this).apply {
                        text = time
                        typeface = Typeface.create("sans-serif", Typeface.BOLD)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 16f else 28f)
                        setTextColor(cream)
                        setShadowLayer(dp(1.5f), dp(1f), dp(1f), sh)
                    })
                    mid.addView(textV(e.title, 17f, cream, true).apply {
                        setShadowLayer(dp(1.5f), dp(1f), dp(1f), sh)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    row.addView(mid, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    if (status.isNotEmpty() && status != "Сегодня") {
                        row.addView(textV(status, 13f, cream, true).apply {
                            setShadowLayer(dp(1.5f), dp(1f), dp(1f), sh)
                        }, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginStart = dp(8f).toInt() })
                    }
                    boardRows.addView(row, lpMW().apply { topMargin = dp(10f).toInt() })
                }
                "board_k" -> {
                    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    row.addView(textV(if (e.allDay) "весь\nдень" else time, 15f, muted).apply {
                        gravity = Gravity.END
                        setPadding(0, dp(4f).toInt(), dp(6f).toInt(), 0)
                    }, LinearLayout.LayoutParams(dp(58f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
                    row.addView(TrackView(this, Color.rgb(70, 70, 76), Color.rgb(200, 200, 205), false, true, i < items.size - 1),
                        LinearLayout.LayoutParams(dp(28f).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
                    val right = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(0, 0, 0, dp(18f).toInt())
                    }
                    right.addView(textV(e.title, 20f, accentCal, true).apply {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    right.addView(textV(status, 13f, amber))
                    row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    boardRows.addView(row, lpMW())
                }
                else -> { // board_l
                    val coral = Color.rgb(255, 70, 50)
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(dp(4f).toInt(), dp(8f).toInt(), 0, dp(8f).toInt())
                    }
                    row.addView(TextView(this).apply {
                        text = time
                        typeface = Typeface.create("sans-serif", Typeface.BOLD)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 14f else 22f)
                        setTextColor(coral)
                        minWidth = dp(92f).toInt()
                    })
                    val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    right.addView(textV(e.title, 21f, accentCal, true).apply {
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    right.addView(textV(status, 13f, Color.rgb(150, 150, 150)))
                    row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    boardRows.addView(row, lpMW())
                }
            }
        }
    }

    private fun renderRowsFG(items: List<CalendarEvents.Item>) {
        val g = design == "board_g"
        val side = dp(20f).toInt()
        val fmt = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
        val now = System.currentTimeMillis()
        fun sep() = View(this).apply {
            setBackgroundColor(if (g) Color.rgb(205, 200, 185) else Color.rgb(50, 50, 50))
        }
        val sepLp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f).toInt().coerceAtLeast(1)) }
        if (!g) boardRows.addView(sep(), sepLp())
        items.forEach { item ->
            val e = item.ev
            val time = if (e.allDay) "ВЕСЬ ДЕНЬ" else fmt.format(Date(e.begin))
            val status = statusText(item.offset, e)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            if (!g) {
                row.setPadding(side, dp(12f).toInt(), side, dp(12f).toInt())
                row.addView(TextView(this).apply {
                    text = time
                    typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 14f else 30f)
                    setTextColor(Color.rgb(255, 214, 0))
                    minWidth = dp(108f).toInt()
                })
                right.addView(textV(e.title, 19f, Color.WHITE, true).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                right.addView(textV(status, 14f, Color.rgb(150, 170, 200)))
                row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val soon = !e.allDay && item.offset == 0 && (e.begin <= now || e.begin - now < 3_600_000L)
                row.addView(View(this).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(if (soon) Color.rgb(0, 170, 70) else Color.rgb(70, 70, 70))
                    }
                }, LinearLayout.LayoutParams(dp(22f).toInt(), dp(22f).toInt()).apply { marginStart = dp(12f).toInt() })
            } else {
                row.setPadding(0, dp(10f).toInt(), 0, dp(10f).toInt())
                val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                left.addView(textV("ВРЕМЯ", 10f, Color.rgb(120, 120, 120)))
                left.addView(TextView(this).apply {
                    text = time
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 14f else 28f)
                    setTextColor(Color.rgb(18, 40, 90))
                })
                row.addView(left, LinearLayout.LayoutParams(dp(112f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
                right.addView(textV("РЕЙС", 10f, Color.rgb(120, 120, 120)))
                right.addView(textV(e.title, 18f, Color.rgb(20, 20, 20), true).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                right.addView(textV(status, 13f, Color.rgb(190, 60, 40)))
                row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            boardRows.addView(row, lpMW())
            boardRows.addView(sep(), sepLp())
        }
    }

    private fun updateBoardClock(cal: java.util.Calendar) {
        if (!boardOn || !::boardClock.isInitialized) return
        val is24 = DateFormat.is24HourFormat(this)
        val split = design == "board_l" || design == "board_u"
        val hh = ClockFaces.hourText(cal.get(java.util.Calendar.HOUR_OF_DAY), is24, pad = split)
        val mm = "%02d".format(cal.get(java.util.Calendar.MINUTE))
        dayLine?.setNow(cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE))
        orbitView?.setTime(cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE))
        if (split && !landscape) {
            boardClock.text = hh
            boardAux.text = mm
        } else {
            boardClock.text = "$hh:$mm"
        }
        when (design) {
            "board_i" -> boardAux.text = SimpleDateFormat("EEEE · d MMMM", ru).format(cal.time).uppercase(ru)
            "board_m", "board_n", "board_p", "board_q", "board_t" -> {
                boardAux.text = SimpleDateFormat("EEEE · d MMMM", ru).format(cal.time).uppercase(ru)
                glyphClock?.setTime(boardClock.text.toString())
            }
            "board_s" -> boardAux.text = SimpleDateFormat("EEEE · d MMMM", ru).format(cal.time).uppercase(ru)
            "board_ny" -> {
                boardAux.text = SimpleDateFormat("EEEE, d MMMM", ru).format(cal.time).replaceFirstChar { it.titlecase(ru) }
                updateNy()
            }
            "board_v" -> boardAux.text = SimpleDateFormat("EE dd.MM.yyyy", ru).format(cal.time).uppercase(ru)
            "board_z" -> updateBento()
            "board_sq", "board_b1", "board_b3" -> updateSq()
            "board_b4" -> {
                boardAux.text = SimpleDateFormat("EE dd.MM", ru).format(cal.time)
                updateSq()
            }
            "board_j" -> boardAux.text = SimpleDateFormat("EEEE, d MMMM", ru).format(cal.time)
                .replaceFirstChar { it.titlecase(ru) }
        }
    }

    private fun updateNy() {
        val today = java.time.LocalDate.now()
        var ny = java.time.LocalDate.of(today.year + 1, 1, 1)
        val days = java.time.temporal.ChronoUnit.DAYS.between(today, ny).toInt()
        nyDays?.text = days.toString()
        nyTree?.setLevel(batLevel, batCharging, p.showBattery)
        val ev = nextEv
        val tf = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
        nyNextTime?.text = if (ev == null) "—" else tf.format(Date(ev.begin))
        nyNextTitle?.text = ev?.title ?: "событий нет"
    }

    private fun untilText(ms: Long): String {
        val min = ms / 60_000L
        return when {
            min <= 0 -> ""
            min < 60 -> "через $min мин"
            else -> "через ${min / 60} ч ${"%02d".format(min % 60)} мин"
        }
    }

    private fun statusText(offset: Int, e: CalendarEvents.Ev): String {
        val now = System.currentTimeMillis()
        if (!e.allDay && e.begin <= now && e.end > now) return "Идёт сейчас"
        return when (offset) {
            0 -> if (e.allDay) "Сегодня" else listOf("Сегодня", untilText(e.begin - now)).filter { it.isNotEmpty() }.joinToString(" · ")
            1 -> "Завтра"
            2 -> "Послезавтра"
            else -> SimpleDateFormat("EE, d MMM", ru).format(java.util.Calendar.getInstance().apply {
                add(java.util.Calendar.DAY_OF_YEAR, offset)
            }.time).replaceFirstChar { it.titlecase(ru) }
        }
    }

    private fun renderBoardRows() {
        if (!boardOn || !::boardRows.isInitialized) return
        boardRows.removeAllViews()
        dayLine?.setEvents(emptyList())
        nextEv = null
        weekView?.setEvents(emptySet())
        if (design in SQ_BOARDS) updateSq()
        if (landscape || Prefs.CALENDAR !in p.blocks) return
        val c = design == "board_c"
        val side = dp(20f).toInt()
        fun note(t: String) = TextView(this).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(withAlpha(when (design) { "board_c", "board_f" -> YELLOW; "board_g" -> Color.rgb(70, 70, 70); else -> accentCal }, 0.7f))
            setPadding(if (c) side else dp(4f).toInt(), dp(8f).toInt(), side, dp(8f).toInt())
        }
        if (!CalendarEvents.allowed(this)) {
            boardRows.addView(note("Нет доступа к календарю — разреши в настройках МурAOD"))
            return
        }
        val items = CalendarEvents.upcoming(this, p)
        if (items.isEmpty()) {
            boardRows.addView(note("Событий нет"))
            return
        }
        if (design in NEW_BOARDS) {
            renderRowsNew(items)
            return
        }
        if (design == "board_f" || design == "board_g") {
            renderRowsFG(items)
            return
        }
        val fmt = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
        items.forEachIndexed { i, item ->
            val e = item.ev
            val time = if (e.allDay) "ВЕСЬ ДЕНЬ" else fmt.format(Date(e.begin))
            val status = statusText(item.offset, e)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            if (c) {
                row.setBackgroundColor(if (i % 2 == 0) Color.rgb(0, 30, 90) else Color.rgb(0, 38, 108))
                row.setPadding(side, dp(12f).toInt(), side, dp(12f).toInt())
                row.addView(TextView(this).apply {
                    text = time
                    typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 15f else 30f)
                    setTextColor(YELLOW)
                    minWidth = dp(108f).toInt()
                })
                right.addView(TextView(this).apply {
                    text = e.title
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    setTextColor(Color.WHITE)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                right.addView(TextView(this).apply {
                    text = status
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(Color.rgb(160, 190, 255))
                })
                row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                boardRows.addView(row, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
            } else {
                row.background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14f)
                    setColor(Color.rgb(18, 20, 28))
                }
                val pad = dp(14f).toInt()
                row.setPadding(pad, pad, pad, pad)
                row.addView(TextView(this).apply {
                    text = time
                    typeface = Typeface.create("monospace", Typeface.BOLD)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (e.allDay) 14f else 28f)
                    setTextColor(accentCal)
                    minWidth = dp(100f).toInt()
                })
                right.addView(TextView(this).apply {
                    text = e.title
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                    setTextColor(withAlpha(accentCal, 0.95f))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                val col = when {
                    status.startsWith("Идёт") || status.startsWith("Сегодня") -> Color.rgb(60, 200, 120)
                    status == "Завтра" -> Color.rgb(255, 176, 0)
                    else -> Color.rgb(140, 160, 200)
                }
                right.addView(TextView(this).apply {
                    text = status
                    typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(col)
                    setPadding(dp(8f).toInt(), dp(2f).toInt(), dp(8f).toInt(), dp(2f).toInt())
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(8f)
                        setColor(Color.argb(46, Color.red(col), Color.green(col), Color.blue(col)))
                    }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4f).toInt() })
                row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                boardRows.addView(row, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8f).toInt() })
            }
        }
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
            if (::boardAlarm.isInitialized) boardAlarm.visibility = View.GONE
            return
        }
        val fmt = if (DateFormat.is24HourFormat(this)) "H:mm" else "h:mm a"
        alarmText.text = SimpleDateFormat(fmt, ru).format(Date(next.triggerTime))
        alarmText.setTextColor(withAlpha(accentClock, 0.85f))
        alarmBell.color = withAlpha(accentClock, 0.9f)
        alarmRow.visibility = View.VISIBLE
        if (::boardAlarm.isInitialized) {
            val col = boardAlarmColor()
            boardAlarmText.text = alarmText.text
            boardAlarmText.setTextColor(withAlpha(col, 0.9f))
            boardBell.color = withAlpha(col, 0.95f)
            boardAlarm.visibility = if (landscape) View.GONE else View.VISIBLE
        }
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
        if (::xmas.isInitialized) xmas.setBattery(batLevel, p.showBattery)
        nyTree?.setLevel(batLevel, batCharging, p.showBattery)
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
        if (!p.compactTop && !landscape && !boardOn) {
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
            icon(sb, weatherDrawable.set(n.code, n.isDay, infoColor()))
            sb.append(" ").append(Weather.temp(n)).append(sep).append("${n.pressureMm} мм рт. ст.")
        }
        if (p.showBattery && batLevel >= 0) {
            sb.append(sep)
            icon(sb, batteryDrawable.set(batLevel, batCharging, infoColor()))
            sb.append(" $batLevel%")
        }
        infoLine.setTextColor(withAlpha(accentInfo, 0.9f))
        infoLine.text = sb
        infoLine.visibility = View.VISIBLE
        infoLine.post { fitInfoLine() }
        if (boardOn && ::boardInfo.isInitialized) {
            boardInfo.text = android.text.SpannableStringBuilder(sb)
            boardInfo.setTextColor(withAlpha(infoColor(), 0.9f))
            boardInfo.post { fitText(boardInfo, 16f) }
            if (design == "board_z") updateBento()
            if (design in SQ_BOARDS) updateSq()
        }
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
        if (::xmas.isInitialized) xmas.setNotifs(if (p.showNotifIcons) NotifListener.items else emptyList())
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

    /** Прогноз на ближайшие 3 часа — для любого дизайна, если включён в настройках. */
    private fun renderForecast() {
        if (!::forecastView.isInitialized) return
        val hours = if (p.forecastOn) Weather.forecast(this) else emptyList()
        xmas.setForecast(hours)
        if (hours.isEmpty() || xmasOn || (landscape && p.landscapeClockOnly)) {
            forecastView.visibility = View.GONE
            return
        }
        forecastView.set(hours, if (boardOn) infoColor() else accentInfo)
        forecastView.visibility = View.VISIBLE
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
        applyDesign()
        renderCalendar()
        renderBoardRows()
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
            fun tv(t: String, sp: Float, a: Float) = smallText(t, sp, a).apply { gravity = Gravity.CENTER }
            if (!CalendarEvents.allowed(this)) {
                calendarBox.visibility = View.VISIBLE
                calendarBox.addView(tv("Нет доступа к календарю — разреши в настройках МурAOD", 15f, 0.55f))
                return
            }
            val items = CalendarEvents.upcoming(this, p)
            if (items.isEmpty()) {
                calendarBox.visibility = View.GONE
                return
            }
            calendarBox.visibility = View.VISIBLE
            val fmt = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", ru)
            val dayFmt = SimpleDateFormat("EE, d MMM", ru)
            items.forEach { item ->
                val offset = item.offset
                val e = item.ev
                val day = when (offset) {
                    0 -> ""
                    1 -> "Завтра, "
                    2 -> "Послезавтра, "
                    else -> dayFmt.format(java.util.Calendar.getInstance().apply {
                        add(java.util.Calendar.DAY_OF_YEAR, offset)
                    }.time) + ", "
                }
                val time = day + (if (e.allDay) "весь день" else fmt.format(Date(e.begin)))
                val sb = android.text.SpannableString("$time  ·  ${e.title}")
                sb.setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, time.length, 0)
                calendarBox.addView(tv("", p.calSize.toFloat(), 0.95f).apply {
                    text = sb
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }, lineLp(if (calendarBox.childCount == 0) 0 else 4))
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
            Prefs.CHURCH -> {
                val holidays = Feeds.holidays(this)
                val offline = Church.lines()
                val online = if (p.churchOnline) Feeds.saints(this) else emptyList()
                val feasts = (offline.drop(1) + online).distinctBy { it.lowercase().take(20) }
                    .filter { f -> holidays.none { it.lowercase().take(20) == f.lowercase().take(20) } }
                box.addView(label(title))
                holidays.take(if (single) 3 else 2).forEach { box.addView(body(it), lineLp(3)) }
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
        if (landscape || xmasOn || style == "off" || list.isEmpty()) return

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
        xmas.animate()
            .translationX(Random.nextFloat() * 2 * dx - dx)
            .translationY(Random.nextFloat() * dy - dy / 2)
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

        std = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        boardRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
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
        std.addView(weatherRow, wrap().apply { bottomMargin = dp(12f).toInt() })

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
        std.addView(frame, LinearLayout.LayoutParams(fs, fs).apply { bottomMargin = dp(20f).toInt() })

        infoLine = smallText("", 17f, 0.9f).apply {
            maxLines = 1
            visibility = View.GONE
        }
        std.addView(infoLine, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14f).toInt() })

        clockBox = FrameLayout(this)
        std.addView(clockBox, LinearLayout.LayoutParams(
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
        std.addView(alarmRow, wrap().apply { topMargin = dp(6f).toInt() })

        calendarBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        std.addView(calendarBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12f).toInt() })

        date = smallText("", 17f, 1f)
        std.addView(date, wrap().apply { topMargin = dp(10f).toInt() })

        battery = smallText("", 13f, 0.7f)
        std.addView(battery, wrap().apply { topMargin = dp(4f).toInt() })

        icons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        std.addView(icons, wrap().apply { topMargin = dp(18f).toInt() })

        notifText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        std.addView(notifText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6f).toInt() })

        blocksBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        std.addView(blocksBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(28f).toInt() })

        content.addView(std, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        content.addView(boardRoot, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        initBoardViews()

        forecastView = ForecastView(this).apply { visibility = View.GONE }
        content.addView(forecastView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(22f).toInt() })

        xmas = XmasView(this).apply { visibility = View.GONE }
        root.addView(xmas, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        var swiped = false
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                swiped = false
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (e1 == null || swiped || !(p.swipeUnlock || isPreview)) return false
                val up = e1.y - e2.y
                val side = Math.abs(e2.x - e1.x)
                // свайп вверх, начатый в нижней половине экрана, почти вертикальный
                if (e1.y > root.height * 0.45f && up > dp(110f) && up > side * 1.5f) {
                    swiped = true
                    unlock()
                    return true
                }
                return false
            }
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


/** Перфорация и штрихкод внизу посадочного талона (рисунок зависит от даты). */
class BarcodeView(ctx: Context) : View(ctx) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: android.graphics.Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        paint.color = Color.BLACK
        val r = h * 0.045f
        var x = r * 2
        while (x < w - r * 2) {
            canvas.drawCircle(x, r * 1.5f, r, paint)
            x += r * 4.2f
        }
        val rnd = java.util.Random(java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR).toLong())
        paint.color = Color.rgb(20, 20, 20)
        var bx = w * 0.07f
        val top = h * 0.28f
        while (bx < w * 0.93f) {
            val bw = floatArrayOf(2f, 3f, 5f)[rnd.nextInt(3)] * resources.displayMetrics.density * 0.6f
            canvas.drawRect(bx, top, bx + bw, h * 0.92f, paint)
            bx += bw + (2 + rnd.nextInt(3)) * resources.displayMetrics.density * 0.6f
        }
    }
}


/** Вертикальная линия таймлайна с точкой: закрашенной («Сейчас») или пустой (событие). */
class TrackView(
    ctx: Context,
    private val lineColor: Int,
    private val dotColor: Int,
    private val filled: Boolean,
    private val lineTop: Boolean,
    private val lineBottom: Boolean,
) : View(ctx) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: android.graphics.Canvas) {
        val d = resources.displayMetrics.density
        val cx = width / 2f
        val cy = 14f * d
        paint.color = lineColor
        paint.strokeWidth = 2.5f * d
        if (lineTop) canvas.drawLine(cx, 0f, cx, cy, paint)
        if (lineBottom) canvas.drawLine(cx, cy, cx, height.toFloat(), paint)
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = if (filled) dotColor else Color.BLACK
        canvas.drawCircle(cx, cy, 6f * d, paint)
        if (!filled) {
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = 2.5f * d
            paint.color = dotColor
            canvas.drawCircle(cx, cy, 6f * d, paint)
            paint.style = android.graphics.Paint.Style.FILL
        }
    }
}


/** Вязаное полотно, жаккард или резинка, нарисованные кодом (кэшируется в bitmap). */
class KnitDrawable(
    private val kind: Int, // 0 — гладь «ёлочкой» со стёжкой, 1 — жаккард, 2 — резинка
    private val base: Int,
    private val radius: Float,
    private val d: Float,
) : android.graphics.drawable.Drawable() {
    private var bmp: Bitmap? = null

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        bmp = null
    }

    private fun mul(c: Int, k: Float) = Color.rgb(
        (Color.red(c) * k).toInt().coerceIn(0, 255),
        (Color.green(c) * k).toInt().coerceIn(0, 255),
        (Color.blue(c) * k).toInt().coerceIn(0, 255),
    )

    private fun render(w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val cream = Color.rgb(240, 228, 205)
        val rnd = java.util.Random(7)
        when (kind) {
            0 -> {
                c.drawColor(mul(base, 0.38f))
                val sw = 8f * d
                val sh = 11f * d
                p.style = android.graphics.Paint.Style.STROKE
                p.strokeWidth = 3f * d
                p.strokeCap = android.graphics.Paint.Cap.ROUND
                var r = -1
                while (r * sh < h) {
                    val off = if (r % 2 != 0) sw / 2 else 0f
                    var col = -1
                    while (col * sw < w + sw) {
                        val x = col * sw + off
                        val y = r * sh
                        p.color = mul(base, 0.78f + rnd.nextFloat() * 0.2f)
                        c.drawLine(x, y + d, x + sw / 2, y + sh - d, p)
                        c.drawLine(x + sw, y + d, x + sw / 2, y + sh - d, p)
                        col++
                    }
                    r++
                }
                // стёжка по краю
                p.color = cream
                p.strokeWidth = 1.4f * d
                p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f * d, 3.5f * d), 0f)
                val ins = 5f * d
                c.drawRoundRect(ins, ins, w - ins, h - ins, (radius - ins).coerceAtLeast(2f), (radius - ins).coerceAtLeast(2f), p)
                p.pathEffect = null
            }
            1 -> {
                c.drawColor(base)
                p.strokeWidth = 1f
                p.color = mul(base, 0.8f)
                var y = 0f
                while (y < h) { c.drawLine(0f, y, w.toFloat(), y, p); y += 3f * d }
                val white = Color.rgb(235, 235, 245)
                val red = Color.rgb(200, 70, 80)
                p.style = android.graphics.Paint.Style.FILL
                fun band(cy: Float) {
                    val s = 15f * d
                    var i = 0
                    while (i * s < w + s) {
                        val cx = i * s + s / 2
                        if (i % 2 == 0) {
                            val path = android.graphics.Path().apply {
                                moveTo(cx, cy - 6f * d); lineTo(cx + 6f * d, cy)
                                lineTo(cx, cy + 6f * d); lineTo(cx - 6f * d, cy); close()
                            }
                            p.color = white; c.drawPath(path, p)
                            p.color = red; c.drawRect(cx - 2f * d, cy - 2f * d, cx + 2f * d, cy + 2f * d, p)
                        } else {
                            p.color = white; c.drawRect(cx - 2f * d, cy - 2f * d, cx + 2f * d, cy + 2f * d, p)
                        }
                        i++
                    }
                }
                fun zig(y0: Float) {
                    val s = 12f * d
                    p.color = red
                    var i = 0
                    while (i * s < w) {
                        val y = y0 + (i % 2) * 6f * d
                        c.drawRect(i * s, y, i * s + 6f * d, y + 6f * d, p)
                        i++
                    }
                }
                band(12f * d); zig(24f * d)
                zig(h - 30f * d); band(h - 12f * d)
            }
            else -> {
                c.drawColor(mul(base, 0.45f))
                p.style = android.graphics.Paint.Style.FILL
                p.color = base
                val sw = 6f * d
                var x = 0f
                while (x < w) { c.drawRect(x, 0f, x + sw - d, h.toFloat(), p); x += sw * 2 }
            }
        }
        // скругление углов
        val m = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        m.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        c.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, m)
        return b
    }

    override fun draw(canvas: android.graphics.Canvas) {
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0 || h <= 0) return
        val b = bmp ?: render(w, h).also { bmp = it }
        canvas.drawBitmap(b, bounds.left.toFloat(), bounds.top.toFloat(), null)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}


private val GLYPHS = mapOf(
    '0' to arrayOf("01110", "10001", "10011", "10101", "11001", "10001", "01110"),
    '1' to arrayOf("00100", "01100", "00100", "00100", "00100", "00100", "01110"),
    '2' to arrayOf("01110", "10001", "00001", "00010", "00100", "01000", "11111"),
    '3' to arrayOf("11110", "00001", "00001", "01110", "00001", "00001", "11110"),
    '4' to arrayOf("00010", "00110", "01010", "10010", "11111", "00010", "00010"),
    '5' to arrayOf("11111", "10000", "11110", "00001", "00001", "10001", "01110"),
    '6' to arrayOf("00110", "01000", "10000", "11110", "10001", "10001", "01110"),
    '7' to arrayOf("11111", "00001", "00010", "00100", "01000", "01000", "01000"),
    '8' to arrayOf("01110", "10001", "10001", "01110", "10001", "10001", "01110"),
    '9' to arrayOf("01110", "10001", "10001", "01111", "00001", "00010", "01100"),
    ':' to arrayOf("0", "0", "1", "0", "1", "0", "0"),
    ' ' to arrayOf("0", "0", "0", "0", "0", "0", "0"),
)

/** Часы крестиком (mode 0) или клетками схемы вязания (mode 1). */
class GlyphClockView(ctx: Context, private val mode: Int, private val color: Int) : View(ctx) {
    private var time = ""
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val cols = 31
    private val rows = 15

    fun setTime(t: String) {
        if (t != time) { time = t; invalidate() }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        setMeasuredDimension(w, (w / cols.toFloat() * rows).toInt())
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val d = resources.displayMetrics.density
        val cell = width / cols.toFloat()
        val r = 6f * d
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = if (mode == 0) Color.rgb(34, 30, 26) else Color.rgb(20, 22, 28)
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        paint.style = android.graphics.Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = if (mode == 0) Color.rgb(46, 42, 36) else Color.rgb(60, 64, 76)
        val step = if (mode == 0) cell / 2 else cell
        var x = 0f
        while (x <= width) { c.drawLine(x, 0f, x, height.toFloat(), paint); x += step }
        var y = 0f
        while (y <= height) { c.drawLine(0f, y, width.toFloat(), y, paint); y += step }

        fun cross(cx: Float, cy: Float, col: Int, thick: Float) {
            val m = cell * 0.18f
            paint.color = col
            paint.strokeWidth = thick
            paint.strokeCap = android.graphics.Paint.Cap.ROUND
            c.drawLine(cx + m, cy + m, cx + cell - m, cy + cell - m, paint)
            c.drawLine(cx + cell - m, cy + m, cx + m, cy + cell - m, paint)
        }
        if (mode == 0) {
            for (i in 1 until cols - 1) {
                cross(i * cell, 1 * cell, Color.rgb(120, 160, 120), 1.3f * d)
                cross(i * cell, (rows - 2) * cell, Color.rgb(120, 160, 120), 1.3f * d)
            }
        }
        val text = time.ifEmpty { "00:00" }
        var total = 0
        text.forEach { total += (GLYPHS[it] ?: GLYPHS[' ']!!)[0].length }
        total += text.length - 1
        var col = (cols - total) / 2
        val row0 = (rows - 7) / 2
        for (ch in text) {
            val g = GLYPHS[ch] ?: GLYPHS[' ']!!
            val gcol = if (ch == ':' && mode == 0) Color.rgb(240, 228, 205) else color
            for (rr in 0 until 7) for (cc in g[rr].indices) {
                if (g[rr][cc] != '1') continue
                val px = (col + cc) * cell
                val py = (row0 + rr) * cell
                if (mode == 0) {
                    cross(px, py, gcol, 2.2f * d)
                } else {
                    paint.style = android.graphics.Paint.Style.FILL
                    paint.color = gcol
                    c.drawRoundRect(px + 1.5f * d, py + 1.5f * d, px + cell - 1.5f * d, py + cell - 1.5f * d, 2f * d, 2f * d, paint)
                    paint.style = android.graphics.Paint.Style.STROKE
                }
            }
            col += g[0].length + 1
        }
    }
}

/** Клубок красных ниток. */
class YarnBallView(ctx: Context) : View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: android.graphics.Canvas) {
        val d = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f - 2f * d
        p.style = android.graphics.Paint.Style.FILL
        p.color = Color.rgb(150, 55, 60)
        c.drawCircle(cx, cy, r, p)
        val path = android.graphics.Path().apply { addCircle(cx, cy, r, android.graphics.Path.Direction.CW) }
        c.save()
        c.clipPath(path)
        p.style = android.graphics.Paint.Style.STROKE
        p.strokeWidth = 1.8f * d
        p.color = Color.rgb(215, 90, 90)
        for (k in -3..3) {
            val oy = cy + k * r * 0.3f
            c.drawArc(cx - r * 1.3f, oy - r * 0.55f, cx + r * 1.3f, oy + r * 0.55f, 200f, 140f, false, p)
        }
        p.color = Color.rgb(235, 125, 115)
        for (a in 0 until 180 step 30) {
            c.drawArc(cx - r, cy - r, cx + r, cy + r, a.toFloat(), 50f, false, p)
        }
        c.restore()
    }
}

/** Волнистая красная нитка по вертикали (левый край под отверстием ярлычка). */
class ThreadView(ctx: Context) : View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: android.graphics.Canvas) {
        val d = resources.displayMetrics.density
        p.style = android.graphics.Paint.Style.STROKE
        p.strokeWidth = 2.2f * d
        p.color = Color.rgb(215, 90, 90)
        val x0 = 34f * d
        val path = android.graphics.Path().apply {
            moveTo(x0, 0f)
            val h = height.toFloat()
            cubicTo(x0 + 7f * d, h * 0.3f, x0 - 7f * d, h * 0.7f, x0, h)
        }
        c.drawPath(path, p)
    }
}

/** Бежевый ярлычок с отверстием и ниткой. */
class TagDrawable(private val d: Float) : android.graphics.drawable.Drawable() {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds
        p.style = android.graphics.Paint.Style.FILL
        p.color = Color.rgb(235, 222, 196)
        c.drawRoundRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), 16f * d, 16f * d, p)
        val hx = b.left + 30f * d
        val hy = b.top + 26f * d
        p.style = android.graphics.Paint.Style.STROKE
        p.strokeWidth = 2.2f * d
        p.color = Color.rgb(215, 90, 90)
        c.drawLine(hx, b.top.toFloat(), hx, hy, p)
        p.style = android.graphics.Paint.Style.FILL
        p.color = Color.BLACK
        c.drawCircle(hx, hy, 8f * d, p)
        p.style = android.graphics.Paint.Style.STROKE
        p.color = Color.rgb(215, 90, 90)
        c.drawCircle(hx, hy, 8f * d, p)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}


/** Вертикальная шкала суток 00–24 с отметкой «сейчас» и событиями дня. */
class DayLineView(ctx: Context, private val evColor: Int, private val textColor: Int) : View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var now = 0
    private var events: List<Pair<Int, String>> = emptyList()

    fun setNow(m: Int) { if (m != now) { now = m; invalidate() } }
    fun setEvents(l: List<Pair<Int, String>>) { events = l; invalidate() }

    override fun onDraw(c: android.graphics.Canvas) {
        val d = resources.displayMetrics.density
        val x = width - 40f * d
        val y0 = 10f * d
        val y1 = height - 10f * d
        fun yy(min: Int) = y0 + (y1 - y0) * min / 1440f
        p.style = android.graphics.Paint.Style.STROKE
        p.strokeWidth = 1f * d
        p.color = Color.rgb(70, 70, 70)
        c.drawLine(x, y0, x, y1, p)
        p.textSize = 11f * d
        p.style = android.graphics.Paint.Style.FILL
        for (h in 0..24 step 3) {
            val y = yy(h * 60)
            p.color = Color.rgb(90, 90, 90)
            c.drawLine(x - 6f * d, y, x + 6f * d, y, p)
            p.color = Color.rgb(130, 130, 130)
            p.textAlign = android.graphics.Paint.Align.LEFT
            c.drawText("%02d".format(h), x + 12f * d, y + 4f * d, p)
        }
        // прошедшая часть суток
        p.style = android.graphics.Paint.Style.STROKE
        p.strokeWidth = 2.2f * d
        p.color = Color.rgb(235, 235, 235)
        c.drawLine(x, y0, x, yy(now), p)
        p.style = android.graphics.Paint.Style.FILL
        c.drawCircle(x, yy(now), 6f * d, p)
        // события
        p.textSize = 14f * d
        p.textAlign = android.graphics.Paint.Align.RIGHT
        var lastY = -100f
        for ((m, label) in events.sortedBy { it.first }) {
            val y = yy(m)
            p.style = android.graphics.Paint.Style.STROKE
            p.strokeWidth = 2f * d
            p.color = evColor
            c.drawCircle(x, y, 4.5f * d, p)
            val ty = maxOf(y, lastY + 18f * d)
            lastY = ty
            p.style = android.graphics.Paint.Style.FILL
            p.color = textColor
            val txt = android.text.TextUtils.ellipsize(label, android.text.TextPaint(p), x - 18f * d, android.text.TextUtils.TruncateAt.END).toString()
            c.drawText(txt, x - 14f * d, ty + 5f * d, p)
        }
    }
}


/** Квадрат: высота равна ширине. */
class SquareFrame(ctx: Context) : android.widget.FrameLayout(ctx) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
        )
    }
}

/** Кольцо заряда батареи с процентом внутри. */
class BatteryRingView(ctx: Context) : View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var level = -1
    private var charging = false

    fun set(l: Int, ch: Boolean) {
        if (l != level || ch != charging) { level = l; charging = ch; invalidate() }
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val d = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) * 0.33f
        val sw = minOf(width, height) * 0.10f
        p.style = android.graphics.Paint.Style.STROKE
        p.strokeWidth = sw
        p.strokeCap = android.graphics.Paint.Cap.ROUND
        p.color = Color.rgb(50, 56, 72)
        c.drawCircle(cx, cy, r, p)
        val frac = if (level < 0) 0f else level / 100f
        p.color = if (level in 0..19) Color.rgb(255, 120, 100) else Color.rgb(120, 230, 150)
        c.drawArc(cx - r, cy - r, cx + r, cy + r, -90f, 360f * frac, false, p)
        p.style = android.graphics.Paint.Style.FILL
        p.color = Color.WHITE
        p.textAlign = android.graphics.Paint.Align.CENTER
        p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        p.textSize = minOf(width, height) * 0.19f
        c.drawText(if (level < 0) "—" else (if (charging) "⚡" else "") + level + "%", cx, cy + p.textSize * 0.35f, p)
    }
}

/** Три орбиты: минуты, часы (12 ч), сутки (24 ч). */
class OrbitView(ctx: Context) : View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var h = 0
    private var m = 0

    fun setTime(hour: Int, minute: Int) {
        if (hour != h || minute != m) { h = hour; m = minute; invalidate() }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        setMeasuredDimension(w, (w * 0.86f).toInt())
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val d = resources.displayMetrics.density
        val w = width.toFloat()
        val cx = w / 2f
        val cy = height / 2f
        val radii = floatArrayOf(w * 0.20f, w * 0.31f, w * 0.42f)
        p.style = android.graphics.Paint.Style.STROKE
        p.strokeWidth = 1.5f * d
        p.color = Color.rgb(60, 60, 72)
        radii.forEach { c.drawCircle(cx, cy, it, p) }
        p.style = android.graphics.Paint.Style.FILL
        p.color = Color.rgb(255, 200, 90)
        c.drawCircle(cx, cy, w * 0.045f, p)
        fun planet(r: Float, frac: Float, col: Int, rad: Float) {
            val a = -Math.PI / 2 + 2 * Math.PI * frac
            p.color = col
            c.drawCircle(cx + (r * Math.cos(a)).toFloat(), cy + (r * Math.sin(a)).toFloat(), rad, p)
        }
        planet(radii[0], m / 60f, Color.rgb(240, 120, 120), w * 0.026f)
        planet(radii[1], ((h % 12) * 60 + m) / 720f, Color.rgb(120, 190, 255), w * 0.034f)
        planet(radii[2], (h * 60 + m) / 1440f, Color.rgb(150, 230, 160), w * 0.028f)
    }
}


/** Тонкая полоска прогресса. */
class BarView(ctx: Context, private val color: Int) : View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var frac = 0f

    fun set(f: Float) { if (f != frac) { frac = f.coerceIn(0f, 1f); invalidate() } }

    override fun onDraw(c: android.graphics.Canvas) {
        val r = height / 2f
        p.color = Color.rgb(48, 52, 66)
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
        if (frac > 0f) {
            p.color = color
            c.drawRoundRect(0f, 0f, maxOf(width * frac, height.toFloat()), height.toFloat(), r, r, p)
        }
    }
}

/** Лента недели: сегодняшний день в красном кружке, точки у дней с событиями. */
class WeekStripView(ctx: Context) : View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var offsets: Set<Int> = emptySet()

    fun setEvents(s: Set<Int>) { offsets = s; invalidate() }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val d = resources.displayMetrics.density
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (88f * d).toInt())
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val d = resources.displayMetrics.density
        p.style = android.graphics.Paint.Style.FILL
        p.color = Color.rgb(228, 224, 213)
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 26f * d, 26f * d, p)
        val names = arrayOf("пн", "вт", "ср", "чт", "пт", "сб", "вс")
        val today = java.util.Calendar.getInstance()
        val dow = (today.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7
        val cw = (width - 20f * d) / 7f
        p.textAlign = android.graphics.Paint.Align.CENTER
        for (i in 0..6) {
            val cx = 10f * d + cw * i + cw / 2
            val day = (today.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, i - dow) }
            val isToday = i == dow
            if (isToday) {
                p.color = Color.rgb(230, 60, 50)
                c.drawCircle(cx, 52f * d, 18f * d, p)
            }
            p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            p.textSize = 12f * d
            p.color = Color.rgb(120, 115, 105)
            c.drawText(names[i], cx, 22f * d, p)
            p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
            p.textSize = 20f * d
            p.color = if (isToday) Color.WHITE else Color.rgb(30, 28, 24)
            c.drawText(day.get(java.util.Calendar.DAY_OF_MONTH).toString(), cx, 59f * d, p)
            if ((i - dow) in offsets) {
                p.color = if (isToday) Color.rgb(230, 60, 50) else Color.rgb(230, 60, 50)
                c.drawCircle(cx, 78f * d, 2.8f * d, p)
            }
        }
    }
}


/** Ёлка-индикатор заряда: зелёная заливка поднимается снизу вверх по уровню батареи. */
class NyTreeView(ctx: Context) : View(ctx) {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var level = -1
    private var charging = false
    private var showPct = true

    fun setLevel(l: Int, ch: Boolean, pct: Boolean) {
        if (l != level || ch != charging || pct != showPct) {
            level = l; charging = ch; showPct = pct
            invalidate()
        }
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2
        p.style = android.graphics.Paint.Style.FILL
        // ствол
        p.color = Color.rgb(110, 70, 30)
        c.drawRect(cx - w * 0.07f, h * 0.88f, cx + w * 0.07f, h, p)
        // силуэт ёлки из трёх ярусов
        val tree = android.graphics.Path()
        listOf(0.12f to 0.52f, 0.34f to 0.74f, 0.56f to 0.98f).forEach { (y0, half) ->
            tree.moveTo(cx, h * (y0 - 0.1f).coerceAtLeast(0.04f))
            tree.lineTo(cx - w * half / 2f, h * (y0 + 0.32f))
            tree.lineTo(cx + w * half / 2f, h * (y0 + 0.32f))
            tree.close()
        }
        c.save()
        c.clipPath(tree)
        p.color = Color.rgb(24, 52, 38)
        c.drawRect(0f, 0f, w, h, p)
        val top = h * 0.04f
        val bottom = h * 0.88f
        val frac = (if (level < 0) 1f else level / 100f).coerceIn(0f, 1f)
        val y = bottom - (bottom - top) * frac
        p.color = Color.rgb(46, 204, 113)
        c.drawRect(0f, y, w, bottom, p)
        c.restore()
        // шары
        listOf(
            0.50f to 0.30f to Color.rgb(230, 60, 60), 0.40f to 0.52f to Color.rgb(255, 210, 70),
            0.62f to 0.55f to Color.rgb(110, 190, 255), 0.30f to 0.76f to Color.rgb(230, 60, 60),
            0.55f to 0.74f to Color.rgb(255, 210, 70), 0.72f to 0.82f to Color.rgb(110, 190, 255),
        ).forEach { (xy, col) ->
            p.color = col
            c.drawCircle(w * xy.first, h * xy.second, w * 0.04f, p)
        }
        // звезда: при зарядке — с ореолом
        if (charging) {
            p.color = Color.argb(90, 255, 210, 70)
            c.drawCircle(cx, h * 0.05f, w * 0.12f, p)
        }
        p.color = Color.rgb(255, 210, 70)
        c.drawCircle(cx, h * 0.05f, w * 0.06f, p)
        // проценты
        if (showPct && level >= 0) {
            p.color = Color.WHITE
            p.textAlign = android.graphics.Paint.Align.CENTER
            p.typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            p.textSize = w * 0.2f
            p.setShadowLayer(w * 0.03f, 0f, 0f, Color.BLACK)
            c.drawText("$level%", cx, h * 0.665f, p)
            p.clearShadowLayer()
        }
    }
}

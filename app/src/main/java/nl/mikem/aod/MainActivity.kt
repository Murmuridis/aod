package nl.mikem.aod

import android.Manifest
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.EditText
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.R as M

/** Настройки AOD и проверка разрешений. */
class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_UPDATE = "update"
    }

    private lateinit var updateStatus: TextView
    private lateinit var updateButton: MaterialButton
    private var latest: Updater.Release? = null
    private var installAfterPermission = false

    private lateinit var p: Prefs
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var permsBox: LinearLayout
    private lateinit var photosLabel: TextView
    private lateinit var enableSwitch: MaterialSwitch
    private lateinit var logView: TextView
    private lateinit var previewBox: android.widget.FrameLayout

    private val pickPhotos = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        val current = p.photos.toMutableList()
        uris.forEach { uri ->
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val s = uri.toString()
                if (s !in current) current.add(s)
            } catch (e: Exception) {
            }
        }
        p.photos = current.takeLast(60)
        if (p.photoStyle == "off") p.photoStyle = "frame"
        updatePhotosLabel()
    }

    private lateinit var placeLabel: TextView
    private lateinit var alarmsBox: LinearLayout

    private val askCalendar = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) Toast.makeText(this, "Без доступа к календарю события не покажутся", Toast.LENGTH_LONG).show()
    }
    private var onAudioPicked: ((Uri) -> Unit)? = null

    private val pickAudio = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
        }
        onAudioPicked?.invoke(uri)
    }

    private val askLocation = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) usePhoneLocation() else placeLabel.text = "Нет доступа к местоположению — выбери город вручную"
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Prefs(this)
        AodService.createChannels(this)
        build()
        if (intent?.getBooleanExtra(EXTRA_UPDATE, false) == true) checkUpdate(installIfNewer = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_UPDATE, false)) checkUpdate(installIfNewer = true)
    }

    override fun onResume() {
        super.onResume()
        if (installAfterPermission && Updater.canInstall(this)) {
            installAfterPermission = false
            startInstall()
        }
        if (p.enabled) AodService.start(this)
        Feeds.refresh(this, p)
        Updater.checkInBackground(this)
        refresh()
    }

    // ---------------------------------------------------------------- состояние

    private fun refresh() {
        enableSwitch.isChecked = p.enabled
        val overlay = Settings.canDrawOverlays(this)
        val reason = AodService.blockReason(this)
        status.text = when {
            !p.enabled -> "AOD выключен. Включи переключатель ниже."
            !overlay && !fsiAllowed() -> "Нужно разрешение «Поверх других приложений» — без него экран AOD не появится."
            reason != null -> "Включён, но сейчас не показывается: $reason."
            else -> "Работает. Погаси экран кнопкой питания или дождись тайм-аута — появятся часы."
        }
        renderPermissions()
        if (::alarmsBox.isInitialized) renderAlarms()
        updatePhotosLabel()
        updateLog()
        updatePreview()
    }

    private fun updatePreview() {
        if (!::previewBox.isInitialized) return
        previewBox.removeAllViews()
        val f = ClockFaces.create(this, p.clockStyle, p.clockScale / 100f)
        f.setColor(p.colorFor("clock"))
        val c = java.util.Calendar.getInstance()
        f.setTime(
            c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE),
            android.text.format.DateFormat.is24HourFormat(this), false,
        )
        previewBox.addView(f.view, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    // ---------------------------------------------------------------- обновления

    private fun onUpdateButton() {
        val r = latest
        if (r != null && Updater.isNewer(this, r)) startInstall() else checkUpdate(installIfNewer = false)
    }

    private fun checkUpdate(installIfNewer: Boolean) {
        updateStatus.text = "Проверяю…"
        updateButton.isEnabled = false
        Thread {
            val r = try {
                Updater.fetchLatest()
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                updateButton.isEnabled = true
                latest = r
                val cur = Updater.currentName(this)
                when {
                    r == null -> {
                        updateStatus.text = "Версия $cur. Не удалось проверить — нет интернета?"
                        updateButton.text = "Проверить обновления"
                    }
                    Updater.isNewer(this, r) -> {
                        updateStatus.text = "Версия $cur. Доступна ${r.versionName}"
                        updateButton.text = "Обновить до ${r.versionName}"
                        if (installIfNewer) startInstall()
                    }
                    else -> {
                        updateStatus.text = "Версия $cur — самая новая"
                        updateButton.text = "Проверить обновления"
                    }
                }
            }
        }.start()
    }

    private fun startInstall() {
        if (!Updater.canInstall(this)) {
            installAfterPermission = true
            updateStatus.text = "Разреши установку из МурAOD и вернись назад — обновление продолжится"
            startSafe(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        updateButton.isEnabled = false
        updateStatus.text = "Скачиваю…"
        Updater.downloadAndInstall(
            this,
            progress = { pct -> updateStatus.text = if (pct >= 0) "Скачиваю… $pct%" else "Скачиваю…" },
            done = { err ->
                updateButton.isEnabled = true
                updateStatus.text = if (err == null) "Устанавливаю… Подтверди установку, если Android спросит"
                else "Не получилось: $err"
            },
        )
    }

    private fun updatePlaceLabel() {
        if (!::placeLabel.isInitialized) return
        val n = Weather.cached(this)
        val where = when {
            !p.hasPlace -> "Место не выбрано"
            p.placeMode == "auto" -> "Место: ${p.placeName} (по телефону)"
            else -> "Место: ${p.placeName}"
        }
        placeLabel.text = if (n != null && p.hasPlace) {
            "$where\nСейчас: ${Weather.describe(n.code)}, ${Weather.line(n)}"
        } else where
    }

    private fun usePhoneLocation() {
        placeLabel.text = "Определяю место…"
        val done = { loc: android.location.Location? ->
            if (loc == null) {
                placeLabel.text = "Телефон пока не знает, где он. Включи геолокацию или выбери город вручную."
            } else {
                Thread {
                    Weather.setFromLocation(this, p, loc)
                    p.placeMode = "auto"
                    runOnUiThread {
                        updatePlaceLabel()
                        Feeds.refresh(this, p, force = true) { updatePlaceLabel() }
                    }
                }.start()
            }
        }
        val last = Weather.lastKnown(this)
        if (last != null || Build.VERSION.SDK_INT < 30) {
            done(last)
            return
        }
        try {
            val lm = getSystemService(android.location.LocationManager::class.java)
            @Suppress("MissingPermission")
            lm.getCurrentLocation(
                android.location.LocationManager.NETWORK_PROVIDER, null, mainExecutor
            ) { done(it) }
        } catch (e: Exception) {
            done(null)
        }
    }

    private fun askCity() {
        val input = android.widget.EditText(this).apply {
            hint = "Например: Вегел или Veghel"
            setSingleLine()
        }
        val box = android.widget.FrameLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Город для погоды")
            .setView(box)
            .setPositiveButton("Найти") { _, _ ->
                val q = input.text.toString()
                if (q.isBlank()) return@setPositiveButton
                placeLabel.text = "Ищу…"
                Thread {
                    val found = try {
                        Weather.search(q)
                    } catch (e: Exception) {
                        null
                    }
                    runOnUiThread { chooseCity(found) }
                }.start()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun chooseCity(found: List<Weather.Place>?) {
        if (found == null) {
            placeLabel.text = "Не удалось найти — нет интернета?"
            return
        }
        if (found.isEmpty()) {
            placeLabel.text = "Такой город не нашёлся"
            return
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Выбери")
            .setItems(found.map { it.name }.toTypedArray()) { _, i ->
                val pl = found[i]
                p.lat = pl.lat
                p.lon = pl.lon
                p.placeName = pl.name.substringBefore(",")
                p.placeMode = "city"
                updatePlaceLabel()
                Feeds.refresh(this, p, force = true) { updatePlaceLabel() }
            }
            .setOnCancelListener { updatePlaceLabel() }
            .show()
    }

    /** Загрузить всё из интернета и показать, что получилось, — для проверки источников. */
    private fun showFeedsNow() {
        val dlg = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Загружаю…")
            .setMessage("Праздники, святые дня и новости")
            .setPositiveButton("OK", null)
            .show()
        Feeds.refresh(this, p, force = true) {
            if (isFinishing) return@refresh
            val sb = StringBuilder()
            val w = Weather.cached(this)
            sb.append("ПОГОДА\n").append(
                if (w == null) "не загрузилась" else "${p.placeName}: ${Weather.describe(w.code)}, ${Weather.line(w)}"
            ).append("\n\n")
            sb.append("ПРАЗДНИК СЕГОДНЯ\n").append(Feeds.holidays(this).joinToString("\n").ifEmpty { "—" })
            sb.append("\n\nЦЕРКОВНЫЙ КАЛЕНДАРЬ\n").append(Church.lines().joinToString("\n"))
            val saints = Feeds.saints(this)
            sb.append("\nИз интернета: ").append(if (saints.isEmpty()) "не загрузилось" else saints.joinToString("\n"))
            sb.append("\n\nНОВОСТИ\n").append(Feeds.news(this, p).joinToString("\n").ifEmpty { "не загрузились" })
            dlg.setTitle("Что будет на экране")
            dlg.setMessage(sb.toString())
            updateLog()
        }
    }

    private fun updateLog() {
        if (!::logView.isInitialized) return
        val log = EventLog.read(this)
        logView.text = if (log.isBlank()) "Пока пусто. Погаси экран и вернись сюда." else log
    }

    private fun fsiAllowed(): Boolean =
        Build.VERSION.SDK_INT >= 34 && getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    private fun notificationsAllowed(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun batteryFree(): Boolean =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun renderPermissions() {
        permsBox.removeAllViews()
        permRow(
            "Поверх других приложений",
            "Обязательно: так AOD появляется, когда гаснет экран.",
            Settings.canDrawOverlays(this)
        ) {
            startSafe(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        permRow(
            "Без ограничений батареи",
            "Иначе Samsung усыпит приложение и AOD перестанет появляться.",
            batteryFree()
        ) {
            startSafe(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        if (Build.VERSION.SDK_INT >= 33) {
            permRow(
                "Уведомления приложения",
                "Для значка «AOD включён» и запасного способа показа.",
                notificationsAllowed()
            ) {
                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permRow(
            "Доступ к уведомлениям",
            "Чтобы показывать значки новых сообщений. Если переключатель серый: " +
                "Настройки → Приложения → МурAOD → ⋮ → «Разрешить ограниченные настройки».",
            NotifListener.isAllowed(this),
            extra = "О приложении" to {
                startSafe(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        ) {
            startSafe(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        if (Build.VERSION.SDK_INT >= 34) {
            permRow(
                "Полноэкранные уведомления",
                "Запасной способ показа, если первое разрешение не сработает.",
                fsiAllowed()
            ) {
                startSafe(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            }
        }
    }

    private fun startSafe(i: Intent) {
        try {
            startActivity(i)
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (e2: Exception) {
            }
        }
    }

    private fun updatePhotosLabel() {
        if (!::photosLabel.isInitialized) return
        val n = p.photos.size
        photosLabel.text = if (n == 0) "Фото не выбраны" else "Выбрано фото: $n (каждый раз новое)"
    }

    // ---------------------------------------------------------------- экран настроек

    private fun build() {
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, dp(20), pad, dp(32))
        }
        scroll.addView(list)
        setContentView(scroll)

        list.addView(text("МурAOD", M.style.TextAppearance_Material3_HeadlineMedium))
        status = text("", M.style.TextAppearance_Material3_BodyMedium).apply { alpha = 0.8f }
        list.addView(status, lp(top = 6))

        // --- главное
        val main = card()
        enableSwitch = MaterialSwitch(this).apply {
            text = "Включить AOD"
            isChecked = p.enabled
            setOnCheckedChangeListener { _, on ->
                if (on == p.enabled) return@setOnCheckedChangeListener
                p.enabled = on
                if (on) AodService.start(this@MainActivity) else AodService.stop(this@MainActivity)
                refresh()
            }
        }
        main.addView(enableSwitch, lp())
        main.addView(MaterialButton(this).apply {
            text = "Предпросмотр"
            setOnClickListener { AodService.launchScreen(this@MainActivity, true) }
        }, lp(top = 8))
        main.addView(hint("В предпросмотре одно касание закрывает экран."))

        // --- обновления
        section("Обновления")
        val upd = card()
        updateStatus = text("Версия ${Updater.currentName(this)}", M.style.TextAppearance_Material3_BodyMedium)
        upd.addView(updateStatus)
        updateButton = MaterialButton(this).apply {
            text = "Проверить обновления"
            setOnClickListener { onUpdateButton() }
        }
        upd.addView(updateButton, lp(top = 6))
        upd.addView(hint(
            "Новая версия скачивается прямо с GitHub. Первый раз Android попросит разрешить " +
                "установку из МурAOD и подтвердить, дальше обычно обновляется без вопросов."
        ))

        // --- разрешения
        section("Разрешения")
        val permsCard = card()
        permsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        permsCard.addView(permsBox)

        // --- будильник
        section("Будильник")
        val alarmCard = card()
        alarmsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        alarmCard.addView(alarmsBox)
        alarmCard.addView(MaterialButton(this).apply {
            text = "Добавить будильник"
            setOnClickListener { editAlarm(null) }
        }, lp(top = 8))
        alarmCard.addView(hint("Будильник звонит и при погашенном экране. Пока он включён, на AOD рядом с часами горит колокольчик. На звонок можно поставить файл с телефона или ссылку на радио / плейлист (.m3u, .pls)."))
        renderAlarms()

        // --- экран
        val prevCard = card()
        previewBox = android.widget.FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.BLACK)
                cornerRadius = dp(16).toFloat()
            }
            val pad = dp(16)
            setPadding(pad, dp(22), pad, dp(22))
        }
        prevCard.addView(previewBox, lp())
        section("Дизайн и часы")
        var screen = card()
        chips(
            screen, "Дизайн экрана",
            listOf(
                "standard" to "Стандартный",
                "board_c" to "Табло Schiphol",
                "board_d" to "Табло: полосы",
                "board_f" to "Табло: вокзал",
                "board_g" to "Посадочный талон",
                "board_i" to "Журнал",
                "board_j" to "Мягкие карточки",
                "board_k" to "Таймлайн дня",
                "board_l" to "Крупная типографика",
                "board_m" to "Вязаный: шарф",
                "board_n" to "Вязаный: жаккард",
                "board_p" to "Вязаный: заплатки",
                "board_q" to "Вязаный: крестиком",
                "board_s" to "Вязаный: ярлычки на нитке",
                "board_t" to "Вязаный: схема вязания",
                "board_u" to "Линия дня (минимализм)",
                "board_v" to "Терминал (ретро)",
                "board_z" to "Бенто",
                "board_sq" to "Квадраты",
                "board_orb" to "Орбиты",
                "board_b1" to "Бенто: тёмный с акцентом",
                "board_b3" to "Бенто: неделя",
                "board_b4" to "Бенто: данные",
                "board_ny" to "Новый год: слово дня (нидерландский)",
            ) + XmasView.DESIGNS,
            p.design
        ) { p.design = it }
        screen.addView(hint("Все дизайны, кроме стандартного, показывают ближайшие события календаря списком. Для них нужен доступ к календарю."))
        chips(screen, "Часы", ClockFaces.STYLES, p.clockStyle) {
            p.clockStyle = it
            updatePreview()
        }
        slider(screen, "Размер часов", 50f, 150f, 10f, p.clockScale.toFloat(), { "${it.toInt()}%" }) {
            p.clockScale = it.toInt()
            updatePreview()
        }
        slider(screen, "Размер часов в альбомном режиме", 50f, 150f, 10f, p.clockScaleLand.toFloat(), { "${it.toInt()}%" }) {
            p.clockScaleLand = it.toInt()
        }
        chips(
            screen, "Положение на экране",
            listOf("center" to "По центру", "top" to "Выше"),
            p.position
        ) { p.position = it }
        section("Цвета")
        screen = card()
        chips(
            screen, "Цвет",
            Prefs.COLORS.mapIndexed { i, c -> i.toString() to c.first },
            p.colorIndex.toString()
        ) {
            p.colorIndex = it.toInt()
            updatePreview()
        }
        listOf(
            "info" to "Цвет строки над часами",
            "clock" to "Цвет часов",
            "calendar" to "Цвет календаря",
            "blocks" to "Цвет блоков под часами",
        ).forEach { (key, title) ->
            chips(
                screen, title,
                listOf("-1" to "Как общий") + Prefs.COLORS.mapIndexed { i, c -> i.toString() to c.first },
                p.colorIdxFor(key).toString()
            ) {
                p.setColorIdxFor(key, it.toInt())
                updatePreview()
            }
        }
        updatePreview()
        section("Яркость и поведение")
        screen = card()
        slider(screen, "Яркость", 1f, 40f, 1f, p.brightness.toFloat(), { "${it.toInt()}%" }) {
            p.brightness = it.toInt()
        }
        chips(
            screen, "Гасить экран AOD через",
            listOf("0" to "Никогда", "1" to "1 мин", "5" to "5 мин", "15" to "15 мин", "30" to "30 мин", "60" to "1 час"),
            p.timeoutMin.toString()
        ) { p.timeoutMin = it.toInt() }
        chips(
            screen, "Сдвиг картинки против выгорания",
            listOf("off" to "Выкл", "small" to "Малый", "normal" to "Обычный"),
            p.shiftMode
        ) { p.shiftMode = it }
        screen.addView(hint("Раз в минуту экран чуть смещается, чтобы не выгорали пиксели. Если картинка «плавает» — поставь «Малый» или «Выкл»."))
        switch(screen, "Адаптивная яркость (по датчику освещённости)", p.autoBrightness) { p.autoBrightness = it }
        switch(screen, "В альбомном режиме — только часы на весь экран", p.landscapeClockOnly) { p.landscapeClockOnly = it }
        switch(screen, "День, дата, погода и заряд — одной строкой над часами", p.compactTop) { p.compactTop = it }
        switch(screen, "Показывать заряд батареи", p.showBattery) { p.showBattery = it }
        switch(screen, "Двойное касание — разблокировать", p.doubleTap) { p.doubleTap = it }
        switch(screen, "Свайп снизу вверх — разблокировать", p.swipeUnlock) { p.swipeUnlock = it }
        switch(screen, "Гасить в кармане (датчик приближения)", p.pocket) { p.pocket = it }
        screen.addView(hint("На многих Samsung датчик приближения ошибается и гасит AOD — поэтому по умолчанию выключено."))

        // --- уведомления
        section("Уведомления")
        val notif = card()
        switch(notif, "Значки приложений с новыми уведомлениями", p.showNotifIcons) { p.showNotifIcons = it }
        switch(notif, "Показывать текст уведомлений", p.showNotifText) { p.showNotifText = it }
        notif.addView(hint("Текст увидит любой, кто посмотрит на телефон, поэтому по умолчанию выключен."))

        // --- фото
        section("Фото")
        val photo = card()
        chips(
            photo, "Как показывать",
            listOf("off" to "Не показывать", "frame" to "В рамке", "bg" to "Фоном"),
            p.photoStyle
        ) { p.photoStyle = it }
        photosLabel = text("", M.style.TextAppearance_Material3_BodyMedium)
        photo.addView(photosLabel, lp(top = 8))
        val photoButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        photoButtons.addView(MaterialButton(this).apply {
            text = "Выбрать фото"
            setOnClickListener { pickPhotos.launch(arrayOf("image/*")) }
        })
        photoButtons.addView(outlined("Очистить") {
            p.photos.forEach {
                try {
                    contentResolver.releasePersistableUriPermission(Uri.parse(it), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (e: Exception) {
                }
            }
            p.photos = emptyList()
            updatePhotosLabel()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        photo.addView(photoButtons, lp(top = 4))
        photo.addView(hint("Фоном — красивее, но тратит больше батареи."))

        // --- мысль дня
        section("Погода над часами")
        val wcard = card()
        switch(wcard, "Показывать погоду: значок, температура, давление", p.weatherOn) {
            p.weatherOn = it
            Feeds.refresh(this, p, force = true)
        }
        switch(wcard, "Прогноз на ближайшие 3 часа (во всех дизайнах)", p.forecastOn) {
            p.forecastOn = it
            Feeds.refresh(this, p, force = true)
        }
        placeLabel = text("", M.style.TextAppearance_Material3_BodyMedium)
        wcard.addView(placeLabel, lp(top = 8))
        updatePlaceLabel()
        val placeButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        placeButtons.addView(MaterialButton(this).apply {
            text = "По телефону"
            setOnClickListener {
                if (Weather.hasLocationPermission(this@MainActivity)) usePhoneLocation()
                else askLocation.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
        })
        placeButtons.addView(outlined("Найти город") { askCity() }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        wcard.addView(placeButtons, lp(top = 4))
        wcard.addView(hint("Погода — Open-Meteo, обновляется раз в полчаса. Давление — у земли, в мм ртутного столба."))

        section("Под часами")
        var q = card()
        multiChips(q, "Что показывать (можно несколько)", Prefs.BLOCKS, p.blocks) {
            p.blocks = it
            if (Prefs.CALENDAR in it && !CalendarEvents.allowed(this)) askCalendar.launch(Manifest.permission.READ_CALENDAR)
            Feeds.refresh(this, p)
        }
        q.addView(hint("«События на день» читает календарь телефона. Чтобы там были события Google Календаря, добавь аккаунт Google в приложении «Календарь» и включи синхронизацию."))
        section("Календарь")
        q = card()
        slider(q, "Сколько событий показывать", 1f, 6f, 1f, p.calCount.toFloat(), { it.toInt().toString() }) {
            p.calCount = it.toInt()
        }
        slider(q, "Заглядывать вперёд (дней)", 1f, 30f, 1f, p.calDays.toFloat(), { it.toInt().toString() }) {
            p.calDays = it.toInt()
        }
        slider(q, "Размер текста", 12f, 26f, 1f, p.calSize.toFloat(), { "${it.toInt()} sp" }) {
            p.calSize = it.toInt()
        }
        switch(q, "Целодневные события", p.calAllDay) { p.calAllDay = it }
        switch(q, "Скрывать сегодняшние, которые уже закончились", p.calHideEnded) { p.calHideEnded = it }
        switch(q, "Бенто: плитка «Следующее событие»", p.bentoNext) { p.bentoNext = it }
        q.addView(outlined("Какие календари показывать…") { pickCalendars() }, lp(top = 6))
        section("Блоки: режим, новости, цитаты")
        q = card()
        chips(
            q, "Как показывать",
            listOf("all" to "Всё выбранное сразу", "rotate" to "По одному, по очереди"),
            p.blocksMode
        ) { p.blocksMode = it }
        q.addView(hint("«По очереди»: при каждом включении AOD — следующий блок, одно касание — листать дальше."))
        chips(
            q, "Новости",
            Feeds.NEWS.map { it.first to it.second },
            p.newsSource
        ) {
            p.newsSource = it
            Feeds.refresh(this, p, force = true)
        }
        switch(q, "Святые дня из интернета (holytrinityorthodox.com)", p.churchOnline) {
            p.churchOnline = it
            Feeds.refresh(this, p)
        }
        q.addView(hint(
            "Церковный календарь считается в телефоне: старый стиль, пост, двунадесятые праздники " +
                "и дни памяти почитаемых святых. Из интернета добавляются остальные святые дня. " +
                "Праздники берутся с calend.ru, без сети — из встроенного списка."
        ))
        chips(
            q, "Цитаты меняются",
            listOf("day" to "Раз в день", "each" to "При каждом показе"),
            p.quoteMode
        ) { p.quoteMode = it }
        q.addView(outlined("Загрузить сейчас и показать") { showFeedsNow() }, lp(top = 8))

        // --- когда показывать
        section("Когда показывать")
        val w = card()
        slider(w, "Не показывать при заряде ниже", 0f, 50f, 5f, p.minBattery.toFloat(), { "${it.toInt()}%" }) {
            p.minBattery = it.toInt()
        }
        switch(w, "Только на зарядке", p.onlyCharging) { p.onlyCharging = it }
        switch(w, "Не показывать ночью", p.nightOff) { p.nightOff = it }
        val times = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var fromBtn: MaterialButton
        lateinit var toBtn: MaterialButton
        fromBtn = outlined("с ${Prefs.hm(p.nightFrom)}") {
            TimePickerDialog(this, { _, h, m ->
                p.nightFrom = h * 60 + m
                fromBtn.text = "с ${Prefs.hm(p.nightFrom)}"
            }, p.nightFrom / 60, p.nightFrom % 60, true).show()
        }
        toBtn = outlined("до ${Prefs.hm(p.nightTo)}") {
            TimePickerDialog(this, { _, h, m ->
                p.nightTo = h * 60 + m
                toBtn.text = "до ${Prefs.hm(p.nightTo)}"
            }, p.nightTo / 60, p.nightTo % 60, true).show()
        }
        times.addView(fromBtn)
        times.addView(toBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        w.addView(times, lp(top = 4))
        w.addView(hint("Во время звонка AOD не появляется."))

        // --- журнал
        section("Журнал")
        val logCard = card()
        logCard.addView(hint("Что происходило с AOD, новые события сверху. Если AOD пропадает — пришли снимок этого журнала."))
        logView = text("", M.style.TextAppearance_Material3_BodySmall).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        logCard.addView(logView, lp(top = 8))
        val logButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        logButtons.addView(outlined("Обновить") { updateLog() })
        logButtons.addView(outlined("Очистить") {
            EventLog.clear(this)
            updateLog()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        logCard.addView(logButtons, lp(top = 4))

        // --- советы
        section("Как пользоваться")
        val tips = card()
        tips.addView(text(
            "• Выключи встроенный Always On Display Samsung (Настройки → Экран блокировки → Always On Display), " +
                "чтобы два AOD не спорили.\n" +
                "• Двойное касание по AOD — разблокировать (отпечаток или PIN).\n" +
                "• Разблокировка по лицу AOD не закрывает — после неё тоже коснись дважды.\n" +
                "• Кнопка питания, когда виден AOD, — экран гаснет полностью до следующего включения.\n" +
                "• Содержимое каждую минуту немного сдвигается — так экран не выгорает.",
            M.style.TextAppearance_Material3_BodyMedium
        ))
    }

    // ---------------------------------------------------------------- строительные блоки

    private fun renderAlarms() {
        alarmsBox.removeAllViews()
        val items = Alarms.load(this)
        if (items.isEmpty()) {
            alarmsBox.addView(hint("Будильников пока нет."))
            return
        }
        items.forEach { a ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { editAlarm(a) }
            }
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(text(a.timeText(), M.style.TextAppearance_Material3_HeadlineMedium).apply {
                alpha = if (a.enabled) 1f else 0.45f
            })
            val sub = listOfNotNull(
                a.daysText(),
                a.label.takeIf { it.isNotBlank() },
                (if (a.sound.isBlank()) null else a.soundName.ifBlank { "своя мелодия" }),
            ).joinToString(" · ")
            left.addView(hint(sub))
            row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(MaterialSwitch(this).apply {
                isChecked = a.enabled
                setOnCheckedChangeListener { _, on ->
                    Alarms.save(this@MainActivity, a.copy(enabled = on))
                    if (on) toastIn(Alarms.nextTrigger(a, System.currentTimeMillis()))
                    renderAlarms()
                }
            })
            alarmsBox.addView(row, lp(top = 6))
        }
    }

    private fun pickCalendars() {
        if (!CalendarEvents.allowed(this)) {
            askCalendar.launch(Manifest.permission.READ_CALENDAR)
            return
        }
        val cals = CalendarEvents.calendars(this)
        if (cals.isEmpty()) {
            Toast.makeText(this, "Календари не найдены. Проверь синхронизацию в приложении «Календарь».", Toast.LENGTH_LONG).show()
            return
        }
        val chosen = p.calIds
        val checked = BooleanArray(cals.size) { chosen.isEmpty() || cals[it].first in chosen }
        MaterialAlertDialogBuilder(this)
            .setTitle("Какие календари показывать")
            .setMultiChoiceItems(
                cals.map { "${it.second.ifBlank { "Календарь" }} (${it.third})" }.toTypedArray(), checked
            ) { _, i, on -> checked[i] = on }
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить") { _, _ ->
                val ids = cals.filterIndexed { i, _ -> checked[i] }.map { it.first }.toSet()
                p.calIds = if (ids.size == cals.size) emptySet() else ids
            }
            .show()
    }

    private fun toastIn(at: Long) {
        val min = ((at - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0)
        val h = min / 60
        val m = min % 60
        val t = when {
            h > 0 && m > 0 -> "$h ч $m мин"
            h > 0 -> "$h ч"
            else -> "$m мин"
        }
        Toast.makeText(this, "Будильник прозвонит через $t", Toast.LENGTH_SHORT).show()
    }

    private fun editAlarm(old: AlarmItem?) {
        var hour = old?.hour ?: 7
        var minute = old?.minute ?: 0
        var days = old?.days ?: 0
        var sound = old?.sound ?: ""
        var soundName = old?.soundName ?: ""

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val timeBtn = MaterialButton(this)
        fun timeLabel() = "%02d:%02d".format(hour, minute)
        timeBtn.text = timeLabel()
        timeBtn.textSize = 28f
        timeBtn.setOnClickListener {
            TimePickerDialog(this, { _, h, m ->
                hour = h; minute = m
                timeBtn.text = timeLabel()
            }, hour, minute, true).show()
        }
        box.addView(timeBtn, lp())

        val group = ChipGroup(this)
        Alarms.DAY_NAMES.forEachIndexed { i, name ->
            group.addView(Chip(this).apply {
                text = name
                isCheckable = true
                isChecked = days and (1 shl i) != 0
                setOnCheckedChangeListener { _, on -> days = if (on) days or (1 shl i) else days and (1 shl i).inv() }
            })
        }
        box.addView(group, lp(top = 8))
        box.addView(hint("Дни не выбраны — будильник прозвонит один раз."))

        val label = EditText(this).apply {
            hint = "Подпись (необязательно)"
            setText(old?.label ?: "")
            setSingleLine()
        }
        box.addView(label, lp(top = 10))

        box.addView(text("Мелодия", M.style.TextAppearance_Material3_LabelLarge), lp(top = 14))
        val soundView = hint("")
        fun soundText() = when {
            sound.isBlank() -> "Стандартная мелодия будильника"
            sound.startsWith("http") -> "Ссылка: $sound"
            else -> "Файл: ${soundName.ifBlank { "выбран" }}"
        }
        soundView.text = soundText()
        box.addView(soundView)

        val link = EditText(this).apply {
            hint = "Ссылка на радио или плейлист (http…)"
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI or android.text.InputType.TYPE_CLASS_TEXT
            setSingleLine()
            if (sound.startsWith("http")) setText(sound)
        }
        link.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val t = s?.toString()?.trim().orEmpty()
                if (t.startsWith("http://") || t.startsWith("https://")) {
                    sound = t; soundName = "ссылка"
                } else if (sound.startsWith("http")) {
                    sound = ""; soundName = ""
                }
                soundView.text = soundText()
            }
        })

        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btns.addView(outlined("Файл…") {
            onAudioPicked = { uri ->
                sound = uri.toString()
                soundName = try {
                    contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
                    }
                } catch (e: Exception) { null } ?: "файл"
                link.setText("")
                soundView.text = soundText()
            }
            pickAudio.launch(arrayOf("audio/*"))
        })
        btns.addView(outlined("Стандартная") {
            sound = ""; soundName = ""
            link.setText("")
            soundView.text = soundText()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        box.addView(btns, lp(top = 6))
        box.addView(link, lp(top = 6))
        box.addView(outlined("Проверить звук") {
            AlarmService.ring(this, AlarmItem(-1, hour, minute, 0, true, label.text.toString().trim(), sound, soundName))
        }, lp(top = 6))

        val b = MaterialAlertDialogBuilder(this)
            .setTitle(if (old == null) "Новый будильник" else "Будильник")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить") { _, _ ->
                val item = AlarmItem(
                    id = old?.id ?: Alarms.nextId(this), hour = hour, minute = minute, days = days,
                    enabled = true, label = label.text.toString().trim(), sound = sound, soundName = soundName,
                )
                Alarms.save(this, item)
                toastIn(Alarms.nextTrigger(item, System.currentTimeMillis()))
                renderAlarms()
            }
        if (old != null) {
            b.setNeutralButton("Удалить") { _, _ ->
                Alarms.delete(this, old.id)
                renderAlarms()
            }
        }
        b.show()
    }

    private var pendingTitle: String? = null
    private val openSections = HashSet<String>()

    /** Следующая card() станет сворачиваемой секцией с этим заголовком. */
    private fun section(title: String) {
        pendingTitle = title
    }

    private fun card(): LinearLayout {
        val c = MaterialCardView(this).apply {
            radius = dp(20).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, pad, pad, pad)
        }
        c.addView(inner)
        val title = pendingTitle
        pendingTitle = null
        if (title == null) {
            list.addView(c, lp(top = 10))
            return inner
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
            visibility = if (title in openSections) View.VISIBLE else View.GONE
        }
        val head = text("", M.style.TextAppearance_Material3_TitleMedium).apply {
            setPadding(0, dp(6), 0, dp(6))
        }
        fun mark() { head.text = (if (body.visibility == View.VISIBLE) "▾  " else "▸  ") + title }
        mark()
        head.setOnClickListener {
            if (body.visibility == View.VISIBLE) { body.visibility = View.GONE; openSections.remove(title) }
            else { body.visibility = View.VISIBLE; openSections.add(title) }
            mark()
        }
        inner.addView(head)
        inner.addView(body)
        list.addView(c, lp(top = 10))
        return body
    }

    private fun permRow(
        title: String,
        desc: String,
        ok: Boolean,
        extra: Pair<String, () -> Unit>? = null,
        open: () -> Unit,
    ) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(text((if (ok) "✓ " else "✗ ") + title, M.style.TextAppearance_Material3_TitleSmall).apply {
            setTextColor(if (ok) 0xFF2E9E5B.toInt() else 0xFFD9534F.toInt())
        })
        box.addView(hint(desc))
        if (!ok) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(MaterialButton(this).apply {
                text = "Разрешить"
                setOnClickListener { open() }
            })
            if (extra != null) {
                row.addView(outlined(extra.first) { extra.second() }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(8) })
            }
            box.addView(row, lp(top = 2))
        }
        permsBox.addView(box, lp(top = if (permsBox.childCount == 0) 0 else 14))
    }

    private fun switch(parent: LinearLayout, title: String, value: Boolean, onChange: (Boolean) -> Unit) {
        parent.addView(MaterialSwitch(this).apply {
            text = title
            isChecked = value
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }, lp(top = 4))
    }

    /** Выпадающий список: кнопка с текущим значением, по нажатию — выбор из диалога. */
    private fun chips(
        parent: LinearLayout,
        title: String,
        options: List<Pair<String, String>>,
        current: String,
        onSelect: (String) -> Unit,
    ) {
        var cur = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
        val btn = MaterialButton(this, null, M.attr.materialButtonOutlinedStyle)
        fun label() { btn.text = "$title: ${options[cur].second}  ▾" }
        label()
        btn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        btn.isAllCaps = false
        btn.setOnClickListener {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setSingleChoiceItems(options.map { it.second }.toTypedArray(), cur) { d, which ->
                    cur = which
                    label()
                    onSelect(options[which].first)
                    d.dismiss()
                }
                .setNegativeButton("Отмена", null)
                .show()
        }
        parent.addView(btn, lp(top = 8))
    }

    private fun multiChips(
        parent: LinearLayout,
        title: String,
        options: List<Pair<String, String>>,
        current: Set<String>,
        onChange: (Set<String>) -> Unit,
    ) {
        parent.addView(text(title, M.style.TextAppearance_Material3_LabelLarge), lp(top = 10))
        val group = ChipGroup(this)
        val selected = current.toMutableSet()
        options.forEach { (value, label) ->
            group.addView(Chip(this).apply {
                setChipDrawable(
                    ChipDrawable.createFromAttributes(
                        this@MainActivity, null, 0, M.style.Widget_Material3_Chip_Filter
                    )
                )
                id = View.generateViewId()
                text = label
                isCheckable = true
                isChecked = value in current
                setOnCheckedChangeListener { _, on ->
                    if (on) selected.add(value) else selected.remove(value)
                    onChange(selected.toSet())
                }
            })
        }
        parent.addView(group, lp())
    }

    private fun slider(
        parent: LinearLayout,
        title: String,
        from: Float,
        to: Float,
        step: Float,
        value: Float,
        format: (Float) -> String,
        onChange: (Float) -> Unit,
    ) {
        val label = text("$title: ${format(value)}", M.style.TextAppearance_Material3_LabelLarge)
        parent.addView(label, lp(top = 10))
        parent.addView(Slider(this).apply {
            valueFrom = from
            valueTo = to
            stepSize = step
            this.value = value.coerceIn(from, to)
            setLabelFormatter { format(it) }
            addOnChangeListener { _, v, fromUser ->
                label.text = "$title: ${format(v)}"
                if (fromUser) onChange(v)
            }
        }, lp())
    }

    private fun outlined(label: String, onClick: () -> Unit) =
        MaterialButton(this, null, M.attr.materialButtonOutlinedStyle).apply {
            text = label
            setOnClickListener { onClick() }
        }

    private fun text(s: String, appearance: Int) = TextView(this).apply {
        text = s
        TextViewCompat.setTextAppearance(this, appearance)
    }

    private fun hint(s: String) = text(s, M.style.TextAppearance_Material3_BodySmall).apply {
        alpha = 0.7f
        setPadding(0, dp(4), 0, 0)
        gravity = Gravity.START
    }

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}

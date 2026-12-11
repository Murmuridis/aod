package nl.mikem.aod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

/** Экран звонка: время, подпись и две кнопки — отложить и выключить. */
class AlarmRingActivity : AppCompatActivity() {
    private val closed = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val item = AlarmService.current
        if (!AlarmService.running || item == null) {
            finish()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(48, 48, 48, 48)
        }
        fun tv(t: String, sp: Float, a: Float) = TextView(this).apply {
            text = t
            setTextColor(Color.WHITE)
            alpha = a
            textSize = sp
            gravity = Gravity.CENTER
        }
        root.addView(tv(item.timeText(), 72f, 1f))
        if (item.label.isNotBlank()) root.addView(tv(item.label, 22f, 0.85f))

        val snooze = MaterialButton(this).apply {
            text = "Отложить на ${Alarms.SNOOZE_MIN} мин"
            setOnClickListener {
                item.takeIf { it.id > 0 }?.let { Alarms.snooze(this@AlarmRingActivity, it.id) }
                AlarmService.action(this@AlarmRingActivity, AlarmService.ACTION_STOP)
                finish()
            }
        }
        val stop = MaterialButton(this).apply {
            text = "Выключить"
            setOnClickListener {
                AlarmService.action(this@AlarmRingActivity, AlarmService.ACTION_STOP)
                finish()
            }
        }
        val lp = { top: Int ->
            LinearLayout.LayoutParams(
                (resources.displayMetrics.density * 260).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (resources.displayMetrics.density * top).toInt() }
        }
        stop.textSize = 22f
        stop.minimumHeight = (resources.displayMetrics.density * 72).toInt()
        root.addView(stop, lp(48))
        root.addView(snooze, lp(12))
        root.addView(tv("Кнопка громкости тоже выключает", 13f, 0.5f), lp(20))
        setContentView(root)

        ContextCompat.registerReceiver(
            this, closed, IntentFilter(AlarmService.ACTION_CLOSED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    /** Любая кнопка громкости выключает будильник. */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == android.view.KeyEvent.KEYCODE_VOLUME_MUTE
        ) {
            AlarmService.action(this, AlarmService.ACTION_STOP)
            finish()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(closed)
        } catch (e: Exception) {
        }
        super.onDestroy()
    }
}

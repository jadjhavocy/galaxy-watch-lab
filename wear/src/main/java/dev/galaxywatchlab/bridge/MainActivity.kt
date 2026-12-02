package dev.galaxywatchlab.bridge

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.galaxywatchlab.gesture.Sensitivity
import dev.galaxywatchlab.gesture.Wrist

/**
 * Minimal round-screen UI: start/stop, how the watch is worn, swaps, desktop stream, live status.
 * Gesture cheat-sheet (forearm in front of you, screen up, hand still for a moment first):
 *   double twist -> play/pause; swing away/toward -> next/previous; flick hand up/down -> volume.
 */
class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var startStop: Button
    private lateinit var wristBtn: Button
    private lateinit var trackBtn: Button
    private lateinit var volBtn: Button
    private lateinit var pcBtn: Button
    private lateinit var hapticBtn: Button
    private lateinit var sensBtn: Button
    private var settings = Settings()

    private val tick = object : Runnable {
        override fun run() { render(); ui.postDelayed(this, 500) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings.load(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(40, 36, 40, 60) // round screen: keep content away from the edge
        }
        root.addView(TextView(this).apply { text = "GWL Gestures v0.8"; textSize = 16f; gravity = Gravity.CENTER })
        status = TextView(this).apply { textSize = 12f; gravity = Gravity.CENTER; setPadding(0, 6, 0, 6) }
        root.addView(status)

        startStop = button { toggleService() }
        sensBtn = button {
            val all = Sensitivity.entries
            update(settings.copy(sensitivity = all[(all.indexOf(settings.sensitivity) + 1) % all.size]))
        }
        wristBtn = button { update(settings.copy(wrist = if (settings.wrist == Wrist.LEFT) Wrist.RIGHT else Wrist.LEFT, crownTowardHand = null)) }
        trackBtn = button { update(settings.copy(swapTrack = !settings.swapTrack)) }
        volBtn = button { update(settings.copy(swapVolume = !settings.swapVolume)) }
        hapticBtn = button { update(settings.copy(haptics = !settings.haptics)) }
        pcBtn = button { update(settings.copy(pcStream = !settings.pcStream)) }
        listOf(startStop, sensBtn, wristBtn, trackBtn, volBtn, hapticBtn, pcBtn).forEach { root.addView(it) }
        root.addView(TextView(this).apply {
            textSize = 11f; gravity = Gravity.CENTER; setPadding(0, 10, 0, 0)
            text = "Рука перед собой, экран вверх, замри на миг:\n" +
                "2× поворот кисти — пауза/play\n" +
                "взмах от себя / к себе — трек ▶ / ◀\n" +
                "взмах кистью вверх / вниз — громкость"
        })
        setContentView(ScrollView(this).apply { addView(root); isVerticalScrollBarEnabled = false })
    }

    private fun button(onClick: () -> Unit) = Button(this).apply {
        textSize = 12f
        setOnClickListener { onClick() }
    }

    private fun toggleService() {
        SensorBridgeService.send(this, if (LiveStatus.running) SensorBridgeService.ACTION_STOP else SensorBridgeService.ACTION_START)
        ui.postDelayed({ render() }, 300)
    }

    private fun update(s: Settings) {
        settings = s
        s.save(this)
        if (LiveStatus.running) SensorBridgeService.send(this, SensorBridgeService.ACTION_RELOAD)
        render()
    }

    private fun render() {
        val s = settings
        startStop.text = if (LiveStatus.running) "■ Стоп" else "▶ Старт жестов"
        sensBtn.text = "Чувствительность: " + when (s.sensitivity) {
            Sensitivity.LOW -> "низкая"; Sensitivity.NORMAL -> "средняя"; Sensitivity.HIGH -> "высокая"
        }
        wristBtn.text = "Рука: " + if (s.wrist == Wrist.LEFT) "левая" else "правая"
        trackBtn.text = "Треки: " + if (s.swapTrack) "от себя = ◀" else "от себя = ▶"
        volBtn.text = "Громкость: " + if (s.swapVolume) "вверх = тише" else "вверх = громче"
        hapticBtn.text = "Вибро: " + if (s.haptics) "вкл" else "выкл"
        pcBtn.text = "Поток на ПК (ADB): " + if (s.pcStream) "вкл" else "выкл"
        status.text = if (!LiveStatus.running) "Остановлено" else buildString {
            append("Жест: ").append(LiveStatus.lastGesture)
            if (LiveStatus.lastDelivery.isNotEmpty()) append("\n").append(LiveStatus.lastDelivery)
            append("\nOK ").append(LiveStatus.accepted.get()).append(" / отказ ").append(LiveStatus.rejected.get())
            if (LiveStatus.lastReject.isNotEmpty()) append("\nпоследний отказ: ").append(LiveStatus.lastReject)
            if (s.pcStream) append("\nПК ошибок: ").append(LiveStatus.pcFailures)
        }
    }

    override fun onResume() { super.onResume(); ui.post(tick) }
    override fun onPause() { ui.removeCallbacks(tick); super.onPause() }
}

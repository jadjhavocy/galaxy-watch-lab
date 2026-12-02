package dev.galaxywatchlab.phone

import android.app.Activity
import android.content.SharedPreferences
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.galaxywatchlab.gesture.MediaCommand

/**
 * Status screen. The phone side works in the background without it; open it once after install
 * (so Android takes the app out of the "stopped" state) and to test commands by hand.
 */
class MainActivity : Activity() {
    private lateinit var log: TextView
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        root.addView(TextView(this).apply {
            textSize = 15f
            text = "GWL Media Bridge принимает жесты с часов и управляет музыкой, которая играет на телефоне " +
                "(Яндекс Музыка, SoundCloud и др.).\n\nСначала включи музыку в плеере, затем проверь кнопками:"
        })
        val labels = mapOf(
            MediaCommand.PLAY_PAUSE to "⏯ Play/Pause", MediaCommand.PREVIOUS to "⏮ Назад", MediaCommand.NEXT to "⏭ Вперёд",
            MediaCommand.VOLUME_DOWN to "🔉 Тише", MediaCommand.VOLUME_UP to "🔊 Громче",
        )
        for ((cmd, label) in labels) {
            root.addView(Button(this).apply {
                text = label
                setOnClickListener { MediaActions.execute(this@MainActivity, cmd); CommandLog.add(this@MainActivity, "test → ${cmd.wire}") }
            })
        }
        root.addView(TextView(this).apply { text = "\nПоследние команды:"; textSize = 15f })
        log = TextView(this).apply { textSize = 13f; setTextIsSelectable(true) }
        root.addView(log)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun render() {
        log.text = CommandLog.read(this).joinToString("\n").ifEmpty { "пока пусто" }
    }

    override fun onResume() {
        super.onResume()
        CommandLog.prefs(this).registerOnSharedPreferenceChangeListener(listener)
        render()
    }

    override fun onPause() {
        CommandLog.prefs(this).unregisterOnSharedPreferenceChangeListener(listener)
        super.onPause()
    }
}

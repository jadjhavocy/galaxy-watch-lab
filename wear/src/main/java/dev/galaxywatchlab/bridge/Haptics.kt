package dev.galaxywatchlab.bridge

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dev.galaxywatchlab.gesture.MediaCommand

/** Distinct short patterns so a gesture can be confirmed without looking at the screen. */
class Haptics(context: Context) {
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)

    fun forCommand(cmd: MediaCommand?) = play(
        when (cmd) {
            MediaCommand.PLAY_PAUSE -> longArrayOf(0, 80)
            MediaCommand.NEXT -> longArrayOf(0, 35, 70, 35)
            MediaCommand.PREVIOUS -> longArrayOf(0, 35, 70, 35, 70, 35)
            MediaCommand.VOLUME_UP, MediaCommand.VOLUME_DOWN -> longArrayOf(0, 25)
            null -> longArrayOf(0, 12) // recognized, but not mapped to a music command
        }
    )

    /** The phone could not be reached. */
    fun error() = play(longArrayOf(0, 350))

    private fun play(pattern: LongArray) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        v.vibrate(VibrationEffect.createWaveform(pattern, -1))
    }
}

package dev.galaxywatchlab.phone

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import dev.galaxywatchlab.gesture.MediaCommand

/**
 * Executes music commands on the phone without special permissions:
 * media keys go to whichever app holds the active media session (Yandex Music, SoundCloud, ...),
 * exactly like a Bluetooth headset button; volume changes STREAM_MUSIC.
 */
object MediaActions {
    fun execute(context: Context, command: MediaCommand) {
        val audio = context.getSystemService(AudioManager::class.java)
        when (command) {
            MediaCommand.PLAY_PAUSE -> key(audio, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            MediaCommand.NEXT -> key(audio, KeyEvent.KEYCODE_MEDIA_NEXT)
            // Most players restart the current track if it has played for a few seconds; a second
            // "previous" then goes to the previous track.
            MediaCommand.PREVIOUS -> key(audio, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            MediaCommand.VOLUME_UP -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            MediaCommand.VOLUME_DOWN -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
        }
    }

    private fun key(audio: AudioManager, code: Int) {
        val now = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }
}

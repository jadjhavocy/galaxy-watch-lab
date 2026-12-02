package dev.galaxywatchlab.phone

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import dev.galaxywatchlab.gesture.GestureEvent
import dev.galaxywatchlab.gesture.MediaCommand
import org.json.JSONObject

/** Receives gesture events from the watch and turns them into media actions. */
class GestureListenerService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != GestureEvent.PATH) return
        val json = runCatching { JSONObject(String(event.data, Charsets.UTF_8)) }.getOrNull()
        if (json == null) { CommandLog.add(this, "bad message"); return }
        val gesture = json.optString("gesture", "?")
        val command = if (json.isNull("command")) null else MediaCommand.fromWire(json.optString("command"))
        if (command == null) { CommandLog.add(this, "$gesture (no command)"); return }
        runCatching { MediaActions.execute(this, command) }
            .onSuccess { CommandLog.add(this, "$gesture → ${command.wire}") }
            .onFailure { CommandLog.add(this, "$gesture → ${command.wire} FAILED: ${it.javaClass.simpleName}") }
    }
}

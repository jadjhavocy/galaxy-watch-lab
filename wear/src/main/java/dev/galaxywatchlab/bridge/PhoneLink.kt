package dev.galaxywatchlab.bridge

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import dev.galaxywatchlab.gesture.GestureEvent
import java.util.concurrent.Executor

/**
 * Sends gesture events to the phone companion app (module :mobile) over the Wear OS Data Layer.
 * The phone app advertises the [GestureEvent.PHONE_CAPABILITY] capability; both apps must share the
 * applicationId and signing key (true for debug builds from the same machine).
 */
class PhoneLink(context: Context, private val executor: Executor) {
    private val app = context.applicationContext
    @Volatile private var node: Node? = null
    @Volatile private var nodeCheckedAt = 0L

    /** [done] is called on [executor] with null on success or a short error text. */
    fun send(event: GestureEvent, done: (String?) -> Unit) {
        withNode { n, err ->
            if (n == null) { done(err); return@withNode }
            Wearable.getMessageClient(app)
                .sendMessage(n.id, GestureEvent.PATH, event.toJson().toByteArray(Charsets.UTF_8))
                .addOnSuccessListener(executor) { done(null) }
                .addOnFailureListener(executor) { e ->
                    node = null // look the phone up again next time
                    done("send failed: ${e.javaClass.simpleName}")
                }
        }
    }

    private fun withNode(block: (Node?, String?) -> Unit) {
        val cached = node
        if (cached != null && SystemClock.elapsedRealtime() - nodeCheckedAt < NODE_TTL_MS) {
            block(cached, null); return
        }
        Wearable.getCapabilityClient(app)
            .getCapability(GestureEvent.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            .addOnSuccessListener(executor) { info ->
                val n = info.nodes.firstOrNull { it.isNearby } ?: info.nodes.firstOrNull()
                node = n
                nodeCheckedAt = SystemClock.elapsedRealtime()
                block(n, if (n == null) "phone app not reachable" else null)
            }
            .addOnFailureListener(executor) { e -> block(null, "capability lookup failed: ${e.javaClass.simpleName}") }
    }

    private companion object { const val NODE_TTL_MS = 60_000L }
}

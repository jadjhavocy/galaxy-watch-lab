package dev.galaxywatchlab.gesture

import java.util.Locale

enum class Wrist { LEFT, RIGHT }

/** Gestures named relative to the body, for a forearm held in front of you with the watch face up. */
enum class Gesture(val wire: String) {
    /** Two quick forearm twists (rotation around the forearm). */
    TWIST_DOUBLE("twist_double"),
    /** One quick twist and back. Not mapped to music by default; still reported (e.g. for a future assistant). */
    TWIST_SINGLE("twist_single"),
    /** Forearm swings horizontally away from the body and back. */
    SWIPE_AWAY("swipe_away"),
    /** Forearm swings horizontally toward the body and back. */
    SWIPE_TOWARD("swipe_toward"),
    /** Hand flicks up (elbow bends) and back. */
    FLICK_UP("flick_up"),
    /** Hand flicks down and back. */
    FLICK_DOWN("flick_down"),
    SWIPE_DOUBLE("swipe_double"),
    FLICK_DOUBLE("flick_double");

    companion object {
        fun fromWire(s: String): Gesture? = entries.firstOrNull { it.wire == s }
    }
}

enum class MediaCommand(val wire: String) {
    PLAY_PAUSE("play_pause"),
    NEXT("next"),
    PREVIOUS("previous"),
    VOLUME_UP("volume_up"),
    VOLUME_DOWN("volume_down");

    companion object {
        fun fromWire(s: String): MediaCommand? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * How the watch is worn. Signs, derived with the right-hand rule in the Android sensor frame:
 *  - Z (screen normal, points up in the gesture pose): rotating about it swings the forearm horizontally.
 *    Its sign depends only on which arm: on the left arm +Z moves the hand away from the body,
 *    on the right arm +Z moves it toward the body. Rotating the watch on the strap does not change this.
 *  - Y (12 o'clock): rotating about it lifts or lowers the hand. A hand on the +X side goes down for +Y.
 *    So the sign depends on whether 3 o'clock (the crown side, +X) points toward the hand.
 *    Default wear: left wrist -> crown toward hand; right wrist -> crown toward elbow.
 *
 * These are derived, not yet measured on the SM-R920; the swap flags exist to fix them from the watch UI.
 */
data class WearConfig(
    val wrist: Wrist = Wrist.LEFT,
    val crownTowardHand: Boolean = wrist == Wrist.LEFT,
    val swapTrack: Boolean = false,
    val swapVolume: Boolean = false,
)

object GestureMapper {

    fun gestureOf(f: Flick, wear: WearConfig): Gesture = when (f.axis) {
        Axis.X -> if (f.isDouble) Gesture.TWIST_DOUBLE else Gesture.TWIST_SINGLE
        Axis.Z -> when {
            f.isDouble -> Gesture.SWIPE_DOUBLE
            else -> {
                val awaySign = if (wear.wrist == Wrist.LEFT) 1 else -1
                if (f.sign == awaySign) Gesture.SWIPE_AWAY else Gesture.SWIPE_TOWARD
            }
        }
        Axis.Y -> when {
            f.isDouble -> Gesture.FLICK_DOUBLE
            else -> {
                val upSign = if (wear.crownTowardHand) -1 else 1
                if (f.sign == upSign) Gesture.FLICK_UP else Gesture.FLICK_DOWN
            }
        }
    }

    fun commandOf(g: Gesture, wear: WearConfig): MediaCommand? = when (g) {
        Gesture.TWIST_DOUBLE -> MediaCommand.PLAY_PAUSE
        Gesture.SWIPE_AWAY -> if (wear.swapTrack) MediaCommand.PREVIOUS else MediaCommand.NEXT
        Gesture.SWIPE_TOWARD -> if (wear.swapTrack) MediaCommand.NEXT else MediaCommand.PREVIOUS
        Gesture.FLICK_UP -> if (wear.swapVolume) MediaCommand.VOLUME_DOWN else MediaCommand.VOLUME_UP
        Gesture.FLICK_DOWN -> if (wear.swapVolume) MediaCommand.VOLUME_UP else MediaCommand.VOLUME_DOWN
        else -> null
    }
}

/**
 * The event the watch emits for every accepted gesture. The same JSON goes to the phone (Wearable
 * MessageClient, path [PATH]) and to the desktop receiver (POST /event), so a future assistant can
 * subscribe to one format.
 */
data class GestureEvent(
    val gesture: Gesture,
    val command: MediaCommand?,
    val flick: Flick,
    val seq: Long,
) {
    fun toJson(): String = buildString {
        append("{\"schema\":1,\"type\":\"gesture\"")
        append(",\"seq\":").append(seq)
        append(",\"gesture\":\"").append(gesture.wire).append('"')
        append(",\"command\":").append(command?.let { "\"${it.wire}\"" } ?: "null")
        append(",\"axis\":\"").append(flick.axis.name.lowercase()).append('"')
        append(",\"sign\":").append(flick.sign)
        append(",\"lobes\":").append(flick.lobes)
        append(",\"peak_rad_s\":").append(String.format(Locale.ROOT, "%.2f", flick.peakRadS))
        append(",\"dominance\":").append(String.format(Locale.ROOT, "%.2f", flick.dominance))
        append(",\"start_ns\":").append(flick.startNs)
        append(",\"end_ns\":").append(flick.endNs)
        append('}')
    }

    companion object {
        const val PATH = "/gwl/gesture"
        /** Capability declared by the phone app (mobile/src/main/res/values/wear.xml). */
        const val PHONE_CAPABILITY = "gwl_media_control"
    }
}

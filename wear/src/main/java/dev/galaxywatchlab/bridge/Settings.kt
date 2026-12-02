package dev.galaxywatchlab.bridge

import android.content.Context
import dev.galaxywatchlab.gesture.DetectorConfig
import dev.galaxywatchlab.gesture.Sensitivity
import dev.galaxywatchlab.gesture.WearConfig
import dev.galaxywatchlab.gesture.Wrist

/** User settings shown on the watch screen; persisted in SharedPreferences. */
data class Settings(
    val wrist: Wrist = Wrist.LEFT,
    /** null = default for the wrist (left: crown toward hand, right: crown toward elbow). */
    val crownTowardHand: Boolean? = null,
    val swapTrack: Boolean = false,
    val swapVolume: Boolean = false,
    /** Also stream raw IMU batches to the desktop receiver over ADB reverse (tcp:8766). */
    val pcStream: Boolean = false,
    /** Haptic feedback when a gesture is recognized. */
    val haptics: Boolean = true,
    val sensitivity: Sensitivity = Sensitivity.NORMAL,
) {
    fun detector() = DetectorConfig().scaled(sensitivity.factor)

    fun wear() = WearConfig(
        wrist = wrist,
        crownTowardHand = crownTowardHand ?: (wrist == Wrist.LEFT),
        swapTrack = swapTrack,
        swapVolume = swapVolume,
    )

    fun save(ctx: Context) {
        prefs(ctx).edit()
            .putString("wrist", wrist.name)
            .putString("crown", crownTowardHand?.toString() ?: "")
            .putBoolean("swap_track", swapTrack)
            .putBoolean("swap_volume", swapVolume)
            .putBoolean("pc_stream", pcStream)
            .putBoolean("haptics", haptics)
            .putString("sensitivity", sensitivity.name)
            .apply()
    }

    companion object {
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("gwl", Context.MODE_PRIVATE)

        fun load(ctx: Context): Settings {
            val p = prefs(ctx)
            return Settings(
                wrist = runCatching { Wrist.valueOf(p.getString("wrist", "LEFT")!!) }.getOrDefault(Wrist.LEFT),
                crownTowardHand = p.getString("crown", "")!!.toBooleanStrictOrNull(),
                swapTrack = p.getBoolean("swap_track", false),
                swapVolume = p.getBoolean("swap_volume", false),
                pcStream = p.getBoolean("pc_stream", false),
                haptics = p.getBoolean("haptics", true),
                sensitivity = runCatching { Sensitivity.valueOf(p.getString("sensitivity", "NORMAL")!!) }.getOrDefault(Sensitivity.NORMAL),
            )
        }
    }
}

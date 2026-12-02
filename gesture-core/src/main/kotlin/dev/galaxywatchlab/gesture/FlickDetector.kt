package dev.galaxywatchlab.gesture

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/** Axes of the Android sensor frame of the watch: X -> 3 o'clock, Y -> 12 o'clock, Z -> out of the screen. */
enum class Axis { X, Y, Z }

/**
 * A motion primitive detected in the watch sensor frame, before any wrist/semantic mapping.
 *
 * A "flick" is a short, fast rotation that is dominated by one axis and (by default) returns:
 * out-and-back gives 2 alternating lobes of angular velocity, a double flick gives 4.
 */
data class Flick(
    val axis: Axis,
    /** Sign of the first lobe of angular velocity on [axis]: +1 or -1. */
    val sign: Int,
    val lobes: Int,
    val peakRadS: Float,
    /** Share of the burst's rotational energy that is on [axis], 0..1. */
    val dominance: Float,
    val startNs: Long,
    val endNs: Long,
) {
    val isDouble: Boolean get() = lobes >= 4
}

sealed class DetectionResult {
    abstract val startNs: Long
    abstract val endNs: Long

    data class Accepted(val flick: Flick) : DetectionResult() {
        override val startNs get() = flick.startNs
        override val endNs get() = flick.endNs
    }

    /** A burst of motion that was seen but deliberately not turned into a gesture. Useful for tuning. */
    data class Rejected(
        val reason: String,
        override val startNs: Long,
        override val endNs: Long,
        val detail: String = "",
    ) : DetectionResult()
}

/** All thresholds in one place so they can be tuned from recordings (see Replay.kt). */
data class DetectorConfig(
    /** The hand must be roughly still before a gesture: max |omega| in the still window. */
    val stillThresholdRadS: Float = 0.8f,
    val stillWindowMs: Int = 250,
    /** Samples right before the trigger are treated as the ramp-up of the gesture, not as stillness. */
    val rampMs: Int = 150,
    /** |omega| that opens a burst. */
    val startThresholdRadS: Float = 2.5f,
    /** A burst ends after |omega| stays below this for [quietGapMs]. */
    val quietThresholdRadS: Float = 0.8f,
    val quietGapMs: Int = 220,
    val maxBurstMs: Int = 1500,
    /** Angular velocity on the dominant axis must exceed this to be part of a lobe. */
    val lobeFloorRadS: Float = 0.9f,
    /** The first lobe (the deliberate "out" motion) must reach this peak. */
    val firstLobeMinRadS: Float = 3.5f,
    /** Any later lobe (the return) must reach this peak to count; weaker lobes are ignored. */
    val returnLobeMinRadS: Float = 1.5f,
    /** In a double flick the second "out" lobe must reach firstLobeMin * this factor. */
    val secondOutFactor: Float = 0.7f,
    /** Share of rotational energy on the dominant axis. */
    val minDominance: Float = 0.65f,
    /** Gate on watch pose: screen facing up (gravity along +Z), as when the forearm is held in front of you. */
    val requireFaceUp: Boolean = true,
    val faceUpMinZ: Float = 5.5f,
    val accelTimeConstantMs: Int = 250,
    /** Dead time after a burst ends. */
    val refractoryMs: Int = 350,
    /** If true, an out-only motion without a return also counts as a single flick. */
    val allowSingleLobe: Boolean = false,
) {
    /**
     * Same config with the speed thresholds multiplied by [factor]: < 1 = more sensitive (slower
     * motions count), > 1 = stricter. Stillness and pose gates are left alone so the protection
     * against everyday motion stays the same.
     */
    fun scaled(factor: Float): DetectorConfig = copy(
        startThresholdRadS = startThresholdRadS * factor,
        firstLobeMinRadS = firstLobeMinRadS * factor,
        returnLobeMinRadS = returnLobeMinRadS * factor,
    )
}

/** User-facing presets for [DetectorConfig.scaled]. */
enum class Sensitivity(val factor: Float) { LOW(1.3f), NORMAL(1.0f), HIGH(0.75f) }

/**
 * Streaming flick detector over gyroscope (+ accelerometer for the pose gate).
 *
 * Pure Kotlin, no Android dependencies, so the same code runs on the watch, in JVM tests and in the
 * desktop replay tool. Not thread-safe: feed it from a single sensor thread.
 */
class FlickDetector(var config: DetectorConfig = DetectorConfig()) {

    private class Sample(val t: Long, val x: Float, val y: Float, val z: Float) {
        val norm: Float = sqrt(x * x + y * y + z * z)
        fun on(axis: Axis) = when (axis) { Axis.X -> x; Axis.Y -> y; Axis.Z -> z }
    }

    private class Lobe(val sign: Int, var peak: Float)

    private val ring = ArrayDeque<Sample>()
    private val burst = ArrayList<Sample>()
    private var inBurst = false
    private var burstStartNs = 0L
    private var lastActiveNs = 0L
    private var stillAtStart = false
    private var faceUpAtStart = false
    private var refractoryUntilNs = Long.MIN_VALUE

    private var accelZ = 0f
    private var accelInit = false
    private var lastAccelNs = 0L

    /** Low-passed acceleration along the screen normal, m/s^2. Exposed for diagnostics. */
    val faceUpComponent: Float get() = accelZ

    fun reset() {
        ring.clear(); burst.clear(); inBurst = false
        refractoryUntilNs = Long.MIN_VALUE
        accelInit = false
    }

    fun onAccel(tNs: Long, x: Float, y: Float, z: Float) {
        if (!accelInit) {
            accelZ = z; accelInit = true; lastAccelNs = tNs; return
        }
        val dtMs = ((tNs - lastAccelNs).coerceAtLeast(0L)) / 1_000_000.0
        lastAccelNs = tNs
        val alpha = 1.0 - exp(-dtMs / config.accelTimeConstantMs)
        accelZ += (alpha * (z - accelZ)).toFloat()
    }

    /** Feed one gyroscope sample (rad/s). Returns a result when a burst of motion has just finished. */
    fun onGyro(tNs: Long, x: Float, y: Float, z: Float): DetectionResult? {
        val s = Sample(tNs, x, y, z)
        val c = config
        if (!inBurst) {
            ring.addLast(s)
            val keepFrom = tNs - ms(c.stillWindowMs + c.rampMs + 100)
            while (ring.isNotEmpty() && ring.first().t < keepFrom) ring.removeFirst()
            if (s.norm >= c.startThresholdRadS && tNs >= refractoryUntilNs) startBurst(tNs)
            return null
        }
        burst.add(s)
        if (s.norm >= c.quietThresholdRadS) lastActiveNs = tNs
        if (tNs - burstStartNs > ms(c.maxBurstMs)) {
            return finish(tNs, DetectionResult.Rejected("too_long", burstStartNs, tNs))
        }
        if (tNs - lastActiveNs >= ms(c.quietGapMs)) {
            return finish(tNs, analyze())
        }
        return null
    }

    private fun startBurst(tNs: Long) {
        val c = config
        val rampFrom = tNs - ms(c.rampMs)
        val stillFrom = rampFrom - ms(c.stillWindowMs)
        val stillSamples = ring.filter { it.t in stillFrom until rampFrom }
        // Require the ring to actually cover most of the still window (not just app start-up).
        val covered = ring.isNotEmpty() && ring.first().t <= stillFrom + ms(c.stillWindowMs / 5)
        stillAtStart = covered && stillSamples.isNotEmpty() && stillSamples.all { it.norm < c.stillThresholdRadS }
        faceUpAtStart = !c.requireFaceUp || (accelInit && accelZ >= c.faceUpMinZ)
        burst.clear()
        burst.addAll(ring.filter { it.t >= rampFrom })
        inBurst = true
        burstStartNs = burst.first().t
        lastActiveNs = tNs
    }

    private fun finish(tNs: Long, result: DetectionResult): DetectionResult {
        inBurst = false
        burst.clear()
        ring.clear() // stillness for the next gesture must be observed afresh
        refractoryUntilNs = tNs + ms(config.refractoryMs)
        return result
    }

    private fun analyze(): DetectionResult {
        val c = config
        val start = burstStartNs
        val end = lastActiveNs
        if (!stillAtStart) return DetectionResult.Rejected("not_still_before", start, end)
        if (!faceUpAtStart) return DetectionResult.Rejected("pose", start, end, "accel_z=%.1f".format(accelZ))

        // Rotational energy per axis, integrated over time.
        val e = DoubleArray(3)
        for (i in burst.indices) {
            val dt = if (i == 0) NOMINAL_DT_S else ((burst[i].t - burst[i - 1].t) / 1e9).coerceIn(0.0, 0.05)
            val s = burst[i]
            e[0] += s.x * s.x * dt; e[1] += s.y * s.y * dt; e[2] += s.z * s.z * dt
        }
        val total = e.sum()
        if (total <= 0.0) return DetectionResult.Rejected("empty", start, end)
        val domIdx = e.indices.maxBy { e[it] }
        val axis = Axis.entries[domIdx]
        val dominance = (e[domIdx] / total).toFloat()
        if (dominance < c.minDominance) {
            return DetectionResult.Rejected("mixed_axes", start, end, "axis=$axis dominance=%.2f".format(dominance))
        }

        val lobes = lobesOn(axis)
        if (lobes.isEmpty()) return DetectionResult.Rejected("weak", start, end)
        val first = lobes[0]
        if (first.peak < c.firstLobeMinRadS) {
            return DetectionResult.Rejected("weak_first", start, end, "axis=$axis peak=%.1f".format(first.peak))
        }
        val n = lobes.size
        val ok = when (n) {
            1 -> c.allowSingleLobe
            2 -> true
            4 -> lobes[2].peak >= c.firstLobeMinRadS * c.secondOutFactor
            else -> false
        }
        if (!ok) return DetectionResult.Rejected("lobes_$n", start, end, "axis=$axis")
        return DetectionResult.Accepted(
            Flick(axis, first.sign, n, lobes.maxOf { it.peak }, dominance, start, end)
        )
    }

    /** Alternating-sign lobes of angular velocity on one axis; weak lobes dropped, same-sign neighbours merged. */
    private fun lobesOn(axis: Axis): List<Lobe> {
        val c = config
        val raw = ArrayList<Lobe>()
        var cur: Lobe? = null
        for (s in burst) {
            val v = s.on(axis)
            if (abs(v) >= c.lobeFloorRadS) {
                val sg = if (v > 0) 1 else -1
                if (cur != null && cur.sign == sg) {
                    if (abs(v) > cur.peak) cur.peak = abs(v)
                } else {
                    cur = Lobe(sg, abs(v)); raw.add(cur)
                }
            } else {
                cur = null
            }
        }
        // Lobes below the return threshold are noise or a small wind-up; dropping them can leave two
        // same-sign lobes next to each other, which are one motion split by a dip, so merge those.
        val merged = ArrayList<Lobe>()
        for (l in raw) {
            if (l.peak < c.returnLobeMinRadS) continue
            val last = merged.lastOrNull()
            if (last != null && last.sign == l.sign) last.peak = maxOf(last.peak, l.peak) else merged.add(Lobe(l.sign, l.peak))
        }
        return merged
    }

    private companion object {
        const val NOMINAL_DT_S = 0.02
        fun ms(v: Int): Long = v * 1_000_000L
    }
}

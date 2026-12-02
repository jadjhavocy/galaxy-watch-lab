package dev.galaxywatchlab.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Synthetic IMU stream at a fixed rate: still periods and half-sine lobes of angular velocity. */
private class Synth(val hz: Int = 50, seed: Int = 1) {
    private val rnd = Random(seed)
    private val dtNs = 1_000_000_000L / hz
    var t = 1_000_000_000L
    val events = ArrayList<RawSample>()
    var gravity = floatArrayOf(0f, 0f, 9.81f)
    var noise = 0.05f

    private fun n() = (rnd.nextFloat() * 2 - 1) * noise

    private fun emit(gx: Float, gy: Float, gz: Float) {
        events.add(RawSample('a', t, gravity[0] + n() * 5, gravity[1] + n() * 5, gravity[2] + n() * 5))
        events.add(RawSample('g', t, gx + n(), gy + n(), gz + n()))
        t += dtNs
    }

    fun still(ms: Int) = repeat(ms * hz / 1000) { emit(0f, 0f, 0f) }

    /** One half-sine lobe of [amp] rad/s on [axis] lasting [ms]. Negative amp = negative rotation. */
    fun lobe(axis: Axis, amp: Float, ms: Int, cross: Float = 0f) {
        val n = (ms * hz / 1000).coerceAtLeast(2)
        for (i in 0 until n) {
            val v = (amp * sin(PI * (i + 0.5) / n)).toFloat()
            val c = cross * v
            when (axis) {
                Axis.X -> emit(v, c, c)
                Axis.Y -> emit(c, v, c)
                Axis.Z -> emit(c, c, v)
            }
        }
    }

    fun flick(axis: Axis, sign: Int, amp: Float = 6f, returnAmp: Float = 4f) {
        lobe(axis, sign * amp, 120); lobe(axis, -sign * returnAmp, 140)
    }

    fun run(config: DetectorConfig = DetectorConfig()): List<DetectionResult> {
        val d = FlickDetector(config)
        val out = ArrayList<DetectionResult>()
        for (s in events) when (s.kind) {
            'a' -> d.onAccel(s.t, s.x, s.y, s.z)
            else -> d.onGyro(s.t, s.x, s.y, s.z)?.let { out.add(it) }
        }
        return out
    }
}

private fun List<DetectionResult>.accepted() = filterIsInstance<DetectionResult.Accepted>().map { it.flick }
private fun List<DetectionResult>.reasons() = filterIsInstance<DetectionResult.Rejected>().map { it.reason }

class FlickDetectorTest {

    @Test fun singleFlickOnEachAxisKeepsAxisAndSign() {
        for (axis in Axis.entries) for (sign in listOf(1, -1)) {
            val s = Synth()
            s.still(600); s.flick(axis, sign); s.still(600)
            val got = s.run().accepted()
            assertEquals("$axis $sign", 1, got.size)
            assertEquals(axis, got[0].axis)
            assertEquals(sign, got[0].sign)
            assertEquals(2, got[0].lobes)
            assertTrue(got[0].dominance > 0.9f)
        }
    }

    @Test fun doubleTwistIsOneEventWithFourLobes() {
        val s = Synth()
        s.still(600)
        s.flick(Axis.X, 1); s.flick(Axis.X, 1)
        s.still(600)
        val got = s.run().accepted()
        assertEquals(1, got.size)
        assertEquals(4, got[0].lobes)
        assertTrue(got[0].isDouble)
    }

    @Test fun twoSeparateFlicksAreTwoEvents() {
        val s = Synth()
        s.still(600); s.flick(Axis.Z, 1); s.still(800); s.flick(Axis.Z, -1); s.still(600)
        val got = s.run().accepted()
        assertEquals(listOf(1, -1), got.map { it.sign })
    }

    @Test fun rejectsWhenHandWasNotStillBefore() {
        val s = Synth()
        s.still(600)
        repeat(6) { s.lobe(Axis.Y, if (it % 2 == 0) 1.2f else -1.2f, 120) } // fidgeting, below start threshold
        s.flick(Axis.Z, 1)
        s.still(600)
        val r = s.run()
        assertTrue(r.accepted().isEmpty())
        assertEquals(listOf("not_still_before"), r.reasons())
    }

    @Test fun rejectsWhenScreenIsNotFacingUp() {
        val s = Synth()
        s.gravity = floatArrayOf(9.81f, 0f, 0f) // arm hanging down, e.g. walking
        s.still(600); s.flick(Axis.Z, 1); s.still(600)
        val r = s.run()
        assertTrue(r.accepted().isEmpty())
        assertEquals(listOf("pose"), r.reasons())
        // ...but the pose gate can be switched off
        assertEquals(1, s.run(DetectorConfig(requireFaceUp = false)).accepted().size)
    }

    @Test fun rejectsMixedAxisMotion() {
        val s = Synth()
        s.still(600)
        s.lobe(Axis.X, 6f, 120, cross = 0.9f); s.lobe(Axis.X, -4f, 140, cross = 0.9f)
        s.still(600)
        val r = s.run()
        assertTrue(r.accepted().isEmpty())
        assertEquals(listOf("mixed_axes"), r.reasons())
    }

    @Test fun ignoresSlowDeliberateRotation() {
        val s = Synth()
        s.still(600); s.lobe(Axis.X, 2.0f, 800); s.still(600) // turning the wrist to read the screen
        assertTrue(s.run().isEmpty())
    }

    @Test fun outWithoutReturnNeedsOptIn() {
        val s = Synth()
        s.still(600); s.lobe(Axis.Z, 6f, 150); s.still(600)
        assertEquals(listOf("lobes_1"), s.run().reasons())
        assertEquals(1, s.run(DetectorConfig(allowSingleLobe = true)).accepted().size)
    }

    @Test fun shakeIsNotAGesture() {
        val s = Synth()
        s.still(600)
        repeat(8) { s.lobe(Axis.Z, if (it % 2 == 0) 6f else -6f, 100) }
        s.still(600)
        val r = s.run()
        assertTrue(r.accepted().isEmpty())
        assertEquals(listOf("lobes_8"), r.reasons())
    }

    @Test fun continuousSwingNeverFires() {
        val s = Synth()
        s.still(400)
        repeat(20) { s.lobe(Axis.Z, if (it % 2 == 0) 5f else -5f, 500) } // 10 s of large swinging
        s.still(600)
        assertTrue(s.run().accepted().isEmpty())
    }

    @Test fun sensitivityPresetsMoveTheSpeedThreshold() {
        val s = Synth()
        s.still(600); s.flick(Axis.Z, 1, amp = 3.0f, returnAmp = 2.0f); s.still(600) // a gentle flick
        assertTrue(s.run().accepted().isEmpty())
        assertEquals(1, s.run(DetectorConfig().scaled(Sensitivity.HIGH.factor)).accepted().size)
        val strong = Synth()
        strong.still(600); strong.flick(Axis.Z, 1, amp = 4.0f, returnAmp = 2.5f); strong.still(600)
        assertEquals(1, strong.run().accepted().size)
        assertTrue(strong.run(DetectorConfig().scaled(Sensitivity.LOW.factor)).accepted().isEmpty())
    }

    @Test fun worksAtTwentyFiveHzToo() {
        val s = Synth(hz = 25)
        s.still(600); s.flick(Axis.Y, -1); s.still(600)
        assertEquals(1, s.run().accepted().size)
    }
}

class GestureMappingTest {
    private fun flick(axis: Axis, sign: Int, lobes: Int = 2) = Flick(axis, sign, lobes, 6f, 0.9f, 0, 0)

    @Test fun leftWristDefaults() {
        val w = WearConfig(Wrist.LEFT)
        assertEquals(Gesture.SWIPE_AWAY, GestureMapper.gestureOf(flick(Axis.Z, 1), w))
        assertEquals(Gesture.FLICK_UP, GestureMapper.gestureOf(flick(Axis.Y, -1), w))
        assertEquals(MediaCommand.NEXT, GestureMapper.commandOf(Gesture.SWIPE_AWAY, w))
        assertEquals(MediaCommand.PLAY_PAUSE, GestureMapper.commandOf(GestureMapper.gestureOf(flick(Axis.X, -1, 4), w), w))
        assertNull(GestureMapper.commandOf(Gesture.TWIST_SINGLE, w))
    }

    @Test fun rightWristFlipsBothSwipeAndLift() {
        val w = WearConfig(Wrist.RIGHT)
        assertEquals(false, w.crownTowardHand)
        assertEquals(Gesture.SWIPE_TOWARD, GestureMapper.gestureOf(flick(Axis.Z, 1), w))
        assertEquals(Gesture.FLICK_UP, GestureMapper.gestureOf(flick(Axis.Y, 1), w))
    }

    @Test fun swapsOnlyChangeCommands() {
        val w = WearConfig(swapTrack = true, swapVolume = true)
        assertEquals(MediaCommand.PREVIOUS, GestureMapper.commandOf(Gesture.SWIPE_AWAY, w))
        assertEquals(MediaCommand.VOLUME_DOWN, GestureMapper.commandOf(Gesture.FLICK_UP, w))
    }

    @Test fun eventJsonIsLocaleIndependent() {
        val prev = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ru-RU"))
            val json = GestureEvent(Gesture.SWIPE_AWAY, MediaCommand.NEXT, flick(Axis.Z, 1), 7).toJson()
            assertTrue(json, json.contains("\"peak_rad_s\":6.00"))
            assertTrue(json.contains("\"command\":\"next\""))
        } finally { java.util.Locale.setDefault(prev) }
    }
}

class ReplayParsingTest {
    @Test fun parsesSchemaTwoBatches() {
        val line = """{"schema":2,"gyro_batch":[[100,0.1,-0.2,3.5],[120,1e-3,0,0]],"accel_batch":[[101,0,0,9.8]]}"""
        val f = java.io.File.createTempFile("20261201_120000_000001_next", ".jsonl")
        f.writeText(line + "\n")
        val (samples, gyro, _) = loadRecording(f)
        assertEquals(2, gyro)
        assertEquals(listOf('g', 'a', 'g'), samples.map { it.kind })
        assertEquals(-0.2f, samples[0].y, 1e-6f)
        assertEquals("next", labelOf("20261201_120000_000001_next.jsonl"))
        assertEquals("volume_up", labelOf("20261201_120000_000001_volume_up.jsonl"))
        f.delete()
    }
}

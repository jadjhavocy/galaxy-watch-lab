package dev.galaxywatchlab.gesture

import java.io.File
import java.util.Locale

/**
 * Desktop replay: runs the exact on-watch detector over recordings made by tools/receiver.py
 * (JSONL files in artifacts/gesture-recordings) and prints what it would have done.
 *
 * Usage (from the repo root):
 *   gradle :gesture-core:run --args="artifacts/gesture-recordings"
 *   gradle :gesture-core:run --args="--wrist=right --set firstLobeMinRadS=3.0 path/to/file.jsonl"
 *
 * Name recordings after the expected result (label in the receiver): next, previous, volume_up,
 * volume_down, play_pause, or none (everyday motion that must NOT trigger). A summary per label is printed.
 */
fun main(args: Array<String>) {
    var wear = WearConfig()
    var config = DetectorConfig()
    val paths = ArrayList<String>()
    var verbose = false
    var i = 0
    while (i < args.size) {
        val a = args[i]
        when {
            a == "-v" || a == "--verbose" -> verbose = true
            a.startsWith("--wrist=") -> {
                val w = Wrist.valueOf(a.substringAfter('=').uppercase())
                wear = wear.copy(wrist = w, crownTowardHand = w == Wrist.LEFT)
            }
            a.startsWith("--sensitivity=") -> config = config.scaled(Sensitivity.valueOf(a.substringAfter('=').uppercase()).factor)
            a.startsWith("--crown-toward-hand=") -> wear = wear.copy(crownTowardHand = a.substringAfter('=').toBoolean())
            a == "--set" -> { config = applySetting(config, args[++i]) }
            a.startsWith("--") -> error("Unknown option $a")
            else -> paths.add(a)
        }
        i++
    }
    if (paths.isEmpty()) {
        println("Usage: replay [--wrist=left|right] [--sensitivity=low|normal|high] [--crown-toward-hand=true|false] [--set name=value]... [-v] <file.jsonl|dir>...")
        println("Tunable: " + DetectorConfig::class.java.declaredFields.joinToString { it.name })
        return
    }
    val files = paths.flatMap { p ->
        val f = File(p)
        if (f.isDirectory) f.listFiles { x -> x.name.endsWith(".jsonl") }!!.sortedBy { it.name } else listOf(f)
    }
    println("wear=$wear")
    println("config=$config\n")

    data class Row(val label: String, val got: List<String>)
    val rows = ArrayList<Row>()
    for (file in files) {
        val (samples, gyroCount, rateHz) = loadRecording(file)
        val detector = FlickDetector(config)
        val results = ArrayList<DetectionResult>()
        for (s in samples) {
            when (s.kind) {
                'a' -> detector.onAccel(s.t, s.x, s.y, s.z)
                'g' -> detector.onGyro(s.t, s.x, s.y, s.z)?.let { results.add(it) }
            }
        }
        val label = labelOf(file.name)
        val t0 = samples.firstOrNull()?.t ?: 0L
        val got = ArrayList<String>()
        println("== ${file.name}  [label=$label, gyro=$gyroCount, ~${"%.0f".format(Locale.ROOT, rateHz)} Hz]")
        if (rateHz in 0.1..40.0) println("   ! gyro rate is low for flick detection; record with schema 2 at 50 Hz")
        for (r in results) {
            val at = String.format(Locale.ROOT, "%6.2fs", (r.startNs - t0) / 1e9)
            when (r) {
                is DetectionResult.Accepted -> {
                    val g = GestureMapper.gestureOf(r.flick, wear)
                    val cmd = GestureMapper.commandOf(g, wear)
                    got.add(cmd?.wire ?: g.wire)
                    println("   $at  + ${g.wire} -> ${cmd?.wire ?: "-"}  (axis=${r.flick.axis} sign=${r.flick.sign} lobes=${r.flick.lobes} peak=%.1f dom=%.2f)"
                        .format(Locale.ROOT, r.flick.peakRadS, r.flick.dominance))
                }
                is DetectionResult.Rejected -> if (verbose) println("   $at  - ${r.reason} ${r.detail}")
            }
        }
        if (results.none { it is DetectionResult.Accepted }) println("   (no gestures)")
        rows.add(Row(label, got))
    }

    println("\n== Summary by label")
    for ((label, group) in rows.groupBy { it.label }) {
        val all = group.flatMap { it.got }
        val hits = all.count { it == label }
        val other = all.size - hits
        val note = if (label == "none") "false positives=${all.size}" else "matching=$hits other=$other"
        println("   %-12s files=%d  %s  %s".format(Locale.ROOT, label, group.size, note,
            all.groupingBy { it }.eachCount().toString()))
    }
}

internal data class RawSample(val kind: Char, val t: Long, val x: Float, val y: Float, val z: Float)

internal fun labelOf(fileName: String): String {
    // receiver.py names files YYYYMMDD_HHMMSS_ffffff_<label>.jsonl
    val base = fileName.removeSuffix(".jsonl")
    val parts = base.split('_')
    return if (parts.size >= 4) parts.drop(3).joinToString("_") else base
}

/** Reads schema 2 batches (gyro_batch/accel_batch) or falls back to schema 1 snapshots. */
internal fun loadRecording(file: File): Triple<List<RawSample>, Int, Double> {
    val out = ArrayList<RawSample>()
    val seenGyro = HashSet<Long>()
    val seenAccel = HashSet<Long>()
    file.forEachLine { line ->
        if (line.isBlank()) return@forEachLine
        val gb = jsonArray(line, "gyro_batch")
        if (gb != null) {
            for (row in rows(gb)) if (row.size >= 4 && seenGyro.add(row[0].toLong()))
                out.add(RawSample('g', row[0].toLong(), row[1].toFloat(), row[2].toFloat(), row[3].toFloat()))
            jsonArray(line, "accel_batch")?.let { ab ->
                for (row in rows(ab)) if (row.size >= 4 && seenAccel.add(row[0].toLong()))
                    out.add(RawSample('a', row[0].toLong(), row[1].toFloat(), row[2].toFloat(), row[3].toFloat()))
            }
        } else {
            val t = Regex("\"timestamp_ns\":(\\d+)").find(line)?.groupValues?.get(1)?.toLong() ?: return@forEachLine
            val g = jsonArray(line, "gyro_rads")?.let { numbers(it) }
            val a = jsonArray(line, "accel_mps2")?.let { numbers(it) }
            if (a != null && a.size == 3) out.add(RawSample('a', t, a[0].toFloat(), a[1].toFloat(), a[2].toFloat()))
            if (g != null && g.size == 3 && seenGyro.add(t)) out.add(RawSample('g', t, g[0].toFloat(), g[1].toFloat(), g[2].toFloat()))
        }
    }
    out.sortWith(compareBy<RawSample> { it.t }.thenBy { if (it.kind == 'a') 0 else 1 })
    val gyro = out.filter { it.kind == 'g' }
    val rate = if (gyro.size > 1) (gyro.size - 1) / ((gyro.last().t - gyro.first().t) / 1e9) else 0.0
    return Triple(out, gyro.size, rate)
}

/** Returns the text of the JSON array value for [key], brackets included, or null. Enough for our own flat format. */
internal fun jsonArray(line: String, key: String): String? {
    val k = line.indexOf("\"$key\":")
    if (k < 0) return null
    var i = line.indexOf('[', k)
    if (i < 0) return null
    val start = i
    var depth = 0
    while (i < line.length) {
        when (line[i]) { '[' -> depth++; ']' -> { depth--; if (depth == 0) return line.substring(start, i + 1) } }
        i++
    }
    return null
}

private val NUMBER = Regex("-?\\d+(?:\\.\\d+)?(?:[eE][-+]?\\d+)?")
internal fun numbers(s: String): List<Double> = NUMBER.findAll(s).map { it.value.toDouble() }.toList()
internal fun rows(s: String): List<List<Double>> =
    Regex("\\[([^\\[\\]]*)]").findAll(s.removePrefix("[").removeSuffix("]")).map { numbers(it.groupValues[1]) }.toList()

private fun applySetting(c: DetectorConfig, kv: String): DetectorConfig {
    val (name, value) = kv.split('=', limit = 2).let { it[0] to it[1] }
    val copy = c.copy()
    val field = DetectorConfig::class.java.getDeclaredField(name)
    field.isAccessible = true
    when (field.type) {
        java.lang.Float.TYPE -> field.setFloat(copy, value.toFloat())
        Integer.TYPE -> field.setInt(copy, value.toInt())
        java.lang.Boolean.TYPE -> field.setBoolean(copy, value.toBoolean())
        else -> error("Unsupported field $name")
    }
    return copy
}

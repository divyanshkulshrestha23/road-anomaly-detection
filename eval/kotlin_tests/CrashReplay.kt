// Replays a ride folder (imu.csv, gps.csv) through the app's CrashRule, the way analyze_ride.py does.
// Usage (via run.sh): java -jar crash_replay.jar RIDE_DIR [test]
import dtu.rider.accident.CrashRule
import java.io.File
import kotlin.math.sqrt

fun main(args: Array<String>) {
    val dir = File(args[0]); val test = args.getOrNull(1) == "test"
    fun rows(f: File): List<Map<String, String>> {
        if (!f.exists() || f.length() == 0L) return emptyList()
        val lines = f.readLines(); val head = lines.first().split(",")
        return lines.drop(1).map { it.split(",") }.filter { it.size == head.size && it.none { v -> v.isEmpty() && false } }
            .map { head.zip(it).toMap() }
    }
    val imu = rows(File(dir, "imu.csv")).filter { it["gz"]?.isNotEmpty() == true }
    val gps = rows(File(dir, "gps.csv"))
    val events = mutableListOf<Triple<Long, Int, () -> Unit>>()
    val evals = mutableListOf<CrashRule.Evaluation>()
    lateinit var rule: CrashRule
    // Like the app: after an alert (SMS), go back to watching.
    rule = CrashRule(testMode = test, onEvaluation = { evals += it },
        listener = { st, _ -> if (st == CrashRule.State.ALERT) rule.reset() })
    var last = -1L; var skipped = 0f
    for (r in imu) {
        val t = r.getValue("t_ns").toLong()
        val ax = r.getValue("ax").toFloat(); val ay = r.getValue("ay").toFloat(); val az = r.getValue("az").toFloat()
        val mag = sqrt(ax * ax + ay * ay + az * az)
        if (last >= 0 && t - last < 18_000_000L) { skipped = maxOf(skipped, mag); continue }
        last = t
        val peak = maxOf(mag, skipped, r["peak"]?.toFloatOrNull() ?: 0f); skipped = 0f
        val w = r.getValue("t_wall_ms").toLong()
        events += Triple(w, 1) { rule.onImu(w, ax, ay, az, peak) }
    }
    for (r in gps) {
        val w = r.getValue("t_wall_ms").toLong(); val s = r["speed_mps"]?.toFloatOrNull()
        val acc = r["accuracy_m"]?.toFloatOrNull()
        events += Triple(w, 0) { rule.onGps(w, s, acc) }
    }
    events.sortedWith(compareBy({ it.first }, { it.second })).forEach { it.third() }
    val t0 = imu.firstOrNull()?.get("t_wall_ms")?.toLong() ?: 0L
    println("mode=${if (test) "test" else "normal"} evaluations=${evals.size}")
    evals.forEach { e ->
        println("t=%.1f peak=%.2f tilt=%.0f tiltOk=%s speedOk=%s still=%s stillOk=%s -> %s".format(
            (e.impactMs - t0) / 1000f, e.peakG, e.maxTiltDeg, e.tiltOk, e.speedOk, e.stillStd?.let { "%.2f".format(it) }, e.stillOk, e.outcome))
    }
}

// Synthetic scenarios for the crash rule. Phone mounted upright in portrait (gravity on +y) unless noted.
import dtu.rider.accident.CrashRule
import kotlin.math.cos
import kotlin.math.sin

private var failures = 0
private fun check(name: String, ok: Boolean) { println((if (ok) "PASS " else "FAIL ") + name); if (!ok) failures++ }

private class Sim(test: Boolean) {
    val evals = mutableListOf<CrashRule.Evaluation>()
    val states = mutableListOf<CrashRule.State>()
    val rule = CrashRule(testMode = test, onEvaluation = { evals += it }, listener = { s, _ -> states += s })
    var t = 1_000_000L
    var speed: Float? = null
    var accuracy: Float? = 5f
    private var nextGps = t
    fun step(ax: Float, ay: Float, az: Float, peak: Float? = null) {
        t += 20
        if (t >= nextGps) { rule.onGps(t, speed, accuracy); nextGps = t + 1000 }
        if (peak != null) rule.onImu(t, ax, ay, az, peak) else rule.onImu(t, ax, ay, az)
    }
    /** Holds a gravity direction (angle from +y towards +z, degrees) with some noise for [ms]. */
    fun hold(deg: Double, ms: Long, noise: Float = 0.05f) {
        val n = (ms / 20).toInt()
        for (i in 0 until n) {
            val j = if (i % 2 == 0) noise else -noise
            step(j, (9.81 * cos(Math.toRadians(deg))).toFloat() + j, (9.81 * sin(Math.toRadians(deg))).toFloat())
        }
    }
    fun riding(ms: Long) { val n = (ms / 20).toInt(); for (i in 0 until n) step(if (i % 3 == 0) 1.2f else -0.8f, 9.81f + (if (i % 2 == 0) 0.9f else -0.9f), 0.5f) }
    fun freeFall(ms: Long) { repeat((ms / 20).toInt()) { step(0.1f, 0.3f, 0.2f) } }
    fun impact(g: Float) = step(0f, g * 9.81f, 2f)
    fun outcome() = evals.lastOrNull()?.outcome ?: "none"
}

fun main() {
    // 1. Test mode: drop from the hand onto a cushion, phone lies flat and untouched -> countdown.
    Sim(test = true).apply {
        hold(0.0, 5000); freeFall(400); impact(4f); hold(90.0, 6000, noise = 0.02f)
        check("test mode: drop and leave it -> countdown (${outcome()})", outcome() == "countdown started")
    }
    // 2. Same drop in normal mode, standing still -> no alert because of the speed check.
    Sim(test = false).apply {
        speed = 0f; hold(0.0, 5000); freeFall(400); impact(4f); hold(90.0, 12000, noise = 0.02f)
        check("normal mode: drop while standing still -> no alert (${outcome()})", outcome() == "no alert: failed speed")
    }
    // 3. Drop and pick it straight back up -> no alert (no lasting tilt / not still).
    Sim(test = true).apply {
        hold(0.0, 5000); freeFall(400); impact(4f); hold(90.0, 400)
        repeat(500) { i -> step(if (i % 2 == 0) 2.5f else -2.5f, 9.81f + (if (i % 3 == 0) 2f else -1.5f), 1f) }
        check("test mode: drop and pick up at once -> no alert (${outcome()})", outcome().startsWith("no alert") && "still" in outcome())
    }
    // 4. Shaking the phone hard while holding it upright -> no alert.
    Sim(test = true).apply {
        hold(0.0, 5000)
        repeat(150) { i -> step(if (i % 2 == 0) 25f else -25f, 9.81f + (if (i % 2 == 0) 15f else -15f), 3f) }
        hold(0.0, 11000)
        check("test mode: hard shake, held upright -> no alert (${outcome()})", outcome().startsWith("no alert"))
    }
    // 5. Real crash at speed: riding 30 km/h, impact, bike on its side, speed to 0, still -> countdown.
    Sim(test = false).apply {
        speed = 8.3f; riding(8000); impact(5f); speed = 0.2f; hold(85.0, 8000, noise = 0.02f)
        check("normal mode: crash at 30 km/h -> countdown (${outcome()})", outcome() == "countdown started")
    }
    // 6. Pothole hit while riding (3 g), bike stays upright and keeps going -> no alert.
    Sim(test = false).apply {
        speed = 8.3f; riding(8000); impact(3f); riding(12000)
        check("normal mode: pothole jolt while riding -> no alert (${outcome()})", outcome().startsWith("no alert"))
    }
    // 7. Phone was lying flat at ride start, then mounted upright; crash happens later. The old rule
    //    learned "upright" at ride start; the new one uses the position just before the impact.
    Sim(test = false).apply {
        hold(90.0, 4000); speed = 8.3f; riding(10000); impact(3f); riding(12000)
        check("phone flat at start, pothole later -> no alert (${outcome()})", outcome().startsWith("no alert") && "tilt" in outcome())
    }
    // 8. Short spike only visible in the throttled-away samples (peak argument) is still an impact.
    Sim(test = true).apply {
        hold(0.0, 5000); step(0f, 9.81f, 0f, peak = 40f); hold(90.0, 6000, noise = 0.02f)
        check("impact seen only via the peak of skipped samples -> countdown (${outcome()})", outcome() == "countdown started")
    }
    // 9. Countdown runs out -> ALERT; cancel works during countdown.
    Sim(test = true).apply {
        hold(0.0, 5000); impact(4f); hold(90.0, 6000, noise = 0.02f)
        check("cancel during countdown", rule.cancel() && rule.state == CrashRule.State.IDLE)
        hold(90.0, 2000); impact(4f); hold(0.0, 25000, noise = 0.02f)
        check("second impact after cancel, then countdown runs out -> ALERT", rule.state == CrashRule.State.ALERT)
    }
    // 11. Indoors with bad GPS (9 Dec): fake 30 km/h then 3 km/h at 40 m accuracy, phone dropped -> no alert.
    Sim(test = false).apply {
        accuracy = 40f; speed = 8.3f; hold(0.0, 5000); impact(4f); speed = 0.8f; hold(90.0, 12000, noise = 0.02f)
        check("normal mode: drop indoors with inaccurate GPS speeds -> no alert (${outcome()})", outcome() == "no alert: failed speed")
    }
    // 10. Ready flag only after ~1 s of data.
    Sim(test = false).apply {
        hold(0.0, 500); val early = rule.ready; hold(0.0, 700)
        check("ready after ~1 s of data, not before", !early && rule.ready)
    }
    println(if (failures == 0) "ALL PASS" else "$failures FAILED")
    if (failures > 0) kotlin.system.exitProcess(1)
}

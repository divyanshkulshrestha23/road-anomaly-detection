import dtu.rider.fusion.FusionEngine
import dtu.rider.fusion.FusionEngine.Type.*

fun check(name: String, cond: Boolean) { println((if (cond) "PASS " else "FAIL ") + name); if (!cond) System.exit(1) }

// Feeds 2 s of quiet IMU at 50 Hz (to fill the median), optional sightings, one jolt at joltT.
fun scenario(sightings: List<Pair<Long, Float>>, joltT: Long?, joltG: Float = 0.6f, speed: Float = 6f, endT: Long = 20_000L): FusionEngine {
    val e = FusionEngine()
    val fix = FusionEngine.Fix(28.5, 77.3, speed)
    var t = 0L
    val s = sightings.toMutableList()
    while (t <= endT) {
        while (s.isNotEmpty() && s.first().first <= t) { val (st, sc) = s.removeAt(0); e.onRoadFrame(st, sc, fix) }
        val g = if (joltT != null && t in joltT until joltT + 60) 9.81f * (1f + joltG) else 9.81f
        e.onImu(t, 0f, g, 0f, fix)
        t += 20
    }
    e.finish(t)
    return e
}

fun main() {
    var e = scenario(listOf(5000L to 0.5f, 5200L to 0.6f), joltT = 6500L)
    check("sighting then jolt 1.3 s later -> confirmed", e.count(CONFIRMED_POTHOLE) == 1 && e.count(UNCONFIRMED_SIGHTING) == 0 && e.count(UNSEEN_JOLT) == 0)
    check("severity from peak 0.6 g -> moderate", e.events.first().severity == "moderate")

    e = scenario(listOf(5000L to 0.5f, 5200L to 0.6f), joltT = 9000L)
    check("jolt 3.8 s after last sighting -> unconfirmed + unseen", e.count(CONFIRMED_POTHOLE) == 0 && e.count(UNCONFIRMED_SIGHTING) == 1 && e.count(UNSEEN_JOLT) == 1)

    e = scenario(listOf(5000L to 0.38f), joltT = null)
    check("single weak sighting is ignored", e.events.isEmpty())

    e = scenario(listOf(5000L to 0.5f), joltT = null)
    check("single strong sighting, no jolt -> unconfirmed", e.count(UNCONFIRMED_SIGHTING) == 1)

    e = scenario(emptyList(), joltT = 8000L, speed = 1f)
    check("jolt while nearly stationary is not reported", e.events.isEmpty())

    e = scenario(listOf(5000L to 0.5f, 5200L to 0.6f), joltT = 6500L, joltG = 0.2f)
    check("jolt below 0.3 g does not confirm", e.count(CONFIRMED_POTHOLE) == 0 && e.count(UNCONFIRMED_SIGHTING) == 1)

    e = scenario(listOf(5000L to 0.5f, 5200L to 0.6f), joltT = 6500L)
    check("recentPotholeImpact finds it within 5 s", e.recentPotholeImpact(9000L) != null && e.recentPotholeImpact(20_000L) == null)

    check("inPath: centred low box", FusionEngine.inPath(200f, 300f, 280f, 400f, 480, 640))
    check("inPath: box at the side is out", !FusionEngine.inPath(0f, 300f, 60f, 400f, 480, 640))
    check("inPath: box high in frame is out", !FusionEngine.inPath(200f, 100f, 280f, 200f, 480, 640))
}

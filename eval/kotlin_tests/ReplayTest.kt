import dtu.rider.fusion.FusionEngine
import java.io.File

// Replays a recorded ride through FusionEngine exactly as the app would feed it.
fun main(args: Array<String>) {
    val dir = File(args[0])
    fun rows(name: String): Pair<List<String>, List<List<String>>> {
        val lines = File(dir, name).readLines()
        return lines[0].split(",") to lines.drop(1).map { it.split(",") }
    }
    val (gh, gr) = rows("gps.csv")
    val gi = gh.indexOf("t_wall_ms"); val la = gh.indexOf("lat"); val lo = gh.indexOf("lon"); val sp = gh.indexOf("speed_mps")
    val gps = gr.map { Triple(it[gi].toLong(), it[la].toDouble() to it[lo].toDouble(), it[sp].toFloatOrNull()) }
    fun fixAt(t: Long): FusionEngine.Fix? {
        val g = gps.lastOrNull { it.first <= t } ?: return null
        if (t - g.first > 5000) return null
        return FusionEngine.Fix(g.second.first, g.second.second, g.third)
    }
    data class Ev(val t: Long, val kind: Int, val v: FloatArray)
    val events = ArrayList<Ev>()
    val (ih, ir) = rows("imu.csv")
    val tn = ih.indexOf("t_ns"); val tw = ih.indexOf("t_wall_ms"); val ax = ih.indexOf("ax")
    var last = Long.MIN_VALUE
    for (r in ir) {
        val ns = r[tn].toLong()
        if (last != Long.MIN_VALUE && ns - last < 18_000_000L) continue   // app keeps ~50 Hz
        last = ns
        events += Ev(r[tw].toLong(), 0, floatArrayOf(r[ax].toFloat(), r[ax + 1].toFloat(), r[ax + 2].toFloat()))
    }
    val (dh, dr) = rows("detections.csv")
    val dt = dh.indexOf("t_ms"); val lb = dh.indexOf("label"); val sc = dh.indexOf("score")
    val l = dh.indexOf("left"); val tp = dh.indexOf("top"); val rt = dh.indexOf("right"); val bt = dh.indexOf("bottom")
    val iw = dh.indexOf("img_w"); val ihh = dh.indexOf("img_h")
    val best = HashMap<Long, Float>(); val frames = LinkedHashSet<Long>()
    for (r in dr) {
        val t = r[dt].toLong(); frames += t
        if (r[lb] != "pothole") continue
        val ok = FusionEngine.inPath(r[l].toFloat(), r[tp].toFloat(), r[rt].toFloat(), r[bt].toFloat(), r[iw].toInt(), r[ihh].toInt())
        if (ok) best[t] = maxOf(best[t] ?: 0f, r[sc].toFloat())
    }
    for (t in frames) events += Ev(t, 1, floatArrayOf(best[t] ?: -1f))
    events.sortWith(compareBy({ it.t }, { -it.kind }))   // frames before IMU at equal times, like the Python sort
    val eng = FusionEngine()
    for (e in events) {
        if (e.kind == 0) eng.onImu(e.t, e.v[0], e.v[1], e.v[2], fixAt(e.t))
        else eng.onRoadFrame(e.t, if (e.v[0] < 0f) null else e.v[0], fixAt(e.t))
    }
    eng.finish(events.last().t)
    for (ev in eng.events.sortedBy { it.tMs }) println("${ev.type},${ev.tMs},${ev.peakG?.let { "%.3f".format(it) } ?: ""},${ev.severity ?: ""},${ev.sightings}")
    println("confirmed=${eng.count(FusionEngine.Type.CONFIRMED_POTHOLE)} unconfirmed=${eng.count(FusionEngine.Type.UNCONFIRMED_SIGHTING)} unseen=${eng.count(FusionEngine.Type.UNSEEN_JOLT)}")
}

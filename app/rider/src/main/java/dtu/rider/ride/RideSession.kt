package dtu.rider.ride

import android.content.Context
import android.location.Location
import dtu.rider.accident.CrashRule
import dtu.rider.fusion.FusionEngine
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bookkeeping for one ride: counters for the summary, GPS distance, the fusion event log
 * (fusion_events.csv) and, at the end, potholes.kml and summary.json.
 * Counters may be bumped from the camera thread; location and fusion events arrive on the main thread.
 */
class RideSession(val dir: File) {
    val startMs = System.currentTimeMillis()
    val potholeAlerts = AtomicInteger()
    val vehicleWarnings = AtomicInteger()
    val signsShown = AtomicInteger()
    val crashAlerts = AtomicInteger()
    @Volatile var distanceM = 0.0; private set
    @Volatile var maxSpeedMps = 0f; private set
    @Volatile var finished = false; private set
    private var lastFix: Location? = null
    private val confirmed = ArrayList<FusionEngine.Event>()

    private val crashOut: BufferedWriter = BufferedWriter(FileWriter(File(dir, "crash_log.csv"))).apply {
        write("t_ms,test_mode,peak_g,max_tilt_deg,tilt_ok,speed_before_kmh,speed_now_kmh,speed_ok,still_std,still_ok,ref_ok,outcome\n"); flush()
    }

    /** One row per impact evaluated by the crash rule (and rows for cancel / SMS). */
    fun onCrashEvaluation(e: CrashRule.Evaluation) {
        if (finished) return
        fun f(v: Float?, k: Float = 1f) = v?.let { String.format(Locale.US, "%.2f", it * k) } ?: ""
        val speedOk = if (e.speedSkipped) "skipped" else e.speedOk.toString()
        crashLine("${e.impactMs},${e.testMode},${f(e.peakG)},${f(e.maxTiltDeg)},${e.tiltOk},${f(e.speedBeforeMps, 3.6f)},${f(e.speedNowMps, 3.6f)}," +
            "$speedOk,${f(e.stillStd)},${e.stillOk},${e.refOk},${e.outcome}")
    }

    fun onCrashNote(tMs: Long, testMode: Boolean, outcome: String) {
        if (!finished) crashLine("$tMs,$testMode,,,,,,,,,,${outcome.replace(",", ";")}")
    }

    private fun crashLine(line: String) {
        try { crashOut.write(line + "\n"); crashOut.flush() } catch (_: java.io.IOException) { }
    }

    private val eventsOut: BufferedWriter = BufferedWriter(FileWriter(File(dir, "fusion_events.csv"))).apply {
        write("t_ms,type,lat,lon,peak_g,severity,sightings,max_score,speed_mps\n")
    }

    /** Adds GPS distance; ignores poor fixes and jitter while stopped. */
    fun onLocation(loc: Location) {
        val speed = if (loc.hasSpeed()) loc.speed else 0f
        if (speed > maxSpeedMps) maxSpeedMps = speed
        val prev = lastFix
        val accurate = !loc.hasAccuracy() || loc.accuracy <= 30f
        if (prev != null && accurate && speed > 1f) {
            val d = prev.distanceTo(loc)
            if (d < 100f) distanceM += d   // > 100 m between 1 s fixes is a GPS jump, not riding
        }
        if (accurate) lastFix = loc
    }

    fun onFusionEvent(e: FusionEngine.Event) {
        if (finished) return
        if (e.type == FusionEngine.Type.CONFIRMED_POTHOLE) confirmed += e
        fun f(v: Float?) = v?.let { String.format(Locale.US, "%.3f", it) } ?: ""
        fun d(v: Double?) = v?.let { String.format(Locale.US, "%.6f", it) } ?: ""
        try {
            eventsOut.write("${e.tMs},${e.type},${d(e.lat)},${d(e.lon)},${f(e.peakG)},${e.severity ?: ""},${e.sightings},${f(e.maxScore)},${f(e.speedMps)}\n")
            eventsOut.flush()
        } catch (_: java.io.IOException) { }
    }

    /** Writes potholes.kml and summary.json, updates the running totals, and returns the summary. */
    fun finish(context: Context, fusion: FusionEngine, moments: Int, locked: Boolean): RideSummary {
        finished = true
        try { eventsOut.close() } catch (_: java.io.IOException) { }
        try { crashOut.close() } catch (_: java.io.IOException) { }
        writeKml(File(dir, "potholes.kml"))
        if (locked) RideStore.setLocked(dir, true)
        val s = RideSummary(
            dir, startMs, System.currentTimeMillis(), distanceM, maxSpeedMps,
            potholeAlerts.get(), fusion.count(FusionEngine.Type.CONFIRMED_POTHOLE),
            fusion.count(FusionEngine.Type.UNCONFIRMED_SIGHTING), fusion.count(FusionEngine.Type.UNSEEN_JOLT),
            vehicleWarnings.get(), signsShown.get(), crashAlerts.get(), locked, moments, true,
        )
        RideStore.write(s)
        Totals(context).add(s)
        return s
    }

    private fun writeKml(f: File) {
        val color = mapOf("mild" to "ff00ffff", "moderate" to "ff0080ff", "severe" to "ff0000ff")
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n  <name>Confirmed potholes</name>\n")
        for (e in confirmed) {
            val lat = e.lat ?: continue
            val lon = e.lon ?: continue
            sb.append("  <Placemark><name>Pothole (${e.severity}, ${String.format(Locale.US, "%.2f", e.peakG ?: 0f)} g)</name>")
            sb.append("<Style><IconStyle><color>${color[e.severity] ?: "ff00ffff"}</color></IconStyle></Style>")
            sb.append("<Point><coordinates>${String.format(Locale.US, "%.6f,%.6f", lon, lat)},0</coordinates></Point></Placemark>\n")
        }
        sb.append("</Document></kml>\n")
        f.writeText(sb.toString())
    }
}

/** Running totals across all rides ever, kept even after old rides are deleted. */
class Totals(context: Context) {
    private val p = context.getSharedPreferences("rider_totals", Context.MODE_PRIVATE)
    val rides get() = p.getInt("rides", 0)
    val km get() = p.getFloat("km", 0f)
    val confirmedPotholes get() = p.getInt("confirmed_potholes", 0)
    val potholeAlerts get() = p.getInt("pothole_alerts", 0)
    val vehicleWarnings get() = p.getInt("vehicle_warnings", 0)
    val signs get() = p.getInt("signs", 0)

    fun add(s: RideSummary) {
        p.edit()
            .putInt("rides", rides + 1)
            .putFloat("km", km + (s.distanceM / 1000.0).toFloat())
            .putInt("confirmed_potholes", confirmedPotholes + s.confirmedPotholes)
            .putInt("pothole_alerts", potholeAlerts + s.potholeAlerts)
            .putInt("vehicle_warnings", vehicleWarnings + s.vehicleWarnings)
            .putInt("signs", signs + s.signsShown)
            .apply()
    }
}

package dtu.rider.ride

import org.json.JSONObject
import java.io.File

/** What the home screen shows for one ride; stored as summary.json in the ride folder. */
data class RideSummary(
    val dir: File,
    val startMs: Long,
    val endMs: Long,
    val distanceM: Double,
    val maxSpeedMps: Float,
    val potholeAlerts: Int,
    val confirmedPotholes: Int,
    val unconfirmedSightings: Int,
    val unseenJolts: Int,
    val vehicleWarnings: Int,
    val signsShown: Int,
    val crashAlerts: Int,
    val locked: Boolean,
    val hasVideo: Boolean,
    val complete: Boolean,
) {
    val durationS: Long get() = ((endMs - startMs) / 1000).coerceAtLeast(0)
    val video: File get() = File(dir, RideStore.VIDEO)

    fun toJson(): JSONObject = JSONObject()
        .put("start_ms", startMs).put("end_ms", endMs).put("distance_m", distanceM).put("max_speed_mps", maxSpeedMps.toDouble())
        .put("pothole_alerts", potholeAlerts).put("confirmed_potholes", confirmedPotholes)
        .put("unconfirmed_sightings", unconfirmedSightings).put("unseen_jolts", unseenJolts)
        .put("vehicle_warnings", vehicleWarnings).put("signs_shown", signsShown).put("crash_alerts", crashAlerts)
        .put("locked", locked).put("has_video", hasVideo).put("complete", complete)

    companion object {
        fun fromJson(dir: File, o: JSONObject) = RideSummary(
            dir, o.optLong("start_ms"), o.optLong("end_ms"), o.optDouble("distance_m", 0.0), o.optDouble("max_speed_mps", 0.0).toFloat(),
            o.optInt("pothole_alerts"), o.optInt("confirmed_potholes"), o.optInt("unconfirmed_sightings"), o.optInt("unseen_jolts"),
            o.optInt("vehicle_warnings"), o.optInt("signs_shown"), o.optInt("crash_alerts"),
            o.optBoolean("locked"), o.optBoolean("has_video"), o.optBoolean("complete"),
        )

        /** For a ride whose summary was never written (app killed): what the folder tells us. */
        fun partial(dir: File): RideSummary {
            val start = dir.lastModified()
            return RideSummary(dir, start, start, 0.0, 0f, 0, 0, 0, 0, 0, 0, 0,
                File(dir, RideStore.LOCK).exists(), File(dir, RideStore.VIDEO).let { it.exists() && it.length() > 0 }, false)
        }
    }
}

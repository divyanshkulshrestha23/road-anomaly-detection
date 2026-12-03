package dtu.rider.ride

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ride folders: Android/data/dtu.rider/files/rides/ride_<yyyyMMdd_HHmmss>/
 *   moments/ (photos), moments.csv, imu.csv, gps.csv, detections.csv, vehicles.csv, fusion_events.csv, potholes.kml,
 *   device.txt, summary.json, and LOCKED if the ride must be kept (crash evidence or user choice).
 * Keeps the newest [KEEP] unlocked rides; locked rides are only removed by the user.
 */
object RideStore {
    const val KEEP = 10      // photos only (no video), so a ride is a few MB
    const val SUMMARY = "summary.json"
    const val LOCK = "LOCKED"
    private const val TAG = "RideStore"

    fun root(context: Context): File = File(context.getExternalFilesDir(null), "rides").apply { mkdirs() }

    fun newRideDir(context: Context): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return File(root(context), "ride_$stamp").apply { mkdirs() }
    }

    /** Newest first. */
    fun list(context: Context): List<RideSummary> =
        (root(context).listFiles()?.filter { it.isDirectory && it.name.startsWith("ride_") } ?: emptyList())
            .sortedByDescending { it.name }
            .map { read(it) }

    fun read(dir: File): RideSummary {
        val f = File(dir, SUMMARY)
        val s = try {
            if (f.exists()) RideSummary.fromJson(dir, JSONObject(f.readText())) else RideSummary.partial(dir)
        } catch (t: Throwable) {
            Log.w(TAG, "Bad summary in ${dir.name}", t); RideSummary.partial(dir)
        }
        // The LOCKED marker is the source of truth for locking.
        return s.copy(locked = File(dir, LOCK).exists())
    }

    fun write(summary: RideSummary) {
        File(summary.dir, SUMMARY).writeText(summary.toJson().toString(2))
    }

    fun setLocked(dir: File, locked: Boolean) {
        val f = File(dir, LOCK)
        if (locked) f.writeText("kept as evidence\n") else f.delete()
    }

    fun delete(dir: File): Boolean = dir.deleteRecursively()

    /** Deletes unlocked rides beyond the newest [KEEP], never touching [active]. */
    fun prune(context: Context, active: File? = null) {
        val unlocked = list(context).filter { !it.locked && it.dir != active }
        val keepSlots = if (active != null) KEEP - 1 else KEEP
        unlocked.drop(keepSlots.coerceAtLeast(0)).forEach {
            Log.i(TAG, "Deleting old ride ${it.dir.name}")
            delete(it.dir)
        }
    }

    /** Free space where rides are stored, in MB. */
    fun freeMb(context: Context): Long = root(context).usableSpace / (1024 * 1024)
}

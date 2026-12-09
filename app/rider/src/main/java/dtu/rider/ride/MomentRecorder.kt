package dtu.rider.ride

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import dtu.rider.detect.Detection
import dtu.rider.fusion.FusionEngine
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Saves photos of the moments that matter instead of a ride video:
 *  - POTHOLE: a pothole the camera saw in the rider's path AND the IMU felt (fusion-confirmed).
 *    The jolt arrives after the pothole has left the frame, so the best in-path sighting frame
 *    from the last few seconds is kept in memory and saved when the confirmation comes.
 *  - CLOSE_VEHICLE: the frame when the collision warning fires (10 s cooldown).
 *  - CRASH: when the crash countdown starts, the frames from the previous ~15 s (one per second),
 *    because the frame at impact usually shows sky or tarmac.
 *
 * Files: <ride>/moments/<name>.jpg (with boxes) and <ride>/moments/raw/<name>.jpg (clean),
 * plus <ride>/moments.csv (t_ms,type,file,lat,lon,detail).
 * Call [onFrame] from the camera thread; the other calls may come from the main thread.
 * JPEG writing happens on a background thread.
 */
class MomentRecorder(
    rideDir: File,
    private val maxMoments: Int = 30,          // pothole + vehicle photos per ride (crash photos are always saved)
    private val historyMs: Long = 15_000L,
    private val historyEveryMs: Long = 1_000L,
    private val candidateMaxAgeMs: Long = 6_000L,
    private val vehicleCooldownMs: Long = 10_000L,
    private val maxSide: Int = 640,
) {
    enum class Kind { POTHOLE, CLOSE_VEHICLE, CRASH }

    private class Frame(val tMs: Long, val bmp: Bitmap, val scale: Float, val dets: List<Detection>, val score: Float,
                        val lat: Double?, val lon: Double?)

    val folder = File(rideDir, MOMENTS).apply { mkdirs() }
    private val rawFolder = File(folder, "raw").apply { mkdirs() }
    private val io = Executors.newSingleThreadExecutor()
    private val csv = BufferedWriter(FileWriter(File(rideDir, "moments.csv"))).apply { write("t_ms,type,file,lat,lon,detail\n"); flush() }
    private val history = ArrayDeque<Frame>()
    private var candidate: Frame? = null
    private var lastVehicleMs = Long.MIN_VALUE / 2
    private var lastCrashMs = Long.MIN_VALUE / 2
    private val limited = AtomicInteger()       // pothole + vehicle photos queued
    private val total = AtomicInteger()         // all photos queued
    @Volatile private var closed = false

    val count: Int get() = total.get()

    /**
     * Every analysed frame. [dets] are the boxes to draw (road detections + labelled vehicle tracks),
     * [inPathPotholeScore] the best pothole score in the rider's path (null if none), [closeVehicle]
     * a description if the collision warning fired on this frame.
     */
    @Synchronized
    fun onFrame(tMs: Long, bmp: Bitmap, dets: List<Detection>, inPathPotholeScore: Float?, closeVehicle: String?,
                lat: Double?, lon: Double?) {
        if (closed) return
        var small: Frame? = null
        fun frame(score: Float): Frame = small ?: shrink(tMs, bmp, dets, score, lat, lon).also { small = it }

        val last = history.lastOrNull()
        if (last == null || tMs - last.tMs >= historyEveryMs) history.addLast(frame(0f))
        while (history.isNotEmpty() && tMs - history.first().tMs > historyMs) history.removeFirst()

        if (inPathPotholeScore != null) {
            val c = candidate
            if (c == null || tMs - c.tMs > candidateMaxAgeMs || inPathPotholeScore > c.score) {
                candidate = frame(0f).let { Frame(it.tMs, it.bmp, it.scale, it.dets, inPathPotholeScore, it.lat, it.lon) }
            }
        }

        if (closeVehicle != null && tMs - lastVehicleMs >= vehicleCooldownMs && limited.get() < maxMoments) {
            lastVehicleMs = tMs
            save(frame(0f), Kind.CLOSE_VEHICLE, "vehicle", closeVehicle)
        }
    }

    /** Fusion confirmed a pothole: save the best sighting frame from just before the jolt. */
    @Synchronized
    fun onPotholeConfirmed(e: FusionEngine.Event) {
        if (closed) return
        val c = candidate ?: return
        if (e.tMs - c.tMs !in 0..candidateMaxAgeMs) return
        candidate = null
        if (limited.get() >= maxMoments) return
        val detail = String.format(Locale.US, "severity=%s; jolt=%.2f g; score=%.2f", e.severity ?: "", e.peakG ?: 0f, c.score)
        save(c, Kind.POTHOLE, "pothole_${e.severity ?: "unknown"}", detail, e.lat ?: c.lat, e.lon ?: c.lon)
    }

    /** Crash countdown started: save the last ~15 s of frames (frames already saved for an earlier countdown are not repeated). */
    @Synchronized
    fun onCrash(tMs: Long, detail: String) {
        if (closed || tMs - lastCrashMs < 5_000L) return
        val since = lastCrashMs
        lastCrashMs = tMs
        history.filter { it.tMs > since }.forEachIndexed { i, f ->
            val secs = (tMs - f.tMs) / 1000
            save(f, Kind.CRASH, "crash_%02d_minus%02ds".format(i, secs), "$detail; ${secs}s before countdown")
        }
    }

    /** Finishes queued writes (up to 5 s) and closes the CSV. */
    fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            history.clear(); candidate = null
        }
        io.shutdown()
        try { io.awaitTermination(5, TimeUnit.SECONDS) } catch (_: InterruptedException) { }
        try { csv.close() } catch (_: java.io.IOException) { }
    }

    private fun shrink(tMs: Long, bmp: Bitmap, dets: List<Detection>, score: Float, lat: Double?, lon: Double?): Frame {
        val s = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        val w = (bmp.width * s).toInt().coerceAtLeast(1)
        val h = (bmp.height * s).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
        // RGB_565 halves the memory of the ~15 frames kept for crash evidence.
        val small = scaled.copy(Bitmap.Config.RGB_565, false) ?: scaled
        if (small !== scaled && scaled !== bmp) scaled.recycle()
        return Frame(tMs, small, s, dets, score, lat, lon)
    }

    private fun save(f: Frame, kind: Kind, tag: String, detail: String, lat: Double? = f.lat, lon: Double? = f.lon) {
        if (kind != Kind.CRASH) limited.incrementAndGet()
        val n = total.incrementAndGet()
        val name = String.format(Locale.US, "%03d_%s.jpg", n, tag)
        io.execute {
            try {
                File(rawFolder, name).outputStream().use { f.bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                File(folder, name).outputStream().use { annotate(f).compress(Bitmap.CompressFormat.JPEG, 85, it) }
                fun d(v: Double?) = v?.let { String.format(Locale.US, "%.6f", it) } ?: ""
                csv.write("${f.tMs},$kind,$name,${d(lat)},${d(lon)},\"${detail.replace("\"", "'")}\"\n")
                csv.flush()
            } catch (t: Throwable) {
                Log.w("MomentRecorder", "Could not save $name", t)
            }
        }
    }

    private fun annotate(f: Frame): Bitmap {
        val out = f.bmp.copy(Bitmap.Config.ARGB_8888, true) ?: return f.bmp
        val c = Canvas(out)
        val box = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 3f; isAntiAlias = true }
        val bg = Paint().apply { style = Paint.Style.FILL }
        val text = Paint().apply { color = Color.WHITE; textSize = 18f; isAntiAlias = true }
        for (d in f.dets) {
            val r = RectF(d.box.left * f.scale, d.box.top * f.scale, d.box.right * f.scale, d.box.bottom * f.scale)
            val col = colorFor(d)
            box.color = col; bg.color = col
            c.drawRect(r, box)
            val label = if (d.classId >= 100) d.label else "${d.label} ${(d.score * 100).toInt()}%"
            val tw = text.measureText(label)
            val top = (r.top - 24f).coerceAtLeast(0f)
            c.drawRect(r.left, top, r.left + tw + 8f, top + 24f, bg)
            c.drawText(label, r.left + 4f, top + 18f, text)
        }
        return out
    }

    private fun colorFor(d: Detection) = when {
        d.classId >= 100 -> Color.rgb(30, 136, 229)       // tracked vehicle
        d.label == "pothole" -> Color.rgb(229, 57, 53)
        d.label in SIGN_LABELS -> Color.rgb(67, 160, 71)
        else -> Color.rgb(251, 140, 0)                    // cracks and other damage
    }

    companion object {
        const val MOMENTS = "moments"
        private val SIGN_LABELS = setOf("regulatory", "warning", "hospital", "school", "speed_limit")

        /** Annotated photos of a ride, oldest first. */
        fun photos(rideDir: File): List<File> =
            File(rideDir, MOMENTS).listFiles()?.filter { it.isFile && it.name.endsWith(".jpg") }?.sortedBy { it.name } ?: emptyList()
    }
}

package dtu.rider

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import dtu.rider.accident.CrashDetector
import dtu.rider.alerts.Alert
import dtu.rider.alerts.AlertLevel
import dtu.rider.alerts.AlertManager
import dtu.rider.databinding.ActivityMainBinding
import dtu.rider.detect.Detection
import dtu.rider.detect.YoloTfliteDetector
import dtu.rider.distance.CollisionWarning
import dtu.rider.distance.DistanceEstimator
import dtu.rider.distance.VehicleTracker
import dtu.rider.emergency.EmergencySms
import dtu.rider.emergency.Profile
import dtu.rider.fusion.FusionEngine
import dtu.rider.home.Permissions
import dtu.rider.pipeline.FrameScheduler
import dtu.rider.pipeline.PotholeWarning
import dtu.rider.ride.RideSession
import dtu.rider.ride.RideStore
import dtu.rider.ride.RideSummary
import dtu.rider.sensors.SensorLogger
import dtu.rider.signs.SignBoard
import dtu.rider.util.CrashReporter
import dtu.rider.util.PublicStorage
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The ride screen. Opening it starts a ride: camera + detection, sensor/detection logs, ride video,
 * and cross-modal fusion. "End Ride" (or Back) stops everything, writes the summary, keeps the last
 * rides (see RideStore) and returns to the home screen.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    private var detector: YoloTfliteDetector? = null
    private var vehicleDetector: YoloTfliteDetector? = null
    private lateinit var distance: DistanceEstimator
    private lateinit var tracker: VehicleTracker
    private val collision = CollisionWarning()
    @Volatile private var lastTracks: List<VehicleTracker.Track> = emptyList()
    @Volatile private var lastRoad: List<Detection> = emptyList()
    @Volatile private var snapRequested = false
    @Volatile private var frameErrorShown = false
    private val signBoard = SignBoard()
    private lateinit var sms: EmergencySms
    private var scheduler: FrameScheduler? = null
    private val potholeWarning = PotholeWarning()
    private lateinit var alerts: AlertManager
    private lateinit var sensors: SensorLogger
    private lateinit var crash: CrashDetector

    // Ride
    private lateinit var session: RideSession
    private lateinit var fusion: FusionEngine
    private val main = Handler(Looper.getMainLooper())
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    @Volatile private var videoRecording = false
    @Volatile private var ending = false
    private var completed = false
    @Volatile private var keepAsEvidence = false
    private var lastPotholeCountMs = 0L
    private var lastVehicleCountMs = 0L

    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var fpsEma = 0f
    private var lastFrameNs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashReporter.install(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // The home screen makes sure of these; if not, go back there instead of riding half-configured.
        if (!Profile(this).isComplete || !Permissions.canRide(this)) {
            Toast.makeText(this, "Finish setup and allow camera + location first", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        cameraExecutor = Executors.newSingleThreadExecutor()
        alerts = AlertManager(binding.alert)
        sensors = SensorLogger(this)
        sms = EmergencySms(this)

        // Make room first, so that with this ride there are at most RideStore.KEEP unlocked rides.
        RideStore.list(this).filter { !it.locked }.drop(RideStore.KEEP - 1).forEach { RideStore.delete(it.dir) }
        val dir = RideStore.newRideDir(this)
        session = RideSession(dir)
        fusion = FusionEngine(listener = { e -> session.onFusionEvent(e) })
        sensors.startRecording(dir)

        crash = CrashDetector(sensors, { state, msg ->
            runOnUiThread {
                Log.i(TAG, "Crash detector: $state $msg")
                when (state) {
                    CrashDetector.State.CONFIRMING -> alerts.post(Alert(AlertLevel.CRASH, msg, "crash_$state"))
                    CrashDetector.State.ALERT -> onCrashAlert()
                    else -> Unit
                }
            }
        })
        sensors.addListener(crash)
        // Fusion and ride distance run on the main thread (sensor and GPS callbacks arrive there).
        sensors.addListener(object : SensorLogger.Listener {
            override fun onImu(tNs: Long, ax: Float, ay: Float, az: Float, gx: Float, gy: Float, gz: Float) {
                if (!ending) fusion.onImu(System.currentTimeMillis(), ax, ay, az, currentFix())
            }
            override fun onGps(tMs: Long, lat: Double, lon: Double, speedMps: Float?, accuracyM: Float?) {
                sensors.lastLocation?.let { session.onLocation(it) }
            }
        })
        binding.alert.setOnClickListener { crash.cancel() }
        binding.snap.setOnClickListener { snapRequested = true }
        binding.endRide.setOnClickListener { confirmEnd() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = confirmEnd()
        })

        distance = DistanceEstimator(this)
        tracker = VehicleTracker(distance)

        val problems = mutableListOf<String>()
        try {
            detector = YoloTfliteDetector(this)
        } catch (t: Throwable) {
            Log.e(TAG, "Road detector failed to load", t)
            problems += "No road model (assets/detector.tflite): ${t.message}"
        }
        try {
            vehicleDetector = YoloTfliteDetector(this, modelAsset = "vehicle.tflite", labelsAsset = "vehicle_labels.txt", scoreThreshold = 0.4f)
        } catch (t: Throwable) {
            Log.e(TAG, "Vehicle detector failed to load", t)
            problems += "No vehicle model (assets/vehicle.tflite): ${t.message}"
        }
        if (detector != null || vehicleDetector != null) scheduler = FrameScheduler(detector, vehicleDetector)
        if (!distance.calibrated) problems += "Distance not calibrated (assets/distance_calib.json)"
        if (problems.isNotEmpty()) binding.stats.text = problems.joinToString("\n")

        startCamera()
        sensors.start()
    }

    private fun currentFix(): FusionEngine.Fix? = sensors.freshLocation()?.let {
        FusionEngine.Fix(it.latitude, it.longitude, if (it.hasSpeed()) it.speed else null)
    }

    private fun onCrashAlert() {
        session.crashAlerts.incrementAndGet()
        // Crash rides are evidence: never auto-deleted. Lock now in case the app is closed later.
        keepAsEvidence = true
        RideStore.setLocked(session.dir, true)
        val now = System.currentTimeMillis()
        val extra = fusion.recentPotholeImpact(now, 10_000L)?.let {
            "after hitting a pothole %.0f s earlier".format((now - it.tMs) / 1000f)
        }
        val err = sms.send(sensors.lastLocation, extra = extra)
        val text = if (err == null) "Emergency SMS sent to ${sms.contactNames()}" else "Emergency SMS NOT sent: $err"
        alerts.post(Alert(AlertLevel.CRASH, text, "crash_sms"))
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val selector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .build()
            val rotation = binding.root.display?.rotation ?: Surface.ROTATION_0
            val preview = Preview.Builder().setResolutionSelector(selector).setTargetRotation(rotation).build()
                .also { it.setSurfaceProvider(binding.preview.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(selector)
                .setTargetRotation(rotation)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            this.preview = preview
            this.analysis = analysis
            analysis.setAnalyzer(cameraExecutor) { proxy ->
                val rot = proxy.imageInfo.rotationDegrees
                val raw = proxy.toBitmap()
                proxy.close()
                val bmp = if (rot == 0) raw else
                    Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
                try {
                    onFrame(bmp)
                } catch (t: Throwable) {
                    // Keep running: show the error once instead of crashing on every frame.
                    Log.e(TAG, "Frame processing failed", t)
                    if (!frameErrorShown) {
                        frameErrorShown = true
                        runOnUiThread { binding.stats.text = "Frame error: ${t.javaClass.simpleName}: ${t.message}" }
                    }
                }
            }

            // Ride video (no audio). Skipped if storage is low or the camera can't run three streams.
            val vc: VideoCapture<Recorder>? = if (RideStore.freeMb(this) >= MIN_FREE_MB_FOR_VIDEO) {
                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                    .setTargetVideoEncodingBitRate(VIDEO_BITRATE)
                    .build()
                VideoCapture.withOutput(recorder).also { it.targetRotation = rotation }
            } else null

            provider.unbindAll()
            var withVideo = false
            if (vc != null) {
                try {
                    provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, vc)
                    withVideo = true
                } catch (t: Throwable) {
                    Log.w(TAG, "Camera cannot record video alongside detection; recording data only", t)
                    provider.unbindAll()
                }
            }
            if (!withVideo) {
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                val why = if (vc == null) "storage is low" else "this camera can't record while detecting"
                Toast.makeText(this, "No ride video: $why. Ride data is still recorded.", Toast.LENGTH_LONG).show()
            } else {
                videoCapture = vc
                startVideo()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startVideo() {
        val vc = videoCapture ?: return
        if (ending) return
        val opts = FileOutputOptions.Builder(File(session.dir, RideStore.VIDEO)).build()
        recording = vc.output.prepareRecording(this, opts).start(ContextCompat.getMainExecutor(this)) { ev ->
            when (ev) {
                is VideoRecordEvent.Start -> videoRecording = true
                is VideoRecordEvent.Finalize -> {
                    videoRecording = false
                    if (ev.hasError()) Log.w(TAG, "Video finalized with error ${ev.error}", ev.cause)
                    if (ending) completeEnd()
                }
                else -> Unit
            }
        }
    }

    private fun onFrame(bmp: Bitmap) {
        if (ending) return
        if (snapRequested) {
            snapRequested = false
            val f = sensors.saveSnapshot(bmp)
            val msg = try { "Saved to ${PublicStorage.saveImage(this, bmp, f.nameWithoutExtension)}" }
                      catch (t: Throwable) { Log.e(TAG, "Public save failed", t); "Saved in app folder only: ${f.name}" }
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
        }
        val sch = scheduler ?: return
        val res = sch.process(bmp)
        val now = System.nanoTime()
        if (lastFrameNs != 0L) {
            val fps = 1e9f / (now - lastFrameNs)
            fpsEma = if (fpsEma == 0f) fps else 0.9f * fpsEma + 0.1f * fps
        }
        lastFrameNs = now
        val w = bmp.width; val h = bmp.height
        val tMs = System.currentTimeMillis()

        val gps = sensors.freshLocation()
        res.road?.let { raw ->
            // Hide implausible sign boxes (speedometer, close-ups) from the overlay as well.
            val dets = raw.filter { !signBoard.isSign(it) || signBoard.plausible(it, w, h) }
            lastRoad = dets
            val fresh = signBoard.update(dets, w, h, distance.focalPx(w, h), gps, tMs)
            if (fresh.isNotEmpty()) session.signsShown.addAndGet(fresh.size)
            fresh.forEach { alerts.post(Alert(AlertLevel.SIGN, SignBoard.pretty(it.label), "sign_${it.label}")) }
            val signText = signBoard.current().joinToString("\n") { sgn ->
                val rem = sgn.remaining(gps)
                SignBoard.pretty(sgn.label) + when {
                    rem == null -> ""
                    rem <= 2f -> "  (passing)"
                    else -> "  ~%.0f m".format(rem)
                }
            }
            runOnUiThread {
                binding.signs.text = signText
                binding.signs.visibility = if (signText.isEmpty()) View.GONE else View.VISIBLE
            }
            if (potholeWarning.update(dets, w, h)) {
                alerts.post(Alert(AlertLevel.POTHOLE, "POTHOLE AHEAD", "pothole"))
                if (tMs - lastPotholeCountMs > COUNT_COOLDOWN_MS) { lastPotholeCountMs = tMs; session.potholeAlerts.incrementAndGet() }
            }
            // Fusion: best pothole score in the rider's path this frame (null if none).
            val best = dets.filter { it.label == "pothole" && FusionEngine.inPath(it.box.left, it.box.top, it.box.right, it.box.bottom, w, h) }
                .maxOfOrNull { it.score }
            val fix = currentFix()
            main.post { if (!ending) fusion.onRoadFrame(tMs, best, fix) }
            sensors.logDetections(res.frameIndex, res.inferenceMs,
                dets.map { "${it.classId},${it.label},${"%.3f".format(it.score)},${it.box.left.toInt()},${it.box.top.toInt()},${it.box.right.toInt()},${it.box.bottom.toInt()}" },
                w, h)
        }
        res.vehicles?.let { all ->
            // Drop the rider's own bike: wide box at the bottom-centre of the frame (23% of detections in the first ride).
            val vdets = all.filter { d ->
                val ego = d.box.bottom > 0.9f * h && d.box.width() > 0.35f * w && d.box.centerX() in 0.2f * w..0.8f * w
                !ego
            }
            val tracks = tracker.update(vdets, w, h, tMs)
            lastTracks = tracks
            collision.check(tracks, w)?.let { t ->
                alerts.post(Alert(AlertLevel.COLLISION, "VEHICLE AHEAD %.0f m".format(t.z), "collision"))
                if (tMs - lastVehicleCountMs > COUNT_COOLDOWN_MS) { lastVehicleCountMs = tMs; session.vehicleWarnings.incrementAndGet() }
            }
            sensors.logVehicles(res.frameIndex, tracks.map { t ->
                "${t.id},${t.label},${"%.2f".format(t.z)},${"%.2f".format(t.closingMps)},${t.ttcS?.let { "%.2f".format(it) } ?: ""}," +
                    "${t.box.left.toInt()},${t.box.top.toInt()},${t.box.right.toInt()},${t.box.bottom.toInt()}"
            }, w, h)
        }

        // Overlay: road detections plus tracked vehicles labelled with distance and TTC.
        val vehicleBoxes = lastTracks.map { t ->
            val ttc = t.ttcS?.let { " TTC %.1fs".format(it) } ?: ""
            Detection(100, "${t.label} %.0fm$ttc".format(t.z), 1f, t.box)
        }
        binding.overlay.update(lastRoad + vehicleBoxes, w, h, potholeWarning.pathZone(w, h))

        val speedKmh = when {
            gps == null && sensors.lastLocation != null -> "GPS stale"
            gps == null -> "no GPS"
            else -> sensors.lastSpeedMps?.let { "%.0f km/h".format(it * 3.6f) } ?: "no speed"
        }
        val gpu = if (detector?.usingGpu == true) "GPU" else "CPU"
        val elapsed = (tMs - session.startMs) / 1000
        val rec = (if (videoRecording) "● REC" else "● DATA") + " %d:%02d".format(elapsed / 60, elapsed % 60)
        runOnUiThread {
            binding.stats.text = "FPS %.1f | road %d ms | veh %d ms | %s | %s | %s%s".format(
                fpsEma, res.inferenceMs, res.vehicleMs, gpu, speedKmh, rec,
                if (distance.calibrated) "" else " | dist uncalibrated")
        }
    }

    private fun confirmEnd() {
        if (ending) return
        AlertDialog.Builder(this)
            .setTitle("End ride?")
            .setMessage("Video and ride data will be saved.")
            .setPositiveButton("End ride") { _, _ -> endRide() }
            .setNegativeButton("Keep riding", null)
            .show()
    }

    /** Stops video (its Finalize event completes the ride) and everything else. */
    private fun endRide() {
        if (ending) return
        ending = true
        binding.endRide.isEnabled = false
        binding.endRide.text = "Saving..."
        val rec = recording
        recording = null
        if (rec != null) {
            rec.stop()
            main.postDelayed({ completeEnd() }, 5000)   // in case Finalize never arrives
        } else {
            completeEnd()
        }
    }

    private fun completeEnd(showSummary: Boolean = true) {
        if (completed) return
        completed = true
        val summary = finishRide()
        if (!showSummary || isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("Ride saved")
            .setMessage(summaryText(summary))
            .setCancelable(false)
            .setPositiveButton("Done") { _, _ -> finish() }
            .show()
    }

    /** Closes logs, flushes fusion, writes the summary and keeps only the last rides. */
    private fun finishRide(): RideSummary {
        sensors.stopRecording()
        fusion.finish(System.currentTimeMillis())
        val video = File(session.dir, RideStore.VIDEO)
        val s = session.finish(this, fusion, video.exists() && video.length() > 0, keepAsEvidence)
        RideStore.prune(this)
        return s
    }

    private fun summaryText(s: RideSummary): String = buildString {
        append("%d min %02d s · %.1f km · top %.0f km/h\n\n".format(s.durationS / 60, s.durationS % 60, s.distanceM / 1000, s.maxSpeedMps * 3.6f))
        append("Pothole alerts: ${s.potholeAlerts}\n")
        append("Potholes confirmed by a jolt: ${s.confirmedPotholes}\n")
        append("Vehicle warnings: ${s.vehicleWarnings}\n")
        append("Road signs: ${s.signsShown}\n")
        if (s.crashAlerts > 0) append("Crash alerts: ${s.crashAlerts} (ride kept as evidence)\n")
        append(if (s.hasVideo) "\nVideo saved." else "\nNo video for this ride (data only).")
    }

    /** Portrait and landscape both work: the activity is not recreated, only the camera rotation updates. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::crash.isInitialized) return
        val rotation = binding.root.display?.rotation ?: Surface.ROTATION_0
        preview?.targetRotation = rotation
        analysis?.targetRotation = rotation
        videoCapture?.targetRotation = rotation
        // The phone's "upright" changed, so the crash detector's tilt reference must be re-learned (~3 s).
        crash.recalibrate()
    }

    override fun onDestroy() {
        // If the ride was not ended with the button (app closed, system kill), still save what we have.
        if (::session.isInitialized && !completed) {
            ending = true
            try { recording?.stop() } catch (_: Throwable) { }
            recording = null
            completed = true
            try { finishRide() } catch (t: Throwable) { Log.e(TAG, "Could not finish ride on destroy", t) }
        }
        super.onDestroy()
        if (::sensors.isInitialized) sensors.stop()
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
        detector?.close()
        vehicleDetector?.close()
        if (::alerts.isInitialized) alerts.release()
    }

    companion object {
        private const val TAG = "RiderAssist"
        private const val VIDEO_BITRATE = 2_500_000          // ~19 MB per minute of 720p video
        private const val MIN_FREE_MB_FOR_VIDEO = 500L
        private const val COUNT_COOLDOWN_MS = 4000L           // one alert counted per 4 s, like the on-screen cooldown
    }
}

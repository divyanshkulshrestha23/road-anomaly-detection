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
import androidx.core.content.ContextCompat
import dtu.rider.accident.CrashDetector
import dtu.rider.accident.CrashRule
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
import dtu.rider.ride.MomentRecorder
import dtu.rider.ride.RideSession
import dtu.rider.ride.RideStore
import dtu.rider.ride.RideSummary
import dtu.rider.sensors.SensorLogger
import dtu.rider.signs.SignBoard
import dtu.rider.util.CrashReporter
import dtu.rider.util.PublicStorage
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The ride screen. Opening it starts a ride: camera + detection, sensor/detection logs, cross-modal
 * pothole fusion and photos of key moments (MomentRecorder). "End Ride" (or Back) stops everything,
 * writes the summary, keeps the last rides (see RideStore) and returns to the home screen.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    @Volatile private var detector: YoloTfliteDetector? = null
    @Volatile private var vehicleDetector: YoloTfliteDetector? = null
    private lateinit var distance: DistanceEstimator
    private lateinit var tracker: VehicleTracker
    private val collision = CollisionWarning()
    @Volatile private var lastTracks: List<VehicleTracker.Track> = emptyList()
    @Volatile private var lastRoad: List<Detection> = emptyList()
    @Volatile private var snapRequested = false
    @Volatile private var frameErrorShown = false
    private val signBoard = SignBoard()
    private lateinit var sms: EmergencySms
    @Volatile private var scheduler: FrameScheduler? = null
    private val potholeWarning = PotholeWarning()
    private lateinit var alerts: AlertManager
    private lateinit var sensors: SensorLogger
    private lateinit var crash: CrashDetector

    // Ride
    private lateinit var session: RideSession
    private lateinit var fusion: FusionEngine
    private lateinit var moments: MomentRecorder
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var ending = false
    private var completed = false
    @Volatile private var keepAsEvidence = false
    private var testMode = false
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
        moments = MomentRecorder(dir)
        fusion = FusionEngine(listener = { e ->
            session.onFusionEvent(e)
            if (e.type == FusionEngine.Type.CONFIRMED_POTHOLE) moments.onPotholeConfirmed(e)
        })
        sensors.startRecording(dir)

        testMode = Profile(this).crashTestMode
        crash = CrashDetector({ state, msg ->
            runOnUiThread {
                Log.i(TAG, "Crash detector: $state $msg")
                when (state) {
                    CrashRule.State.CONFIRMING -> {
                        showCountdown()
                        moments.onCrash(System.currentTimeMillis(), "crash check: $msg")
                    }
                    CrashRule.State.ALERT -> { hideCountdown(); onCrashAlert() }
                    else -> hideCountdown()
                }
            }
        }, onEvaluation = { e -> session.onCrashEvaluation(e) }, testMode = testMode)
        sensors.addListener(crash)
        // Fusion and ride distance run on the main thread (sensor and GPS callbacks arrive there).
        sensors.addListener(object : SensorLogger.Listener {
            override fun onImu(tNs: Long, ax: Float, ay: Float, az: Float, gx: Float, gy: Float, gz: Float, peakMag: Float) {
                if (!ending) fusion.onImu(System.currentTimeMillis(), ax, ay, az, currentFix())
            }
            override fun onGps(tMs: Long, lat: Double, lon: Double, speedMps: Float?, accuracyM: Float?) {
                sensors.lastLocation?.let { session.onLocation(it) }
            }
        })
        binding.crashCancel.setOnClickListener {
            if (crash.cancel()) {
                session.onCrashNote(System.currentTimeMillis(), testMode, "cancelled by rider")
                Toast.makeText(this, "Crash alert cancelled", Toast.LENGTH_SHORT).show()
            }
            hideCountdown()
        }
        // Start the sensors before the models load (~8 s on a Galaxy S23 FE), so crash detection
        // and the logs run from the first second of the ride.
        sensors.start()
        binding.snap.setOnClickListener { snapRequested = true }
        binding.endRide.setOnClickListener { confirmEnd() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = confirmEnd()
        })

        distance = DistanceEstimator(this)
        tracker = VehicleTracker(distance)

        // Load the models in the background (~6-8 s on a Galaxy S23 FE). Sensor and GPS callbacks arrive
        // on the main thread, so loading there would leave crash detection blind for those seconds.
        binding.stats.text = "Loading models... crash detection is already on"
        cameraExecutor.execute {
            val problems = mutableListOf<String>()
            val road = try { YoloTfliteDetector(this) } catch (t: Throwable) {
                Log.e(TAG, "Road detector failed to load", t)
                problems += "No road model (assets/detector.tflite): ${t.message}"; null
            }
            val veh = try {
                YoloTfliteDetector(this, modelAsset = "vehicle.tflite", labelsAsset = "vehicle_labels.txt", scoreThreshold = 0.4f)
            } catch (t: Throwable) {
                Log.e(TAG, "Vehicle detector failed to load", t)
                problems += "No vehicle model (assets/vehicle.tflite): ${t.message}"; null
            }
            if (!distance.calibrated) problems += "Distance not calibrated (assets/distance_calib.json)"
            runOnUiThread {
                if (isFinishing || isDestroyed || ending) { road?.close(); veh?.close(); return@runOnUiThread }
                detector = road
                vehicleDetector = veh
                if (road != null || veh != null) scheduler = FrameScheduler(road, veh)
                binding.stats.text = if (problems.isNotEmpty()) problems.joinToString("\n") else "Models loaded"
                startCamera()
            }
        }
    }

    private fun currentFix(): FusionEngine.Fix? = sensors.freshLocation()?.let {
        FusionEngine.Fix(it.latitude, it.longitude, if (it.hasSpeed()) it.speed else null)
    }

    // Crash countdown: a big banner that stays up, counts down and beeps every second until the
    // rider cancels or the SMS goes out. (Before 9 Dec it was a normal alert that vanished after 2 s.)
    private var countdownEndMs = 0L
    private val countdownTone = try { android.media.ToneGenerator(android.media.AudioManager.STREAM_ALARM, 100) } catch (_: Throwable) { null }
    private val countdownTick = object : Runnable {
        override fun run() {
            val left = ((countdownEndMs - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0)
            binding.crashCancel.text = (if (testMode) "TEST: " else "") +
                "CRASH DETECTED\nSMS to your contacts in $left s\n\nTAP HERE TO CANCEL"
            countdownTone?.startTone(android.media.ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 400)
            if (binding.crashCancel.visibility == View.VISIBLE) main.postDelayed(this, 1000)
        }
    }

    private fun showCountdown() {
        countdownEndMs = System.currentTimeMillis() + crash.confirmMs
        binding.crashCancel.visibility = View.VISIBLE
        main.removeCallbacks(countdownTick)
        countdownTick.run()
    }

    private fun hideCountdown() {
        main.removeCallbacks(countdownTick)
        binding.crashCancel.visibility = View.GONE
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
        val err = sms.send(sensors.lastLocation, extra = extra, demo = testMode)
        val text = (if (testMode) "TEST " else "") +
            (if (err == null) "Emergency SMS sent to ${sms.contactNames()}" else "Emergency SMS NOT sent: $err")
        session.onCrashNote(now, testMode, if (err == null) "SMS sent" else "SMS failed: $err")
        crash.reset()   // keep watching (e.g. several tests in one ride)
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

            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        }, ContextCompat.getMainExecutor(this))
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
        var bestInPath: Float? = null
        var closeVehicle: String? = null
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
            bestInPath = dets.filter { it.label == "pothole" && FusionEngine.inPath(it.box.left, it.box.top, it.box.right, it.box.bottom, w, h) }
                .maxOfOrNull { it.score }
            val fix = currentFix()
            val best = bestInPath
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
                closeVehicle = "%s at %.1f m, closing %.1f m/s%s".format(t.label, t.z, t.closingMps, t.ttcS?.let { ", TTC %.1f s".format(it) } ?: "")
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
        val shown = lastRoad + vehicleBoxes
        binding.overlay.update(shown, w, h, potholeWarning.pathZone(w, h))
        moments.onFrame(tMs, bmp, shown, bestInPath, closeVehicle, gps?.latitude, gps?.longitude)

        val speedKmh = when {
            gps == null && sensors.lastLocation != null -> "GPS stale"
            gps == null -> "no GPS"
            else -> sensors.lastSpeedMps?.let { "%.0f km/h".format(it * 3.6f) } ?: "no speed"
        }
        val gpu = if (detector?.usingGpu == true) "GPU" else "CPU"
        val crashStatus = when {
            !crash.ready -> "crash: starting"
            testMode -> "CRASH TEST MODE"
            else -> "crash: on"
        }
        val elapsed = (tMs - session.startMs) / 1000
        val rec = "● RIDE %d:%02d · %d photos".format(elapsed / 60, elapsed % 60, moments.count)
        runOnUiThread {
            binding.stats.text = "FPS %.1f | road %d ms | veh %d ms | %s | %s | %s | %s%s".format(
                fpsEma, res.inferenceMs, res.vehicleMs, gpu, speedKmh, crashStatus, rec,
                if (distance.calibrated) "" else " | dist uncalibrated")
        }
    }

    private fun confirmEnd() {
        if (ending) return
        AlertDialog.Builder(this)
            .setTitle("End ride?")
            .setMessage("Ride data and photos will be saved.")
            .setPositiveButton("End ride") { _, _ -> endRide() }
            .setNegativeButton("Keep riding", null)
            .show()
    }

    private fun endRide() {
        if (ending) return
        ending = true
        binding.endRide.isEnabled = false
        binding.endRide.text = "Saving..."
        completeEnd()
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
        moments.close()
        val s = session.finish(this, fusion, moments.count, keepAsEvidence)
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
        append("\nPhotos of key moments: ${s.moments}")
    }

    /** Portrait and landscape both work: the activity is not recreated, only the camera rotation updates. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::crash.isInitialized) return
        val rotation = binding.root.display?.rotation ?: Surface.ROTATION_0
        preview?.targetRotation = rotation
        analysis?.targetRotation = rotation
    }

    override fun onDestroy() {
        main.removeCallbacks(countdownTick)
        countdownTone?.release()
        // If the ride was not ended with the button (app closed, system kill), still save what we have.
        if (::session.isInitialized && !completed) {
            ending = true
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
        private const val COUNT_COOLDOWN_MS = 4000L           // one alert counted per 4 s, like the on-screen cooldown
    }
}

package dtu.rider.home

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import dtu.rider.MainActivity
import dtu.rider.databinding.ActivityHomeBinding
import dtu.rider.emergency.Profile
import dtu.rider.ride.MomentRecorder
import dtu.rider.ride.RideStore
import dtu.rider.ride.RideSummary
import dtu.rider.ride.Totals
import dtu.rider.util.CrashReporter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Landing page: ready checks, Start Ride, totals, and the last rides (photos / share / keep / delete). */
class HomeActivity : AppCompatActivity() {
    private lateinit var b: ActivityHomeBinding
    private lateinit var profile: Profile
    private var setupShown = false

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refresh()
        if (Permissions.canRide(this) && profile.isComplete) startRide()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashReporter.install(this)
        b = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(b.root)
        profile = Profile(this)
        b.startRide.setOnClickListener { onStartClicked() }
        b.editSetup.setOnClickListener { startActivity(Intent(this, SetupActivity::class.java)) }
        b.crashTestMode.setOnCheckedChangeListener { _, on ->
            if (profile.crashTestMode != on) { profile.crashTestMode = on; refresh() }
        }
    }

    override fun onResume() {
        super.onResume()
        // Setup is required: open it automatically the first time.
        if (!profile.isComplete && !setupShown) {
            setupShown = true
            startActivity(Intent(this, SetupActivity::class.java))
        }
        refresh()
    }

    private fun onStartClicked() {
        when {
            !profile.isComplete -> startActivity(Intent(this, SetupActivity::class.java))
            !Permissions.canRide(this) -> permissionLauncher.launch(Permissions.missing(this).toTypedArray())
            else -> startRide()
        }
    }

    private fun startRide() = startActivity(Intent(this, MainActivity::class.java))

    private fun refresh() {
        b.greeting.text = if (profile.riderName.isNotBlank()) "Hi ${profile.riderName}" else "Welcome. Please complete setup."

        val checks = mutableListOf<String>()
        val contacts = profile.contacts
        checks += if (contacts.isNotEmpty()) "✓ Emergency contacts: ${contacts.joinToString { it.name }}" else "✗ No emergency contact (required)"
        Permissions.required.forEach { (p, why) -> checks += (if (Permissions.granted(this, p)) "✓ " else "✗ ") + why.substringBefore(":") }
        val assets = try { assets.list("")?.toSet() ?: emptySet() } catch (_: Exception) { emptySet() }
        checks += if ("detector.tflite" in assets) "✓ Road model" else "✗ Road model missing (assets/detector.tflite)"
        checks += if ("vehicle.tflite" in assets) "✓ Vehicle model" else "✗ Vehicle model missing (assets/vehicle.tflite)"
        checks += if ("distance_calib.json" in assets) "✓ Distance calibrated" else "• Distance not calibrated (distances are rough)"
        if (profile.crashTestMode) checks += "⚠ Crash test mode is ON: speed check skipped, SMS marked TEST. Turn off for real riding."
        val free = RideStore.freeMb(this)
        checks += if (free >= 200) "✓ Storage: %.1f GB free".format(free / 1024f) else "⚠ Storage low (%d MB free)".format(free)
        b.checks.text = checks.joinToString("\n")
        b.crashTestMode.isChecked = profile.crashTestMode

        val ready = profile.isComplete && Permissions.canRide(this)
        b.startRide.text = when {
            !profile.isComplete -> "Complete setup to start"
            !Permissions.canRide(this) -> "Allow camera and location to start"
            else -> "Start Ride"
        }
        b.startRide.alpha = if (ready) 1f else 0.6f

        val t = Totals(this)
        b.totals.text = "%d rides, %.1f km\n%d pothole alerts, %d potholes confirmed by a jolt\n%d vehicle warnings, %d road signs".format(
            t.rides, t.km, t.potholeAlerts, t.confirmedPotholes, t.vehicleWarnings, t.signs)

        showRides()
    }

    private fun showRides() {
        b.rides.removeAllViews()
        val rides = RideStore.list(this)
        if (rides.isEmpty()) {
            b.rides.addView(TextView(this).apply { text = "No rides yet."; setPadding(0, 12, 0, 0) })
            return
        }
        for (r in rides) b.rides.addView(rideCard(r))
    }

    private fun rideCard(r: RideSummary): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 20)
            setBackgroundColor(if (r.crashAlerts > 0) Color.argb(40, 211, 47, 47) else Color.argb(25, 128, 128, 128))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 16 }
        }
        val date = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(r.startMs))
        card.addView(TextView(this).apply {
            text = date + (if (r.locked) "  🔒 kept" else "") + (if (r.crashAlerts > 0) "  ⚠ crash alert" else "")
            setTypeface(typeface, Typeface.BOLD)
        })
        val stats = if (r.complete) "%d min · %.1f km · top %.0f km/h\n%d pothole alerts (%d confirmed by jolt) · %d vehicle warnings · %d signs".format(
            r.durationS / 60, r.distanceM / 1000, r.maxSpeedMps * 3.6f, r.potholeAlerts, r.confirmedPotholes, r.vehicleWarnings, r.signsShown)
        else "Ride did not end normally (app closed); data up to that point is saved."
        card.addView(TextView(this).apply { text = stats })

        val photos = MomentRecorder.photos(r.dir)
        if (photos.isNotEmpty()) {
            card.addView(TextView(this).apply { text = "Key moments (${photos.size}) · tap to open"; textSize = 12f; setPadding(0, 12, 0, 4) })
            val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (f in photos) strip.addView(thumbnail(f))
            card.addView(HorizontalScrollView(this).apply { addView(strip) })
        }

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label; isAllCaps = false; textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }
        row1.addView(button("Share data") { shareData(r) })
        row1.addView(button(if (r.locked) "Unkeep" else "Keep") {
            RideStore.setLocked(r.dir, !r.locked); refresh()
        })
        row1.addView(button("Delete") { confirmDelete(r) })
        card.addView(row1)
        return card
    }

    private fun uriFor(f: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", f)

    /** Small preview (decoded at 1/4 size); tap opens the photo in the phone's gallery/photo viewer. */
    private fun thumbnail(f: File): View {
        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
        val bmp = try { BitmapFactory.decodeFile(f.absolutePath, opts) } catch (_: Throwable) { null }
        return ImageView(this).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(220, 165).apply { rightMargin = 8 }
            contentDescription = f.nameWithoutExtension
            setOnClickListener { openPhoto(f) }
        }
    }

    private fun openPhoto(f: File) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uriFor(f), "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(i) } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No photo viewer app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(f: File, mime: String) {
        if (!f.exists()) { Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show(); return }
        val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uriFor(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Share ${f.name}"))
    }

    /** Zips the whole ride folder (CSVs, summary, fusion events, pothole map, photos) and shares it. */
    private fun shareData(r: RideSummary) {
        val outDir = File(cacheDir, "share").apply { mkdirs() }
        val zip = File(outDir, "${r.dir.name}_data.zip")
        try {
            ZipOutputStream(zip.outputStream()).use { z ->
                r.dir.walkTopDown().filter { it.isFile }.forEach { f ->
                    z.putNextEntry(ZipEntry("${r.dir.name}/${f.relativeTo(r.dir).path}"))
                    f.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                }
            }
            share(zip, "application/zip")
        } catch (t: Throwable) {
            Toast.makeText(this, "Could not create zip: ${t.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(r: RideSummary) {
        val msg = if (r.locked) "This ride is kept as evidence. Delete its photos and data permanently?" else "Delete this ride's photos and data?"
        AlertDialog.Builder(this)
            .setTitle("Delete ride")
            .setMessage(msg)
            .setPositiveButton("Delete") { _, _ -> RideStore.delete(r.dir); refresh() }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

package dtu.rider.home

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** The runtime permissions the app uses, with the reason shown to the rider. */
object Permissions {
    val required: List<Pair<String, String>> get() = buildList {
        add(Manifest.permission.CAMERA to "Camera: to detect potholes, signs and vehicles and save photos of key moments")
        add(Manifest.permission.ACCESS_FINE_LOCATION to "Precise location: speed, sign distances, pothole map and the location in the crash SMS")
        add(Manifest.permission.SEND_SMS to "SMS: to alert your contacts if a crash is detected")
        if (Build.VERSION.SDK_INT < 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE to "Storage: to save Snap photos (Android 8-9 only)")
    }

    fun granted(context: Context, p: String) =
        ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    fun missing(context: Context) = required.map { it.first }.filter { !granted(context, it) }

    /** Camera and location are needed to ride; SMS is strongly recommended but not blocking. */
    fun canRide(context: Context) =
        granted(context, Manifest.permission.CAMERA) && granted(context, Manifest.permission.ACCESS_FINE_LOCATION)
}

package dtu.rider.emergency

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Sends the crash SMS (with a map link) to every saved emergency contact. */
class EmergencySms(private val context: Context) {
    val profile = Profile(context)

    fun hasPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    /** [extra] is added evidence, e.g. "after hitting a pothole 2 s earlier". */
    /** [test]: setup-screen test SMS. [demo]: a crash detected in crash test mode (marked TEST). */
    fun message(location: Location?, test: Boolean, extra: String? = null, demo: Boolean = false): String {
        val rider = profile.riderName.ifBlank { "The rider" }
        val time = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val where = location?.let {
            "Location: https://maps.google.com/?q=%.6f,%.6f (accuracy %.0f m)".format(Locale.US, it.latitude, it.longitude, if (it.hasAccuracy()) it.accuracy else 0f)
        } ?: "Location unavailable (no GPS fix)."
        val head = if (test) "TEST from Rider Assist for $rider. Please ignore."
        else if (demo) "TEST (crash detection demo): Rider Assist detected a simulated crash for $rider at $time. Please ignore." + (extra?.let { " ($it)" } ?: "")
        else "Rider Assist: $rider may have crashed at $time and did not cancel the alert." + (extra?.let { " ($it)" } ?: "")
        return "$head $where"
    }

    /** Sends to all contacts. Returns null if every SMS was handed to the phone, else a short error. */
    fun send(location: Location?, test: Boolean = false, extra: String? = null, demo: Boolean = false): String? {
        val contacts = profile.contacts
        if (contacts.isEmpty()) return "No emergency contact set"
        if (!hasPermission()) return "SMS permission not granted"
        val sms: SmsManager = try {
            if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()
        } catch (t: Throwable) {
            return "SMS unavailable: ${t.message}"
        }
        val parts = sms.divideMessage(message(location, test, extra, demo))
        val failed = mutableListOf<String>()
        for (c in contacts) {
            try {
                sms.sendMultipartTextMessage(c.number, null, parts, null, null)
                Log.i("EmergencySms", "SMS sent to ${c.name} (test=$test)")
            } catch (t: Throwable) {
                Log.e("EmergencySms", "SMS to ${c.name} failed", t)
                failed += c.name.ifBlank { c.number }
            }
        }
        return if (failed.isEmpty()) null else "SMS failed for ${failed.joinToString()}"
    }

    fun contactNames(): String = profile.contacts.joinToString { it.name.ifBlank { it.number } }
}

package dtu.rider.home

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import dtu.rider.databinding.ActivitySetupBinding
import dtu.rider.emergency.Contact
import dtu.rider.emergency.EmergencySms
import dtu.rider.emergency.Profile

/** Required first-run setup: rider name, 1-3 emergency contacts, permissions, test SMS. */
class SetupActivity : AppCompatActivity() {
    private lateinit var b: ActivitySetupBinding
    private lateinit var profile: Profile

    private var finishAfterPermissions = false

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        showPermissions()
        if (finishAfterPermissions) finish()
    }

    private val nameFields get() = listOf(b.contactName1, b.contactName2, b.contactName3)
    private val phoneFields get() = listOf(b.contactPhone1, b.contactPhone2, b.contactPhone3)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(b.root)
        profile = Profile(this)

        b.riderName.setText(profile.riderName)
        profile.contacts.forEachIndexed { i, c ->
            if (i < Profile.MAX_CONTACTS) { nameFields[i].setText(c.name); phoneFields[i].setText(c.number) }
        }
        b.grantPermissions.setOnClickListener {
            val missing = Permissions.missing(this)
            if (missing.isEmpty()) Toast.makeText(this, "All permissions granted", Toast.LENGTH_SHORT).show()
            else permissionLauncher.launch(missing.toTypedArray())
        }
        b.testSms.setOnClickListener { sendTest() }
        b.save.setOnClickListener { save() }
        showPermissions()
    }

    override fun onResume() {
        super.onResume()
        showPermissions()
    }

    private fun showPermissions() {
        b.permissionStatus.text = Permissions.required.joinToString("\n") { (p, why) ->
            (if (Permissions.granted(this, p)) "✓ " else "✗ ") + why
        }
        b.grantPermissions.visibility = if (Permissions.missing(this).isEmpty()) View.GONE else View.VISIBLE
    }

    /** Reads the form; returns an error message or null when valid. */
    private fun collect(): Pair<List<Contact>, String?> {
        val contacts = mutableListOf<Contact>()
        for (i in 0 until Profile.MAX_CONTACTS) {
            val number = phoneFields[i].text.toString().trim()
            val name = nameFields[i].text.toString().trim()
            if (number.isEmpty()) {
                if (name.isNotEmpty()) return contacts to "Contact ${i + 1} has a name but no number."
                continue
            }
            if (!Profile.isValidNumber(number)) return contacts to "Contact ${i + 1}: \"$number\" is not a valid phone number (10-15 digits, + allowed)."
            contacts += Contact(name.ifEmpty { "Contact ${i + 1}" }, number)
        }
        if (contacts.isEmpty()) return contacts to "Add at least one emergency contact."
        return contacts to null
    }

    private fun showError(msg: String?) {
        b.setupError.text = msg ?: ""
        b.setupError.visibility = if (msg == null) View.GONE else View.VISIBLE
    }

    private fun sendTest() {
        val (contacts, err) = collect()
        if (err != null) { showError(err); return }
        showError(null)
        profile.riderName = b.riderName.text.toString()
        profile.contacts = contacts
        val sms = EmergencySms(this)
        if (!sms.hasPermission()) {
            permissionLauncher.launch(arrayOf(android.Manifest.permission.SEND_SMS))
            return
        }
        val result = sms.send(null, test = true)
        Toast.makeText(this, result ?: "Test SMS sent to ${sms.contactNames()}", Toast.LENGTH_LONG).show()
    }

    private fun save() {
        val name = b.riderName.text.toString().trim()
        if (name.isEmpty()) { showError("Enter your name (it goes in the crash SMS)."); return }
        val (contacts, err) = collect()
        if (err != null) { showError(err); return }
        showError(null)
        profile.riderName = name
        profile.contacts = contacts
        val missing = Permissions.missing(this)
        if (missing.isNotEmpty()) {
            // Saved; ask for the remaining permissions, then leave. Home shows anything still missing.
            finishAfterPermissions = true
            permissionLauncher.launch(missing.toTypedArray())
        } else {
            finish()
        }
    }
}

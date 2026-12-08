package dtu.rider.emergency

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Rider name and 1-3 emergency contacts, stored on the phone only (SharedPreferences). */
data class Contact(val name: String, val number: String)

class Profile(context: Context) {
    private val prefs = context.getSharedPreferences("rider_assist", Context.MODE_PRIVATE)

    var riderName: String
        get() = prefs.getString("rider_name", "") ?: ""
        set(v) { prefs.edit().putString("rider_name", v.trim()).apply() }

    var contacts: List<Contact>
        get() {
            val raw = prefs.getString("contacts_json", null)
            if (raw != null) {
                val arr = JSONArray(raw)
                return (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    Contact(o.optString("name"), o.optString("number"))
                }.filter { it.number.isNotBlank() }
            }
            // Migrate the single contact saved by earlier app versions.
            val old = prefs.getString("emergency_contact", null)?.takeIf { it.isNotBlank() }
            return if (old != null) listOf(Contact("Contact", old)) else emptyList()
        }
        set(list) {
            val arr = JSONArray()
            list.take(MAX_CONTACTS).forEach { arr.put(JSONObject().put("name", it.name.trim()).put("number", it.number.trim())) }
            prefs.edit().putString("contacts_json", arr.toString()).apply()
        }

    /** Crash test mode: the crash rule skips its speed check so a crash can be demonstrated standing still; SMS says TEST. */
    var crashTestMode: Boolean
        get() = prefs.getBoolean("crash_test_mode", false)
        set(v) { prefs.edit().putBoolean("crash_test_mode", v).apply() }

    /** Setup is complete when the rider has a name and at least one contact. */
    val isComplete: Boolean get() = riderName.isNotBlank() && contacts.isNotEmpty()

    companion object {
        const val MAX_CONTACTS = 3

        /** Accepts digits with an optional leading +, spaces and dashes; 10-15 digits. */
        fun isValidNumber(s: String): Boolean {
            val t = s.trim()
            if (!Regex("^\\+?[0-9 \\-]+$").matches(t)) return false
            val digits = t.count { it.isDigit() }
            return digits in 10..15
        }
    }
}

package app.skiin

import android.content.Context
import app.skiin.settings.NoteSwitch
import java.util.UUID

/**
 * The one place that reads and writes saved settings. A value is saved the moment it is set.
 * Defaults are those of the spec (03-home, "הגדרות"; 02-onboarding).
 */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("skiin", Context.MODE_PRIVATE)

    /** A random id of this install. It is not tied to the person or to the phone. */
    val deviceId: String
        get() {
            sp.getString(KEY_DEVICE, null)?.let { return it }
            val id = UUID.randomUUID().toString().replace("-", "").take(16)
            sp.edit().putString(KEY_DEVICE, id).apply()
            return id
        }

    // ---- first run (02-onboarding)

    /** "הכניסה הראשונה הושלמה". */
    var onboardDone: Boolean
        get() = flag("onboardDone", false)
        set(v) = put("onboardDone", v)

    /** "השלב האחרון שהוצג", 1 to 4. */
    var onboardStep: Int
        get() = sp.getInt("onboardStep", 1)
        set(v) = sp.edit().putInt("onboardStep", v).apply()

    /** When the first run was finished; 0 while it was not. */
    var onboardDoneMs: Long
        get() = sp.getLong("onboardDoneMs", 0)
        set(v) = sp.edit().putLong("onboardDoneMs", v).apply()

    /** When the privacy screen was confirmed; 0 while it was not. Without it no location permission is asked. */
    var privacyAcceptedMs: Long
        get() = sp.getLong("privacyAcceptedMs", 0)
        set(v) = sp.edit().putLong("privacyAcceptedMs", v).apply()

    /** The version of the terms document that was in force when the privacy screen was confirmed. */
    var privacyTermsVersion: Int
        get() = sp.getInt("privacyTermsVersion", 0)
        set(v) = sp.edit().putInt("privacyTermsVersion", v).apply()

    /** How many times Android's request for the permission named [perm] came back refused. */
    fun denials(perm: String): Int = sp.getInt("denied.$perm", 0)

    fun addDenial(perm: String) = sp.edit().putInt("denied.$perm", denials(perm) + 1).apply()

    /** The permissions the user chose to skip in the first run, by name. */
    var skippedPerms: Set<String>
        get() = sp.getStringSet("skippedPerms", emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("skippedPerms", v).apply()

    // ---- settings (03-home, "הגדרות")

    /** "פתיחה ישר למפה כשאני גולש". */
    var mapFirst: Boolean
        get() = flag("mapFirst", true)
        set(v) = put("mapFirst", v)

    /** "הפעלה אוטומטית של האפליקציה באתר". */
    var autoStart: Boolean
        get() = flag("autoStart", true)
        set(v) = put("autoStart", v)

    /** "פתיחה לבד בלי לגעת בהתראה". */
    var selfOpen: Boolean
        get() = flag("selfOpen", false)
        set(v) = put("selfOpen", v)

    /** "דגימה מלאה בכל מקום". */
    var fullSampling: Boolean
        get() = flag("fullSampling", false)
        set(v) = put("fullSampling", v)

    /** "הסתר אותי מהקבוצה עכשיו". Stays on until it is switched off by hand. */
    var hideMe: Boolean
        get() = flag("hideMe", false)
        set(v) = put("hideMe", v)

    /** "ווקי-טוקי". */
    var walkie: Boolean
        get() = flag("walkie", true)
        set(v) = put("walkie", v)

    /** "עזור לשפר את המפה". */
    var improveMap: Boolean
        get() = flag("improveMap", true)
        set(v) = put("improveMap", v)

    /** "שאלות על מצב מסלול" (spec 10, rule 8 and rule 18): off, no question of the server is shown at all. */
    var siteQuestions: Boolean
        get() = note(NoteSwitch.Questions)
        set(v) = setNote(NoteSwitch.Questions, v)

    // ---- "התראות" (spec 11; spec 10, rule 8)

    /** One switch of the notifications screen. A notification with a switch is posted only while it is on. */
    fun note(s: NoteSwitch): Boolean = flag(s.key, NoteSwitch.DEFAULT_ON)

    fun setNote(s: NoteSwitch, on: Boolean) = put(s.key, on)

    /** "גיבוי אוטומטי". */
    var autoBackup: Boolean
        get() = flag("autoBackup", true)
        set(v) = put("autoBackup", v)

    /** The chosen language as a tag (he, en, de, fr); empty until the user chooses, which means the phone's language. */
    var language: String
        get() = sp.getString("language", "") ?: ""
        set(v) = sp.edit().putString("language", v).apply()

    // ---- the group (05-group-avatar)

    /** The id of my group on the server, empty when I am in none. The recording sends my position only when set. */
    var groupId: String
        get() = sp.getString("groupId", "") ?: ""
        set(v) = sp.edit().putString("groupId", v).apply()

    /** The last group view the server sent, as JSON, so the group screen opens without signal. */
    var groupCache: String
        get() = sp.getString("groupCache", "") ?: ""
        set(v) = sp.edit().putString("groupCache", v).apply()

    // ---- navigation (04-map-navigation)

    /** "הנחיות קול בניווט". */
    var navVoice: Boolean
        get() = flag("navVoice", true)
        set(v) = put("navVoice", v)

    /** The level last chosen on the plan screen, by its name; empty until one was chosen. */
    var navLevel: String
        get() = sp.getString("navLevel", "") ?: ""
        set(v) = sp.edit().putString("navLevel", v).apply()

    /** The place of the map that was marked as the hotel, by its id; empty until one was marked. */
    var navHotel: String
        get() = sp.getString("navHotel", "") ?: ""
        set(v) = sp.edit().putString("navHotel", v).apply()

    // ---- recording and place

    /** The user stopped the recording by hand; it does not start again by itself. */
    var recStoppedByUser: Boolean
        get() = flag("recStoppedByUser", false)
        set(v) = put("recStoppedByUser", v)

    /** When a position was last measured inside the ground of a resort; 0 when never. Written by resort detection. */
    var lastInResortMs: Long
        get() = sp.getLong("lastInResortMs", 0)
        set(v) = sp.edit().putLong("lastInResortMs", v).apply()

    /** The name of that resort. */
    var lastResortName: String
        get() = sp.getString("lastResortName", "") ?: ""
        set(v) = sp.edit().putString("lastResortName", v).apply()

    // ---- development only (More > "פיתוח"); none of these exists in the spec

    /** Show the home screen of a resort although no resort was detected. */
    var devInResort: Boolean
        get() = flag("dev.inResort", false)
        set(v) = put("dev.inResort", v)

    /** Fill the home screens with the sample group, day and holiday of the design. */
    var devSampleData: Boolean
        get() = flag("dev.sampleData", false)
        set(v) = put("dev.sampleData", v)

    private fun flag(key: String, default: Boolean) = sp.getBoolean(key, default)

    private fun put(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()

    private companion object {
        const val KEY_DEVICE = "deviceId"
    }
}

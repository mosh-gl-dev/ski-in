package app.skiin.rec

import android.content.Context
import app.skiin.core.sites.RecMem

/**
 * What the recording keeps on the phone between two moments: the state machine's memory ([RecMem]: site ids
 * and times, never a position), and two small things of its own. Written the moment it changes.
 */
class RecStore(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("skiin.rec", Context.MODE_PRIVATE)

    var mem: RecMem
        get() = RecMem.decode(sp.getString("mem", null))
        set(v) = sp.edit().putString("mem", v.encode()).apply()

    /** Development only: the recording was started by hand on the screen "בדיקת הקלטה", and runs wherever the phone is. */
    var byHand: Boolean
        get() = sp.getBoolean("byHand", false)
        set(v) = sp.edit().putBoolean("byHand", v).apply()

    /** A notification that waits for the end of the quiet hours: "arrived:<site id>", "ended:<site id>" or empty. */
    var dueNote: String
        get() = sp.getString("dueNote", "") ?: ""
        set(v) = sp.edit().putString("dueNote", v).apply()
}

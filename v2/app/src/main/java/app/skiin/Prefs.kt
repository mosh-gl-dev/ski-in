package app.skiin

import android.content.Context
import java.util.UUID

/** The one place that reads and writes saved settings. */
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

    private companion object {
        const val KEY_DEVICE = "deviceId"
    }
}

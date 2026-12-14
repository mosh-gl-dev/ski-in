package app.skiin.io

import android.content.Context
import android.util.Log
import app.skiin.data.Prefs

/**
 * Ready-made map content that ships inside the app (assets/packs): lifts and places of a resort as
 * ordinary map suggestions of a fixed pseudo author, in the app's own CSV format. Each pack is
 * imported once per phone, in the background, the first time the app starts with it; the records have
 * stable ids, so a second import (after a failure half way, or by hand from a file) changes nothing.
 *
 * A new version of a pack gets a new entry here (a new key), never a changed file under an old key.
 */
object ContentPacks {
    private const val TAG = "SkiInPacks"

    /** key (remembered in the preferences once imported) to asset path. */
    private val PACKS = listOf(
        "pack_ischgl_v2" to "packs/ischgl_map.csv",
    )

    @JvmStatic
    fun importNewAsync(context: Context) {
        val app = context.applicationContext
        val prefs = Prefs.get(app)
        val todo = PACKS.filter { !prefs.getBoolean(it.first, false) }
        if (todo.isEmpty()) return
        Thread({
            for ((key, asset) in todo) {
                try {
                    val s = CsvImporter.importStream(app, app.assets.open(asset))
                    Log.i(TAG, "$key: edits=${s.mapEdits} bad=${s.badLines} error=${s.error}")
                    // (a failed import is tried again at the next start)
                    if (s.error == null) prefs.putBoolean(key, true)
                } catch (t: Throwable) {
                    Log.w(TAG, "$key failed", t)
                }
            }
        }, "skiin-packs").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }
}

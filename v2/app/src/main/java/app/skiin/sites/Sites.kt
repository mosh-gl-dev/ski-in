package app.skiin.sites

import android.content.Context
import android.util.Log
import app.skiin.Prefs
import app.skiin.core.sites.SiteCatalog

/**
 * The site catalogue of the app: the asset `sites/sites.bin`, read once, on the first question that needs it.
 * A missing or damaged asset gives an empty catalogue, which means "far from every ski site" everywhere.
 */
object Sites {
    private const val ASSET = "sites/sites.bin"

    @Volatile
    private var loaded: SiteCatalog? = null

    fun catalog(context: Context): SiteCatalog {
        loaded?.let { return it }
        synchronized(this) {
            loaded?.let { return it }
            val c = try {
                context.applicationContext.assets.open(ASSET).use { SiteCatalog.read(it) }
            } catch (t: Throwable) {
                Log.e("SkiIn", "cannot read the site catalogue", t)
                SiteCatalog(emptyList())
            }
            loaded = c
            return c
        }
    }

    /**
     * The catalogue if it was read already, else null: a screen shown again takes it in its first frame, so a list
     * is not empty for a frame (which would lose its saved scroll position).
     */
    fun cached(): SiteCatalog? = loaded

    /** The name of the site [id] in the language of the app, empty for an unknown id. */
    fun name(context: Context, id: String): String =
        catalog(context).site(id)?.name(hebrew = Prefs(context).language.ifEmpty { "he" } == "he") ?: ""
}

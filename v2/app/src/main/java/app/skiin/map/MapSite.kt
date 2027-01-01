package app.skiin.map

import android.content.Context
import app.skiin.Prefs
import app.skiin.packs.PackStore
import app.skiin.rec.PlaceState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Which site the mountain map shows. Until now the app had one map (MapModel.SITE, Ischgl); with country downloads
 * any site whose map is on the phone can be opened. Screens that open the map call [open] with the site and then go
 * to the map destination; the map reads [current].
 */
object MapSite {
    private val site = MutableStateFlow(PackStore.SHIPPED)
    @Volatile private var chosen = false

    /** The site the map shows now. */
    val current: StateFlow<String> = site

    /** Makes [id] the site the map shows. The caller checks first that its map is on the phone. */
    fun open(id: String) {
        chosen = true
        site.value = id
    }

    /**
     * The site "למפת ההר" opens (spec 03): the one the phone is at now ("באתר", the catalogue's siteAt as the recording
     * keeps it) when its map is on the phone, else the last site the map showed, else the shipped one. Blocking (it
     * looks at files): a few file checks.
     */
    fun pick(ctx: Context, nowMs: Long = System.currentTimeMillis()): String {
        val here = PlaceState.status.value.mem.siteNow(nowMs)
        if (here.isNotEmpty() && PackStore.onDevice(ctx, here)) return here
        val last = Prefs(ctx).lastMapSite
        if (last.isNotEmpty() && PackStore.onDevice(ctx, last)) return last
        return PackStore.SHIPPED
    }

    /**
     * A map screen opened in this process without anyone choosing a site (navigation from "עוד", the day screen):
     * the site of [pick]. Once a site was chosen, it is kept.
     */
    fun ensure(ctx: Context) {
        if (chosen) return
        open(pick(ctx))
    }

    /** The map of [id] was read and is on screen: it is "the last site the map showed" from now on. */
    fun shown(ctx: Context, id: String) {
        val p = Prefs(ctx)
        if (p.lastMapSite != id) p.lastMapSite = id
    }
}

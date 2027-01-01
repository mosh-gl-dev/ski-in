package app.skiin.map

import android.content.Context
import app.skiin.core.packs.PackMeta
import app.skiin.packs.PackStore
import java.io.File

/**
 * The raw files of a site's map as it came to the phone, before anything is laid over it: a downloaded pack
 * ([PackStore], decision 128) or the map the app ships in its assets. The server's published map (site/MapUpdates.kt)
 * and the user's own edits win over these; [MapStore] puts them in that order.
 */
object MapFiles {
    /** The site document's JSON; null when the site's map is not on the phone. Blocking. */
    fun docText(ctx: Context, site: String): String? = read(ctx, site, PackStore.docFile(ctx, site), "doc")

    /** The site's height grid JSON; null when the phone has none for it (the map is then drawn flat). Blocking. */
    fun heightsText(ctx: Context, site: String): String? = read(ctx, site, PackStore.heightsFile(ctx, site), "heights")

    /**
     * The server's map version the downloaded pack of [site] is (its meta line, README "map packs": the number
     * `/v1/site/<site>/map?version=N` continues from); 0 when the site has no pack or the meta cannot be read. A pack
     * can be a published version (decision 97) while the doc's own `rev` is unchanged, so the doc cannot tell. Blocking.
     */
    fun packVersion(ctx: Context, site: String): Int {
        if (site.isEmpty() || !PackStore.downloaded(ctx, site)) return 0
        val line = try { PackStore.metaFile(ctx, site).readText(Charsets.UTF_8) } catch (_: Exception) { return 0 }
        return PackMeta.parse(line)?.mapVersion?.coerceAtLeast(0) ?: 0
    }

    /**
     * Changes when the pack of [site] is written again or removed, and stays the same when another site's pack
     * comes: the map on screen is read again only for its own pack. Blocking (three file stats).
     */
    fun signature(ctx: Context, site: String): Long {
        var sig = 17L
        for (f in listOf(PackStore.docFile(ctx, site), PackStore.heightsFile(ctx, site), PackStore.metaFile(ctx, site))) {
            sig = sig * 31 + (if (f.isFile) f.lastModified() * 31 + f.length() else -1L)
        }
        return sig
    }

    // a downloaded pack first: the shipped site is never downloaded (PackStore), but if it ever is, the pack is newer
    private fun read(ctx: Context, site: String, pack: File, kind: String): String? {
        if (site.isEmpty()) return null
        if (PackStore.downloaded(ctx, site)) try {
            return pack.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            // a pack removed while it is read: the assets may still have the site
        }
        return try {
            ctx.applicationContext.assets.open("maps/$site.$kind.json").use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (_: Exception) {
            null
        }
    }
}

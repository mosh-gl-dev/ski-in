package app.skiin.packs

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Where downloaded site maps live on the phone (the country packs of `/v1/maps`, decision 128). This file is the one
 * meeting point between the download code (which writes) and the map code (which reads): a site's map is on the
 * phone when the app ships it in its assets, or when both files of its pack are here.
 *
 * Layout, under the app's private files dir: `packs/<site>.doc.json`, `packs/<site>.heights.json` (unpacked, ready to
 * read) and `packs/<site>.meta` (one line: `<doc etag> <heights etag> <map version> <bytes>`). A download writes into
 * `packs/tmp/` and moves the finished files into place, doc last, so a half-written pack is never seen as present.
 * The user's own map edits stay where they are (`MapStore.editedFile`) and still win over a pack.
 */
object PackStore {
    /** The site whose map the app ships in its assets (Ischgl). It is always on the phone and never downloaded. */
    const val SHIPPED = "3e67d6a45d39"

    private val bump = MutableStateFlow(0)

    /** Ticks each time a pack is added or removed, so screens and the map can react. */
    val changes: StateFlow<Int> = bump

    fun dir(ctx: Context): File = File(ctx.applicationContext.filesDir, "packs").also { it.mkdirs() }

    fun tmpDir(ctx: Context): File = File(dir(ctx), "tmp").also { it.mkdirs() }

    fun docFile(ctx: Context, site: String): File = File(dir(ctx), "$site.doc.json")

    fun heightsFile(ctx: Context, site: String): File = File(dir(ctx), "$site.heights.json")

    fun metaFile(ctx: Context, site: String): File = File(dir(ctx), "$site.meta")

    /** True when the site's pack is complete on the phone (not counting the shipped map). */
    fun downloaded(ctx: Context, site: String): Boolean =
        docFile(ctx, site).isFile && heightsFile(ctx, site).isFile

    /** True when the phone can open the site's map: shipped in the app, or downloaded. */
    fun onDevice(ctx: Context, site: String): Boolean = site == SHIPPED || downloaded(ctx, site)

    /** Every downloaded site, shipped one not included. */
    fun sites(ctx: Context): List<String> =
        dir(ctx).listFiles { f -> f.name.endsWith(".doc.json") }.orEmpty()
            .map { it.name.removeSuffix(".doc.json") }
            .filter { downloaded(ctx, it) }
            .sorted()

    /** Bytes the downloaded packs take on the phone (the unpacked files). */
    fun bytes(ctx: Context): Long =
        dir(ctx).listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }

    /** Deletes a site's pack. The shipped map cannot be deleted. */
    fun remove(ctx: Context, site: String) {
        if (site == SHIPPED) return
        listOf(docFile(ctx, site), heightsFile(ctx, site), metaFile(ctx, site)).forEach { it.delete() }
        changed()
    }

    /** Call after a pack was written or removed. */
    fun changed() {
        bump.value = bump.value + 1
    }
}

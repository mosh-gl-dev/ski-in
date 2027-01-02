package app.skiin.packs

import android.content.Context
import app.skiin.core.packs.PackIndex
import app.skiin.core.packs.PackLevel
import app.skiin.core.packs.PackLevels
import app.skiin.core.packs.PackMap
import app.skiin.core.packs.PackMeta
import app.skiin.core.packs.PackResume
import app.skiin.core.packs.PackRules
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.net.Api
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/** A download that did not work. [offline]: the server could not be reached (no reception, a cut line). */
class PackFail(val offline: Boolean, msg: String) : Exception(msg)

/**
 * The calls of v2/server/README.md, "Map packs per country": the index, and the two files of a site with resume.
 * All of them are public site data asked without the account and without any id (spec 12): only the path leaves
 * the phone. Blocking: run them off the main thread.
 */
object PackFetch {
    /**
     * Asks for the index with the ETag of the kept one. True when the kept index is now the server's (new or a 304).
     * Throws [PackFail].
     */
    fun index(ctx: Context): Boolean {
        val c = open(ctx, "/v1/maps/index")
        val etag = PackLocal.indexEtag(ctx)
        c.setRequestProperty("Accept-Encoding", "gzip")
        if (etag.isNotEmpty() && PackLocal.index(ctx) != null) c.setRequestProperty("If-None-Match", etag)
        try {
            val code = c.responseCode
            val now = System.currentTimeMillis()
            if (code == 304) {
                PackLocal.touchIndex(ctx, now)
                return true
            }
            if (code != 200) throw PackFail(false, "index $code")
            val raw = c.inputStream
            val body = (if (c.getHeaderField("Content-Encoding")?.contains("gzip") == true) GZIPInputStream(raw) else raw)
                .use { it.readBytes().toString(Charsets.UTF_8) }
            val index = try {
                PackIndex.parse(body)
            } catch (e: IllegalArgumentException) {
                throw PackFail(false, "index unreadable")
            }
            PackLocal.keepIndex(ctx, body, index, c.getHeaderField("ETag") ?: "", now)
            return true
        } catch (e: IOException) {
            throw PackFail(true, "index offline")
        } finally {
            c.disconnect()
        }
    }

    /** The raw bytes of [site]'s files kept so far from a cut download, for the progress of a stopped one. */
    fun keptBytes(ctx: Context, site: String): Long = PARTS.sumOf { gz(ctx, site, it).length() }

    /**
     * Downloads and installs [map] at detail level [level]: its files into [PackStore.tmpDir], resumed where an
     * earlier try stopped, checked by reading them as a site doc and a height grid, then moved into place (heights
     * first, doc last) and the meta line written. Until then the site's old pack, if any, stays in use ("עד אז המפה
     * הישנה ממשיכה לשמש"). The level "קלה" asks for the thinned heights (`heights-light`), the level "מלאה" for the
     * whole grid. A file the phone already has at the server's version is not sent again (a 304): a site that is
     * there at "קלה" and moves to "מלאה" downloads its heights alone ("יורדת רק התוספת"). A site that is there at
     * "מלאה" keeps its whole grid whatever is asked. [onBytes] hears every chunk that arrives; [stop] is asked
     * between chunks. Throws [PackFail].
     */
    fun site(ctx: Context, map: PackMap, level: PackLevel, onBytes: (Long) -> Unit, stop: () -> Boolean) {
        val old = PackLocal.meta(ctx, map.id)
        val heightsInPlace = PackStore.heightsFile(ctx, map.id).isFile
        val docInPlace = PackStore.docFile(ctx, map.id).isFile
        val whole = heightsInPlace && old != null && old.level == PackLevel.Full
        val want = if (whole) PackLevel.Full else map.served(level)
        val part = if (want == PackLevel.Light) HEIGHTS_LIGHT else HEIGHTS
        val haveHeights = old?.heightsEtag?.takeIf { heightsInPlace && old.level == want && it.isNotEmpty() }
        val h = file(ctx, map.id, part, have = haveHeights, onBytes, stop)
        // stopped during the heights: no request for the doc
        if (stop()) return
        // the doc is asked for with the phone's ETag only when the index says the phone has that very doc (a move
        // between levels); an update always takes the doc the server sends
        val haveDoc = old?.docEtag?.takeIf { docInPlace && heightsInPlace && it.isNotEmpty() && it == map.version }
        val d = file(ctx, map.id, DOC, have = haveDoc, onBytes, stop)
        if (stop()) return
        if (d == null && old == null) throw PackFail(false, "doc not sent")
        val tmp = PackStore.tmpDir(ctx)
        val docJson = File(tmp, "${map.id}.doc.json")
        val heightsJson = File(tmp, "${map.id}.heights.json")
        try {
            if (d != null) {
                unpack(gz(ctx, map.id, DOC), docJson)
                SiteDocParser.parse(docJson.readText(Charsets.UTF_8))
            }
            if (h != null) {
                unpack(gz(ctx, map.id, part), heightsJson)
                Heights.parse(heightsJson.readText(Charsets.UTF_8))
            }
        } catch (e: Exception) {
            // a broken file is never resumed: the next try starts it again
            forget(ctx, map.id)
            docJson.delete()
            heightsJson.delete()
            throw PackFail(false, "check ${map.id}: ${e.javaClass.simpleName}")
        }
        if (h != null) move(heightsJson, PackStore.heightsFile(ctx, map.id))
        if (d != null) move(docJson, PackStore.docFile(ctx, map.id))
        val meta = PackMeta(
            d?.etag ?: old?.docEtag ?: "", h?.etag ?: old?.heightsEtag ?: "", d?.mapVersion ?: old?.mapVersion ?: 1,
            map.bytes(want), want,
        )
        writeMeta(ctx, map.id, meta)
        forget(ctx, map.id)
        PackStore.changed()
    }

    /**
     * "מעבר מ'מלאה' ל'קלה' ... מיד, בלי הורדה": thins the height grid of [site] on the phone ([PackLevels.thin], the
     * grid the server sends for the level) and marks the site "קלה". [bytes]: the index's size of the site at the
     * level, null when there is no index (the old number stays). False when the site is not on the phone at
     * "מלאה". A grid that cannot be thinned stays and the site is marked all the same. Blocking; the caller holds
     * the site's lock.
     */
    fun thin(ctx: Context, site: String, bytes: Long?): Boolean {
        val old = PackLocal.meta(ctx, site) ?: return false
        if (old.level != PackLevel.Full || !PackStore.downloaded(ctx, site)) return false
        val file = PackStore.heightsFile(ctx, site)
        val text = try {
            PackLevels.thin(file.readText(Charsets.UTF_8))?.also { Heights.parse(it) }
        } catch (e: Exception) {
            null
        }
        if (text != null) {
            val tmp = File(PackStore.tmpDir(ctx), "$site.heights.json")
            tmp.writeText(text, Charsets.UTF_8)
            move(tmp, file)
        }
        // no ETag: the grid on the phone is no file of the server, so a later download never takes it for one
        writeMeta(ctx, site, PackMeta(old.docEtag, "", old.mapVersion, bytes ?: old.bytes, PackLevel.Light))
        forget(ctx, site)
        return true
    }

    private fun writeMeta(ctx: Context, site: String, meta: PackMeta) {
        val metaTmp = File(PackStore.tmpDir(ctx), "$site.meta")
        metaTmp.writeText(meta.line(), Charsets.UTF_8)
        move(metaTmp, PackStore.metaFile(ctx, site))
    }

    /** The kept parts of a site's download: gone once it is installed, or when it is cancelled. */
    fun forget(ctx: Context, site: String) {
        for (part in PARTS) {
            gz(ctx, site, part).delete()
            tag(ctx, site, part).delete()
        }
        File(PackStore.tmpDir(ctx), "$site.doc.v").delete()
    }

    /** A file that arrived: its bare ETag and, for the doc, the site map version it is. */
    private class Got(val etag: String, val mapVersion: Int)

    /** Brings one file to its complete gzip part. Null when the server says the phone's own copy ([have]) is current. */
    private fun file(ctx: Context, site: String, part: String, have: String?, onBytes: (Long) -> Unit, stop: () -> Boolean): Got? {
        val out = gz(ctx, site, part)
        val tagFile = tag(ctx, site, part)
        var kept = if (out.isFile) out.length() else 0L
        var etag = if (kept > 0 && tagFile.isFile) tagFile.readText().trim() else ""
        if (etag.isEmpty()) kept = 0L
        val c = open(ctx, "/v1/maps/$site/$part")
        for ((k, v) in PackResume.headers(kept, etag, have)) c.setRequestProperty(k, v)
        try {
            val code = c.responseCode
            val range = c.getHeaderField("Content-Range")
            val mapVersion = c.getHeaderField("X-Map-Version")?.trim()?.toIntOrNull() ?: 1
            when (PackResume.step(code, range, kept)) {
                PackResume.Step.Same -> return null
                PackResume.Step.Complete -> return Got(etag, readVersion(ctx, site, part, mapVersion))
                PackResume.Step.Fail -> throw PackFail(false, "$part $code")
                PackResume.Step.Restart -> {
                    etag = PackMeta.bare(c.getHeaderField("ETag"))
                    // the ETag is written before the first byte, so that a cut part can always be resumed
                    tagFile.writeText(etag)
                    keepVersion(ctx, site, part, mapVersion)
                    if (kept > 0) onBytes(-kept)
                    kept = 0L
                    copy(c.inputStream, out, append = false, onBytes, stop)
                }
                PackResume.Step.Append -> copy(c.inputStream, out, append = true, onBytes, stop)
            }
            if (stop()) return Got(etag, mapVersion)
            val total = PackResume.total(range).takeIf { it > 0 } ?: c.getHeaderField("Content-Length")?.toLongOrNull()
            if (total != null && out.length() != total && code == 206) throw PackFail(true, "$part cut")
            if (code == 200 && total != null && out.length() != total) throw PackFail(true, "$part cut")
            return Got(etag, readVersion(ctx, site, part, mapVersion))
        } catch (e: IOException) {
            throw PackFail(true, "$part offline")
        } finally {
            c.disconnect()
        }
    }

    /** The doc's map version is said by the first answer; a resumed part keeps it beside the ETag. */
    private fun keepVersion(ctx: Context, site: String, part: String, v: Int) {
        if (part == DOC) File(PackStore.tmpDir(ctx), "$site.doc.v").writeText(v.toString())
    }

    private fun readVersion(ctx: Context, site: String, part: String, fallback: Int): Int {
        if (part != DOC) return fallback
        return File(PackStore.tmpDir(ctx), "$site.doc.v").takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull() ?: fallback
    }

    private fun copy(input: InputStream, out: File, append: Boolean, onBytes: (Long) -> Unit, stop: () -> Boolean) {
        input.use { inp ->
            FileOutputStream(out, append).use { o ->
                val buf = ByteArray(64 * 1024)
                while (!stop()) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    onBytes(n.toLong())
                }
            }
        }
    }

    private fun unpack(gz: File, to: File) {
        GZIPInputStream(gz.inputStream().buffered()).use { inp -> to.outputStream().use { inp.copyTo(it, 64 * 1024) } }
    }

    /** A rename inside the app's files replaces the target at once. */
    private fun move(from: File, to: File) {
        if (!from.renameTo(to)) {
            to.delete()
            if (!from.renameTo(to)) throw PackFail(false, "move ${to.name}")
        }
    }

    private fun open(ctx: Context, path: String): HttpURLConnection {
        val base = Api.base(ctx)
        if (base.isEmpty()) throw PackFail(true, "no server")
        val c = try {
            URL(base + path).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw PackFail(true, "open")
        }
        // nothing that names the phone or the person: no account, no id, only the app's name
        c.setRequestProperty("User-Agent", "SkiIn")
        c.connectTimeout = PackRules.CONNECT_MS
        c.readTimeout = PackRules.READ_MS
        c.useCaches = false
        return c
    }

    private fun gz(ctx: Context, site: String, part: String) = File(PackStore.tmpDir(ctx), "$site.$part.gz")

    private fun tag(ctx: Context, site: String, part: String) = File(PackStore.tmpDir(ctx), "$site.$part.etag")

    private const val DOC = "doc"
    private const val HEIGHTS = "heights"

    /** The heights of the level "קלה" (v2/server/skiin/maps.py, LIGHT_PART). */
    private const val HEIGHTS_LIGHT = "heights-light"
    private val PARTS = listOf(DOC, HEIGHTS, HEIGHTS_LIGHT)
}

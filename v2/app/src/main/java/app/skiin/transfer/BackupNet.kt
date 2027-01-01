package app.skiin.transfer

import android.content.Context
import app.skiin.core.transfer.ExportDay
import app.skiin.core.transfer.TransferRules
import app.skiin.net.Api
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.zip.GZIPInputStream

/** A day in the backup on the server, as `GET /v1/backup` lists it. */
data class BackedDay(val day: ExportDay, val bytes: Long)

/**
 * The backup of ski days on the Ski-In server (v2/server/README.md, "The user's own data"; skiin/mydata.py). It belongs
 * to the account: every call carries it. Blocking calls that throw [Api.Fail]; run them off the main thread.
 */
object BackupNet {
    fun list(ctx: Context): List<BackedDay> {
        val a = Api.call(ctx, "GET", "/v1/backup").optJSONArray("days") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val date = runCatching { LocalDate.parse(o.getString("date")) }.getOrNull() ?: return@mapNotNull null
            BackedDay(ExportDay(date, o.optString("site"), o.optLong("rec_ms")), o.optLong("bytes"))
        }
    }

    /** Sends one day's packed copy in parts; the server swaps it in when the last part is there. */
    fun put(ctx: Context, day: ExportDay, stamp: String, packed: ByteArray) {
        val size = TransferRules.BACKUP_PART_BYTES
        val parts = maxOf(1, (packed.size + size - 1) / size)
        val headers = mapOf(
            "X-Parts" to parts.toString(), "X-Version" to version(stamp, packed.size),
            "X-Site" to day.site, "X-Rec-Ms" to day.recordedMs.toString(),
        )
        for (i in 0 until parts) {
            val part = packed.copyOfRange(i * size, minOf(packed.size, (i + 1) * size))
            Api.upload(ctx, "/v1/backup/${day.date}/$i", part, "application/gzip", headers)
        }
    }

    /** The lines of a day in the backup; null when it is not there (any more). */
    fun get(ctx: Context, date: LocalDate): Sequence<String>? {
        val first = try {
            Api.download(ctx, "/v1/backup/$date/0")
        } catch (f: Api.Fail) {
            if (f.status == 404) return null
            throw f
        } ?: return null
        val parts = header(first.second, "X-Parts")?.toIntOrNull() ?: 1
        val all = ByteArrayOutputStream()
        all.write(first.first)
        for (i in 1 until parts) {
            val next = Api.download(ctx, "/v1/backup/$date/$i") ?: return null
            all.write(next.first)
        }
        val text = GZIPInputStream(ByteArrayInputStream(all.toByteArray())).bufferedReader(Charsets.UTF_8)
        return sequence { text.use { yieldAll(it.lineSequence()) } }
    }

    fun delete(ctx: Context, date: LocalDate) {
        Api.call(ctx, "DELETE", "/v1/backup/$date")
    }

    /** "מחק מהשרת": the whole backup. Returns how many days went. */
    fun deleteAll(ctx: Context): Int = Api.call(ctx, "DELETE", "/v1/backup").optInt("days")

    /** The copy's name for the server: two copies of one day differ in it, and nothing of the content shows. */
    private fun version(stamp: String, size: Int): String {
        val d = MessageDigest.getInstance("SHA-256").digest("$stamp|$size".toByteArray())
        return d.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun header(h: Map<String, String>, name: String): String? = h.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

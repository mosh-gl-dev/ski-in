package app.skiin.segments

import app.skiin.core.Rules
import java.io.File

/** What the server made of one segment. */
enum class SendResult {
    /** `{ok}`, or `{ok, dup}` for an id it already had: either way it is there. */
    SENT,
    /** `429 quota_full`: the site's day is full; the segment waits and goes later. */
    QUOTA,
    /** Any other refusal (`bad_segment`, `outside_site`, ...): sending it again cannot help, it is dropped. */
    REFUSED,
    /** No answer, or the server failed: tried again later. */
    OFFLINE,
}

/**
 * The phone's queue of anonymous segments (spec 12 "כשהשרת לא זמין", spec 10 rule 9): one small file per segment
 * in [dir], so it survives a restart of the app or the phone. A segment goes out at once; when it cannot, the
 * next try is after 30 s, then after twice as long each time, up to 15 minutes. A segment that waited 14 days
 * is dropped without being sent and without a word to the user. Its random id goes with it on every try, so
 * the server keeps it once ("dup").
 *
 * The file holds the request body and the times of the queue: when it was cut (kept on the phone only, never
 * sent), how many tries failed and when the next one is due. Not thread-safe: one caller at a time.
 */
class SegmentQueue(private val dir: File) {
    class Item(val id: String, val createdMs: Long, val failures: Int, val nextMs: Long, val body: String)

    fun add(id: String, body: String, nowMs: Long) = write(Item(id, nowMs, 0, nowMs, body))

    /** Every segment waiting, oldest first; files that cannot be read are dropped. */
    fun items(): List<Item> {
        val out = ArrayList<Item>()
        for (f in dir.listFiles { f -> f.name.endsWith(EXT) } ?: emptyArray()) {
            val item = read(f)
            if (item == null) f.delete() else out.add(item)
        }
        out.sortWith(compareBy({ it.createdMs }, { it.id }))
        return out
    }

    val size: Int get() = dir.listFiles { f -> f.name.endsWith(EXT) }?.size ?: 0

    /** Drops what waited [Rules.SEG_MAX_AGE_MS]; returns how many. */
    fun dropOld(nowMs: Long): Int {
        var n = 0
        for (i in items()) if (nowMs - i.createdMs >= Rules.SEG_MAX_AGE_MS) {
            remove(i.id); n++
        }
        return n
    }

    /** Everything goes (the switch "עזור לשפר את המפה" was turned off). */
    fun clear() {
        for (f in dir.listFiles { f -> f.name.endsWith(EXT) || f.name.endsWith(TMP) } ?: emptyArray()) f.delete()
    }

    fun remove(id: String) {
        File(dir, id + EXT).delete()
    }

    /** When the next try of anything is due; null when nothing waits. */
    fun nextDueMs(): Long? = items().minOfOrNull { it.nextMs }

    /**
     * Sends what is due, oldest first, through [post], and keeps the queue to what the answers say. Stops at the
     * first segment that could not go (no network, or the day is full), since the next ones would fare the same:
     * the whole queue then waits as long as that one (rule 9 has one queue with one wait, not a try a second for
     * each segment in turn). Returns how many reached the server.
     */
    fun send(nowMs: Long, post: (Item) -> SendResult): Int {
        dropOld(nowMs)
        var sent = 0
        val all = items()
        for (i in all) {
            if (i.nextMs > nowMs) continue
            when (post(i)) {
                SendResult.SENT -> {
                    remove(i.id); sent++
                }
                SendResult.REFUSED -> remove(i.id)
                SendResult.QUOTA -> {
                    holdAll(all, i, i.failures, nowMs + Rules.SEG_QUOTA_WAIT_MS)
                    return sent
                }
                SendResult.OFFLINE -> {
                    holdAll(all, i, i.failures + 1, nowMs + backoffMs(i.failures + 1))
                    return sent
                }
            }
        }
        return sent
    }

    /** [failed] waits until [untilMs] with [failures]; every other segment still in the queue waits at least as long. */
    private fun holdAll(all: List<Item>, failed: Item, failures: Int, untilMs: Long) {
        write(Item(failed.id, failed.createdMs, failures, untilMs, failed.body))
        for (o in all) {
            if (o.id == failed.id || o.nextMs >= untilMs || !File(dir, o.id + EXT).exists()) continue
            write(Item(o.id, o.createdMs, o.failures, untilMs, o.body))
        }
    }

    private fun write(i: Item) {
        dir.mkdirs()
        val tmp = File(dir, i.id + TMP)
        tmp.writeText("1 ${i.createdMs} ${i.failures} ${i.nextMs}\n${i.body}", Charsets.UTF_8)
        val f = File(dir, i.id + EXT)
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    private fun read(f: File): Item? = try {
        val text = f.readText(Charsets.UTF_8)
        val nl = text.indexOf('\n')
        val head = text.substring(0, nl).split(' ')
        if (head[0] != "1" || nl + 1 >= text.length) null
        else Item(f.name.removeSuffix(EXT), head[1].toLong(), head[2].toInt(), head[3].toLong(), text.substring(nl + 1))
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val EXT = ".seg"
        private const val TMP = ".tmp"

        /** Rule 9: after the n-th failure in a row, 30 s, 60 s, 2, 4, 8 minutes, then every 15 minutes. */
        fun backoffMs(failures: Int): Long {
            var d = Rules.SEG_RETRY_FIRST_MS
            repeat(maxOf(0, failures - 1)) { d = minOf(Rules.SEG_RETRY_MAX_MS, d * 2) }
            return minOf(Rules.SEG_RETRY_MAX_MS, d)
        }
    }
}

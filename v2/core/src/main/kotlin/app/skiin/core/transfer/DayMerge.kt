package app.skiin.core.transfer

import java.time.LocalDate

/** What happens to one incoming day (spec 10, rule 4). */
enum class Merge {
    /** Not on the phone: added ("נוספו"). */
    Add,
    /** On the phone, and the incoming copy holds at least 60 s more recording: it replaces it ("עודכנו"). */
    Replace,
    /** On the phone, and kept as it is ("כבר היו"). */
    Keep,
}

/** "נוספו N ימים, עודכנו K, M כבר היו": the one result of import, restore and sync. */
data class MergeCount(val added: Int = 0, val updated: Int = 0, val kept: Int = 0) {
    operator fun plus(m: Merge): MergeCount = when (m) {
        Merge.Add -> copy(added = added + 1)
        Merge.Replace -> copy(updated = updated + 1)
        Merge.Keep -> copy(kept = kept + 1)
    }

    operator fun plus(o: MergeCount) = MergeCount(added + o.added, updated + o.updated, kept + o.kept)

    /** Something changed on the phone, so holidays, statistics and records must be computed again before the result shows. */
    val changed: Boolean get() = added + updated > 0
}

/**
 * Spec 10, rule 4: a day is told by its date and site. A day the phone does not have is added; one it has is replaced
 * only by a copy whose recording time is longer by [TransferRules.REPLACE_LONGER_MS] or more; anything else keeps the
 * phone's copy. Days are never doubled and nothing is deleted.
 *
 * The phone files a recording by its own calendar day (one file a day), so the date here is the file's date; one
 * file never holds two sites in practice, so the site is compared only when both sides know it.
 */
object DayMerge {
    fun decide(local: ExportDay?, incoming: ExportDay): Merge = when {
        local == null -> Merge.Add
        local.site.isNotEmpty() && incoming.site.isNotEmpty() && local.site != incoming.site -> Merge.Keep
        incoming.recordedMs >= local.recordedMs + TransferRules.REPLACE_LONGER_MS -> Merge.Replace
        else -> Merge.Keep
    }
}

/** What a sync does: which days go up, which come down, which leave the backup. */
data class SyncPlan(
    /** Days of the phone that are not in the backup as they are now. Sent after [remove] was done. */
    val upload: List<LocalDate>,
    /** Days of the backup the phone lacks, or holds shorter by a minute or more, with what each will be. */
    val download: List<Pair<ExportDay, Merge>>,
    /** Days the user deleted on the phone that are still in the backup (spec 10, rule 13). */
    val remove: List<LocalDate>,
    /** Days of the backup that stay as they are on the phone ("כבר היו"). */
    val same: Int,
) {
    companion object {
        /**
         * [phone]: the days on the phone; [sent]: for each date, the stamp of the copy that was backed up from this
         * phone ([stamp] of the day now, when it did not change since); [server]: the days in the backup; [deleted]:
         * the dates the user deleted here; one of them that is on the phone again is both removed and sent, and
         * never comes down. A day that is on both sides and was not sent from here is left alone on
         * the server: it was backed up by an earlier phone of the account, and the merge rule decides which copy stays.
         */
        fun of(
            phone: List<ExportDay>, stamp: (LocalDate) -> String, sent: Map<LocalDate, String>,
            server: List<ExportDay>, deleted: Set<LocalDate>,
        ): SyncPlan {
            val mine = phone.associateBy { it.date }
            val theirs = server.associateBy { it.date }
            val upload = phone.filter { d ->
                val s = theirs[d.date]
                val was = sent[d.date]
                when {
                    // Deleted here, and on the phone again since (an import of an old file, a new recording on
                    // that date): the copy in the backup is the deleted one and leaves ([remove], which the sync
                    // does first), and the day as it is now goes up in the same sync. Left out, the sync would
                    // end well with this day in no backup at all.
                    d.date in deleted -> true
                    s == null -> true
                    was == stamp(d.date) -> false
                    // a copy in the backup longer by a minute is not overwritten by a shorter one: it comes down instead
                    DayMerge.decide(d, s) == Merge.Replace -> false
                    // changed here since it was sent from here
                    was != null -> true
                    // backed up by another phone of the account: replaced only by a copy longer by a minute
                    else -> DayMerge.decide(s, d) == Merge.Replace
                }
            }.map { it.date }.sorted()
            val download = ArrayList<Pair<ExportDay, Merge>>()
            var same = 0
            for (s in server.sortedBy { it.date }) {
                if (s.date in deleted) continue
                when (val m = DayMerge.decide(mine[s.date], s)) {
                    Merge.Keep -> same++
                    else -> download.add(s to m)
                }
            }
            val remove = deleted.filter { it in theirs }.sorted()
            return SyncPlan(upload, download, remove, same)
        }
    }
}

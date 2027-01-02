package app.skiin.account

import java.io.File

/**
 * What "מחק הכול" removes from the phone besides the recordings and the settings (spec 11: everything of the person).
 * Plain names and files, so a test can show what goes and what stays. The downloaded maps (packs, maps, the pack
 * index) and the anonymous segments queue are not here: they are nobody's.
 */
object WipeList {
    /**
     * Folders under the app's files: the trip plans, the community queue with its "sent" mark and the copies of the
     * site pages, the weather kept for the sites the person looked at, the walkie message that waits, and the
     * personal map edits.
     */
    val FILE_DIRS = listOf("plans", "community", "weather", "walkie", "edits")

    /** Folders under the app's cache: the group's last voice message. */
    val CACHE_DIRS = listOf("walkie", "edit_photo", "site_photos")

    /**
     * Settings files other than "skiin" and "skiin.transfer": the recording's memory of sites, the walkie, the
     * daily presence id, the mark of the notification switches (it names the account), and what the move between
     * phones keeps (app.skiin.handover): the key a transfer code was shown with, a claim that waits for its answer,
     * a link that waits for the first run, and the notices.
     */
    val PREFS = listOf("skiin.rec", "skiin.walkie", "skiin.presence", "skiin.notes.sync", "skiin.move", "skiin.terms.sync")

    /** Deletes the folders; false when one of them could not be deleted whole. */
    fun files(filesDir: File, cacheDir: File?): Boolean {
        var ok = true
        for (name in FILE_DIRS) if (!File(filesDir, name).deleteRecursively()) ok = false
        if (cacheDir != null) for (name in CACHE_DIRS) if (!File(cacheDir, name).deleteRecursively()) ok = false
        return ok
    }
}

/** An account whose deletion the server has not taken yet: the server it is on and its key. */
data class OldAccount(val base: String, val token: String)

/**
 * The deletions that wait for signal, as one text: a line "server<TAB>key" for each. More than one can wait: a person
 * may delete, start again and delete again before the phone has signal.
 */
object PendingDeletes {
    fun encode(list: List<OldAccount>): String = list.distinct().joinToString("\n") { it.base + "\t" + it.token }

    fun decode(text: String?): List<OldAccount> = (text ?: "").lineSequence().mapNotNull { line ->
        val tab = line.indexOf('\t')
        if (tab <= 0 || tab == line.length - 1) null else OldAccount(line.substring(0, tab), line.substring(tab + 1))
    }.distinct().toList()

    /**
     * Is the account gone after this answer to `DELETE /v1/me`: the server deleted it now, or no longer knows its
     * key (401, 404). Anything else (no answer is 0, a server failure) keeps the request for the next start.
     */
    fun gone(status: Int): Boolean = status in 200..299 || status == 401 || status == 404
}

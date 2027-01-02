package app.skiin.planner

import android.content.Context
import app.skiin.core.planner.PlanMerge
import app.skiin.core.planner.PlanShelf
import app.skiin.core.planner.PlanText
import app.skiin.core.planner.SavedPlan
import java.io.File

/**
 * The planner's plans on the phone (spec 07, "בטלפון: הטיוטה הנוכחית (נשמרת בכל שינוי), התוכניות השמורות"), in the
 * small text format of [PlanText] (JSON is for maps and server bodies only): `plans/draft.plan` and one
 * `plans/saved/<site>_<from>.plan` a saved plan. Blocking calls, all small files.
 */
object PlannerStore {
    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "plans").also { it.mkdirs() }
    private fun savedDir(ctx: Context) = File(dir(ctx), "saved").also { it.mkdirs() }

    /** The last plan edited, or null the first time. */
    fun draft(ctx: Context): SavedPlan? = runCatching { File(dir(ctx), "draft.plan").takeIf { it.isFile }?.readText()?.let(PlanText::read) }.getOrNull()

    fun keepDraft(ctx: Context, p: SavedPlan) {
        runCatching { File(dir(ctx), "draft.plan").writeText(PlanText.write(p)) }
    }

    /** The saved plans, newest first. */
    fun saved(ctx: Context): List<SavedPlan> =
        savedDir(ctx).listFiles { f -> f.name.endsWith(".plan") }.orEmpty()
            .mapNotNull { f -> runCatching { PlanText.read(f.readText()) }.getOrNull() }
            .sortedByDescending { it.savedMs }

    /** The saved plan kept under [key] ([app.skiin.core.planner.Trip.saveKey]), or null. */
    fun byKey(ctx: Context, key: String): SavedPlan? = saved(ctx).firstOrNull { it.trip.saveKey == key }

    /**
     * Saves [p] by the shelf's rules: the same site and first day replaced, the oldest dropped when there are 10.
     * One save at a time: a second one running beside it would delete the file the first just wrote. The server is
     * told of both later ([PlanSync]): the plan saved, and the one that left the shelf.
     */
    @Synchronized
    fun save(ctx: Context, p: SavedPlan): List<SavedPlan> {
        val before = saved(ctx)
        val after = PlanShelf.save(before, p)
        keepOnly(ctx, after)
        p.trip.saveKey?.let { File(savedDir(ctx), "${safe(it)}.plan").writeText(PlanText.write(p)) }
        PlanSync.note(ctx, put = listOfNotNull(p.trip.saveKey), delete = gone(before, after))
        return after
    }

    /** Deletes the saved plan of [key] from the phone; the server is told later ([PlanSync]). The shelf after it. */
    @Synchronized
    fun delete(ctx: Context, key: String): List<SavedPlan> {
        val before = saved(ctx)
        val after = before.filter { it.trip.saveKey != key }
        keepOnly(ctx, after)
        PlanSync.note(ctx, put = emptyList(), delete = gone(before, after))
        return after
    }

    /**
     * The plans the account has on the [server] come to the shelf by [PlanMerge]: a plan this phone saved later
     * than the server's copy stays as it is. True when the shelf changed.
     *
     * [adopt]: what waits in the queue was written for another account than the one of [server] (a move to this
     * phone, or an account made after plans were saved without one). Those waiting saves and deletions are not
     * that account's: the deletions do not hold its plans back, and the queue is left with what this merge asks
     * for only (a plan saved here later than the account's copy is among it).
     */
    @Synchronized
    fun merge(ctx: Context, server: List<SavedPlan>, adopt: Boolean = false): Boolean {
        val before = saved(ctx)
        val m = PlanMerge.merge(before, server, if (adopt) emptySet() else PlanSync.deleting(ctx))
        keepOnly(ctx, m.shelf)
        for (p in m.shelf) {
            if (before.any { it === p }) continue
            p.trip.saveKey?.let { File(savedDir(ctx), "${safe(it)}.plan").writeText(PlanText.write(p)) }
        }
        PlanSync.note(ctx, put = m.put, delete = m.delete, fresh = adopt)
        return m.shelf.map { it.trip.saveKey to it.savedMs } != before.map { it.trip.saveKey to it.savedMs }
    }

    /** The files of plans that are not in [shelf] go. */
    private fun keepOnly(ctx: Context, shelf: List<SavedPlan>) {
        val keep = shelf.mapNotNull { it.trip.saveKey?.let(::safe) }.toSet()
        for (f in savedDir(ctx).listFiles { f -> f.name.endsWith(".plan") }.orEmpty()) {
            if (f.name.removeSuffix(".plan") !in keep) f.delete()
        }
    }

    private fun gone(before: List<SavedPlan>, after: List<SavedPlan>): List<String> {
        val left = after.mapNotNull { it.trip.saveKey }.toSet()
        return before.mapNotNull { it.trip.saveKey }.filter { it !in left }
    }

    /** A file name from a key: the site id and a date, nothing else is let through. */
    private fun safe(key: String) = key.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
}

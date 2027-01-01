package app.skiin.planner

import android.content.Context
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

    /**
     * Saves [p] by the shelf's rules: the same site and first day replaced, the oldest dropped when there are 10.
     * One save at a time: a second one running beside it would delete the file the first just wrote.
     */
    @Synchronized
    fun save(ctx: Context, p: SavedPlan): List<SavedPlan> {
        val after = PlanShelf.save(saved(ctx), p)
        val keep = after.mapNotNull { it.trip.saveKey?.let(::safe) }.toSet()
        for (f in savedDir(ctx).listFiles { f -> f.name.endsWith(".plan") }.orEmpty()) {
            if (f.name.removeSuffix(".plan") !in keep) f.delete()
        }
        p.trip.saveKey?.let { File(savedDir(ctx), "${safe(it)}.plan").writeText(PlanText.write(p)) }
        return after
    }

    /** A file name from a key: the site id and a date, nothing else is let through. */
    private fun safe(key: String) = key.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
}

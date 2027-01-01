package app.skiin.map.edit

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import app.skiin.core.sitedoc.ops.DocCtx
import app.skiin.core.sitedoc.ops.DocHeights
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.edit.EditClient
import app.skiin.core.sitedoc.ops.edit.PersonalLayer
import app.skiin.core.sitedoc.ops.renderText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import app.skiin.core.sitedoc.ops.edit.EditConst as CoreConst

/**
 * Keeps one [EditMicModel] per site for as long as the activity lives (through rotation, and while the user is on
 * another screen of the shell), so a proposal, a request in flight, the undo window or a question card are not lost
 * on recreation, and coming back to the map does not hand the same doc over again.
 */
class EditMicStore : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val models = HashMap<String, EditMicModel>()

    fun model(site: String, context: Context): EditMicModel =
        models.getOrPut(site) { EditMicModel(site, AndroidEditFiles(context), EditTransports.client(context), scope) }

    override fun onCleared() {
        scope.cancel()
    }

    companion object {
        /** The activity's store, or null when [context] has no activity (a preview). */
        fun of(context: Context): EditMicStore? {
            var c: Context? = context
            while (c != null && c !is ComponentActivity) c = (c as? ContextWrapper)?.baseContext
            val a = c as? ComponentActivity ?: return null
            return ViewModelProvider(a)[EditMicStore::class.java]
        }
    }
}

/**
 * The personal edits for the code that loads the map (MapStore), so they are part of the doc wherever it is shown
 * (the plan and day screens too) and no load can draw the plain doc over them:
 *
 *     val text = <the doc text MapStore read>
 *     val shown = EditFold.apply(context, site, text) ?: text     // then SiteDocParser.parse(shown), as now
 *
 * Blocking (call it where MapStore.load runs, off the main thread). Null when this phone has no personal edits for
 * [site], or when the edit rules are missing or the doc text is not JSON (then show the doc as it is).
 */
object EditFold {
    @Volatile private var engine: DocOps? = null
    private val heightsBySite = HashMap<String, DocHeights?>()

    // with the stamp: a pack that comes later brings its heights, and "no heights" must not be remembered for the site
    private fun heightsKey(files: EditFiles, site: String) = site + "|" + files.shippedStamp(site)

    fun apply(context: Context, site: String, baseDocText: String): String? = apply(AndroidEditFiles(context), site, baseDocText)

    fun apply(files: EditFiles, site: String, baseDocText: String): String? = try {
        val file = EditSetup.personalFile(files, site)
        if (!file.isFile) null else {
            val layer = PersonalLayer(file, site)
            if (layer.batches().isEmpty()) null else {
                val ops = engine ?: (EditSetup.engine(files) as? EngineSetup.Ready)?.ops?.also { engine = it }
                if (ops == null) null else {
                    val h = heightsKey(files, site).let { k -> synchronized(heightsBySite) { heightsBySite.getOrPut(k) { EditSetup.heights(files, site) } } }
                    val base = DocJson.parseObj(baseDocText)
                    renderText(layer.fold(ops, base, DocCtx(CoreConst.SPAN_M_DEFAULT, heights = h)).first)
                }
            }
        }
    } catch (_: Exception) {
        null
    }
}

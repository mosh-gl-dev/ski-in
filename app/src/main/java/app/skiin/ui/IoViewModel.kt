package app.skiin.ui

import android.app.Application
import android.net.Uri
import android.text.format.Formatter
import androidx.lifecycle.AndroidViewModel
import app.skiin.R
import app.skiin.io.CsvExporter
import app.skiin.io.CsvImporter
import app.skiin.io.IoProgress
import app.skiin.viewer.DemoData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Runs the long jobs of the main screen (export, import, demo data) on one worker thread and keeps
 * their state across activity recreation (rotation). The activity only renders [state].
 *
 * Cancel = interrupt the worker; CsvExporter / CsvImporter stop at the next batch boundary and leave
 * the DB / file system consistent.
 */
class IoViewModel(app: Application) : AndroidViewModel(app) {

    enum class ExportTarget { SHARE, DOWNLOADS }

    sealed class State {
        object Idle : State()

        /** @param total <= 0 = indeterminate */
        data class Running(
            val title: String,
            val detail: String,
            val done: Long,
            val total: Long,
            val cancellable: Boolean,
        ) : State()

        /** Export finished and the file must be handed to the share sheet (one-shot). */
        class ShareReady(val file: File, val summary: String) : State()

        /** A result the user has to acknowledge (one-shot). */
        class Message(val title: String, val text: String) : State()
    }

    private val executor: ExecutorService =
        Executors.newSingleThreadExecutor { r -> Thread(r, "skiin-ui-io").apply { isDaemon = true } }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> get() = _state

    private val lock = Any()
    private var future: Future<*>? = null

    /** Incremented for every job and on cancel; results of an outdated job are dropped. */
    private var generation = 0

    val isBusy: Boolean get() = _state.value is State.Running

    private fun str(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private fun launch(initial: State.Running, job: (gen: Int) -> State) {
        synchronized(lock) {
            if (_state.value is State.Running) return
            val gen = ++generation
            _state.value = initial
            try {
                future = executor.submit {
                    val result = try {
                        job(gen)
                    } catch (t: Throwable) {
                        State.Message(str(R.string.io_error_title), "${t.javaClass.simpleName}: ${t.message ?: ""}")
                    }
                    synchronized(lock) {
                        if (gen == generation) _state.value = result
                    }
                }
            } catch (t: Throwable) {
                _state.value = State.Message(str(R.string.io_error_title), t.toString())
            }
        }
    }

    private fun progress(gen: Int, base: State.Running, detail: (done: Long, total: Long) -> String) =
        IoProgress { done, total ->
            synchronized(lock) {
                if (gen == generation && _state.value is State.Running) {
                    _state.value = base.copy(detail = detail(done, total), done = done, total = total)
                }
            }
        }

    // ------------------------------------------------------------------ jobs

    fun export(target: ExportTarget) {
        val app = getApplication<Application>()
        val base = State.Running(str(R.string.io_exporting), "", 0, -1, true)
        launch(base) { gen ->
            val res = CsvExporter.exportToCache(app, progress(gen, base) { done, total ->
                if (total > 0) str(R.string.io_progress_of, done, total) else str(R.string.io_progress_count, done)
            })
            val file = res.file
            if (res.error == CsvExporter.ERROR_CANCELLED) return@launch State.Idle
            if (!res.ok || file == null) {
                return@launch State.Message(str(R.string.io_export_failed_title), res.error ?: "")
            }
            val summary = str(
                R.string.io_export_summary,
                res.points, res.events, Formatter.formatShortFileSize(app, res.bytes),
            )
            if (target == ExportTarget.SHARE) return@launch State.ShareReady(file, summary)
            val uri = CsvExporter.saveToDownloads(app, file)
            if (uri == null) {
                State.Message(str(R.string.io_export_failed_title), str(R.string.io_export_save_failed))
            } else {
                State.Message(
                    str(R.string.io_export_done_title),
                    str(R.string.io_export_saved, file.name) + "\n\n" + summary,
                )
            }
        }
    }

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val app = getApplication<Application>()
        val base = State.Running(str(R.string.io_importing), "", 0, -1, true)
        launch(base) { gen ->
            var sum = CsvImporter.Summary()
            val errors = StringBuilder()
            var cancelled = false
            for ((index, uri) in uris.withIndex()) {
                val prefix = str(R.string.io_import_file, index + 1, uris.size)
                val s = CsvImporter.importUri(app, uri, progress(gen, base) { done, _ ->
                    prefix + "\n" + str(R.string.io_progress_lines, done)
                })
                // Summary.plus keeps only the first error; collect them all for the report.
                sum = (sum + s).copy(error = null)
                if (s.error == CsvImporter.ERROR_CANCELLED) {
                    cancelled = true
                    break
                }
                if (s.error != null) {
                    val reason = if (s.error == CsvImporter.ERROR_NOT_SKIIN) str(R.string.io_import_not_skiin) else (s.error ?: "")
                    errors.append('\n').append(str(R.string.io_import_file_error, index + 1, reason))
                }
            }
            val text = StringBuilder()
            if (cancelled) text.append(str(R.string.io_cancelled)).append("\n\n")
            text.append(
                str(
                    R.string.io_import_summary,
                    uris.size, sum.inserted, sum.duplicates, sum.badLines, sum.events, sum.devices, sum.mapEdits,
                )
            )
            if (errors.isNotEmpty()) text.append('\n').append(errors)
            State.Message(str(R.string.io_import_done_title), text.toString())
        }
    }

    fun demoGenerate() {
        val app = getApplication<Application>()
        launch(State.Running(str(R.string.dbg_demo_generating), "", 0, -1, false)) {
            val n = DemoData.generate(app)
            State.Message(str(R.string.dbg_demo_title), str(R.string.dbg_demo_generated, n))
        }
    }

    fun demoDelete() {
        val app = getApplication<Application>()
        launch(State.Running(str(R.string.dbg_demo_deleting), "", 0, -1, false)) {
            val n = DemoData.delete(app)
            State.Message(str(R.string.dbg_demo_title), str(R.string.dbg_demo_deleted, n))
        }
    }

    // ------------------------------------------------------------------ control

    /** Cancels the running (cancellable) job. */
    fun cancel() {
        synchronized(lock) {
            val s = _state.value
            if (s is State.Running && s.cancellable) {
                generation++
                future?.cancel(true)
                _state.value = State.Idle
            }
        }
    }

    /** The activity has shown a one-shot state. */
    fun consume(shown: State) {
        synchronized(lock) {
            if (_state.value === shown) _state.value = State.Idle
        }
    }

    override fun onCleared() {
        // The screen went away (Back on the main screen): do NOT abort a running import / export half
        // way - let it finish in the background (it only needs the application context); only its
        // summary dialog is lost. shutdown() lets the queued job complete and then ends the thread.
        synchronized(lock) {
            generation++
        }
        try {
            executor.shutdown()
        } catch (_: Throwable) {
        }
    }
}

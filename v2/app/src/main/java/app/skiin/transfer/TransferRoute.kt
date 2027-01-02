package app.skiin.transfer

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.BuildConfig
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.transfer.SkiinFile
import java.time.LocalDate

/**
 * "ייצוא, ייבוא, גיבוי ושחזור" with the flows behind it. [start] is the settings row the user came from: that flow
 * begins at once, once (export opens its privacy warning, import the file picker). The export file is saved where the
 * user picks in Android's save dialog (the Storage Access Framework); the app never sends it anywhere by itself.
 * [onIdentify] opens "העברה מטלפון ישן" when "שחזור מגיבוי" finds that the account on the phone is new and has no
 * backup (spec 10, rule 4); without it "החשבון שלי" opens, where that row is.
 */
@Composable
fun TransferRoute(
    start: Flow?, onBack: () -> Unit, onAccount: () -> Unit, onFirstApp: () -> Unit, onIdentify: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val t by TransferModel.state.collectAsStateWithLifecycle()
    val autoBackup = remember { Prefs(ctx).autoBackup }
    val facts = rememberBackupFacts(autoBackup)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(MIME)) { uri ->
        if (uri != null) TransferModel.export(ctx, uri)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // another flow still runs (the picker was opened before it began, or from the settings row): the file was
        // not looked at, and that is said instead of leaving the user waiting for a question that never comes
        if (uri != null && !TransferModel.pickedForImport(ctx, uri)) {
            Toast.makeText(ctx, R.string.tr_import_busy, Toast.LENGTH_LONG).show()
        }
    }
    // "שחזור מגיבוי" was started on this visit of the screen and its answer did not come yet. The flows outlive the
    // screen: an answer that comes after the screen was closed stays in the model, and the next visit, for any
    // action, must not be sent to the identification by it.
    var restoreAsked by rememberSaveable { mutableStateOf(false) }
    val checkRestore: () -> Unit = {
        restoreAsked = true
        TransferModel.checkRestore(ctx)
    }
    val identify = t.ask == Ask.Identify
    LaunchedEffect(identify) {
        if (identify) {
            // answered by leaving: back here, the screen does not send the person away a second time by itself
            TransferModel.dismiss()
            if (RestoreRules.leavesToIdentify(restoreAsked)) {
                restoreAsked = false
                (onIdentify ?: onAccount)()
            }
        }
    }
    var started by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (started) return@LaunchedEffect
        started = true
        when (start) {
            Flow.Import -> pick.launch(arrayOf("*/*"))
            Flow.Restore -> checkRestore()
            Flow.Sync -> TransferModel.sync(ctx)
            Flow.BackupNow -> TransferModel.backupNow(ctx)
            // export waits for the answer to its privacy warning
            Flow.Export, null -> {}
        }
    }
    TransferScreen(
        t, facts,
        TransferActions(
            back = onBack,
            sync = { TransferModel.sync(ctx) },
            export = { save.launch(SkiinFile.fileName(LocalDate.now())) },
            // any type: Android does not know ".skiin", and the file is checked by its content
            import = { pick.launch(arrayOf("*/*")) },
            restore = checkRestore,
            backupCell = { TransferModel.backupNow(ctx) },
            stop = { TransferModel.stop() },
            dismiss = { TransferModel.dismiss() },
            importGo = { (t.ask as? Ask.Import)?.let { TransferModel.import(ctx, it.uri) } },
            restoreGo = { TransferModel.restore(ctx) },
            cellular = { TransferModel.cellular(ctx, it) },
            account = onAccount,
            firstApp = if (BuildConfig.DEBUG) onFirstApp else null,
        ),
        exportWarn = start == Flow.Export && !started,
    )
}

/** Not in the spec: what the save dialog is told the file is; ".skiin" has no registered type. */
private const val MIME = "application/octet-stream"

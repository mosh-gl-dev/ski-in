package app.skiin.transfer

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.core.transfer.TransferRules
import app.skiin.ui.HistoryHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the backup group of the settings and the transfer screen say of the backup (spec 11, "מצבים ותנאים"). */
data class BackupFacts(
    /** "גובה לאחרונה: היום 18:40 · 14 ימי גלישה", "עוד לא גובה", or "הגיבוי כבוי ...". */
    val status: String = "",
    /** "N ימים עוד לא גובו. התחבר ל-Wi-Fi": after 3 days without Wi-Fi with days not backed up; null otherwise. */
    val warn: String? = null,
    /** The phone has ski days ("ייצוא" is grey without them). */
    val hasSkiDays: Boolean = false,
)

/** Days whose file changed since it was backed up from here, or that never were. */
private fun unbacked(ctx: Context, dates: List<LocalDate>): Int {
    val days = PhoneDays(ctx)
    val sent = TransferPrefs(ctx).sent
    return dates.count { sent[it] != days.stamp(it) }
}

/** The backup facts, read again whenever the processed days or a flow change. */
@Composable
fun rememberBackupFacts(autoBackup: Boolean): BackupFacts {
    val ctx = LocalContext.current
    val store = remember { HistoryHub.store(ctx) }
    val h by store.state.collectAsStateWithLifecycle()
    val t by TransferModel.state.collectAsStateWithLifecycle()
    val ski = h.days.filter { it.skiDay }.map { it.date }
    var open by remember { mutableStateOf(0) }
    LaunchedEffect(ski, t.busy) { open = withContext(Dispatchers.IO) { unbacked(ctx, ski) } }
    val prefs = remember { TransferPrefs(ctx) }
    val now = System.currentTimeMillis()
    val last = prefs.lastBackupMs
    val status = when {
        !autoBackup -> stringResource(R.string.tr_backup_off)
        last == 0L -> stringResource(R.string.tr_backup_never)
        else -> stringResource(R.string.tr_backup_last, whenText(last), prefs.backedDays)
    }
    val wifiGone = prefs.lastWifiMs > 0 && now - prefs.lastWifiMs > TransferRules.NO_WIFI_WARN_MS
    val warn = if (autoBackup && wifiGone && open > 0) pluralStringResource(R.plurals.tr_unbacked, open, open) else null
    return BackupFacts(status, warn, ski.isNotEmpty())
}

/** "היום 18:40", or the date and the hour of another day, by the phone's clock. */
@Composable
private fun whenText(ms: Long): String {
    val t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val hm = t.format(DateTimeFormatter.ofPattern("HH:mm"))
    return if (t.toLocalDate() == LocalDate.now()) stringResource(R.string.tr_today_at, hm)
    else stringResource(R.string.tr_at, t.format(DateTimeFormatter.ofPattern("d.M.yyyy HH:mm")))
}

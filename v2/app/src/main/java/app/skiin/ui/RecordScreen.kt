package app.skiin.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.core.rec.MinuteRow
import app.skiin.core.units.Shown
import app.skiin.core.units.UnitName
import app.skiin.core.units.UnitRules
import app.skiin.core.units.UnitSystem
import app.skiin.core.units.Units
import app.skiin.rec.PhoneState
import app.skiin.rec.RecState
import app.skiin.rec.RecordingService
import app.skiin.settings.rememberUnitText
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The recording test screen: start and stop, what stands in the recording's way right now, and
 * minute by minute how many usable positions arrived with the screen on, off and in deep doze.
 */
@Composable
fun RecordScreen() {
    val context = LocalContext.current
    val status by RecState.status.collectAsStateWithLifecycle()
    var phone by remember { mutableStateOf(PhoneState.read(context)) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var denied by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            phone = PhoneState.read(context)
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            denied = false
            RecordingService.start(context)
        } else denied = true
    }
    val clock = remember { SimpleDateFormat("HH:mm", Locale.US) }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.rec_title), color = Ink.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                if (status.running) stringResource(R.string.rec_on, clock.format(Date(status.startedMs)))
                else stringResource(R.string.rec_off),
                color = if (status.running) Ink.Good else Ink.Dim, fontSize = 15.sp,
            )
        }
        item {
            Button(
                onClick = {
                    if (status.running) RecordingService.stop(context)
                    else if (hasFineLocation(context)) RecordingService.start(context)
                    else ask.launch(wanted())
                },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (status.running) Ink.Surface else Ink.Primary,
                    contentColor = if (status.running) Ink.Text else Ink.Bg,
                ),
            ) {
                Text(
                    stringResource(if (status.running) R.string.rec_stop else R.string.rec_start),
                    fontSize = 18.sp, fontWeight = FontWeight.Bold,
                )
            }
            if (denied) Text(stringResource(R.string.rec_need_location), color = Ink.Bad, fontSize = 14.sp)
        }
        if (!phone.locationOn) item {
            Warning(stringResource(R.string.warn_location_off), stringResource(R.string.warn_location_off_btn)) {
                open(context, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
        }
        if (phone.powerSave) item {
            Warning(stringResource(R.string.warn_power_save), stringResource(R.string.warn_power_save_btn)) {
                open(context, Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
            }
        }
        if (!phone.batteryExempt) item {
            Warning(stringResource(R.string.warn_battery_opt), stringResource(R.string.warn_battery_opt_btn)) {
                askExemption(context)
            }
        }
        if (status.running) item {
            Panel {
                val f = status.lastFix
                // in the chosen units ("יחידות", spec 11); a fix that reports no accuracy keeps its "?"
                val units = rememberUnitText()
                Text(
                    if (f == null) stringResource(R.string.rec_no_fix)
                    else stringResource(
                        R.string.rec_last_fix_u, age(now - f.timeMs), fixAccuracy(f.hAcc, units.sys)?.let { units.text(it) } ?: "?",
                    ),
                    color = if (f != null && f.usable && now - f.timeMs < 10_000) Ink.Good else Ink.Amber, fontSize = 15.sp,
                )
                Text(stringResource(R.string.rec_sats, status.satsUsed, status.satsSeen), color = Ink.Text, fontSize = 15.sp)
                Text(
                    if (!status.hasBarometer) stringResource(R.string.rec_no_baro)
                    else stringResource(R.string.rec_baro, status.pressureHpa?.let { "%.1f".format(Locale.US, it) } ?: "…"),
                    color = Ink.Text, fontSize = 15.sp,
                )
                if (status.file.isNotEmpty()) Text(stringResource(R.string.rec_file, status.file), color = Ink.Dim, fontSize = 13.sp)
            }
        }
        val done = status.minutes.drop(1) // the running minute is not judged
        if (done.isNotEmpty()) item {
            Panel {
                Text(stringResource(R.string.rec_target), color = Ink.Dim, fontSize = 13.sp)
                val off = done.filter { it.screenOffSec >= 50 }
                val on = done.filter { it.screenOffSec <= 10 }
                val doze = done.filter { it.dozeSec >= 50 }
                if (on.isNotEmpty()) Summary(stringResource(R.string.rec_summary_on, on.size, share(on)), share(on))
                if (off.isNotEmpty()) Summary(stringResource(R.string.rec_summary_off, off.size, share(off)), share(off))
                if (doze.isNotEmpty()) Summary(stringResource(R.string.rec_summary_doze, doze.size, share(doze)), share(doze))
            }
        }
        if (status.minutes.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Cell(stringResource(R.string.col_time), 1.1f, Ink.Dim)
                    Cell(stringResource(R.string.col_points), 1f, Ink.Dim)
                    Cell(stringResource(R.string.col_usable), 1f, Ink.Dim)
                    Cell(stringResource(R.string.col_windows), 1f, Ink.Dim)
                    Cell(stringResource(R.string.col_state), 2.2f, Ink.Dim)
                }
            }
            items(status.minutes, key = { it.startMs }) { m ->
                Row(Modifier.fillMaxWidth()) {
                    Cell(clock.format(Date(m.startMs)), 1.1f, Ink.Text)
                    Cell(m.points.toString(), 1f, Ink.Text)
                    Cell(m.usable.toString(), 1f, Ink.Text)
                    Cell("${m.windows}/${m.windowsTotal}", 1f, if (m.onTarget) Ink.Good else Ink.Bad)
                    Cell(stateWords(m), 2.2f, Ink.Dim)
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun stateWords(m: MinuteRow): String {
    val parts = ArrayList<String>(3)
    parts.add(stringResource(if (m.screenOffSec >= 30) R.string.state_screen_off else R.string.state_screen_on))
    if (m.dozeSec >= 30) parts.add(stringResource(R.string.state_doze))
    if (m.powerSave) parts.add(stringResource(R.string.state_saver))
    return parts.joinToString(" · ")
}

private fun share(rows: List<MinuteRow>): Int {
    val total = rows.sumOf { it.windowsTotal }
    return if (total == 0) 0 else rows.sumOf { it.windows } * 100 / total
}

@Composable
private fun Summary(text: String, percent: Int) {
    Text(text, color = if (percent >= 90) Ink.Good else Ink.Bad, fontSize = 15.sp, fontWeight = FontWeight.Medium)
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ink.Surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
}

@Composable
private fun Warning(text: String, action: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ink.AmberSoft).padding(start = 14.dp, end = 14.dp, top = 12.dp),
    ) {
        Text(text, color = Ink.Amber, fontSize = 15.sp)
        TextButton(onClick = onClick) { Text(action, color = Ink.Primary, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Cell(text: String, weight: Float, color: Color) {
    Text(text, Modifier.weight(weight).padding(vertical = 3.dp), color = color, fontSize = 13.sp, textAlign = TextAlign.Start, maxLines = 1)
}

@Composable
private fun age(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0).toInt()
    return if (s < 60) stringResource(R.string.age_seconds, s) else stringResource(R.string.age_minutes, s / 60)
}

private fun hasFineLocation(c: Context) =
    ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun wanted(): Array<String> {
    val list = arrayListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
    return list.toTypedArray()
}

@SuppressLint("BatteryLife")
private fun askExemption(c: Context) {
    open(c, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.packageName)))
}

private fun open(c: Context, intent: Intent) {
    try {
        c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Throwable) {
        try { c.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) {}
    }
}

/**
 * The accuracy of a fix in the chosen units; null when the fix reports none. Metric: whole metres, as before.
 * Imperial: feet rounded to 10, the finest rounding rule 15 has; its 50 feet of a short distance would hide the 25 m
 * line of a usable fix, which is what this line is read for. Ten feet still round a fix better than 5 feet (1.5 m,
 * which a dual-frequency phone reports) down to "0 רגל", so such a fix is written as one step, "10 רגל": no fix is
 * exact, and metric writes "1 מ׳" for it.
 */
internal fun fixAccuracy(hAcc: Float?, sys: UnitSystem): Shown? = hAcc?.let {
    val shown = Units.height(it.toDouble(), sys)
    if (sys == UnitSystem.Imperial && it > 0f && shown.number == "0") Shown(UnitRules.HEIGHT_FT_STEP.toString(), UnitName.Ft) else shown
}

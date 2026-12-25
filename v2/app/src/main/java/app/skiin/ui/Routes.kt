package app.skiin.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.BuildConfig
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.home.DevSwitches
import app.skiin.home.HomeActions
import app.skiin.home.HomeAwayScreen
import app.skiin.home.HomeData
import app.skiin.home.HomePreview
import app.skiin.home.HomeResortScreen
import app.skiin.home.MoreActions
import app.skiin.home.MoreScreen
import app.skiin.home.RecLine
import app.skiin.onboard.Perm
import app.skiin.onboard.PermAndroid
import app.skiin.rec.PhoneState
import app.skiin.rec.RecState
import app.skiin.rec.RecordingService
import app.skiin.settings.RecRow
import app.skiin.settings.SettingsActions
import app.skiin.settings.SettingsFacts
import app.skiin.settings.SettingsScreen
import app.skiin.settings.SettingsValues
import kotlinx.coroutines.delay

// The routes join a screen to what stands behind it: saved settings, the recording service, Android.
// The screens themselves know none of these, which is also what lets them be drawn to a picture on the PC.

private fun open(c: Context, intent: Intent) {
    try {
        c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Throwable) {
        try { c.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) {}
    }
}

/** What the phone and Android say right now, read again every [Rules.PHONE_STATE_REFRESH_MS] and on every return. */
private class Live(val phone: PhoneState, val granted: Set<Perm>)

@Composable
private fun rememberLive(): Live {
    val context = LocalContext.current
    var live by remember { mutableStateOf(Live(PhoneState.read(context), PermAndroid.granted(context))) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(Rules.PHONE_STATE_REFRESH_MS)
            live = Live(PhoneState.read(context), PermAndroid.granted(context))
        }
    }
    LifecycleResumeEffect(Unit) {
        live = Live(PhoneState.read(context), PermAndroid.granted(context))
        onPauseOrDispose { }
    }
    return live
}

/** The made-up group, day and holiday, until the real ones exist (home/PreviewData.kt). */
private fun homeData(prefs: Prefs): HomeData {
    val data = if (prefs.devSampleData) HomePreview.designed else HomePreview.empty
    return if (prefs.lastResortName.isEmpty()) data else data.copy(resort = prefs.lastResortName)
}

/** The five tabs. The three that are not built yet say so. */
@Composable
fun TabsHost(state: ShellState, prefs: Prefs) {
    val tabs: @Composable () -> Unit = { TabBar(state.tab) { state.tab = it } }
    val soon: (Int) -> () -> Unit = { title -> { state.go(Dest.Soon(title)) } }
    when (state.tab) {
        Tab.Home -> HomeRoute(state, prefs, tabs)
        Tab.More -> {
            var inResort by remember { mutableStateOf(prefs.devInResort) }
            var sample by remember { mutableStateOf(prefs.devSampleData) }
            MoreScreen(
                partner = homeData(prefs).partner,
                act = MoreActions(
                    group = soon(R.string.more_group), avatar = soon(R.string.more_avatar), sites = soon(R.string.more_sites),
                    planner = soon(R.string.more_planner), editMap = soon(R.string.more_edit), navigate = { state.go(Dest.NavPlan) },
                    transfer = soon(R.string.more_transfer), settings = { state.go(Dest.Settings) },
                    partner = { state.tab = Tab.Partners },
                    devRecord = { state.go(Dest.DevRecord) }, devMap = { state.go(Dest.DevMap) }, devDay = { state.go(Dest.DevDay) },
                ),
                dev = DevSwitches(
                    inResort, sample,
                    onInResort = {
                        inResort = it
                        prefs.devInResort = it
                    },
                    onSampleData = {
                        sample = it
                        prefs.devSampleData = it
                    },
                ),
                tabs = tabs,
            )
        }
        else -> Page(tabs = tabs) {
            TabHeader(stringResource(state.tab.label))
            SoonCard()
        }
    }
}

@Composable
private fun HomeRoute(state: ShellState, prefs: Prefs, tabs: @Composable () -> Unit) {
    val context = LocalContext.current
    val status by RecState.status.collectAsStateWithLifecycle()
    val live = rememberLive()
    var stopped by remember { mutableStateOf(prefs.recStoppedByUser) }
    val pretend = prefs.devInResort
    val inResort = pretend || Boot.recentlyInResort(prefs.lastInResortMs, System.currentTimeMillis())
    val missing = Perm.entries.filter { it !in live.granted }
    val soon: (Int) -> () -> Unit = { title -> { state.go(Dest.Soon(title)) } }

    val line = RecLine.of(status.running, stopped, inResort, live.phone.locationOn, missing.size)
    val strip = when (line) {
        RecLine.Recording -> StripState(
            StripTone.Recording, AnnotatedString(stringResource(R.string.strip_recording)), stringResource(R.string.stop),
            onAction = {
                RecordingService.stop(context)
                prefs.recStoppedByUser = true
                stopped = true
            },
        )
        RecLine.Stopped -> StripState(
            StripTone.Warning, AnnotatedString(stringResource(R.string.strip_stopped)), stringResource(R.string.resume),
            onAction = {
                if (Perm.Fine in live.granted) {
                    RecordingService.start(context)
                    prefs.recStoppedByUser = false
                    stopped = false
                } else state.go(Dest.PermissionsAgain)
            },
        )
        RecLine.Far -> StripState(
            StripTone.Calm,
            buildAnnotatedString {
                withStyle(SpanStyle(color = Ink.Text, fontWeight = FontWeight.Bold)) { append(stringResource(R.string.strip_idle_bold)) }
                append(stringResource(R.string.strip_idle_far))
            },
        )
        RecLine.LocationOff -> StripState(
            StripTone.Warning, AnnotatedString(stringResource(R.string.strip_location_off)),
            onClick = { open(context, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) },
        )
        RecLine.PermissionMissing -> StripState(
            StripTone.Warning,
            AnnotatedString(
                stringResource(
                    when (missing.first()) {
                        Perm.Fine -> R.string.strip_no_fine
                        Perm.Always -> R.string.strip_no_always
                        Perm.Notify -> R.string.strip_no_notify
                        Perm.Battery -> R.string.strip_no_battery
                    },
                ),
            ),
            onClick = { state.go(Dest.PermissionsAgain) },
        )
    }
    val act = HomeActions(
        avatar = soon(R.string.more_avatar), group = soon(R.string.more_group), map = { state.go(Dest.DevMap) },
        globe = soon(R.string.home_globe), timeline = soon(R.string.today_timeline), holiday = soon(R.string.away_last_holiday),
        planner = soon(R.string.more_planner), sites = soon(R.string.more_sites),
    )
    val data = homeData(prefs)
    if (inResort) HomeResortScreen(data, strip, here = pretend, act = act, tabs = tabs)
    else HomeAwayScreen(data, strip, act, tabs)
}

/** "הגדרות" with the saved values behind it. Every change is written at once. */
@Composable
fun SettingsRoute(state: ShellState, prefs: Prefs) {
    val context = LocalContext.current
    val status by RecState.status.collectAsStateWithLifecycle()
    val live = rememberLive()
    var stopped by remember { mutableStateOf(prefs.recStoppedByUser) }
    var values by remember {
        mutableStateOf(
            SettingsValues(
                prefs.mapFirst, prefs.autoStart, prefs.selfOpen && Settings.canDrawOverlays(context), prefs.fullSampling,
                prefs.hideMe, prefs.walkie, prefs.improveMap, prefs.autoBackup,
                // only Hebrew texts exist so far, so Hebrew is what is shown until the user picks
                prefs.language.ifEmpty { "he" },
            ),
        )
    }
    var overlayAsked by remember { mutableStateOf(false) }

    fun save(v: SettingsValues) {
        values = v
        prefs.mapFirst = v.mapFirst
        prefs.autoStart = v.autoStart
        prefs.selfOpen = v.selfOpen
        prefs.fullSampling = v.fullSampling
        prefs.hideMe = v.hideMe
        prefs.walkie = v.walkie
        prefs.improveMap = v.improveMap
        prefs.autoBackup = v.autoBackup
        prefs.language = v.language
    }
    LifecycleResumeEffect(Unit) {
        // the switch is on only while Android really lets the app show itself over others
        val allowed = Settings.canDrawOverlays(context)
        if (overlayAsked || (values.selfOpen && !allowed)) save(values.copy(selfOpen = allowed))
        overlayAsked = false
        onPauseOrDispose { }
    }

    val data = homeData(prefs)
    val soon: (Int) -> () -> Unit = { title -> { state.go(Dest.Soon(title)) } }
    val facts = SettingsFacts(
        rec = if (status.running) RecRow.Recording else if (stopped) RecRow.Stopped else RecRow.Idle,
        resort = data.resort,
        inGroup = data.group != null,
        missingPerms = Perm.entries.count { it !in live.granted },
        maps = data.maps,
        partner = data.partner,
        hasSkiDays = data.lastHoliday != null,
        version = stringResource(R.string.set_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
    )
    SettingsScreen(
        values, facts,
        SettingsActions(
            back = { state.back() },
            change = { save(it) },
            stopRec = {
                RecordingService.stop(context)
                prefs.recStoppedByUser = true
                stopped = true
            },
            resumeRec = {
                if (Perm.Fine in live.granted) {
                    RecordingService.start(context)
                    prefs.recStoppedByUser = false
                    stopped = false
                } else state.go(Dest.PermissionsAgain)
            },
            askOverlay = {
                overlayAsked = true
                open(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
            },
            checklist = { state.go(Dest.PermissionsAgain) },
            units = soon(R.string.set_units), notifications = soon(R.string.set_notifications), maps = soon(R.string.set_maps),
            account = soon(R.string.set_account), restore = soon(R.string.set_restore), export = soon(R.string.set_export),
            import = soon(R.string.set_import), sync = soon(R.string.set_sync),
            partner = soon(R.string.set_partners), about = soon(R.string.set_about_row),
            privacy = { state.go(Dest.PrivacyAgain) },
        ),
    )
}

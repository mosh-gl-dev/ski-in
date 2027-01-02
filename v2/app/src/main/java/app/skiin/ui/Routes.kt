package app.skiin.ui

import app.skiin.partner.PartnerRoute
import app.skiin.group.GroupRepo
import app.skiin.group.ON_MOUNTAIN_MS
import app.skiin.group.faceOf
import app.skiin.home.GroupLine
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
import app.skiin.nav.NavGuidance
import app.skiin.home.MoreScreen
import app.skiin.home.RecLine
import app.skiin.onboard.Perm
import app.skiin.onboard.PermAndroid
import app.skiin.core.sites.RecMode
import app.skiin.rec.PhoneState
import app.skiin.rec.PlaceState
import app.skiin.rec.RecPlace
import app.skiin.rec.RecState
import app.skiin.rec.RecordingService
import app.skiin.settings.NoteActions
import app.skiin.sitelist.SiteListFrom
import app.skiin.settings.NoteChannels
import app.skiin.settings.NoteFacts
import app.skiin.settings.NoteSwitch
import app.skiin.settings.NotificationsScreen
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

/**
 * Tells the recording that the app is on the screen, and that it left it (spec 10, rule 6: after an arrival the
 * recording starts at the first opening). Nothing is told before the first run is finished.
 */
@Composable
fun OpenWatch(onboardDone: Boolean) {
    val context = LocalContext.current
    LifecycleResumeEffect(onboardDone) {
        if (onboardDone) RecPlace.opened(context)
        onPauseOrDispose { RecPlace.closed() }
    }
}

/** The made-up group, day and holiday, until the real ones exist (home/PreviewData.kt). The resort's name is real. */
private fun homeData(prefs: Prefs): HomeData {
    val data = if (prefs.devSampleData) HomePreview.designed else HomePreview.empty
    return if (prefs.lastResortName.isEmpty()) data else data.copy(resort = prefs.lastResortName)
}

/** The five tabs. The three that are not built yet say so. */
@Composable
fun TabsHost(state: ShellState, prefs: Prefs) {
    val tabs: @Composable () -> Unit = { TabBar(state.tab) { state.tab = it } }
    val soon: (Int) -> () -> Unit = { title -> { state.go(Dest.Soon(title)) } }
    HistoryStart()
    // my saved figure for every screen that draws me, and a save still waiting for the server (spec 05)
    val ctx = LocalContext.current
    remember {
        app.skiin.avatar.MyAvatar.load(ctx)
        app.skiin.avatar.AvatarSync.start(ctx)
    }
    when (state.tab) {
        Tab.Home -> HomeRoute(state, prefs, tabs)
        Tab.Holidays -> HolidaysRoute(state, tabs)
        Tab.Stats -> StatsRoute(tabs)
        Tab.More -> {
            var inResort by remember { mutableStateOf(prefs.devInResort) }
            var sample by remember { mutableStateOf(prefs.devSampleData) }
            MoreScreen(
                partner = homeData(prefs).partner,
                act = MoreActions(
                    group = { state.go(Dest.Group) }, avatar = { state.go(Dest.Avatar()) }, sites = { state.go(Dest.SiteList(SiteListFrom.More)) },
                    // "עריכת המפה" and "ניווט בהר": the current site, else the last one (spec 03); guidance keeps its own site
                    planner = { state.go(Dest.Planner()) },
                    editMap = { app.skiin.map.MapSite.open(app.skiin.map.MapSite.pick(ctx)); state.go(Dest.DevMap) },
                    navigate = {
                        if (!NavGuidance.active) app.skiin.map.MapSite.open(app.skiin.map.MapSite.pick(ctx))
                        state.go(if (NavGuidance.active) Dest.NavGo else Dest.NavPlan)
                    },
                    transfer = { state.go(Dest.Transfer()) }, settings = { state.go(Dest.Settings) },
                    partner = { state.tab = Tab.Partners },
                    devRecord = { state.go(Dest.DevRecord) }, devMap = { state.map.devEntry = true; state.go(Dest.DevMap) }, devDay = { state.go(Dest.DevDay) },
                    devImport = { state.go(Dest.DevImport) }, devNavSim = { state.go(Dest.NavSim) },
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
        Tab.Partners -> PartnerRoute(state, tabs = tabs)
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
    remember { RecPlace.publish(context) }
    val place by PlaceState.status.collectAsStateWithLifecycle()
    val live = rememberLive()
    val now = System.currentTimeMillis()
    // "כאילו אני באתר" (More > פיתוח) shows the home screen of a resort wherever the phone is
    val pretend = prefs.devInResort
    val inResort = pretend || Boot.recentlyInResort(place.mem.lastSiteMs, now)
    val missing = Perm.entries.filter { it !in live.granted }
    val soon: (Int) -> () -> Unit = { title -> { state.go(Dest.Soon(title)) } }

    val line = RecLine.of(status.running, place.mode, pretend, live.phone.locationOn, missing.size)
    val strip = when (line) {
        RecLine.Recording -> StripState(
            StripTone.Recording, AnnotatedString(stringResource(R.string.strip_recording)), stringResource(R.string.stop),
            onAction = { RecordingService.stop(context) },
        )
        RecLine.Stopped -> StripState(
            StripTone.Warning, AnnotatedString(stringResource(R.string.strip_stopped)), stringResource(R.string.resume),
            onAction = {
                // after a stop by hand this is "המשך"; with "כאילו אני באתר" outside a stay it records by hand
                if (Perm.Fine in live.granted) RecordingService.start(context) else state.go(Dest.PermissionsAgain)
            },
        )
        RecLine.Checking -> StripState(
            StripTone.Calm,
            buildAnnotatedString {
                withStyle(SpanStyle(color = Ink.Text, fontWeight = FontWeight.Bold)) { append(stringResource(R.string.strip_idle_bold)) }
                append(stringResource(R.string.strip_idle_checking))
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
    // "היום על ההר" and "החופשה האחרונה" from the days of "חופשות" (spec 03); the sample of the design under "נתוני הדגמה"
    val days = rememberHomeDays()
    val act = HomeActions(
        avatar = { state.go(Dest.Avatar()) }, group = { state.go(Dest.Group) },
        // "למפת ההר": the site the phone is at when its map is here, else the last one the map showed (spec 03)
        map = {
            app.skiin.map.MapSite.open(app.skiin.map.MapSite.pick(context))
            state.go(Dest.DevMap)
        },
        globe = { state.go(Dest.Globe) },
        timeline = { days.todayDate?.let { state.go(Dest.DayLine(it)) } },
        holiday = { days.holidayId?.let { state.go(Dest.Trip(it)) } },
        planner = { state.go(Dest.Planner()) }, sites = { state.go(Dest.SiteList(SiteListFrom.Home)) },
    )
    val here = place.atSite(now)
    val resort = if (here) place.here else place.last
    // the group strip is live while home is open (spec 12, "מצב הקבוצה")
    val grp by GroupRepo.state.collectAsStateWithLifecycle()
    app.skiin.group.HoldGroupLine()
    val data = homeData(prefs).let { if (resort.isEmpty()) it else it.copy(resort = resort) }
        .let { if (prefs.devSampleData) it else it.copy(today = days.today, lastHoliday = days.holiday) }.let { d ->
        val g = grp.group ?: return@let d
        val hidden = prefs.hideMe
        val fresh = g.members.count { m -> m.id != grp.me && !m.hidden && grp.points[m.id]?.let { now - it.t < ON_MOUNTAIN_MS } == true }
        // me first, then the others
        val faces = g.members.sortedBy { if (it.id == grp.me) 0 else 1 }.map { faceOf(it) }
        d.copy(group = GroupLine(faces, fresh + if (!hidden && here && status.running) 1 else 0, g.name, hidden))
    }
    if (inResort) HomeResortScreen(data, strip, here = here || pretend, act = act, tabs = tabs)
    else HomeAwayScreen(data, strip, act, tabs)
}

/** "הגדרות" with the saved values behind it. Every change is written at once. */
@Composable
fun SettingsRoute(state: ShellState, prefs: Prefs) {
    val context = LocalContext.current
    val status by RecState.status.collectAsStateWithLifecycle()
    remember { RecPlace.publish(context) }
    val place by PlaceState.status.collectAsStateWithLifecycle()
    val live = rememberLive()
    val stopped = place.mode == RecMode.Stopped
    var values by remember {
        mutableStateOf(
            SettingsValues(
                prefs.mapFirst, prefs.autoStart, prefs.selfOpen && Settings.canDrawOverlays(context), prefs.fullSampling,
                prefs.hideMe, prefs.walkie, prefs.improveMap, prefs.autoBackup,
                // only Hebrew texts exist so far, so Hebrew is what is shown until the user picks
                prefs.language.ifEmpty { "he" },
                prefs.navVoice,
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
        if (prefs.walkie != v.walkie) app.skiin.group.GroupRepo.walkieChanged(context, v.walkie)
        prefs.walkie = v.walkie
        prefs.improveMap = v.improveMap
        prefs.autoBackup = v.autoBackup
        app.skiin.work.WorkPlan.backup(context)
        prefs.language = v.language
        prefs.navVoice = v.navVoice
        // "דגימה מלאה בכל מקום" changes what the recording does at once
        RecPlace.tick(context, "SETTINGS")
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
        // "הגודל הכולל בשורה 'מפות שהורדו' בהגדרות שווה לשורת הסיכום" of "מפות ואחסון"
        maps = app.skiin.packs.rememberPacksLine() ?: data.maps.takeIf { prefs.devSampleData },
        partner = data.partner,
        version = stringResource(R.string.set_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
    ).let { f ->
        // "ייצוא" and the backup line from the stored days (spec 11); the units row from the saved choice
        val b = app.skiin.transfer.rememberBackupFacts(values.autoBackup)
        f.copy(
            hasSkiDays = b.hasSkiDays, backupStatus = b.status, backupWarn = b.warn,
            imperial = app.skiin.settings.rememberUnits() == app.skiin.core.units.UnitSystem.Imperial,
        )
    }
    SettingsScreen(
        values, facts,
        SettingsActions(
            back = { state.back() },
            change = { save(it) },
            stopRec = { RecordingService.stop(context) },
            resumeRec = { if (Perm.Fine in live.granted) RecPlace.resume(context) else state.go(Dest.PermissionsAgain) },
            askOverlay = {
                overlayAsked = true
                open(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
            },
            checklist = { state.go(Dest.PermissionsAgain) },
            units = { state.go(Dest.Units) }, notifications = { state.go(Dest.Notifications) }, maps = { state.go(Dest.Packs) },
            account = { state.go(Dest.Account) },
            restore = { state.go(Dest.Transfer(app.skiin.transfer.Flow.Restore)) },
            export = { state.go(Dest.Transfer(app.skiin.transfer.Flow.Export)) },
            import = { state.go(Dest.Transfer(app.skiin.transfer.Flow.Import)) },
            sync = { state.go(Dest.Transfer(app.skiin.transfer.Flow.Sync)) },
            backupCell = { state.go(Dest.Transfer(app.skiin.transfer.Flow.BackupNow)) },
            backupOff = { deleteServer ->
                save(values.copy(autoBackup = false))
                if (deleteServer) app.skiin.transfer.TransferModel.deleteBackup(context)
            },
            partner = soon(R.string.set_partners), about = { state.go(Dest.About) },
            privacy = { state.go(Dest.Terms) },
        ),
    )
}

/**
 * "התראות" with the saved switches behind it. What Android allows (the permission, blocked channels) is read again
 * on every return, since the user comes back here from the system settings.
 */
@Composable
fun NotificationsRoute(state: ShellState, prefs: Prefs) {
    val context = LocalContext.current
    // every channel exists before its screen can be opened, also those that never posted yet
    remember { NoteChannels.ensureAll(context) }
    var on by remember { mutableStateOf(NoteSwitch.entries.associateWith { prefs.note(it) }) }
    var facts by remember { mutableStateOf(NoteFacts(NoteChannels.permission(context), NoteChannels.blocked(context))) }
    LifecycleResumeEffect(Unit) {
        facts = NoteFacts(NoteChannels.permission(context), NoteChannels.blocked(context))
        onPauseOrDispose { }
    }
    NotificationsScreen(
        { on[it] ?: NoteSwitch.DEFAULT_ON }, facts,
        NoteActions(
            back = { state.back() },
            change = { s, v ->
                prefs.setNote(s, v)
                on = on + (s to v)
                // spec 11: which switches are off is kept in the account (sent without the push address)
                app.skiin.settings.NoteSync.changed(context)
            },
            openChannel = { open(context, NoteChannels.channelScreen(context, it)) },
            openSettings = { open(context, NoteChannels.appScreen(context)) },
        ),
    )
}

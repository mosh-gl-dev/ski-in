package app.skiin.ui

import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.avatar.AvatarRoute
import app.skiin.globe.GlobeRoute
import app.skiin.nav.GuideWatch
import app.skiin.nav.NavGoRoute
import app.skiin.nav.NavPickRoute
import app.skiin.nav.NavPlanRoute
import app.skiin.nav.NavSimRoute
import app.skiin.onboard.PermissionsRoute
import app.skiin.onboard.PrivacyScreen
import app.skiin.onboard.SplashScreen
import app.skiin.onboard.WelcomeScreen
import app.skiin.sitelist.SiteListRoute
import app.skiin.sitepage.SitePageRoute
import app.skiin.planner.PlannerRoute
import app.skiin.planner.plannerExits
import app.skiin.community.AddInfoRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where a cold start leads (spec 01, "מסך עלייה"), from what is saved on the phone. No position is read for it. */
object Boot {
    /**
     * The screens to start with, the last one on top. A first run that was cut short opens at the last step
     * the user reached, with the steps before it under it, so that back works as if they had just walked there.
     * The permission step is never reached without the saved consent of the privacy step.
     */
    fun route(onboardDone: Boolean, step: Int, privacyAccepted: Boolean): List<Dest> = when {
        onboardDone -> listOf(Dest.Tabs)
        step >= 3 && privacyAccepted -> listOf(Dest.Welcome, Dest.Privacy, Dest.Permissions)
        step >= 2 -> listOf(Dest.Welcome, Dest.Privacy)
        else -> listOf(Dest.Welcome)
    }

    /**
     * [route] and the fourth step of the first run, "איפה אתה גולש בעיקר" (spec 11): "היכרות שנקטעה בשלב הזה נפתחת
     * בו שוב בהפעלה הבאה". The permissions step saves step 4 when it is done.
     */
    fun start(onboardDone: Boolean, step: Int, privacyAccepted: Boolean): List<Dest> {
        val route = route(onboardDone, step, privacyAccepted)
        val fourth = !onboardDone && step >= Rules.ONBOARDING_STEPS && route.lastOrNull() == Dest.Permissions
        return if (fourth) route + Dest.MainCountries(firstRun = true) else route
    }

    /** "היה באתר לאחרונה": the home screen is the one of a resort inside this window. */
    fun recentlyInResort(lastInResortMs: Long, nowMs: Long): Boolean =
        lastInResortMs > 0 && nowMs - lastInResortMs < Rules.RECENT_RESORT_MS
}

/** The names of the stack's screens whose state the shell keeps ([EntryKeys]), saved as a plain list. */
private val seenSaver = Saver<HashSet<String>, ArrayList<String>>(save = { ArrayList(it) }, restore = { HashSet(it) })

/** The screens of the first run: while one of them is on top the recording is not told that the app is open. */
private val firstRun = setOf(Dest.Welcome, Dest.Privacy, Dest.Permissions, Dest.MainCountries(firstRun = true))

/**
 * The shell of the app: the splash screen while the saved state loads, then whatever [ShellState] says.
 * It is the only place that knows which screen follows which.
 */
@Composable
fun AppShell(state: ShellState, prefs: Prefs) {
    if (!state.booted) {
        Splash(state, prefs)
        return
    }
    BackHandler(enabled = state.depth > 1 || (state.top == Dest.Tabs && state.tab != Tab.Home)) {
        if (!state.back()) state.tab = Tab.Home
    }
    OpenWatch(onboardDone = state.top != null && state.top !in firstRun && prefs.onboardDone)
    GuideWatch(state)
    // once a start: a deletion of the account that had no signal, then the move between phones, then the daily
    // backup on Wi-Fi (spec 11). The move comes before the backup: the old phone of a moved account must learn it
    // before a backup goes out (it would make a new account and send every day up beside the one that moved), and
    // a move to this phone whose answer was lost is finished before anything is sent with the account it replaces.
    val bootContext = LocalContext.current
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            app.skiin.account.AccountData.retry(bootContext)
            app.skiin.handover.MoveStart.run(bootContext)
            app.skiin.transfer.TransferModel.maybeBackup(bootContext)
        }
    }
    // the old phone of a moved account says so (spec 11), and the new phone says that a move was finished
    app.skiin.handover.MovedNotice()
    app.skiin.settings.TermsUpdateNotice(onboardDone = prefs.onboardDone, onRead = { state.go(Dest.Terms) })
    app.skiin.packs.PackWatch(state, prefs.onboardDone)
    val soon: (Int) -> () -> Unit = { title -> { state.go(Dest.Soon(title)) } }
    // every screen of the stack keeps its scroll position while another covers it, and loses it when it is closed
    val holder = rememberSaveableStateHolder()
    // The names are saved with the holder's own state: the stack dies with the process while the holder's entries are
    // restored, so without the names nothing would ever remove them, and a screen opened much later at the same
    // depth would get the old one's state (an action it had cut for a name, going on by itself).
    val seen = rememberSaveable(saver = seenSaver) { HashSet<String>() }
    val key = EntryKeys.of(state.depth, state.top)
    SideEffect {
        for (gone in EntryKeys.dead(seen, key)) {
            holder.removeState(gone)
            seen.remove(gone)
        }
        seen.add(key)
    }
    holder.SaveableStateProvider(key) {
        when (val dest = state.top) {
            null, Dest.Welcome -> WelcomeScreen(
                // spec 11: "יש לי כבר חשבון" opens "העברה מטלפון ישן"; the privacy screen is confirmed first
                onHaveAccount = {
                    app.skiin.onboard.HaveAccount.linkTapped()
                    if (prefs.onboardStep < 2) prefs.onboardStep = 2
                    state.go(Dest.Privacy)
                },
                onNext = {
                    app.skiin.onboard.HaveAccount.nextTapped()
                    if (prefs.onboardStep < 2) prefs.onboardStep = 2
                    state.go(Dest.Privacy)
                },
            )
            Dest.Privacy -> PrivacyScreen(
                firstRun = true,
                onBack = { state.back() },
                onAccept = {
                    if (prefs.privacyAcceptedMs == 0L) { // a second tap after coming back leaves the first consent as it is
                        prefs.privacyAcceptedMs = System.currentTimeMillis()
                        prefs.privacyTermsVersion = app.skiin.settings.TermsCheck.inForce(bootContext)
                    }
                    if (prefs.onboardStep < 3) prefs.onboardStep = 3
                    when (app.skiin.onboard.HaveAccount.afterConsent(app.skiin.onboard.HaveAccount.asked, prefs.privacyAcceptedMs > 0)) {
                        app.skiin.onboard.FirstRunNext.MOVE_IN -> {
                            // a QR of the old phone that was scanned before the consent: its digits open the move,
                            // and the link is not opened a second time when the first run ends
                            val link = app.skiin.handover.MoveLinkBox.waiting(bootContext)
                            if (link != null) app.skiin.handover.MoveLinkBox.forget(bootContext)
                            state.go(Dest.MoveIn(link))
                        }
                        app.skiin.onboard.FirstRunNext.PERMISSIONS -> state.go(Dest.Permissions)
                    }
                },
                onTerms = { state.go(Dest.Terms) },
            )
            Dest.Permissions -> PermissionsRoute(
                prefs, firstRun = true, onBack = { state.back() },
                onDone = {
                    // the fourth step, "איפה אתה גולש בעיקר"; a first run cut there opens there again
                    prefs.onboardStep = Rules.ONBOARDING_STEPS
                    state.go(Dest.MainCountries(firstRun = true))
                },
            )
            is Dest.MainCountries -> app.skiin.packs.MainCountriesRoute(state, prefs, dest.firstRun, done = {
                prefs.onboardStep = Rules.ONBOARDING_STEPS
                prefs.onboardDone = true
                // the first run is over: the daily backup and the queue are planned now, not at the next start
                app.skiin.work.WorkPlan.account(bootContext)
                prefs.onboardDoneMs = System.currentTimeMillis()
                state.tab = Tab.Home
                state.start(Dest.Tabs)
            })
            Dest.Packs -> app.skiin.packs.PacksRoute(state, prefs)
            Dest.Tabs -> TabsHost(state, prefs)
            Dest.Settings -> SettingsRoute(state, prefs)
            Dest.Notifications -> NotificationsRoute(state, prefs)
            Dest.PrivacyAgain -> PrivacyScreen(firstRun = false, onBack = { state.back() }, onAccept = {}, onTerms = { state.go(Dest.Terms) })
            Dest.PermissionsAgain -> PermissionsRoute(prefs, firstRun = false, onBack = { state.back() }, onDone = { state.back() })
            Dest.DevRecord -> DevFrame(stringResource(R.string.rec_title), { state.back() }) { RecordScreen() }
            Dest.DevMap -> DevFrame(stringResource(R.string.tab_map), { state.back() }) { MountainMapRoute(state) }
            is Dest.SiteMap -> DevFrame(stringResource(R.string.tab_map), { state.back() }) { SiteMapRoute(state, dest.site) }
            is Dest.MapPick -> DevFrame(stringResource(if (dest.purpose.route) R.string.w9_pick_nav_title else R.string.w7_pick_title), { state.back() }) { MapPickRoute(state, dest.site, dest.purpose) }
            Dest.DevDay -> DayRoute(state)
            Dest.NavPlan -> NavPlanRoute(state)
            is Dest.NavPick -> NavPickRoute(state, dest.start, dest.quick)
            Dest.NavGo -> NavGoRoute(state)
            Dest.NavSim -> NavSimRoute(state)
            is Dest.Trip -> TripRoute(state, dest.id)
            is Dest.DayLine -> DayLineRoute(state, prefs, dest.date)
            Dest.DevImport -> ImportRoute(state)
            Dest.Group -> GroupRoute(state)
            Dest.Globe -> GlobeRoute(state)
            is Dest.SiteList -> SiteListRoute(state, dest.from)
            is Dest.SitePage -> SitePageRoute(state, dest.id, dest.part)
            is Dest.Planner -> PlannerRoute(dest.site, plannerExits(state))
            is Dest.AddInfo -> AddInfoRoute(state, dest.site, dest.kind)
            Dest.MyItems -> app.skiin.community.MyItemsRoute(state)
            Dest.Partner -> app.skiin.partner.PartnerRoute(state, back = { state.back() })
            is Dest.Avatar -> AvatarRoute(nameFirst = dest.nameFirst, nameNeeded = dest.nameNeeded, done = { state.back() })
            Dest.Units -> app.skiin.settings.UnitsRoute { state.back() }
            Dest.About -> app.skiin.settings.AboutScreen({ state.back() }, { state.go(Dest.Licences) })
            Dest.Licences -> app.skiin.settings.LicencesScreen { state.back() }
            Dest.Terms -> app.skiin.settings.TermsScreen { state.back() }
            Dest.Account -> app.skiin.account.AccountRoute(
                // on the name field, and no more: no action waits for a name here, a figure alone may be saved
                onBack = { state.back() }, onAvatar = { state.go(Dest.Avatar(nameFirst = true)) },
                onSoon = { state.go(Dest.Soon(it)) }, onDelete = { state.go(Dest.AccountDelete) },
                onRestore = { state.go(Dest.Transfer(app.skiin.transfer.Flow.Restore)) },
            )
            is Dest.MoveIn -> app.skiin.handover.MoveInRoute(
                // closed without a move: "הבנתי, ממשיכים" of the first run goes on to the permissions from now on
                onBack = {
                    app.skiin.onboard.HaveAccount.closed()
                    state.back()
                },
                // in the first run the restore screen is not opened: the days come down by themselves
                onRestore = if (prefs.onboardDone) ({ state.back(); state.go(Dest.Transfer(app.skiin.transfer.Flow.Restore)) }) else null,
                code = dest.code,
                // the first run goes on after the move: the permissions, then "איפה אתה גולש בעיקר"
                onDone = if (prefs.onboardDone) null else ({
                    app.skiin.onboard.HaveAccount.moved()
                    state.back()
                    state.go(Dest.Permissions)
                }),
            )
            Dest.AccountDelete -> app.skiin.account.AccountDeleteRoute(
                onExport = { state.go(Dest.Transfer(app.skiin.transfer.Flow.Export)) },
                // a new install: the first run again, from "מה האפליקציה עושה"
                onDone = {
                    state.tab = Tab.Home
                    state.start(Dest.Welcome)
                },
                onCancel = { state.back() },
            )
            is Dest.Transfer -> app.skiin.transfer.TransferRoute(
                dest.start, onBack = { state.back() }, onAccount = { state.go(Dest.Account) }, onFirstApp = { state.go(Dest.DevImport) },
                onIdentify = { state.go(Dest.MoveIn()) },
            )
            is Dest.Soon -> SoonScreen(stringResource(dest.title)) { state.back() }
        }
    }
}

/**
 * Shows the splash screen while the saved settings are read, then routes. A load shorter than
 * [Rules.SPLASH_PROGRESS_AFTER_MS] shows no progress bar, and nothing is delayed on purpose.
 */
@Composable
private fun Splash(state: ShellState, prefs: Prefs) {
    val context = LocalContext.current
    var progress by remember { mutableStateOf<Float?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val motion = remember {
        try { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f } catch (_: Throwable) { true }
    }
    LaunchedEffect(attempt) {
        failed = false
        val bar = launch {
            delay(Rules.SPLASH_PROGRESS_AFTER_MS)
            progress = 0f
        }
        try {
            val route = withContext(Dispatchers.IO) { Boot.start(prefs.onboardDone, prefs.onboardStep, prefs.privacyAcceptedMs > 0) }
            bar.cancel()
            state.tab = Tab.Home
            state.start(*route.toTypedArray())
            state.booted = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            bar.cancel()
            failed = true
        }
    }
    SplashScreen(progress, failed, motion, onRetry = { attempt++ })
}

/** A development screen inside the shell: a top bar with back, and the old screen under it as it is. */
@Composable
private fun DevFrame(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    val bars = LocalBars.current
    Column(Modifier.fillMaxSize().background(Ink.Bg).padding(top = bars.top + 8.dp, bottom = bars.bottom)) {
        TopBar(title, onBack, Modifier.padding(horizontal = 16.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

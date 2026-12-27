package app.skiin.nav

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.nav.Level
import app.skiin.core.nav.NavGuide
import app.skiin.core.nav.NavPlanner
import app.skiin.core.nav.NavRoute
import app.skiin.core.nav.OptionKind
import app.skiin.core.nav.RouteSim
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.group.GroupLine
import app.skiin.group.GroupRepo
import app.skiin.site.SiteChannel
import app.skiin.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How the simulated skier behaves; null in [GuideStart.sim] means the real position. */
enum class SimKind { PLAIN, WRONG_TURN }

/** What "התחל ניווט" hands over: the site, the open option, how it was chosen, and the [friend] it leads to, if any. */
class GuideStart(
    val doc: SiteDoc, val planner: NavPlanner, val route: NavRoute, val level: Level, val kind: OptionKind,
    val sim: SimKind? = null, val friend: FriendDest? = null,
)

/**
 * The one active guidance of the app, for the screens: they read [ui] and ask through the functions here.
 * The guidance itself lives in [GuideService], so it goes on with the screen off and the phone in a pocket.
 */
object NavGuidance {
    private val flow = MutableStateFlow<GuideUi?>(null)

    /** Null when there is no guidance. */
    val ui: StateFlow<GuideUi?> get() = flow

    val active: Boolean get() = flow.value != null

    /** The friend the running guidance leads to; the guidance screen tells when they stop sharing (spec 05). */
    var friend: FriendDest? = null
        private set

    internal var pending: GuideStart? = null
    internal var session: GuideSession? = null

    internal fun set(ui: GuideUi?) {
        flow.value = ui
        if (ui == null) friend = null
    }

    /** Starts guidance along [start]; one that is going on is replaced. Call it while the app is on the screen. */
    fun start(context: Context, start: GuideStart) {
        pending = start
        friend = start.friend
        context.startForegroundService(Intent(context, GuideService::class.java))
    }

    /** "סיום הניווט". */
    fun stop(context: Context) {
        pending = null
        context.stopService(Intent(context, GuideService::class.java))
    }

    fun acceptHarder() {
        session?.acceptHarder()
    }

    /** The voice control was tapped: on becomes off and off becomes on; when something else keeps it silent, the reason is shown. */
    fun toggleVoice(prefs: Prefs) {
        val s = session ?: return
        if (s.ui.block != null) {
            s.voiceChanged(showWhy = true)
            return
        }
        prefs.navVoice = !prefs.navVoice
        s.voiceChanged()
    }

    fun dismissNote() {
        session?.dismissNote()
    }
}

/**
 * Guidance while skiing, kept alive with the screen off: a foreground service of its own, with its own line
 * on the lock screen ("עכשיו: רכבל B2 · ואז: מסלול 11, אדום · הגעה ב-11:54") and the processor kept awake.
 * It is of the kind "media playback" because what it does in the background is speak; it reads no location
 * itself. The positions come from the recording through [RecFeed], or from the simulation.
 */
class GuideService : Service() {
    private var scope: CoroutineScope? = null
    private var voice: NavVoice? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var shown = ""
    private var shownAtMs = 0L
    private var legShown = -1
    private var routeShown: NavRoute? = null
    private lateinit var words: NavWords
    private var dest = ""
    /** Who this service is to the group line while it leads to a friend ([follow]). */
    private val lineHolder = Any()
    private var holdingLine = false
    /** Who this service is to the site channel while guidance lives ([watchSite]). */
    private val siteHolder = Any()
    private var holdingSite = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finish()
            return START_NOT_STICKY
        }
        val start = NavGuidance.pending
        NavGuidance.pending = null
        words = NavWords { id, args -> getString(id, *args) }
        try {
            val text = getString(R.string.nav_notif_starting)
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, notification(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(NOTIF_ID, notification(text))
        } catch (t: Throwable) {
            Log.e("SkiIn", "cannot start guidance", t)
            finish()
            return START_NOT_STICKY
        }
        if (start == null) {
            // restarted by the system without its route: there is nothing to guide along
            if (NavGuidance.session == null) finish()
            return START_NOT_STICKY
        }
        begin(start)
        return START_NOT_STICKY
    }

    @SuppressLint("WakelockTimeout")
    private fun begin(start: GuideStart) {
        close()
        val prefs = Prefs(this)
        dest = words.place(start.route.to)
        if (wakeLock == null) {
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "skiin:guidance").apply {
                setReferenceCounted(false)
                acquire() // released when guidance ends; it ends by itself after NAV_IDLE_END_MS without movement
            }
        }
        val mine = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = mine
        lateinit var session: GuideSession
        val speaker = NavVoice(this, words, { prefs.navVoice }) { if (scope === mine) session.voiceChanged() }
        voice = speaker
        val friend = start.friend
        // every whole new route is planned off this thread (decision 112): leaving the route, a friend who moved, a closure
        val guide = NavGuide(start.planner, start.route, start.level, start.kind, toFriend = friend != null, planLater = true)
        val feed: GuideFeed =
            if (start.sim == null) RecFeed(start.doc)
            else SimFeed(RouteSim(start.route, detour = start.sim == SimKind.WRONG_TURN), System.currentTimeMillis()) {
                NavGuidance.ui.value?.snap?.let { it.notice != null || it.blocked } == true
            }
        session = GuideSession(
            guide, feed::nowMs, speaker, start.sim != null, onRoute = feed::follow,
            publish = { ui ->
                NavGuidance.set(ui)
                show(ui)
            },
            // a whole new route (left the route, a friend who moved, a closure ahead) is planned on a worker thread and
            // taken on this one; a guidance that ended meanwhile (its scope cancelled) never takes it. A planning that
            // fails costs that one new route, not the guidance (an exception here would end the app with no handler
            // on this scope); the session runs one at a time
            plan = { work, done ->
                mine.launch {
                    val found = try {
                        withContext(Dispatchers.Default) { work() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("SkiIn", "guidance replan: ${e.javaClass.simpleName}")
                        null
                    }
                    done(found)
                }
            },
        )
        NavGuidance.session = session
        session.start()
        mine.launch { feed.fixes.collect { session.onFix(it) } }
        watchSite(mine, session, start.doc)
        if (friend != null) follow(mine, session, friend, start.doc)
        mine.launch {
            while (true) {
                delay(Rules.NAV_TICK_MS)
                if (!session.tick()) {
                    finish()
                    break
                }
            }
        }
    }

    /**
     * Guidance leads to [friend]: their live point comes from the group ([GroupRepo.state]) and is handed to the
     * session whenever it changes. The group line is held for as long as this guidance lives, so the point keeps
     * coming with the screen off and the phone in a pocket (spec 04: "מהשרת: מיקום חי של החבר שהוא היעד"); the
     * guidance screen and the recording at a site may hold it too, and it is one line however many hold it.
     * While the friend hides or has no point nothing is handed in, and the way goes on to the last point seen.
     */
    private fun follow(scope: CoroutineScope, session: GuideSession, friend: FriendDest, doc: SiteDoc) {
        if (Prefs(this).groupId.isNotEmpty()) {
            GroupLine.hold(this, lineHolder)
            holdingLine = true
        }
        val noName = getString(R.string.friends_no_name)
        scope.launch {
            GroupRepo.state.map { FriendTargets.current(friend.id, it, noName) }.filterNotNull()
                .distinctUntilChanged { a, b -> a.lat == b.lat && a.lon == b.lon }
                .collect { f -> session.onFriend(doc.east(f.lon).toFloat(), doc.north(f.lat).toFloat()) }
        }
    }

    /**
     * The site channel is held for as long as this guidance lives, with the screen off too, so a run or lift that
     * closes ahead reaches it (spec 04, "רכבל או מסלול גלישה בהמשך שנסגר"); the map and the recording at the site
     * may hold it as well, and it is one line however many hold it. Every new state is looked at at once; the
     * session's tick looks again every second, which is what lets a closure settle. A simulated skier is on the
     * real site too, so the line is held for the simulation as well: a closure set in the admin shows on it.
     */
    private fun watchSite(scope: CoroutineScope, session: GuideSession, doc: SiteDoc) {
        SiteChannel.hold(this, siteHolder, doc.site)
        holdingSite = true
        scope.launch {
            SiteChannel.ui.map { it.state }.distinctUntilChanged().collect { session.closuresChanged() }
        }
    }

    /** Keeps the lock-screen line current: at once when the leg or the route changes, the arrival time no more than once a minute. */
    private fun show(ui: GuideUi) {
        val text = words.status(ui.snap, clock(ui.snap.arrivalMs))
        val changed = ui.snap.current != legShown || ui.snap.route !== routeShown || ui.snap.arrived
        val now = System.currentTimeMillis()
        if (text == shown || (!changed && now - shownAtMs < Rules.NAV_NOTIFICATION_ETA_MS)) return
        shown = text; shownAtMs = now; legShown = ui.snap.current; routeShown = ui.snap.route
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, notification(text))
    }

    private fun close() {
        scope?.cancel()
        scope = null
        voice?.close()
        voice = null
        if (holdingLine) {
            GroupLine.drop(lineHolder)
            holdingLine = false
        }
        if (holdingSite) {
            SiteChannel.drop(siteHolder)
            holdingSite = false
        }
        NavGuidance.session = null
        shown = ""; legShown = -1; routeShown = null
    }

    private fun finish() {
        close()
        NavGuidance.set(null)
        try { wakeLock?.release() } catch (_: Throwable) {}
        wakeLock = null
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        finish()
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.nav_notif_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 3, Intent(this, GuideService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle(if (dest.isEmpty()) getString(R.string.more_nav) else getString(R.string.nav_notif_to, dest))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, getString(R.string.nav_end), stop).build())
            .build()
    }

    private companion object {
        const val CHANNEL = "guidance"
        const val NOTIF_ID = 20                                // RecNotes uses 1 to 6
        const val ACTION_STOP = "app.skiin.nav.STOP"
    }
}

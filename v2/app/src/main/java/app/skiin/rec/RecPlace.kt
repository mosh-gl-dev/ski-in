package app.skiin.rec

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.util.Log
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.sites.RecCfg
import app.skiin.core.sites.RecClock
import app.skiin.core.sites.RecEvent
import app.skiin.core.sites.RecMachine
import app.skiin.core.sites.RecMem
import app.skiin.core.sites.RecMode
import app.skiin.core.sites.RecNote
import app.skiin.sites.Sites
import java.time.ZoneId

/**
 * The recording that starts and stops by itself. Everything that happens (a check's position, the app
 * opening, "עצור", "המשך", a start of the phone) comes through here: the state machine of core/sites decides,
 * and this object does what follows on the phone: it saves the new state, starts or ends the service, shows
 * the notifications, sets the next check and tells the screens ([PlaceState]). Call it on the main thread.
 *
 * A position that comes in is used for the decision and dropped. Nothing here writes one down.
 */
object RecPlace {
    private var appOpen = false
    private var checking = false

    private fun fineLocation(c: Context) = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Location "כל הזמן"; before Android 10 there was no such permission and the precise one covered it. */
    private fun alwaysLocation(c: Context) =
        Build.VERSION.SDK_INT < 29 || c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * May the service be started at this moment. With the app on the screen, or from a tap of the user, always.
     * From the background (a check, a start of the phone) only with location "כל הזמן": without it Android gives
     * a service started there no position, and from Android 14 refuses its start in a way that ends the app.
     * The state stays "recording", and the next opening of the app starts it (spec 10, rule 6).
     */
    private fun mayStart(c: Context, byUser: Boolean) = appOpen || byUser || alwaysLocation(c)

    private fun cfg(c: Context): RecCfg =
        RecCfg(canRecord = fineLocation(c) && PhoneState.read(c).locationOn, fullSampling = Prefs(c).fullSampling)

    /** The service runs exactly when this is true. */
    fun shouldRun(c: Context): Boolean = RecStore(c).let { it.byHand || it.mem.mode == RecMode.Recording }

    // ------------------------------------------------------------------ what happens

    /** The app came to the screen: an arrival that waited for it starts recording, and a check may run. */
    fun opened(context: Context) {
        val c = context.applicationContext
        appOpen = true
        val mem = apply(c, RecEvent.Opened, "OPEN")
        if (RecMachine.checkOnOpen(mem, System.currentTimeMillis())) check(c) {}
    }

    fun closed() {
        appOpen = false
    }

    /** "עצור". [fromNote] is true for the button of the permanent notification, which is answered by "ההקלטה נעצרה". */
    fun stop(context: Context, fromNote: Boolean = false) {
        val c = context.applicationContext
        val store = RecStore(c)
        val wasRecording = store.mem.mode == RecMode.Recording
        store.byHand = false
        apply(c, RecEvent.Stop, "USER")
        if (fromNote && wasRecording) RecNotes.stopped(c)
    }

    /** "המשך". [fromNote] is true for the button of a notification, pressed while the app is not on the screen. */
    fun resume(context: Context, fromNote: Boolean = false) {
        apply(context.applicationContext, RecEvent.Resume, "RESUME", byUser = fromNote)
    }

    /**
     * Development only (the screen "בדיקת הקלטה", and "כאילו אני באתר"): record now, wherever the phone is.
     * After a stop by hand inside a stay it is simply "המשך".
     */
    fun startByHand(context: Context) {
        val c = context.applicationContext
        val store = RecStore(c)
        if (store.mem.mode == RecMode.Stopped) {
            resume(c)
            return
        }
        store.byHand = true
        apply(c, RecEvent.Tick, "BY_HAND")
    }

    /** Nothing happened, and a permission, a switch or the phone's location may have changed. */
    fun tick(context: Context, cause: String = "TICK") {
        apply(context.applicationContext, RecEvent.Tick, cause)
    }

    /** After a start of the phone: back to the state it was in, and once more a little later if Android refused. */
    fun boot(context: Context, cause: String) {
        val c = context.applicationContext
        apply(c, RecEvent.Tick, cause)
        val now = System.currentTimeMillis()
        if (shouldRun(c) && mayStart(c, false) && !RecState.status.value.running) RecAlarms.set(c, RecAlarms.RETRY, now + Rules.BOOT_RESTART_MS / 2)
        // a start of the phone loses the alarms: a notification that waits for the end of the quiet hours is set again
        if (RecStore(c).dueNote.isNotEmpty()) {
            val zone = ZoneId.systemDefault()
            RecAlarms.set(c, RecAlarms.NOTE, if (RecClock.quiet(now, zone)) RecClock.quietEndMs(now, zone) else now, now)
        }
    }

    /** A position of the running recording. Returns true while its lines must be held back (outside the anchor's range). */
    fun recorded(context: Context, lat: Double, lon: Double, accuracyM: Float, speedMps: Float?, usable: Boolean): Boolean {
        val c = context.applicationContext
        val mem = apply(c, RecEvent.Position(lat, lon, accuracyM, speedMps, appOpen, usable), "FIX")
        return holds(c, mem)
    }

    /** Lines are held back while the phone is outside the range of its anchor, unless it was told to record everywhere. */
    private fun holds(c: Context, mem: RecMem): Boolean = mem.outsideSinceMs > 0 && !everywhere(c)

    /** The user told it to record wherever the phone is: "דגימה מלאה בכל מקום", or by hand in development. */
    fun everywhere(context: Context): Boolean = RecStore(context).byHand || Prefs(context).fullSampling

    /** The light check: one position, the decision, and the position is gone. [done] is called when it is over. */
    fun check(context: Context, done: () -> Unit) {
        val c = context.applicationContext
        if (checking) {
            done()
            return
        }
        checking = true
        val catalog = Sites.catalog(c)
        var open = true
        fun over(l: Location?) {
            if (!open) return
            open = false
            checking = false
            val event = if (l == null || !l.hasAccuracy()) RecEvent.NoPosition
            else RecEvent.Position(l.latitude, l.longitude, l.accuracy, if (l.hasSpeed()) l.speed else null, appOpen)
            try { apply(c, event, "CHECK") } finally { done() }
        }
        try {
            LightCheck.run(
                c,
                sharper = { it.accuracy > Rules.CHECK_SITE_ACCURACY_M && catalog.mayBeAtSite(it.latitude, it.longitude, it.accuracy) },
            ) { over(it) }
        } catch (t: Throwable) {
            // a check that broke is a check without a position: the next one is still set, and none is ever stuck
            Log.e("SkiIn", "the light check failed", t)
            over(null)
        }
    }

    /** The reminder's hour came. */
    fun remind(context: Context) {
        val c = context.applicationContext
        val mem = RecStore(c).mem
        if (mem.mode != RecMode.Stopped || mem.reminded) return
        val now = System.currentTimeMillis()
        // the hour was missed with the phone off and it is night now: the next step sets it for the morning
        if (RecClock.reminderDueMs(mem.stoppedMs, now, ZoneId.systemDefault()) > now) {
            tick(c, "REMIND_LATER")
            return
        }
        RecNotes.reminder(c)
        apply(c, RecEvent.Reminded, "REMIND")
    }

    /** The quiet hours ended: the notification that waited is shown, if it is still true. */
    fun dueNote(context: Context) {
        val c = context.applicationContext
        val store = RecStore(c)
        val due = store.dueNote
        if (due.isEmpty()) return
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        if (RecClock.quiet(now, zone)) {
            // the alarm came early, or the phone started in the night: it still waits for the morning
            RecAlarms.set(c, RecAlarms.NOTE, RecClock.quietEndMs(now, zone), now)
            return
        }
        store.dueNote = ""
        val site = Sites.name(c, due.substringAfter(':', ""))
        when {
            site.isEmpty() -> {}
            due.startsWith("arrived:") -> if (store.mem.mode == RecMode.Waiting) RecNotes.arrived(c, site)
            due.startsWith("ended:") -> RecNotes.ended(c, site)
        }
    }

    /** Tells the screens the saved state without changing anything: for a screen drawn before anything happened. */
    fun publish(context: Context) {
        val c = context.applicationContext
        val store = RecStore(c)
        publish(c, store.mem, store.byHand)
    }

    // ------------------------------------------------------------------ one step and what follows from it

    private fun apply(c: Context, event: RecEvent, cause: String, byUser: Boolean = false): RecMem {
        val store = RecStore(c)
        val prefs = Prefs(c)
        val now = System.currentTimeMillis()
        val before = store.mem
        val step = RecMachine(Sites.catalog(c)).step(before, event, now, cfg(c))
        val mem = step.mem
        if (mem != before) store.mem = mem

        for (note in step.notes) when (note) {
            is RecNote.Arrived -> {
                RecordingService.note("ARRIVE", note.site)
                if (mem.mode == RecMode.Waiting && prefs.autoStart) quietly(c, "arrived:${note.site}", now) { RecNotes.arrived(c, it) }
            }
            is RecNote.AnchorMoved -> {
                RecordingService.note("ANCHOR", note.site)
                // still waiting for the opening: the arrival notification names the site the phone is at now,
                // not the first one the road passed. It changes without a sound, and only while it is still shown.
                if (mem.mode == RecMode.Waiting) {
                    if (store.dueNote.startsWith("arrived:")) store.dueNote = "arrived:${note.site}"
                    else RecNotes.renameArrived(c, Sites.name(c, note.site))
                }
            }
            is RecNote.Ended -> quietly(c, "ended:${note.site}", now) { RecNotes.ended(c, it) }
            is RecNote.Left -> {}
        }
        if (before.mode == RecMode.Waiting && mem.mode != RecMode.Waiting) {
            RecNotes.hideArrived(c)
            if (store.dueNote.startsWith("arrived:")) store.dueNote = ""
        }
        if (before.mode == RecMode.Stopped && mem.mode != RecMode.Stopped) RecNotes.hideStopped(c)
        if (mem.mode == RecMode.Blocked && before.mode != RecMode.Blocked) {
            RecNotes.blocked(c, c.getString(if (fineLocation(c)) R.string.note_blocked_location else R.string.note_blocked_permission))
        }
        if (before.mode == RecMode.Blocked && mem.mode != RecMode.Blocked) RecNotes.hideBlocked(c)

        // the service runs exactly while the state says "recording" (or by hand, in development)
        val run = store.byHand || mem.mode == RecMode.Recording
        val running = RecState.status.value.running
        if (run && !running && mayStart(c, byUser)) RecordingService.run(c, cause)
        if (!run && running) RecordingService.end(if (step.notes.any { it is RecNote.Ended }) RecordingService.OUT_OF_RANGE else cause)
        if (run && running && mem.anchor != before.anchor) RecordingService.refresh()

        // what older parts of the app read from the settings
        if (prefs.recStoppedByUser != (mem.mode == RecMode.Stopped)) prefs.recStoppedByUser = mem.mode == RecMode.Stopped
        if (mem.lastSiteMs != before.lastSiteMs || (mem.lastSiteMs > 0 && prefs.lastInResortMs != mem.lastSiteMs)) {
            // "היה באתר לאחרונה" is rewritten at most once a minute while the phone stays in the site
            if (mem.lastSite != before.lastSite || mem.lastSiteMs - prefs.lastInResortMs >= Rules.HEARTBEAT_MS) {
                prefs.lastInResortMs = mem.lastSiteMs
                prefs.lastResortName = Sites.name(c, mem.lastSite)
            }
        }

        RecAlarms.set(c, RecAlarms.CHECK, maxOf(mem.lastCheckMs, now - RecMachine.checkEveryMs(mem.mode)) + RecMachine.checkEveryMs(mem.mode), now)
        if (mem.mode == RecMode.Stopped && !mem.reminded) RecAlarms.set(c, RecAlarms.REMIND, RecClock.reminderDueMs(mem.stoppedMs, now, ZoneId.systemDefault()), now)
        else RecAlarms.cancel(c, RecAlarms.REMIND)

        publish(c, mem, store.byHand)
        if (mem.mode != before.mode) Log.i("SkiIn", "recording ${before.mode} -> ${mem.mode} ($cause)")
        return mem
    }

    /** Shows a notification now, or keeps it for the end of the quiet hours. [show] gets the site's name. */
    private fun quietly(c: Context, due: String, now: Long, show: (String) -> Unit) {
        val zone = ZoneId.systemDefault()
        if (RecClock.quiet(now, zone)) {
            RecStore(c).dueNote = due
            RecAlarms.set(c, RecAlarms.NOTE, RecClock.quietEndMs(now, zone), now)
        } else show(Sites.name(c, due.substringAfter(':')))
    }

    private fun publish(c: Context, mem: RecMem, byHand: Boolean) {
        val old = PlaceState.status.value
        fun name(id: String, oldId: String, oldName: String) = if (id == oldId && oldName.isNotEmpty()) oldName else Sites.name(c, id)
        PlaceState.set(
            PlaceStatus(
                mem,
                here = name(mem.hereSite, old.mem.hereSite, old.here),
                anchor = name(mem.anchor, old.mem.anchor, old.anchor),
                last = name(mem.lastSite, old.mem.lastSite, old.last),
                byHand = byHand,
            ),
        )
    }
}

package app.skiin.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.skiin.Prefs
import app.skiin.R
import app.skiin.group.WalkieNotes
import app.skiin.map3d.Map3dDebug
import app.skiin.transfer.TransferModel
import kotlinx.coroutines.delay

/** The one activity. It draws behind the system bars and hands the screen to [AppShell]. */
class MainActivity : ComponentActivity() {
    private val shell: ShellState by viewModels()
    /** Counts the debug intents and the site-question taps that asked for the map, so each one opens it once. */
    private var debugMapAsked by mutableIntStateOf(0)
    /** Counts the taps on "הודעה קולית מ[שם]" (spec 10, rule 8), so that each one opens the group screen once. */
    private var groupAsked by mutableIntStateOf(0)
    /** Counts the export files opened from another app ("פתח באמצעות", spec 11); [importUri] is the last of them. */
    private var importAsked by mutableIntStateOf(0)
    private var importUri: Uri? = null
    /**
     * Counts the scanned QR links (skiin://move, spec 11). The code itself waits in handover.MoveLinkBox, on the
     * disk, until "העברה מטלפון ישן" can open: a new phone scans the QR before its first run is over.
     */
    private var moveAsked by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        debugIntent(intent)
        if (savedInstanceState == null && WalkieNotes.opensGroup(intent)) groupAsked++
        // not after a rotation: the file was already asked about once
        if (savedInstanceState == null) openedFile(intent)
        if (savedInstanceState == null) movedLink(intent)
        // a file that was still waiting for a running transfer when the screen was rebuilt (see the effect below)
        else savedInstanceState.getString(KEY_IMPORT_URI)?.let {
            importUri = Uri.parse(it)
            importAsked++
        }
        if (savedInstanceState == null && app.skiin.site.SiteNotes.opensQuestion(intent)) debugMapAsked++   // the card waits on the map
        setContent {
            SkiInTheme {
                // a debug intent that asked for the map: opened as soon as the splash screen has routed
                LaunchedEffect(debugMapAsked, shell.booted) {
                    if (debugMapAsked > 0 && shell.booted && shell.top != Dest.DevMap) shell.go(Dest.DevMap)
                }
                // the walkie-talkie notification: home, then the group screen (rule 10: back from it goes home)
                LaunchedEffect(groupAsked, shell.booted) {
                    if (groupAsked > 0 && shell.booted && prefs.onboardDone) {
                        groupAsked = 0
                        shell.tab = Tab.Home
                        // guidance keeps its screen under the group screen, as it would come back over it anyway
                        shell.start(*listOfNotNull(Dest.Tabs, Dest.NavGo.takeIf { app.skiin.nav.NavGuidance.active }, Dest.Group).toTypedArray())
                    }
                }
                // a file opened from another app: the transfer screen with the import question, as after picking
                // the file in "ייבוא". Before the first run ended nothing is imported: the consent comes first.
                // The address is kept until the transfer model really took it: the model runs one flow at a time and
                // ignores a call made while another runs, so a file opened during a sync or an export waits for it to
                // end (and for its result to be closed) instead of being dropped without a word. importAsked is not
                // reset here: it is a key of this effect, and resetting it would cancel the wait.
                LaunchedEffect(importAsked, shell.booted) {
                    val uri = importUri
                    if (importAsked > 0 && shell.booted && uri != null) {
                        if (!prefs.onboardDone) {
                            importUri = null
                            return@LaunchedEffect
                        }
                        var waited = false
                        while (true) {
                            val st = TransferModel.state.value
                            if (OpenWith.handOver(TransferModel.running, waited, st.note != null || st.ask != null)) {
                                // only the table of contents is read; nothing changes before "ייבא" (TransferModel).
                                // Typed Any so that an answer of false ("another flow got in first") is honoured
                                // whether or not the model reports one.
                                val started: Any = TransferModel.pickedForImport(applicationContext, uri)
                                if (started != false) break
                            }
                            if (!waited) {
                                waited = true
                                // the running flow's progress is what the user sees meanwhile, with a word about the file
                                if (shell.top !is Dest.Transfer) shell.go(Dest.Transfer())
                                Toast.makeText(applicationContext, R.string.openwith_waits, Toast.LENGTH_LONG).show()
                            }
                            delay(IMPORT_WAIT_MS)
                        }
                        // not a newer file that came meanwhile (it restarts this effect with its own address)
                        if (importUri == uri) importUri = null
                        if (shell.top !is Dest.Transfer) shell.go(Dest.Transfer())
                    }
                }
                // The QR of the old phone. Before the first run ended nothing opens (the consent comes first): the
                // code waits, at most the 10 minutes it lives, and the screen opens when the first run is done
                // (shell.top is a key for that: it changes when the tabs start). A link that comes while the screen
                // already shows an older code takes its place, unless an account is moving right now.
                val top = shell.top
                LaunchedEffect(moveAsked, shell.booted, top) {
                    if (!shell.booted || top == null) return@LaunchedEffect
                    // in the first run the link is used only by "העברה מטלפון ישן" itself, which opens after the consent was saved
                    if (!prefs.onboardDone && top !is Dest.MoveIn) return@LaunchedEffect
                    val code = app.skiin.handover.MoveLinkBox.waiting(applicationContext) ?: return@LaunchedEffect
                    when (MoveLinkOpen.of(onTop = (top as? Dest.MoveIn)?.let { it.code ?: "" }, code = code, idle = app.skiin.handover.MoveInFlow.idle)) {
                        MoveLinkOpen.OPEN -> shell.go(Dest.MoveIn(code))
                        MoveLinkOpen.REPLACE -> {
                            shell.back()
                            shell.go(Dest.MoveIn(code))
                        }
                        MoveLinkOpen.NOTHING -> Unit
                    }
                    app.skiin.handover.MoveLinkBox.forget(applicationContext)
                }
                val insets = WindowInsets.systemBars.asPaddingValues()
                CompositionLocalProvider(LocalBars provides Bars(insets.calculateTopPadding(), insets.calculateBottomPadding())) {
                    AppShell(shell, prefs)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        debugIntent(intent)
        if (WalkieNotes.opensGroup(intent)) groupAsked++
        if (app.skiin.site.SiteNotes.opensQuestion(intent)) debugMapAsked++
        openedFile(intent)
        movedLink(intent)
    }

    /** The QR of the old phone: the code it carries opens "העברה מטלפון ישן" with the digits filled in. */
    private fun movedLink(intent: Intent?) {
        if (intent == null || OpenWith.fromHistory(intent.flags)) return
        val code = app.skiin.handover.MoveLinks.code(intent) ?: return
        app.skiin.handover.MoveLinkBox.keep(applicationContext, code)
        moveAsked++
        // not dropped without a word: the first run goes on, and the move opens after it
        if (!Prefs(this).onboardDone && shell.top !is Dest.MoveIn) Toast.makeText(applicationContext, R.string.mv_link_waits, Toast.LENGTH_LONG).show()
    }

    /** The file that still waits for the transfer model survives a rotation; a handed-over one is not asked about again. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        importUri?.let { outState.putString(KEY_IMPORT_URI, it.toString()) }
    }

    /** "פתח באמצעות" on an export file (the intent filters of the manifest): remembered until the shell has routed. */
    private fun openedFile(intent: Intent?) {
        if (intent == null) return
        // The same intent given again by the list of recent apps is not a new "open with": without this the import
        // question (or "הקובץ לא נקרא", once the grant is gone) came back on every return to the app.
        if (OpenWith.fromHistory(intent.flags)) return
        val uri = intent.data ?: return
        if (!OpenWith.accepts(intent.action, uri.scheme)) return
        importUri = uri
        importAsked++
    }

    /**
     * Debug builds only, for scripted views of the 3D map over adb:
     * `am start --activity-single-top -n <package>/app.skiin.ui.MainActivity --ez map3d true --ef e -1900 --ef n 1600
     * --ef dist 3000 --ef tilt 60 --ef heading 180 --ez fps true`. e, n are site metres; tilt is degrees from
     * straight down; heading is the compass direction of view. Without e and n only the map is opened.
     */
    private fun debugIntent(intent: Intent?) {
        if (intent == null || applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        if (!intent.getBooleanExtra(EXTRA_MAP3D, false)) return
        Map3dDebug.fps = intent.getBooleanExtra(EXTRA_FPS, false)
        Map3dDebug.off = intent.getIntExtra(EXTRA_OFF, 0)
        if (intent.hasExtra(EXTRA_E) && intent.hasExtra(EXTRA_N)) {
            Map3dDebug.look = Map3dDebug.Look(
                intent.getFloatExtra(EXTRA_E, 0f).toDouble(), intent.getFloatExtra(EXTRA_N, 0f).toDouble(),
                intent.getFloatExtra(EXTRA_DIST, 0f).toDouble(), intent.getFloatExtra(EXTRA_TILT, Float.NaN).toDouble(),
                intent.getFloatExtra(EXTRA_HEADING, 0f).toDouble(),
            )
        }
        shell.map.devEntry = true   // the scripted map stays "חי" wherever the phone is
        debugMapAsked++
    }

    private companion object {
        const val EXTRA_MAP3D = "map3d"
        const val EXTRA_FPS = "fps"
        /** `--ei off <mask>`: layers of the 3D map to leave out, see [Map3dDebug.off]. */
        const val EXTRA_OFF = "off"
        const val EXTRA_E = "e"
        const val EXTRA_N = "n"
        const val EXTRA_DIST = "dist"
        const val EXTRA_TILT = "tilt"
        const val EXTRA_HEADING = "heading"
        const val KEY_IMPORT_URI = "app.skiin.import_uri"
        /** How often a waiting file looks whether the transfer model is free. */
        const val IMPORT_WAIT_MS = 500L
    }
}

/** What a link of the QR does when it comes: plain, so a test can show it. */
enum class MoveLinkOpen {
    OPEN, REPLACE, NOTHING;

    companion object {
        /**
         * [onTop]: the code of "העברה מטלפון ישן" when that screen is on top ("" when it was opened without one), null
         * when another screen is. [idle]: no account is being asked about or moved there. The same code again changes
         * nothing; another code takes the screen's place, unless the screen is busy, and then the link is let go.
         */
        fun of(onTop: String?, code: String, idle: Boolean): MoveLinkOpen = when {
            onTop == null -> OPEN
            onTop == code || !idle -> NOTHING
            else -> REPLACE
        }
    }
}

/**
 * Which intents are a file handed over by another app for import (spec 11: "פתיחת קובץ ייצוא מאפליקציה אחרת ... פותחת
 * את שאלת הייבוא"). Only a view of a content address: another app cannot hand over a plain file path on today's
 * Android, and the app holds no storage permission to read one. Whether it is an export file at all is decided by
 * its content when it is read, not by its name or type.
 */
object OpenWith {
    fun accepts(action: String?, scheme: String?): Boolean = action == Intent.ACTION_VIEW && scheme == "content"

    /**
     * Whether the intent with these [flags] is an old one that Android gave again because the task was reopened from
     * the list of recent apps. Such a file was already asked about once (as WalkieNotes.opensGroup and
     * SiteNotes.opensQuestion do for their taps).
     */
    fun fromHistory(flags: Int): Boolean = flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0

    /**
     * Whether an opened file can be given to the transfer model now. Never while a flow runs: the model would ignore
     * it. A file that had to wait ([waited]) also waits until the result or the question the other flow left
     * ([shown]) was closed, since reading the file replaces what the transfer screen shows. A file that did not wait
     * goes at once, as a file picked in "ייבוא" does.
     */
    fun handOver(running: Boolean, waited: Boolean, shown: Boolean): Boolean = !running && !(waited && shown)
}

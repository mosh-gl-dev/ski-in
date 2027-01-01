package app.skiin.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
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
import app.skiin.group.WalkieNotes
import app.skiin.map3d.Map3dDebug
import app.skiin.transfer.TransferModel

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

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        debugIntent(intent)
        if (savedInstanceState == null && WalkieNotes.opensGroup(intent)) groupAsked++
        // not after a rotation: the file was already asked about once
        if (savedInstanceState == null) openedFile(intent)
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
                LaunchedEffect(importAsked, shell.booted) {
                    if (importAsked > 0 && shell.booted) {
                        val uri = importUri
                        importAsked = 0
                        importUri = null
                        if (uri != null && prefs.onboardDone) {
                            // only the table of contents is read; nothing changes before "ייבא" (TransferModel)
                            TransferModel.pickedForImport(applicationContext, uri)
                            shell.go(Dest.Transfer())
                        }
                    }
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
    }

    /** "פתח באמצעות" on an export file (the intent filters of the manifest): remembered until the shell has routed. */
    private fun openedFile(intent: Intent?) {
        if (intent == null) return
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
}

package app.skiin.onboard

import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.skiin.Prefs
import app.skiin.core.Rules

/**
 * The permission step with Android behind it: it reads what is granted every time the screen comes back,
 * sends one request per tap on "אשר", and remembers refusals and skips in [Prefs].
 * Opened again after the first run ([firstRun] false) it starts with nothing skipped, so that the first
 * missing permission carries the button, and the skips of the first run stay as they were saved.
 */
@Composable
fun PermissionsRoute(prefs: Prefs, firstRun: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(PermAndroid.granted(context)) }
    var coarseOnly by remember { mutableStateOf(PermAndroid.coarseOnly(context)) }
    var skipped by remember {
        mutableStateOf(if (firstRun) prefs.skippedPerms.mapNotNull { n -> Perm.entries.find { it.name == n } }.toSet() else emptySet())
    }
    var instant by remember { mutableStateOf(emptySet<Perm>()) } // refused by Android with no window shown
    var tick by remember { mutableStateOf(0) } // a refusal was counted: read the counts again
    // saved, because Android may rebuild the activity under its own window (rotation) before the answer comes
    var asked by rememberSaveable { mutableStateOf<Perm?>(null) }
    var askedAt by rememberSaveable { mutableStateOf(0L) }

    fun reread() {
        granted = PermAndroid.granted(context)
        coarseOnly = PermAndroid.coarseOnly(context)
    }

    /** Counts a refusal. Returns the permission when Android refused it by itself, with no window shown ([fromWindow] only). */
    fun answered(fromWindow: Boolean): Perm? {
        val p = asked ?: return null
        asked = null
        reread()
        if (p in granted) return null
        prefs.addDenial(p.name)
        tick++
        if (!fromWindow || SystemClock.elapsedRealtime() - askedAt >= Rules.PERMISSION_INSTANT_REFUSAL_MS) return null
        instant = instant + p
        return p
    }

    val screen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answered(fromWindow = false) }

    fun open(p: Perm, intent: Intent, fallback: Intent) {
        asked = p
        askedAt = SystemClock.elapsedRealtime()
        try {
            screen.launch(intent)
        } catch (_: Throwable) {
            try { screen.launch(fallback) } catch (_: Throwable) { asked = null }
        }
    }

    fun openSettings(p: Perm) = open(p, PermAndroid.appSettings(context), Intent(android.provider.Settings.ACTION_SETTINGS))

    val window = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Android showed nothing: the tap must still open something, so it goes on to Android's settings
        answered(fromWindow = true)?.let { openSettings(it) }
    }
    LifecycleResumeEffect(Unit) {
        reread()
        onPauseOrDispose { }
    }

    val refused = remember(tick, granted) { Perm.entries.filter { prefs.denials(it.name) > 0 && it !in granted }.toSet() }
    val blocked = remember(tick, granted, instant) {
        Perm.entries.filter {
            it != Perm.Battery && it !in granted &&
                (prefs.denials(it.name) >= Rules.PERMISSION_ASKS_BEFORE_SETTINGS || it in instant)
        }.toSet()
    }
    val state = PermState(granted, coarseOnly, refused, skipped - granted, blocked)

    fun setSkipped(s: Set<Perm>) {
        skipped = s
        if (firstRun) prefs.skippedPerms = s.map { it.name }.toSet()
    }

    PermissionsScreen(
        state = state,
        firstRun = firstRun,
        onBack = onBack,
        onApprove = { p ->
            val names = PermAndroid.names(p)
            when {
                p == Perm.Battery -> open(p, PermAndroid.batteryRequest(context), PermAndroid.batteryList())
                state.needsSettings(p) || names.isEmpty() -> openSettings(p)
                else -> {
                    asked = p
                    askedAt = SystemClock.elapsedRealtime()
                    try { window.launch(names) } catch (_: Throwable) { asked = null }
                }
            }
        },
        onSkip = { p -> setSkipped(skipped + p) },
        onReopen = { p -> setSkipped(skipped - p) },
        onDone = onDone,
    )
}

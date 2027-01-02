package app.skiin.group

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.skiin.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The one event line of the group, shared by everyone who needs it: the screens that show the group (only while they
 * are on screen) and the recording at a site (so that a walkie-talkie message plays with the screen off, spec 05).
 * One connection however many hold it; it closes when the last one lets go.
 */
object GroupLine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val holders = mutableSetOf<Any>()
    private var job: Job? = null
    private var closing: Job? = null
    private val recording = Any()
    /** Moving from one screen to the next lets go and holds again at once: the line stays through such a gap. */
    private const val GRACE_MS = 3_000L

    @Synchronized
    fun hold(ctx: Context, who: Any) {
        val app = ctx.applicationContext
        holders += who
        closing?.cancel()
        closing = null
        Walkie.attach(app)                                       // the walkie follows the same state
        // a line that ended by itself (the account moved to another phone) is opened again by the next holder
        if (job?.isActive != true) job = scope.launch { GroupRepo.listen(app) }
    }

    @Synchronized
    fun drop(who: Any) {
        holders -= who
        if (holders.isEmpty() && closing == null) closing = scope.launch {
            delay(GRACE_MS)
            synchronized(this@GroupLine) {
                if (holders.isEmpty()) {
                    job?.cancel()
                    job = null
                }
                closing = null
            }
        }
    }

    /**
     * "מחק הכול" (the account's wipe): the line of the erased account closes now and nobody holds it any more, so
     * it is not read on, and not opened again, with what is being deleted. The next screen that holds it opens a
     * new one. Safe on any thread.
     */
    @Synchronized
    fun stop() {
        closing?.cancel()
        closing = null
        job?.cancel()
        job = null
        holders.clear()
    }

    /** A new group (made or joined here): the line starts again at once instead of after the 15 s wait for a group. */
    @Synchronized
    fun restart(ctx: Context) {
        job?.cancel()
        job = null
        if (holders.isNotEmpty()) {
            val app = ctx.applicationContext
            job = scope.launch { GroupRepo.listen(app) }
        }
    }

    /**
     * The recording holds the line while it runs at a site, in a group, with the walkie-talkie on. Until there are push
     * messages (Firebase) this is how a message reaches a phone in a pocket. The phone is awake for the GPS anyway.
     */
    fun recording(ctx: Context, on: Boolean) {
        val want = on && Prefs(ctx).let { it.groupId.isNotEmpty() && it.walkie }
        synchronized(this) {
            if (want == (recording in holders)) return
            if (want) hold(ctx, recording) else drop(recording)
        }
    }
}

/**
 * Holds the group line while the calling screen is on screen (started), and lets go in the background.
 * [always]: also without a group (the group screen, which must notice a group joined from elsewhere).
 */
@Composable
fun HoldGroupLine(always: Boolean = false) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // read on every return to the screen: a group joined meanwhile counts
            if (!always && Prefs(context).groupId.isEmpty()) {
                GroupRepo.warm(context)
                return@repeatOnLifecycle
            }
            val me = Any()
            GroupLine.hold(context, me)
            try {
                awaitCancellation()
            } finally {
                GroupLine.drop(me)
            }
        }
    }
}

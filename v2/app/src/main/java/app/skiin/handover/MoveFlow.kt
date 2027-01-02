package app.skiin.handover

import android.content.Context
import app.skiin.core.handover.MoveCode
import app.skiin.core.handover.MoveProblem
import app.skiin.net.Api
import app.skiin.transfer.PhoneDays
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun problemOf(e: Throwable?): MoveProblem = (e as? Api.Fail)?.let { MoveProblem.of(it.status, it.code) } ?: MoveProblem.OTHER

/** Plain decisions of "העברה מטלפון ישן" as a screen that is built again and again, so a test can show them. */
object MoveInRules {
    /** The server is being asked, or the account is moving: nothing leaves the screen and nothing starts beside it. */
    fun busy(s: MoveInStep): Boolean = when (s) {
        is MoveInStep.Type -> s.busy
        is MoveInStep.Found -> s.busy
        MoveInStep.Resuming -> true
        is MoveInStep.Done -> false
    }

    /**
     * The screen is opened anew (not turned): does it go on showing [s], which is about the code [shown], or start
     * from the field. It goes on while the account is moving, whatever opened it, and on "החשבון עבר לטלפון הזה" of
     * the very code the link [link] brings (the link opened again). Never is a code that was already used asked
     * about again by itself.
     */
    fun keeps(s: MoveInStep, shown: String?, link: String?): Boolean = when (s) {
        is MoveInStep.Found -> s.busy
        MoveInStep.Resuming -> true
        is MoveInStep.Done -> link != null && link == shown
        is MoveInStep.Type -> false
    }

    /** What the screen shows after a take that failed with [problem]; [waits]: the claim is kept and goes again. */
    fun afterFailedTake(found: MoveInStep.Found, problem: MoveProblem, waits: Boolean): MoveInStep =
        if (waits) found.copy(busy = false, problem = problem) else MoveInStep.Type(problem = problem)
}

/**
 * Where "העברה מטלפון ישן" stands, kept while the app lives and not in the screen: the activity is built again when
 * the phone is turned, and a screen that kept the step itself came back at the code field, asked the server about a
 * code that was just used ("הקוד פג") and lost "החשבון עבר לטלפון הזה". The take itself runs here too, so it goes on
 * and its result is shown whatever happens to the screen. Called on the main thread.
 */
object MoveInFlow {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val stepFlow = MutableStateFlow<MoveInStep>(MoveInStep.Type())
    private val typedFlow = MutableStateFlow("")
    /** The code [step] is about, once the server was asked about it. */
    private var code: String? = null
    /** Counts the questions: an answer that comes after the screen started over is dropped. */
    private var round = 0

    val step: StateFlow<MoveInStep> = stepFlow
    /** The digits in the field. */
    val typed: StateFlow<String> = typedFlow

    /** Nothing is asked or moving: the screen may be closed or given another code. */
    val idle: Boolean get() = !MoveInRules.busy(stepFlow.value)

    /**
     * The screen was opened (not turned). [link]: the code of the QR link that opened it; it is asked about at once,
     * one time. A claim that still waits for its answer is finished first.
     */
    fun enter(ctx: Context, link: String?) {
        val app = ctx.applicationContext
        if (MoveInRules.keeps(stepFlow.value, code, link)) return
        start(MoveCode.typed(link.orEmpty()))
        val waits = MoveIn.waiting(app)
        when {
            waits != null && (link == null || link == waits) -> {
                typedFlow.value = waits
                again(app, waits)
            }
            link != null && MoveCode.clean(typedFlow.value) != null -> find(app)
        }
    }

    /** The screen was closed by the person: the next visit starts from an empty field. */
    fun leave() {
        if (idle) start("")
    }

    fun type(text: String) {
        val now = stepFlow.value
        if (now !is MoveInStep.Type || now.busy) return
        typedFlow.value = MoveCode.typed(text)
        // a problem said about the digits before is not about these
        if (now.problem != null) stepFlow.value = MoveInStep.Type()
    }

    /** "המשך": whose account the code is of, and what the account this phone holds has in it. */
    fun find(ctx: Context) {
        val app = ctx.applicationContext
        val now = stepFlow.value
        if (now !is MoveInStep.Type || now.busy) return
        val c = MoveCode.clean(typedFlow.value)
        if (c == null) {
            stepFlow.value = MoveInStep.Type(problem = MoveProblem.BAD_CODE)
            return
        }
        // this code was sent already and its answer never came: asked about again it would say "הקוד פג"
        if (MoveIn.waiting(app) == c) {
            again(app, c)
            return
        }
        val mine = ++round
        code = c
        stepFlow.value = MoveInStep.Type(busy = true)
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val found = MoveNet.find(app, c)
                    // the move puts the account in the place of the one this phone holds: said before, not after
                    val own = MoveIn.own(app)?.takeIf { !it.empty }
                    // spec 11: "בטלפון הזה יש N ימי גלישה. הם יתווספו לחשבון שעובר"
                    val days = runCatching { PhoneDays(app).ski().size }.getOrDefault(0)
                    MoveInStep.Found(found.name, found.days, days, own = own)
                }
            }
            if (round != mine) return@launch
            stepFlow.value = r.getOrNull() ?: MoveInStep.Type(problem = problemOf(r.exceptionOrNull()))
        }
    }

    /** "העבר לטלפון הזה", or with an account of this phone's own on the confirmation, "מחק אותו והעבר לטלפון הזה". */
    fun take(ctx: Context) {
        val app = ctx.applicationContext
        val now = stepFlow.value
        val c = code
        if (now !is MoveInStep.Found || now.busy || c == null) return
        val mine = ++round
        stepFlow.value = now.copy(busy = true, problem = null)
        scope.launch {
            val r = runCatching { MoveIn.take(app, c, now.days, dropOwn = now.own != null) }
            val waits = withContext(Dispatchers.IO) { MoveIn.waiting(app) } == c
            if (round != mine) return@launch
            val e = r.exceptionOrNull()
            when {
                r.isSuccess -> stepFlow.value = MoveInStep.Done(r.getOrDefault(now.days))
                !waits && e is Api.Fail && e.status == 409 && e.code == MoveIn.OWN -> {
                    // the account of this phone got something in it since it was looked at: asked again, and said
                    stepFlow.value = MoveInStep.Type()
                    find(app)
                }
                else -> stepFlow.value = MoveInRules.afterFailedTake(now, problemOf(e), waits)
            }
        }
    }

    /** "בטל" on the confirmation: back to the code. */
    fun cancel() {
        val now = stepFlow.value
        if (now is MoveInStep.Found && !now.busy) {
            round++
            stepFlow.value = MoveInStep.Type()
        }
    }

    private fun start(typed: String) {
        round++
        code = null
        typedFlow.value = typed
        stepFlow.value = MoveInStep.Type()
    }

    /** The claim of [c] that waits goes again. */
    private fun again(app: Context, c: String) {
        val mine = ++round
        code = c
        stepFlow.value = MoveInStep.Resuming
        scope.launch {
            val r = runCatching { MoveIn.resume(app) }
            if (round != mine) return@launch
            val days = r.getOrNull()
            stepFlow.value = when {
                days != null -> MoveInStep.Done(days)
                // finished meanwhile by the start of the app: the shell says so
                r.isSuccess -> MoveInStep.Type()
                else -> MoveInStep.Type(problem = problemOf(r.exceptionOrNull()))
            }
        }
    }
}

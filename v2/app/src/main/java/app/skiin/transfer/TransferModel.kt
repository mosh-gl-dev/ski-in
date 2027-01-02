package app.skiin.transfer

import app.skiin.work.WorkPlan
import app.skiin.work.StepEnd
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import androidx.annotation.StringRes
import app.skiin.BuildConfig
import app.skiin.Prefs
import app.skiin.R
import app.skiin.avatar.AvatarSync
import app.skiin.avatar.MyAvatar
import app.skiin.core.Rules
import app.skiin.core.avatar.Avatar
import app.skiin.core.packs.PackNet
import app.skiin.core.transfer.BackupCheck
import app.skiin.core.transfer.BackupStep
import app.skiin.core.transfer.BoundedRead
import app.skiin.core.transfer.DayMerge
import app.skiin.core.transfer.DeletedDays
import app.skiin.core.transfer.ExportDay
import app.skiin.core.transfer.HotelPoint
import app.skiin.core.transfer.Hotels
import app.skiin.core.transfer.Manifest
import app.skiin.core.transfer.Merge
import app.skiin.core.transfer.MergeCount
import app.skiin.core.transfer.ReadEnd
import app.skiin.core.transfer.SkiinFile
import app.skiin.core.transfer.SyncPlan
import app.skiin.core.transfer.TransferCount
import app.skiin.core.transfer.TransferError
import app.skiin.core.transfer.TransferRules
import app.skiin.net.Api
import app.skiin.packs.PackNets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicReference

/** The four flows of spec 11, "ייצוא, ייבוא, גיבוי ושחזור", and "גבה עכשיו בסלולר". */
enum class Flow { Export, Import, Restore, Sync, BackupNow }

/** A question waiting for the user. */
sealed interface Ask {
    /** "בקובץ N ימי גלישה, מ-[תאריך] עד [תאריך]. לייבא?" */
    data class Import(val uri: Uri, val days: Int, val first: LocalDate, val last: LocalDate) : Ask
    /** "נמצאו N ימי גלישה ב-M חופשות" with "שחזר". */
    data class Restore(val days: Int, val holidays: Int) : Ask
    /** The size in MB before moving it on mobile data: "להוריד בסלולר?" (restore) or above 5 MB (sync, backup). */
    data class Cellular(val flow: Flow, val mb: Long) : Ask
    /**
     * "שחזור מגיבוי" on a phone whose account is new and has no backup, or that holds no account: the identification
     * of the earlier account opens ("העברה מטלפון ישן"), and nothing is brought down (spec 10, rule 4).
     */
    data object Identify : Ask
}

/** What the screen says when a flow ended. */
sealed interface Note {
    /** "נוספו N ימים, עודכנו K, M כבר היו". */
    data class Result(val flow: Flow, val count: MergeCount) : Note
    data class Exported(val days: Int) : Note
    /** A sentence of the string files, with its one number when it has one. */
    data class Say(@StringRes val text: Int, val arg: Long? = null) : Note
}

/** Everything the transfer screen shows; the flows outlive the screen, so this lives in [TransferModel]. */
data class TransferState(
    val busy: Flow? = null,
    /** Days done and the days of the flow, for "מייבא יום N מתוך M"; of = 0 while it is still counting. */
    val done: Int = 0,
    val of: Int = 0,
    /** The days are being processed again before the result shows. */
    val reading: Boolean = false,
    val ask: Ask? = null,
    val note: Note? = null,
)

/**
 * Runs export, import, restore, sync and the automatic backup off the main thread, one at a time, for as long as the
 * process lives. Every flow ends in a [Note]; import and restore never delete anything from the phone (spec 11).
 */
object TransferModel {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flow = MutableStateFlow(TransferState())
    private var job: Job? = null
    @Volatile private var stopped = false
    /** What the cellular question is about, until it is answered. */
    private var pending: (suspend () -> Unit)? = null
    /** The question now in the state was put by the restore that follows a move ([autoRestore]), not by a tap here. */
    @Volatile private var autoAsk = false
    /** How many screens of the move between phones show now: only there is that question put, and answered. */
    private val moveScreens = java.util.concurrent.atomic.AtomicInteger(0)
    /**
     * Held by whatever changes the days of the backup on the server: a backup or a sync, and the deletion of single
     * days ([sendDeleted]). Without it a day deleted while its copy goes up could be deleted on the server first and
     * arrive there a moment later, and then come back in a restore.
     */
    private val serverDays = Mutex()

    val state: StateFlow<TransferState> get() = flow

    val running: Boolean get() = job?.isActive == true

    /** "עצור": what was already done stays. */
    fun stop() {
        stopped = true
    }

    fun dismiss() = flow.update { it.copy(note = null, ask = null) }

    private fun run(f: Flow, work: suspend () -> Unit) {
        start(f, work)
    }

    /** Starts [work] as the flow [f]. False when another flow is running: nothing was started and nothing changed. */
    private fun start(f: Flow, work: suspend () -> Unit): Boolean {
        if (running) return false
        stopped = false
        autoAsk = false
        flow.value = TransferState(busy = f)
        job = scope.launch {
            try {
                work()
            } catch (e: Api.Fail) {
                if (RestoreRules.movedAway(e.status, e.code)) {
                    // the account of this phone moved to another phone: a restore leads to the identification, and
                    // the rest say why nothing went instead of "נכשל"
                    if (f == Flow.Restore) end(null, Ask.Identify) else end(Note.Say(R.string.w7_tr_moved))
                    return@launch
                }
                val text = if (e.status == 0) (if (f == Flow.Sync) R.string.tr_no_signal_sync else R.string.tr_no_signal) else R.string.tr_failed
                end(Note.Say(text))
            } catch (e: Exception) {
                // the reason is not logged: a message of a reader may quote a line of a recording
                android.util.Log.e("SkiIn", "transfer: ${f.name} failed (" + e.javaClass.simpleName + ")")
                end(Note.Say(R.string.tr_failed))
            }
        }
        return true
    }

    private fun end(n: Note?, ask: Ask? = null) {
        flow.value = TransferState(note = n, ask = ask)
    }

    private fun progress(done: Int, of: Int) = flow.update { it.copy(done = done, of = of) }

    /** Recomputes holidays, statistics and records before the result shows (spec 11). */
    private suspend fun reread(days: PhoneDays, n: Note) {
        flow.update { it.copy(reading = true) }
        days.settled()
        end(n)
    }

    // ------------------------------------------------------------------ export

    /** Writes every ski day into [uri], a file the user created in Android's save dialog. */
    fun export(ctx: Context, uri: Uri) = run(Flow.Export) {
        val app = ctx.applicationContext
        val days = PhoneDays(app)
        val list = days.ski()
        if (list.isEmpty()) return@run end(Note.Say(R.string.set_export_none))
        progress(0, list.size)
        // The figure as it is saved on the phone goes with the days (spec 05: "הדמות נכללת בגיבוי, בייצוא ובייבוא");
        // a phone that never saved one writes none. The display name stays out: the file names nobody (SkiinFile).
        val prefs = Prefs(app)
        val figure = Avatar.decode(prefs.myAvatar)
        val m = Manifest(
            TransferRules.FORMAT_VERSION, LocalDate.now(), BuildConfig.VERSION_NAME, Rules.DAY_RULES_VERSION, list,
            figure, if (figure == null) 0L else prefs.myAvatarMs,
            // the hotel of each holiday, one a site (spec 11: "ונקודת המלון של כל חופשה")
            hotels = HotelPoints.all(app),
        )
        try {
            val out = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("no stream")
            out.use { SkiinFile.write(it, m, days::lines, { n -> progress(n, list.size) }, { stopped }) }
        } catch (e: IOException) {
            drop(app, uri)
            val full = (e.message ?: "").let { it.contains("ENOSPC") || it.contains("No space", ignoreCase = true) }
            return@run end(if (full) Note.Say(R.string.tr_export_space, TransferCount.mb(list.sumOf { days.bytes(it.date) })) else Note.Say(R.string.tr_export_failed))
        }
        if (stopped) {
            drop(app, uri)
            return@run end(null)
        }
        end(Note.Exported(list.size))
    }

    /** A file left half written is no export: it goes. */
    private fun drop(ctx: Context, uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, uri) }
    }

    // ------------------------------------------------------------------ import

    /**
     * Reads only the table of contents of the picked file and asks before anything changes. Returns false when
     * another flow is running: the file was not looked at, and the caller says so (a file opened from another app
     * would otherwise be dropped without a word).
     *
     * The file is served by whatever app handed it over, and a provider that never answers cannot be interrupted.
     * So the read is waited for on the side ([BoundedRead]): for [TransferRules.OPEN_FILE_TIMEOUT_MS] at most, and
     * only until "עצור". A read that was given up is cancelled where the provider listens and left to end by itself;
     * this flow ends either way, so the other flows are not held for the life of the process.
     */
    fun pickedForImport(ctx: Context, uri: Uri): Boolean = start(Flow.Import) {
        val signal = CancellationSignal()
        val opened = AtomicReference<Closeable?>(null)
        val got = BoundedRead.run(
            timeoutMs = TransferRules.OPEN_FILE_TIMEOUT_MS,
            stopped = { stopped },
            giveUp = {
                // a provider blocked in its open hears the signal; one blocked in a read loses its stream
                runCatching { signal.cancel() }
                runCatching { opened.get()?.close() }
            },
            read = {
                // what openInputStream does for a content address, with a signal the wait can cancel
                val fd = ctx.contentResolver.openAssetFileDescriptor(uri, "r", signal) ?: throw TransferError(TransferError.Kind.Unreadable)
                val input = try { fd.createInputStream() } catch (e: IOException) {
                    runCatching { fd.close() }
                    throw e
                }
                input.use {
                    opened.set(it)
                    SkiinFile.readManifest(it)
                }
            },
        )
        val m: Manifest = when (got) {
            is ReadEnd.Done -> got.value
            // "עצור": nothing was read into the phone, so there is nothing to say
            is ReadEnd.Stopped -> return@start end(null)
            is ReadEnd.TimedOut -> return@start end(Note.Say(R.string.tr_bad_file))
            is ReadEnd.Failed -> {
                // not there, not allowed, not an export: nothing changed, whatever the reason
                val e = got.error
                return@start end(Note.Say(if (e is TransferError && e.kind == TransferError.Kind.Newer) R.string.tr_newer else R.string.tr_bad_file))
            }
        }
        val first = m.first
        val last = m.last
        if (first == null || last == null) return@start end(Note.Say(R.string.tr_bad_file))
        end(null, Ask.Import(uri, m.days.size, first, last))
    }

    /** "ייבא": merges day by day by spec 10, rule 4. A day cut in the middle is not kept; a second import completes it. */
    fun import(ctx: Context, uri: Uri) = run(Flow.Import) {
        val app = ctx.applicationContext
        val days = PhoneDays(app)
        val local = days.all().associateBy { it.date }
        var count = MergeCount()
        var n = 0
        var head: Manifest? = null
        // "מחק הכול" while this runs: the hotels of the file are not written after it
        val hotelEra = HotelPoints.era(app)
        try {
            val first = app.contentResolver.openInputStream(uri)?.use { SkiinFile.readManifest(it) }
                ?: throw TransferError(TransferError.Kind.Unreadable)
            head = first
            val total = first.days.size
            progress(0, total)
            app.contentResolver.openInputStream(uri)?.use { input ->
                SkiinFile.read(input, { day, lines ->
                    n++
                    count += merge(days, local[day.date], day, lines, fromFile = true)
                    progress(n, total)
                }, { stopped })
            } ?: throw TransferError(TransferError.Kind.Unreadable)
        } catch (e: TransferError) {
            if (count == MergeCount()) return@run end(Note.Say(if (e.kind == TransferError.Kind.Newer) R.string.tr_newer else R.string.tr_bad_file))
        } catch (_: IOException) {
            // the file broke inside a day: that day was dropped, the ones before it stay
        }
        if (!stopped) takeFigure(app, head)
        // the hotels of the file: for each site the later marking stays, and nothing is taken away
        if (!stopped) head?.let { HotelPoints.take(app, it.hotels, hotelEra) }
        reread(days, Note.Result(Flow.Import, count))
    }

    /**
     * The figure of an imported file (spec 05: "הדמות נכללת בגיבוי, בייצוא ובייבוא"). The phone keeps its own unless
     * it never saved one or the file's was saved later (MyAvatar.takeImported); import takes nothing away, so a file
     * without a figure changes nothing. A figure that was taken is the account's figure from now on, so it goes to
     * the server like a save made on this phone, without the "no signal" note of the editor.
     */
    private fun takeFigure(app: Context, m: Manifest?) {
        if (m == null) return
        val figure = m.avatar ?: return
        if (MyAvatar.takeImported(app, figure, m.avatarMs)) AvatarSync.saved(app, offlineNote = false)
    }

    /**
     * One incoming day against the phone's copy; the phone keeps a day being recorded right now. A day the user
     * deleted here does not come back from the backup, also when it was deleted while the flow runs; only a file
     * that holds it brings it back ([fromFile]; spec 11: "יום שנמחק יכול לחזור רק בייבוא של קובץ ישן שכולל אותו").
     * Such a day stays in the list of deleted days on purpose: the copy in the backup is still the deleted one, and
     * the next sync removes it and sends the day as it is now ([SyncPlan.of]).
     */
    private fun merge(days: PhoneDays, local: ExportDay?, incoming: ExportDay, lines: Sequence<String>, fromFile: Boolean = false): Merge {
        if (days.busy(incoming.date)) return Merge.Keep
        if (!fromFile && days.deleted(incoming.date)) return Merge.Keep
        val m = DayMerge.decide(local, incoming)
        if (m == Merge.Keep) return m
        // the table of contents only promised the recording time: the day itself decides
        val wrote = days.write(incoming.date, lines) { ms -> local == null || ms >= local.recordedMs + TransferRules.REPLACE_LONGER_MS }
        return if (wrote) m else Merge.Keep
    }

    // ------------------------------------------------------------------ restore

    /** "שחזור מגיבוי": what the backup holds that the phone lacks. */
    fun checkRestore(ctx: Context) = run(Flow.Restore) {
        val app = ctx.applicationContext
        // a phone that holds no account has no backup to look at, and no account is made for the question
        if (RestoreRules.before(Api.parked(app), Api.account(app) != null) == RestoreStart.IDENTIFY) return@run end(null, Ask.Identify)
        val days = PhoneDays(app)
        val listed = BackupNet.list(app)
        // spec 11: "כשהחשבון שבטלפון חדש ואין לו גיבוי: פותחת את זיהוי החשבון הקודם"
        val identified = RestoreRules.identified(TransferPrefs(app).movedIn, Api.account(app))
        if (RestoreRules.afterList(identified, listed.size) == RestoreStart.IDENTIFY) return@run end(null, Ask.Identify)
        val missing = missing(app, days, listed)
        if (missing.isEmpty()) return@run end(Note.Say(R.string.tr_restore_none))
        end(null, Ask.Restore(missing.size, TransferCount.holidays(missing.map { it.first.day })))
    }

    /** "שחזר": asks first on mobile data, with the size. */
    fun restore(ctx: Context) = run(Flow.Restore) {
        val app = ctx.applicationContext
        val days = PhoneDays(app)
        val missing = missing(app, days)
        if (missing.isEmpty()) return@run end(Note.Say(R.string.tr_restore_none))
        val go: suspend () -> Unit = { download(app, days, missing, Flow.Restore, same = 0) }
        if (PackNets.now(app) != PackNet.Wifi) {
            pending = go
            return@run end(null, Ask.Cellular(Flow.Restore, TransferCount.mb(missing.sumOf { it.first.bytes })))
        }
        go()
    }

    /**
     * The account [account] came to this phone by a move between phones (app.skiin.handover): it is the identified
     * one from now on, and its ski days start to come down by themselves (spec 11, "החשבון שלי": "ימי הגלישה יורדים
     * ברקע עם מד התקדמות, ב-Wi-Fi כברירת מחדל"). On mobile data the question of the restore is put, with the size;
     * answered "חכה ל-Wi-Fi", or with no answer, the days come down at the next opening of the app on Wi-Fi.
     */
    fun afterMove(ctx: Context, account: String) {
        val app = ctx.applicationContext
        TransferPrefs(app).apply {
            movedIn = account
            restoreDue = true
            restoreFails = 0
            restoreFailMs = 0
        }
        // the question of mobile data is put only where it shows: a move that the start of the app finished, with
        // no screen of the move open, waits for Wi-Fi instead of leaving a question for another screen
        autoRestore(app, asks = moveScreens.get() > 0)
    }

    /** A screen of the move between phones is built ([shown]) or gone: see [afterMove]. */
    fun moveScreen(shown: Boolean) {
        if (shown) moveScreens.incrementAndGet() else moveScreens.updateAndGet { maxOf(0, it - 1) }
    }

    /**
     * The screen of the move was closed by the person. A question of the restore after the move that nobody
     * answered goes with it ("חכה ל-Wi-Fi": the days come down at the next opening of the app on Wi-Fi), so it does
     * not show later on the transfer screen over another action.
     */
    fun moveClosed() {
        if (!RestoreRules.dropsAsk(flow.value, autoAsk)) return
        autoAsk = false
        pending = null
        flow.update { if (RestoreRules.dropsAsk(it, true)) it.copy(ask = null) else it }
    }

    /**
     * The restore that follows a move, when one is still due for the account on the phone. [asks]: on mobile data
     * the question is put; without it the restore waits. False when nothing was started. A failure says nothing
     * and leaves the restore due: nobody asked for it just now. Failures are counted, and after a few the restore
     * starts by itself once a day only ([RestoreRules.autoTries]): one day of the backup that cannot be read must
     * not be asked for at every opening of the app.
     */
    private fun autoRestore(app: Context, asks: Boolean): Boolean {
        val prefs = TransferPrefs(app)
        if (!prefs.restoreDue || !RestoreRules.identified(prefs.movedIn, Api.account(app))) return false
        if (!asks && !RestoreRules.autoTries(prefs.restoreFails, System.currentTimeMillis() - prefs.restoreFailMs)) return false
        return start(Flow.Restore) {
            try {
                val days = PhoneDays(app)
                val missing = missing(app, days)
                when (RestoreRules.auto(due = true, missing = missing.size, wifi = PackNets.now(app) == PackNet.Wifi, asks = asks)) {
                    AutoRestore.NOTHING, AutoRestore.WAIT -> end(null)
                    AutoRestore.OVER -> {
                        prefs.restoreDue = false
                        end(null)
                    }
                    AutoRestore.DOWNLOAD -> download(app, days, missing, Flow.Restore, same = 0)
                    AutoRestore.ASK -> {
                        pending = { download(app, days, missing, Flow.Restore, same = 0) }
                        end(null, Ask.Cellular(Flow.Restore, TransferCount.mb(missing.sumOf { it.first.bytes })))
                        autoAsk = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // no signal is not the restore's failure: it is tried again at the next opening, as before
                if (RestoreRules.autoFailCounts((e as? Api.Fail)?.status)) {
                    prefs.restoreFails = prefs.restoreFails + 1
                    prefs.restoreFailMs = System.currentTimeMillis()
                }
                end(null)
            }
        }
    }

    private suspend fun missing(ctx: Context, days: PhoneDays, listed: List<BackedDay> = BackupNet.list(ctx)): List<Pair<BackedDay, Merge>> {
        // a day deleted here that is still in the backup is not offered: "אינם חוזרים בשחזור" (spec 10, rule 13)
        val back = DeletedDays.offered(listed.map { it.day }, TransferPrefs(ctx).deleted).map { it.date }.toSet()
        val server = listed.filter { it.day.date in back }
        val local = days.all().associateBy { it.date }
        return server.mapNotNull { b -> DayMerge.decide(local[b.day.date], b.day).takeIf { it != Merge.Keep }?.let { b to it } }
    }

    private suspend fun download(
        ctx: Context, days: PhoneDays, list: List<Pair<BackedDay, Merge>>, f: Flow, same: Int,
        // when the flow began, for its hotels: they are not written after "מחק הכול" (HotelPoints.era)
        hotelEra: String = HotelPoints.era(ctx),
    ) {
        flow.update { it.copy(busy = f) }
        val local = days.all().associateBy { it.date }
        val prefs = TransferPrefs(ctx)
        var count = MergeCount(kept = same)
        list.forEachIndexed { i, (b, _) ->
            if (stopped) return@forEachIndexed
            progress(i, list.size)
            // the hotel line of the day that comes down (Hotels: the first line of a day's copy)
            val hotels = ArrayList<Pair<ExportDay, HotelPoint>>()
            val lines = BackupNet.get(ctx, b.day.date)?.let { raw -> Hotels.tap(lines = raw, onHotel = { h -> hotels.add(b.day to h) }) }
            val m = if (lines == null) Merge.Keep else merge(days, local[b.day.date], b.day, lines)
            // a day that came from the backup is in it as it is now: it does not go up again
            if (m != Merge.Keep) prefs.sent = prefs.sent + (b.day.date to days.stamp(b.day.date))
            count += m
            // The hotel came with the day: the later marking of each site stays (spec 11: "ונקודת המלון של כל
            // חופשה"). Taken now and not after the last day: a later day that fails leaves this one on the phone,
            // and a day that is on the phone is never read from the backup again.
            HotelPoints.restored(ctx, hotels, hotelEra)
        }
        progress(list.size, list.size)
        // the restore that a move asked for has run, whole or until "עצור": it does not start by itself again
        if (f == Flow.Restore) prefs.restoreDue = false
        // The figure is kept with the account, not with the days: a restore asks for it again, so a phone that was
        // just moved to its old account shows the old figure with the old days (spec 05: "מגיע מהשרת: הדמות השמורה
        // בעת שחזור"). A figure saved later on this phone stays.
        AvatarSync.restored(ctx)
        reread(days, Note.Result(f, count))
    }

    /** The answer to [Ask.Cellular]: go on, or wait for Wi-Fi. */
    fun cellular(ctx: Context, go: Boolean) {
        val work = pending
        val f = (flow.value.ask as? Ask.Cellular)?.flow
        pending = null
        if (!go || work == null || f == null) return dismiss()
        run(f) { work() }
    }

    // ------------------------------------------------------------------ sync and backup

    /** "סנכרון": backs up now and brings down what the phone lacks, on any network; above 5 MB on mobile data it asks. */
    fun sync(ctx: Context) = run(Flow.Sync) { syncWork(ctx.applicationContext, Flow.Sync, down = true, ask = true) }

    /** "גבה עכשיו בסלולר": the backup only. */
    fun backupNow(ctx: Context) = run(Flow.BackupNow) { syncWork(ctx.applicationContext, Flow.BackupNow, down = false, ask = true) }

    /**
     * The automatic backup (spec 03): once in [TransferRules.BACKUP_EVERY_MS], on Wi-Fi only, up only. Called when
     * the app opens; does nothing while another flow runs or when the switch is off. A "מחק מהשרת" that waits goes
     * first, whatever the switch and the network say ([BackupCheck]).
     */
    fun maybeBackup(ctx: Context) {
        val app = ctx.applicationContext
        val prefs = TransferPrefs(app)
        val wifi = PackNets.now(app) == PackNet.Wifi
        if (wifi) prefs.lastWifiMs = System.currentTimeMillis()
        // days deleted on this phone that the server was not told of: whatever the switch and the network say
        sendDeleted(app)
        // The ski days of an account that moved to this phone and waited for Wi-Fi come down now (spec 11: "ב-Wi-Fi
        // כברירת מחדל"). The backup check of this opening follows the restore, however it ends: a restore that
        // fails again and again must not keep the days recorded on this phone out of the backup.
        if (wifi && Prefs(app).onboardDone && autoRestore(app, asks = false)) {
            val restoring = job
            scope.launch {
                restoring?.join()
                backupStep(app)
            }
            return
        }
        backupStep(app)
    }

    /** The backup check itself ([BackupCheck]); never starts a restore, so it can follow one. */
    private fun backupStep(app: Context) {
        val prefs = TransferPrefs(app)
        val wifi = PackNets.now(app) == PackNet.Wifi
        val step = BackupCheck.next(
            Prefs(app).onboardDone, Prefs(app).autoBackup, wifi, running, prefs.deleteBackupPending,
            System.currentTimeMillis() - prefs.lastBackupMs,
        )
        when (step) {
            BackupStep.Nothing -> Unit
            // both through the one gate of the quiet steps, so the background job and this never send the same twice
            BackupStep.DeleteOnServer -> scope.launch { deleteAllQuiet(app) }
            // quietly: nothing of it shows on the screen, and a failure waits for the next opening
            BackupStep.Backup -> scope.launch { backupQuiet(app) }
        }
    }

    /**
     * Deletes the whole backup on the server. The request is marked as waiting before it goes, so one that is cut
     * (no signal, the app closed in the middle) is sent again by [maybeBackup]; when the server took it the phone
     * forgets what it had sent, as nothing of it is there any more.
     */
    private fun deleteOnServer(app: Context) {
        val prefs = TransferPrefs(app)
        prefs.deleteBackupPending = true
        try {
            BackupNet.deleteAll(app)
            prefs.deleteBackupPending = false
            prefs.sent = emptyMap()
            // the hotel lines went with the days that carried them
            HotelPoints.forgetSent(app)
            prefs.backedDays = 0
            // the whole backup is gone, and with it every day that waited to be deleted from it
            prefs.dropDeleted(prefs.deleted)
        } catch (_: Exception) {
            // stays waiting
        }
    }

    private suspend fun syncWork(ctx: Context, f: Flow, down: Boolean, ask: Boolean, quiet: Boolean = false) {
        val days = PhoneDays(ctx)
        val prefs = TransferPrefs(ctx)
        val phone = days.ski()
        // The days deleted on this phone since the server was last told (spec 10, rule 13): they leave the backup,
        // are not sent and do not come down. Taken once, so a day deleted while this runs waits for the next time.
        val deleted = prefs.deleted
        // the automatic backup of a phone without ski days has nothing to say to the server, but for its deletions
        if (quiet && phone.isEmpty() && deleted.isEmpty()) return
        val server = BackupNet.list(ctx)
        val plan = SyncPlan.of(phone, days::stamp, prefs.sent, server.map { it.day }, deleted = deleted)
        val down0 = if (down) plan.download else emptyList()
        // The hotel of a site goes up inside the copies of its days. One marked after its days were backed up has
        // its site's last day sent again, only when that copy in the backup is this phone's own as it is now.
        val hotels = HotelPoints.all(ctx)
        val hotelEra = HotelPoints.era(ctx)
        val sentNow = prefs.sent
        val mine = phone.map { it.date }.filter { d -> sentNow[d].let { it != null && it == days.stamp(d) } }.toSet()
        val upload = plan.upload + HotelPoints.resend(ctx, hotels, phone, plan.upload.toSet(), mine)
        val bytes = plan.upload.sumOf { days.bytes(it) / PLAIN_TO_GZIP } + down0.sumOf { (d, _) -> server.first { it.day.date == d.date }.bytes }
        val go: suspend () -> Unit = {
            if (!quiet) flow.update { it.copy(busy = f) }
            // the figure's part of the backup is the account's copy on the server: a save that still waits goes now
            AvatarSync.start(ctx)
            val byDate = phone.associateBy { it.date }
            serverDays.withLock {
                // the deletions go first: should the rest be cut, the deleted days are out of the backup already
                for (date in plan.remove) BackupNet.delete(ctx, date)
                // every day that was deleted before this started is out of the backup now, or was never in it
                prefs.dropDeleted(deleted)
                for ((i, date) in upload.withIndex()) {
                    if (stopped && !quiet) break
                    if (quiet) quietAlive()
                    if (!quiet) progress(i, upload.size + down0.size)
                    val day = byDate[date] ?: continue
                    // deleted a moment ago, while this runs: its copy does not go up after it. A day that was
                    // deleted before and is on the phone again was just forgotten above, and goes up.
                    if (days.deleted(date)) continue
                    val stamp = days.stamp(date)
                    val packed = days.packed(date, HotelPoints.dayLine(hotels, day.site)) ?: continue
                    BackupNet.put(ctx, day, stamp, packed)
                    prefs.sent = prefs.sent + (date to stamp)
                    HotelPoints.wentUp(ctx, hotels, day, hotelEra)
                }
            }
            // "מחק הכול" while the quiet backup ran: nothing of it is asked or written after the phone was emptied
            if (quiet) quietAlive()
            prefs.lastBackupMs = System.currentTimeMillis()
            val kept = BackupNet.list(ctx).size
            if (quiet) quietAlive()
            prefs.backedDays = kept
            if (down) {
                val list = down0.map { (d, m) -> server.first { it.day.date == d.date } to m }
                download(ctx, days, list, f, same = plan.same, hotelEra = hotelEra)
            } else if (!quiet) {
                end(Note.Result(f, MergeCount(kept = plan.same)))
            }
        }
        if (ask && !quiet && PackNets.now(ctx) == PackNet.Cellular && bytes > TransferRules.CELL_ASK_BYTES) {
            pending = go
            return end(null, Ask.Cellular(f, TransferCount.mb(bytes)))
        }
        go()
    }

    /**
     * Tells the server of the days that were deleted on this phone, now and apart from the daily backup (spec 06:
     * "חוץ ממחיקה, המסך אינו שולח דבר לשרת"; spec 11: "בלי קליטה עובדים: ... מחיקת יום"). A date that could not be
     * sent stays remembered: it goes when the app is next opened ([maybeBackup]) or with the next backup or sync.
     * Nothing but the dates is sent, and nothing at all from a phone without an account.
     */
    fun sendDeleted(ctx: Context) {
        val app = ctx.applicationContext
        scope.launch {
            try {
                pushDeleted(app)
            } catch (_: Exception) {
                // no signal, or the server refused: the dates stay and are sent again later
            }
        }
    }

    private suspend fun pushDeleted(app: Context) {
        val prefs = TransferPrefs(app)
        if (!DeletedDays.sendsNow(Prefs(app).onboardDone, Api.account(app) != null, prefs.deleted.isNotEmpty())) return
        serverDays.withLock {
            // read again under the lock: a sync that just ended may have told the server already
            val waiting = prefs.deleted.sorted()
            if (waiting.isEmpty()) return@withLock
            for (date in waiting) {
                BackupNet.delete(app, date)
                prefs.dropDeleted(listOf(date))
            }
            // "מה שמור עליי" and the backup line count the days that are left
            prefs.backedDays = BackupNet.list(app).size
        }
    }

    /** "כיבוי הגיבוי" answered "מחק מהשרת": without signal it waits for the next backup check ([maybeBackup]). */
    fun deleteBackup(ctx: Context) {
        val app = ctx.applicationContext
        scope.launch {
            deleteOnServer(app)
            // planned after the try, when the mark says how it ended: a request that did not arrive goes with the
            // background job on the first network, also with the app closed
            WorkPlan.backup(app)
        }
    }

    // ------------------------------------------------------------------ the quiet steps (maybeBackup and app.skiin.work)

    /** One quiet step at a time in the process: the automatic backup or "מחק מהשרת", whoever asked for it. */
    private val quietBusy = AtomicBoolean(false)

    /** "מחק הכול" while a quiet backup runs ([stopQuiet]): it stops at its next day and writes nothing more. */
    @Volatile private var quietStop = false

    private class QuietStopped : Exception()

    /** A quiet backup or a quiet "מחק מהשרת" runs now. They never show in [running], which is of the screen's flows. */
    val backupRunning: Boolean get() = quietBusy.get()

    /** Stops the quiet backup that runs, if one does; the next one starts as usual. Returns at once. */
    fun stopQuiet() {
        quietStop = true
    }

    /** Inside the quiet backup, before each request and each write: ends it when it was stopped or its job cancelled. */
    private suspend fun quietAlive() {
        currentCoroutineContext().ensureActive()
        if (quietStop) throw QuietStopped()
    }

    private suspend fun quietStep(work: suspend () -> Boolean): StepEnd {
        if (running || !quietBusy.compareAndSet(false, true)) return StepEnd.Busy
        quietStop = false
        return try {
            if (work()) StepEnd.Done else StepEnd.Failed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            StepEnd.Failed
        } finally {
            quietBusy.set(false)
        }
    }

    /**
     * The automatic backup itself, up only, with nothing on the screen. It answers how it ended, so the background
     * job need not guess: [StepEnd.Busy] when a flow of the screen or another quiet step runs (nothing was started,
     * so the same days never go up twice), [StepEnd.Failed] when the server did not take it.
     */
    suspend fun backupQuiet(ctx: Context): StepEnd {
        val app = ctx.applicationContext
        return quietStep {
            syncWork(app, Flow.BackupNow, down = false, ask = false, quiet = true)
            true
        }
    }

    /** A "מחק מהשרת" that waits, sent now; [StepEnd.Done] only when the server took it. */
    suspend fun deleteAllQuiet(ctx: Context): StepEnd {
        val app = ctx.applicationContext
        return quietStep {
            deleteOnServer(app)
            !TransferPrefs(app).deleteBackupPending
        }
    }

    /**
     * The dates of the days deleted on this phone, sent now ([sendDeleted], with its end). [StepEnd.Busy] while a
     * backup or a sync holds the days of the server: it takes the dates it knew of, and the rest go at the next try.
     */
    suspend fun deletedQuiet(ctx: Context): StepEnd {
        val app = ctx.applicationContext
        if (serverDays.isLocked) return StepEnd.Busy
        return try {
            pushDeleted(app)
            if (TransferPrefs(app).deleted.isEmpty()) StepEnd.Done else StepEnd.Failed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            StepEnd.Failed
        }
    }

    /** Not in the spec: a day's file shrinks about this much in gzip; only for the size shown before a sync. */
    private const val PLAIN_TO_GZIP = 5
}

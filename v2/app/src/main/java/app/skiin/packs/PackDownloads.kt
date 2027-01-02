package app.skiin.packs

import android.content.Context
import android.util.Log
import app.skiin.Prefs
import app.skiin.core.packs.PackIndex
import app.skiin.core.packs.PackLevel
import app.skiin.core.packs.PackMap
import app.skiin.core.packs.PackNet
import app.skiin.core.packs.PackPlan
import app.skiin.core.packs.PackQueue
import app.skiin.core.packs.PackRules
import app.skiin.core.packs.PackUpdate
import app.skiin.core.packs.QueueItem
import app.skiin.core.packs.QueueState
import app.skiin.nav.NavGuidance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** How far a download is: [done] of [total] bytes. */
class PackProgress(val done: Long, val total: Long) {
    /** 0..100, never 100 before the last byte. */
    val percent: Int get() = if (total <= 0L) 0 else ((done.coerceIn(0L, total) * 100) / total).toInt().coerceAtMost(if (done >= total) 100 else 99)
}

/** The downloads as the screens see them: the queue, how far each item is, what runs, and the network. */
class PacksNow(
    val queue: List<QueueItem>,
    val progress: Map<String, PackProgress>,
    val running: Set<String>,
    val net: PackNet,
    /** Changes with every publish, so a screen that keys on it reads the packs on the phone again. */
    val tick: Long,
) {
    fun item(target: String): QueueItem? = queue.firstOrNull { it.target == target }

    fun state(target: String, nowMs: Long = System.currentTimeMillis()): QueueState? =
        item(target)?.let { if (target in running) QueueState.Ready else PackQueue.state(it, net, nowMs) }

    companion object {
        val EMPTY = PacksNow(emptyList(), emptyMap(), emptySet(), PackNet.None, 0L)
    }
}

/**
 * The map downloader (spec 11, "מפות ואחסון"; spec 10, rule 11). It lives in the app's process, apart from any
 * screen, so a download goes on while screens change and while the app is in the background; the queue is saved
 * ([PackLocal]), so a download that the closing of the app cut goes on from where it stopped at the next start.
 * At most two items run together; each fetches its sites one after the other ([PackFetch.site]).
 *
 * It also keeps the downloaded maps current: the index is asked for at most once a day, a published change of a
 * downloaded site (up to 1 MB) is fetched on any network, and a rebuilt pack waits for Wi-Fi, for the switch
 * "עדכון מפות אוטומטי" and for the end of any guidance.
 */
object PackDownloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val live = ConcurrentHashMap<String, PackProgress>()

    /**
     * One lock per site: a country download and a single-site update of the same site may run together (two items
     * run at once), and both write the same kept parts in [PackStore.tmpDir]. The second waits and then finds the
     * site current.
     */
    private val siteLocks = ConcurrentHashMap<String, Mutex>()

    /** Targets the loop must not start now: their country is moving to the level "קלה" ([levelLight]). */
    private val held: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val flow = MutableStateFlow(PacksNow.EMPTY)

    @Volatile
    private var app: Context? = null

    @Volatile
    private var lastNoteMs = 0L

    /** The last background ask for the index, so that a server that does not answer is not asked every poll. */
    @Volatile
    private var lastIndexTryMs = 0L

    /** The downloads now. */
    val now: StateFlow<PacksNow> = flow

    /** True while the app is on the screen: a finished download then needs no "המפה ירדה" notification. */
    @Volatile
    var onScreen = false

    /** Starts the downloader once per process: cut downloads go on, and the daily index check is due. */
    fun start(ctx: Context) {
        if (app != null) return
        synchronized(this) {
            if (app != null) return
            app = ctx.applicationContext
        }
        scope.launch { loop() }
    }

    /**
     * Starts the downloader when a download was left in the saved queue, and only then: for a process that starts
     * without a screen (the Application, after a boot, with the recording service), so that a download the closing
     * of the app cut goes on as soon as the app's process lives again. With an empty queue it does nothing, so such
     * a process asks the server for nothing by itself.
     */
    fun resumeSaved(ctx: Context) {
        val c = ctx.applicationContext
        if (app == null && PackLocal.queue(c).isNotEmpty()) start(c)
    }

    /** Looks at the queue now rather than at the next poll. */
    fun poke() {
        wake.trySend(Unit)
    }

    /**
     * "הורד" (or "עדכן") of country [cc]. [cellular]: the user approved mobile data for it ("הורד עכשיו");
     * otherwise it runs on Wi-Fi only, now or at the next Wi-Fi. A country that is not on the phone yet comes at
     * detail level [level], or at the level of new downloads when none is given, and keeps it from then on, whatever
     * the picker says later; a country that is on the phone keeps the level it has.
     */
    fun downloadCountry(ctx: Context, cc: String, cellular: Boolean, level: PackLevel? = null) {
        val c = ctx.applicationContext
        if (PackLocal.level(c, cc) == null && cc !in PackLocal.countries(c)) {
            PackLocal.setLevel(c, cc, level ?: PackLocal.freshLevel(c))
        }
        add(c, QueueItem(QueueItem.ofCountry(cc), System.currentTimeMillis(), cellular))
    }

    /**
     * "עבור לרמה מלאה" of a downloaded country [cc]: the country is "מלאה" from now on, and the heights its sites
     * lack are queued like any download ("יורדת רק התוספת"). [cellular] as in [downloadCountry].
     */
    fun levelFull(ctx: Context, cc: String, cellular: Boolean) {
        val c = ctx.applicationContext
        PackLocal.setLevel(c, cc, PackLevel.Full)
        add(c, QueueItem(QueueItem.ofCountry(cc), System.currentTimeMillis(), cellular))
    }

    /**
     * "עבור לרמה קלה" of a downloaded country [cc]: at once and without a download, the height grid of each of its
     * sites is thinned on the phone. A download of the country that runs stops first and goes on afterwards at the
     * new level (an add-on that was on its way has nothing left to fetch).
     */
    suspend fun levelLight(ctx: Context, cc: String) {
        val c = ctx.applicationContext
        val target = QueueItem.ofCountry(cc)
        held += target
        try {
            PackLocal.setLevel(c, cc, PackLevel.Light)
            jobs[target]?.cancelAndJoin()
            // without the kept index nothing says which sites are the country's: nothing is thinned
            val index = PackLocal.index(c) ?: PackIndex.EMPTY
            for (s in PackStore.sites(c)) {
                val map = index.map(s)
                // a site the server has no "קלה" of stays whole: a later update would bring the whole grid back
                if (s == PackStore.SHIPPED || map == null || index.countryOf(s) != cc || !map.hasLight) continue
                siteLocks.getOrPut(s) { Mutex() }.withLock {
                    try {
                        PackFetch.thin(c, s, map.bytes(PackLevel.Light))
                    } catch (f: PackFail) {
                        Log.w("SkiIn", "packs: thin $s ${f.message}")
                    }
                }
            }
        } finally {
            held -= target
        }
        live.remove(target)
        PackStore.changed()
        refresh(c)
        poke()
    }

    /** "השהה": the item stops and keeps its bytes. */
    fun pause(ctx: Context, target: String) {
        PackLocal.editQueue(ctx) { q -> q.map { if (it.target == target) it.copy(paused = true) else it } }
        jobs[target]?.cancel()
        refresh(ctx)
    }

    /** "המשך" after a pause, and "נסה שוב" after 3 failures. */
    fun resume(ctx: Context, target: String) {
        PackLocal.editQueue(ctx) { q -> q.map { if (it.target == target) it.copy(paused = false, fails = 0, retryAt = 0L) else it } }
        refresh(ctx)
        poke()
    }

    /** "הורד בסלולר" of an item waiting for Wi-Fi, after the confirmation. */
    fun allowCellular(ctx: Context, target: String) {
        PackLocal.editQueue(ctx) { q -> q.map { if (it.target == target) it.copy(cellular = true, paused = false) else it } }
        refresh(ctx)
        poke()
    }

    /**
     * "מחק" of country [cc]: its queued download stops, and every site of it leaves the phone. It waits for a running
     * download of the country to stop first, so that no file it was about to move into place comes back after the
     * deletion.
     */
    suspend fun deleteCountry(ctx: Context, cc: String) {
        val c = ctx.applicationContext
        val index = PackLocal.index(c)
        val sites = PackStore.sites(c).filter { (index?.countryOf(it) ?: "") == cc }.toSet() +
            index?.country(cc)?.maps.orEmpty().map { it.id }
        val targets = setOf(QueueItem.ofCountry(cc)) + sites.map { QueueItem.ofSite(it) }
        // off the queue first, so that the loop does not start it again while it stops
        PackLocal.editQueue(c) { q -> q.filterNot { it.target in targets } }
        for (t in targets) jobs[t]?.cancelAndJoin()
        for (s in sites) {
            PackFetch.forget(c, s)
            PackStore.remove(c, s)
        }
        for (t in targets) live.remove(t)
        PackLocal.setCountry(c, cc, false)
        // the next download of the country comes at the level of new downloads
        PackLocal.setLevel(c, cc, null)
        PackStore.changed()
        refresh(c)
    }

    /**
     * Asks for the index when the kept one is older than [maxAgeMs] (a screen that shows sizes). True when it came;
     * false without reception. Blocking. A new index runs the update rules.
     */
    fun refreshIndex(ctx: Context, maxAgeMs: Long = PackRules.INDEX_SCREEN_MS): Boolean {
        val c = ctx.applicationContext
        val now = System.currentTimeMillis()
        if (PackLocal.index(c) != null && now - PackLocal.indexAtMs(c) < maxAgeMs) return true
        return try {
            PackFetch.index(c)
            planUpdates(c)
            true
        } catch (f: PackFail) {
            false
        }
    }

    // ------------------------------------------------------------------ the loop

    private fun add(ctx: Context, item: QueueItem) {
        val c = ctx.applicationContext
        start(c)
        PackLocal.editQueue(c) { PackQueue.add(it, item) }
        refresh(c)
        poke()
    }

    private suspend fun loop() {
        while (true) {
            val c = app ?: return
            try {
                pump(c)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w("SkiIn", "packs: ${t.javaClass.simpleName}")
            }
            withTimeoutOrNull(PackRules.NET_POLL_MS) { wake.receive() }
        }
    }

    private fun pump(c: Context) {
        val net = PackNets.now(c)
        val now = System.currentTimeMillis()
        if (net != PackNet.None && now - PackLocal.indexAtMs(c) >= PackRules.INDEX_EVERY_MS && now - lastIndexTryMs >= PackRules.INDEX_SCREEN_MS) {
            lastIndexTryMs = now
            refreshIndex(c, PackRules.INDEX_EVERY_MS)
        }
        val items = dropCurrentSites(c, PackLocal.queue(c))
        // a running item the network no longer allows (Wi-Fi gone, reception gone) stops and keeps its bytes
        for (it in items) if (jobs.containsKey(it.target) && PackQueue.state(it, net, now) != QueueState.Ready) jobs[it.target]?.cancel()
        // an automatic country update waits while guidance runs ("רק כשאין הנחיה פעילה"), and while the switch
        // "עדכון מפות אוטומטי" is off (it may have been turned off after the update was queued)
        val auto = Prefs(c).autoMapUpdates
        val allowed = items.filter { it.target !in held && (it.user || it.country == null || (auto && !NavGuidance.active)) }
        for (item in PackQueue.pick(allowed, net, now, jobs.keys)) launch(c, item)
        publish(c, net)
    }

    private fun launch(c: Context, item: QueueItem) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                run(c, item)
            } catch (e: CancellationException) {
                throw e
            } catch (f: PackFail) {
                // a download stopped by "השהה", "מחק" or the network the loop saw go is not a failure
                if (isActive) failed(c, item, f)
            } catch (t: Throwable) {
                if (isActive) failed(c, item, PackFail(false, t.javaClass.simpleName))
            } finally {
                jobs.remove(item.target)
                publish(c, PackNets.now(c))
                poke()
            }
        }
        jobs[item.target] = job
        job.start()
    }

    /** Fetches the sites of [item] and takes it off the queue when all are on the phone. */
    private suspend fun run(c: Context, item: QueueItem) {
        refreshIndex(c)
        val index = PackLocal.index(c) ?: throw PackFail(true, "no index")
        val todo = fetchList(c, index, item)
        live[item.target] = progressOf(c, index, item)
        val me = coroutineContext[Job]
        for (t in todo) {
            if (me?.isActive == false) return
            val m = t.map
            siteLocks.getOrPut(m.id) { Mutex() }.withLock {
                // another item may have brought this site while this one waited for it
                val here = PackStore.downloaded(c, m.id)
                if (here && PackPlan.need(m, true, PackLocal.meta(c, m.id), t.level) == null) {
                    add(c, item.target, t.bytes)
                } else {
                    PackFetch.site(c, m, t.level, onBytes = { add(c, item.target, it) }, stop = { me?.isActive == false })
                }
            }
        }
        if (me?.isActive == false) return
        PackLocal.editQueue(c) { q -> q.filterNot { it.target == item.target } }
        live.remove(item.target)
        val cc = item.country
        if (cc != null && item.user) PackLocal.setCountry(c, cc, true)
        if (item.user && cc != null && !onScreen) PackNotes.done(c, cc)
    }

    /**
     * Takes off the queue the single-site updates that have nothing left to fetch (the site came with a download of
     * its country, or left the index). One that runs is left alone: it takes itself off when it ends.
     */
    private fun dropCurrentSites(c: Context, items: List<QueueItem>): List<QueueItem> {
        if (items.none { it.site != null }) return items
        val index = PackLocal.index(c) ?: return items
        val current = items.filter { it.site != null && !jobs.containsKey(it.target) && fetchList(c, index, it).isEmpty() }
            .mapNotNull { it.site }.toSet()
        if (current.isEmpty()) return items
        for (s in current) live.remove(QueueItem.ofSite(s))
        return PackLocal.editQueue(c) { q -> PackQueue.dropSites(q, current) }
    }

    /** A failed try: a cut without reception waits for it; any other failure counts, up to "ההורדה לא הצליחה". */
    private fun failed(c: Context, item: QueueItem, f: PackFail) {
        Log.w("SkiIn", "packs: ${item.target} ${f.message}")
        val now = System.currentTimeMillis()
        // a cut because reception went, or because Wi-Fi gave way to mobile data the item was not approved for,
        // waits for the network; it never counts towards "ההורדה לא הצליחה"
        val waits = PackQueue.state(item, PackNets.now(c), now).let { it == QueueState.NoSignal || it == QueueState.WaitingWifi }
        if (f.offline && waits) return
        PackLocal.editQueue(c) { q ->
            q.map { if (it.target == item.target) it.copy(fails = it.fails + 1, retryAt = now + PackQueue.retryDelay(it.fails + 1)) else it }
        }
    }

    private fun add(c: Context, target: String, bytes: Long) {
        val p = live[target] ?: return
        live[target] = PackProgress(p.done + bytes, p.total)
        val now = System.currentTimeMillis()
        if (now - lastNoteMs >= PackRules.PROGRESS_EVERY_MS) {
            lastNoteMs = now
            publish(c, flow.value.net)
        }
    }

    /** One site an item fetches: at which detail level, and the bytes that takes. */
    private class Todo(val map: PackMap, val level: PackLevel, val bytes: Long)

    /**
     * The sites [item] still has to fetch: missing on the phone, at another version than the index's, or at the
     * level "קלה" in a country that moved to "מלאה". A single-site update keeps the level the site has.
     */
    private fun fetchList(c: Context, index: PackIndex, item: QueueItem): List<Todo> {
        val metas = PackLocal.metas(c)
        item.site?.let { id ->
            val m = index.map(id) ?: return emptyList()
            if (id == PackStore.SHIPPED || metas[id]?.docEtag == m.version) return emptyList()
            val level = metas[id]?.level ?: PackLevel.Full
            return listOf(Todo(m, level, m.bytes(level)))
        }
        val cc = item.country ?: return emptyList()
        val plan = PackPlan.countries(index, metas, emptyMap(), PackLocal.countries(c), PackStore.SHIPPED, PackLocal.levels(c), PackLocal.freshLevel(c))
            .firstOrNull { it.cc == cc } ?: return emptyList()
        return plan.fetch.map { Todo(it, plan.level, plan.cost[it.id] ?: it.bytes(plan.level)) }
    }

    /**
     * How far [item] is from what the phone has. A new country counts every site of it, so a download that was cut
     * at 40% shows 40% again after the app was closed ("ממשיכה מ-40% לפחות ולא מ-0%"); an update counts only what it
     * fetches.
     */
    private fun progressOf(c: Context, index: PackIndex, item: QueueItem): PackProgress {
        val todo = fetchList(c, index, item)
        val kept = todo.sumOf { PackFetch.keptBytes(c, it.map.id) }
        val cc = item.country
        if (cc == null || cc in PackLocal.countries(c)) return PackProgress(kept, todo.sumOf { it.bytes })
        val level = todo.firstOrNull()?.level ?: PackLocal.level(c, cc) ?: PackLocal.freshLevel(c)
        val all = index.country(cc)?.maps.orEmpty().filter { it.id != PackStore.SHIPPED }
        val total = all.sumOf { it.bytes(level) }
        return PackProgress(total - todo.sumOf { it.bytes } + kept, total)
    }

    /** Reads the queue again and tells the screens. */
    private fun refresh(c: Context) = scope.launch { publish(c, PackNets.now(c)) }

    @Synchronized
    private fun publish(c: Context, net: PackNet) {
        val queue = PackLocal.queue(c)
        val index = PackLocal.index(c)
        val progress = HashMap<String, PackProgress>()
        for (q in queue) {
            progress[q.target] = live[q.target] ?: index?.let { progressOf(c, it, q) }?.also { live[q.target] = it } ?: continue
        }
        val running = jobs.keys.toSet()
        flow.value = PacksNow(queue, progress, running, net, flow.value.tick + 1)
        PackNotes.progress(c, queue.filter { it.target in running }, progress)
    }

    /**
     * The update rules after a new index (spec 10, rule 11): a published change of up to 1 MB is queued for any
     * network; a rebuilt pack, or a site added to a downloaded country, is queued for Wi-Fi when "עדכון מפות
     * אוטומטי" is on. Neither shows "המפה ירדה".
     */
    private fun planUpdates(c: Context) {
        val index = PackLocal.index(c) ?: return
        val chosen = PackLocal.countries(c)
        val auto = Prefs(c).autoMapUpdates
        val now = System.currentTimeMillis()
        val add = ArrayList<QueueItem>()
        for (plan in PackPlan.countries(index, PackLocal.metas(c), emptyMap(), chosen, PackStore.SHIPPED, PackLocal.levels(c), PackLocal.freshLevel(c))) {
            if (!plan.hasUpdate) continue
            var full = plan.cc in chosen && plan.fetch.any { it.id !in plan.updates }
            for ((id, kind) in plan.updates) {
                if (kind == PackUpdate.Small) add += QueueItem(QueueItem.ofSite(id), now, cellular = true, user = false)
                if (kind == PackUpdate.Full) full = true
            }
            if (full && auto) add += QueueItem(QueueItem.ofCountry(plan.cc), now, cellular = false, user = false)
        }
        if (add.isEmpty()) return
        // an automatic item that gave up is armed again by each new answer of the index ([PackQueue.addAuto])
        PackLocal.editQueue(c) { q -> add.fold(q) { acc, it -> PackQueue.addAuto(acc, it) } }
        poke()
    }
}

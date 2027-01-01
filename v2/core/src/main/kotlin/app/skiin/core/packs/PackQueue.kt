package app.skiin.core.packs

/** The network the phone is on, as the download rules see it. */
enum class PackNet {
    /** "אין קליטה". */
    None,

    /** Wi-Fi, or any network Android says is not metered. */
    Wifi,

    /** A metered network: mobile data. */
    Cellular,
}

/** What a queued download is doing now, as the row of "מפות ואחסון" says it. */
enum class QueueState {
    /** It may run now. */
    Ready,

    /** "ממתין ל-Wi-Fi": approved for Wi-Fi only and the phone is on mobile data. */
    WaitingWifi,

    /** No reception: "ההורדה נעצרה ב-N%" until it comes back. */
    NoSignal,

    /** "השהה" was pressed. */
    Paused,

    /** "ההורדה לא הצליחה" after [PackRules.MAX_FAILS] failures, until "נסה שוב". */
    Failed,

    /** A try failed; the next one waits a little (not in the spec). */
    Backoff,
}

/**
 * One download in the queue: a country (`c:AT`) or a single site (`s:<id>`, an update). [order] keeps "לפי סדר
 * הלחיצה"; [cellular] is the network the user approved for it ("ברשת שאושרה לה"); [user] says the user pressed
 * "הורד" for it (an automatic update is not: no "המפה ירדה" notification for it).
 */
data class QueueItem(
    val target: String,
    val order: Long,
    val cellular: Boolean,
    val paused: Boolean = false,
    val fails: Int = 0,
    val user: Boolean = true,
    /** Not tried again before this time (ms), after a failure. */
    val retryAt: Long = 0L,
) {
    val country: String? get() = target.takeIf { it.startsWith(COUNTRY) }?.removePrefix(COUNTRY)
    val site: String? get() = target.takeIf { it.startsWith(SITE) }?.removePrefix(SITE)

    companion object {
        const val COUNTRY = "c:"
        const val SITE = "s:"

        fun ofCountry(cc: String) = COUNTRY + cc
        fun ofSite(id: String) = SITE + id
    }
}

/**
 * The download queue as plain data: which items may run, and its saved form. It is kept as text lines in the app's
 * settings (one item a line), so a download the app was closed in the middle of goes on at the next start.
 */
object PackQueue {
    fun state(item: QueueItem, net: PackNet, nowMs: Long): QueueState = when {
        item.paused -> QueueState.Paused
        item.fails >= PackRules.MAX_FAILS -> QueueState.Failed
        net == PackNet.None -> QueueState.NoSignal
        net == PackNet.Cellular && !item.cellular -> QueueState.WaitingWifi
        nowMs < item.retryAt -> QueueState.Backoff
        else -> QueueState.Ready
    }

    /**
     * The items to start now: ready, not [running] already, oldest press first, so that no more than
     * [PackRules.MAX_RUNNING] run together.
     */
    fun pick(items: List<QueueItem>, net: PackNet, nowMs: Long, running: Set<String>): List<QueueItem> {
        val room = PackRules.MAX_RUNNING - running.size
        if (room <= 0) return emptyList()
        return items.asSequence()
            .filter { it.target !in running && state(it, net, nowMs) == QueueState.Ready }
            .sortedBy { it.order }
            .take(room)
            .toList()
    }

    /** The wait before the next try after [fails] failures: doubled each time. */
    fun retryDelay(fails: Int): Long = PackRules.RETRY_FIRST_MS shl (fails - 1).coerceIn(0, 10)

    /** Adds [item], or for a target already queued keeps its place and widens what it may do. */
    fun add(items: List<QueueItem>, item: QueueItem): List<QueueItem> {
        val old = items.firstOrNull { it.target == item.target } ?: return items + item
        val merged = old.copy(
            cellular = old.cellular || item.cellular, paused = false, fails = 0, retryAt = 0L, user = old.user || item.user,
        )
        return items.map { if (it.target == item.target) merged else it }
    }

    /**
     * Queues an automatic update [item] (`user` false). A target already queued stays as it is, with one exception:
     * an automatic item that gave up after [PackRules.MAX_FAILS] failures is armed again. No screen has "נסה שוב" for
     * a single site, so without this a published fix whose first tries met a dead server would never arrive. It is
     * called once per answer of the index, so a server that stays down is tried a few times per index check and not
     * in a loop. An item the user pressed keeps its "ההורדה לא הצליחה" until the user presses "נסה שוב".
     */
    fun addAuto(items: List<QueueItem>, item: QueueItem): List<QueueItem> {
        val old = items.firstOrNull { it.target == item.target } ?: return items + item
        if (old.user || old.fails < PackRules.MAX_FAILS) return items
        return items.map { if (it.target == item.target) it.copy(fails = 0, retryAt = 0L) else it }
    }

    /**
     * Drops the single-site updates whose site is in [current]: the site is at the index's version already (a
     * download of its country brought it) or the index no longer has it, so the line has nothing left to fetch. A
     * failed one would otherwise stay in the saved queue for ever.
     */
    fun dropSites(items: List<QueueItem>, current: Set<String>): List<QueueItem> =
        items.filterNot { it.site?.let { s -> s in current } == true }

    fun encode(items: List<QueueItem>): String = items.joinToString("\n") {
        listOf(it.target, it.order, it.cellular.bit(), it.paused.bit(), it.fails, it.user.bit(), it.retryAt).joinToString(" ")
    }

    /** Lines that cannot be read are dropped: a lost download is pressed again, a wrong one would never end. */
    fun decode(text: String?): List<QueueItem> = text.orEmpty().lines().mapNotNull { line ->
        val p = line.trim().split(' ')
        if (p.size != 7) return@mapNotNull null
        val target = p[0]
        val ok = target.startsWith(QueueItem.COUNTRY) && PackIndex.CC.matches(target.removePrefix(QueueItem.COUNTRY)) ||
            target.startsWith(QueueItem.SITE) && PackIndex.ID.matches(target.removePrefix(QueueItem.SITE))
        if (!ok) return@mapNotNull null
        QueueItem(
            target, p[1].toLongOrNull() ?: return@mapNotNull null, p[2] == "1", p[3] == "1",
            p[4].toIntOrNull() ?: return@mapNotNull null, p[5] == "1", p[6].toLongOrNull() ?: 0L,
        )
    }.distinctBy { it.target }

    private fun Boolean.bit() = if (this) "1" else "0"
}

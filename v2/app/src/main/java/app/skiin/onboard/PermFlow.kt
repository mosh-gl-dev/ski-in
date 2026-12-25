package app.skiin.onboard

/** The four permissions background recording needs, in the fixed order they are asked for (spec 02, "הרשאות"). */
enum class Perm { Fine, Always, Notify, Battery }

/** The one tag a permission card wears. */
enum class PermTag { Granted, Now, Waiting, Refused }

/**
 * Where the permission step stands. [granted] is what Android says now and nothing else;
 * the rest is what the app remembers of the asking: [refused] were asked and not given,
 * [skipped] were passed over by the user, [blocked] can no longer be asked in a window.
 * It only decides what the cards show; it asks for nothing.
 */
data class PermState(
    val granted: Set<Perm> = emptySet(),
    val coarseOnly: Boolean = false,
    val refused: Set<Perm> = emptySet(),
    val skipped: Set<Perm> = emptySet(),
    val blocked: Set<Perm> = emptySet(),
) {
    /** Android gives "all the time" only after "while in use", so that card waits for precise location. */
    fun askable(p: Perm): Boolean = p != Perm.Always || Perm.Fine in granted

    /** The card that carries the button: the first in order that is not granted and not skipped. */
    val current: Perm? get() = Perm.entries.firstOrNull { it !in granted && it !in skipped && askable(it) }

    val missing: List<Perm> get() = Perm.entries.filter { it !in granted }

    val complete: Boolean get() = missing.isEmpty()

    private fun wasRefused(p: Perm) = p in refused || (p == Perm.Fine && coarseOnly)

    fun tag(p: Perm): PermTag = when {
        p in granted -> PermTag.Granted
        !askable(p) -> PermTag.Waiting
        p == current -> if (wasRefused(p)) PermTag.Refused else PermTag.Now
        p in skipped || wasRefused(p) -> PermTag.Refused
        else -> PermTag.Waiting
    }

    /**
     * A card the user skipped can be tapped to become current again. A refused card that only waits its turn
     * behind an earlier one is not tappable: un-skipping it would change nothing.
     */
    fun canReopen(p: Perm): Boolean = p in skipped && p != current && tag(p) == PermTag.Refused

    /** The current card offers to be skipped once it was refused. */
    fun canSkip(p: Perm): Boolean = p == current && tag(p) == PermTag.Refused

    /** No window will come up any more: the card's button opens Android's settings instead. */
    fun needsSettings(p: Perm): Boolean = p in blocked && p !in granted
}

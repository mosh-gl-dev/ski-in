package app.skiin.avatar

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.skiin.Prefs
import app.skiin.core.avatar.Avatar
import app.skiin.core.avatar.AvatarMerge
import app.skiin.group.GroupRepo
import app.skiin.net.Api

/**
 * My own name and figure as the phone keeps them (spec 05, "נשמר במכשיר"). Compose state, so every screen that
 * draws me (the home strip, the group, the map) changes the moment "שמור" is tapped, before the server knows.
 */
object MyAvatar {
    /** The saved figure; the spec's default while none was saved. */
    var avatar by mutableStateOf(Avatar.DEFAULT)
        private set
    /** Whether the user ever saved a figure. */
    var saved by mutableStateOf(false)
        private set
    /** "השם שלי", empty until saved. */
    var name by mutableStateOf("")
        private set

    /** My account on the server, to know which member of the group is me. */
    @Volatile
    var account: String? = null
        private set

    private var loaded = false

    /** Goes up at every [reset], so a figure on its way to the screen from before it is not shown after it. */
    @Volatile
    private var epoch = 0
    private val ui by lazy { Handler(Looper.getMainLooper()) }

    /**
     * One writer of the saved profile at a time. The name and the figure are written together (Prefs.saveProfile),
     * and [named] and [takeImported] run off the main thread: each reads the half it keeps and writes both, so
     * without this a save on the screen at the same moment could be written over by the older half.
     */
    private val lock = Any()

    /** Reads what is saved, once per process. */
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        read(Prefs(ctx))
        account = Api.account(ctx)
    }

    /**
     * "מחק הכול" (the account's wipe): drops the name and the figure held in memory, so the erased person is not
     * drawn, offered in the editor or sent to the server again, and the next [load] reads the storage anew. Also
     * stops the sync of the erased profile.
     */
    fun reset() {
        epoch++
        loaded = false
        account = null
        show("", Avatar.DEFAULT, false)
        AvatarSync.reset()
    }

    /** My figure when [memberId] is me and I saved one: the group's copy may be older than this phone's. */
    fun of(memberId: String): Avatar? = if (saved && memberId == account) avatar else null

    /** Whether [memberId] is my own account. */
    fun isMe(memberId: String): Boolean = memberId == account

    /**
     * "שמור": written to the phone's storage before it returns, and marked for the server. False when storage
     * failed (spec 05: the screen stays open).
     */
    fun save(ctx: Context, name: String, avatar: Avatar): Boolean {
        val ok = synchronized(lock) { Prefs(ctx).saveProfile(name, avatar.encode(), System.currentTimeMillis(), pending = true) }
        if (ok) {
            show(name, avatar)
            // the group's screens read the name from the group's state: it is told now, not at the next GET /v1/me
            GroupRepo.nameIs(name)
        }
        return ok
    }

    /**
     * A name given outside this screen and already taken by the server (the small dialog before a group or a first
     * contribution, GroupRepo.setName): kept as "השם שלי" too, so the editor opens on it and a later save of the
     * figure sends the same name. The figure, its time and whether a save still waits for the server stay as they
     * are: the name itself needs no sending, the server has it. Safe off the main thread.
     */
    fun named(ctx: Context, name: String) {
        if (name.isEmpty()) return
        val at = epoch
        val p = Prefs(ctx)
        val ok = synchronized(lock) {
            if (p.myName == name) return
            p.saveProfile(name, p.myAvatar, p.myAvatarMs, p.profilePending)
        }
        if (ok) ui.post { if (at == epoch) this.name = name }
    }

    /**
     * The figure of an imported export file (spec 05: "הדמות נכללת בגיבוי, בייצוא ובייבוא"), saved at [ms] on the
     * phone that made the file. Taken only when this phone never saved one or saved an earlier one
     * ([AvatarMerge.fileWins]); then it is marked for the server like a save made here, with its own time, so the
     * server too keeps the later of the two. The name is not in the file and stays. True when it was taken. Safe
     * off the main thread.
     */
    fun takeImported(ctx: Context, avatar: Avatar, ms: Long): Boolean {
        val at = epoch
        val p = Prefs(ctx)
        val name = synchronized(lock) {
            if (!AvatarMerge.fileWins(p.myAvatarMs, ms)) return false
            val keep = p.myName
            // a time of 0 means "never saved" on this phone: a file that gives none is the oldest save there can be
            if (!p.saveProfile(keep, avatar.encode(), ms.coerceAtLeast(1L), pending = true)) return false
            keep
        }
        ui.post { if (at == epoch) show(name, avatar) }
        return true
    }

    /**
     * A newer figure or a name from the server (a new phone, another save): kept as it is, not sent back. [avatar]
     * null keeps "no figure saved yet".
     */
    fun adopt(ctx: Context, name: String, avatar: Avatar?, ms: Long) {
        val at = epoch
        val ok = synchronized(lock) { Prefs(ctx).saveProfile(name, avatar?.encode() ?: "", if (avatar == null) 0L else ms, pending = false) }
        if (ok) {
            ui.post { if (at == epoch) show(name, avatar ?: Avatar.DEFAULT, avatar != null) }
            GroupRepo.nameIs(name)
        }
    }

    /** The account was made or changed by a call. */
    fun accountIs(id: String?) {
        account = id
    }

    private fun read(p: Prefs) {
        val a = Avatar.decode(p.myAvatar)
        show(p.myName, a ?: Avatar.DEFAULT, a != null)
    }

    private fun show(name: String, avatar: Avatar, saved: Boolean = true) {
        this.name = name
        this.avatar = avatar
        this.saved = saved
    }
}

package app.skiin.avatar

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.skiin.Prefs
import app.skiin.core.avatar.Avatar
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
        val ok = Prefs(ctx).saveProfile(name, avatar.encode(), System.currentTimeMillis(), pending = true)
        if (ok) show(name, avatar)
        return ok
    }

    /**
     * A newer figure or a name from the server (a new phone, another save): kept as it is, not sent back. [avatar]
     * null keeps "no figure saved yet".
     */
    fun adopt(ctx: Context, name: String, avatar: Avatar?, ms: Long) {
        val at = epoch
        if (Prefs(ctx).saveProfile(name, avatar?.encode() ?: "", if (avatar == null) 0L else ms, pending = false)) {
            ui.post { if (at == epoch) show(name, avatar ?: Avatar.DEFAULT, avatar != null) }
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

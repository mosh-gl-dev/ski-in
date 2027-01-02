package app.skiin.ui

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.group.GroupActions
import app.skiin.group.GroupRepo
import app.skiin.group.GroupScreen
import app.skiin.group.GroupLine
import app.skiin.group.GroupView
import app.skiin.group.HoldGroupLine
import app.skiin.group.JoinAsk
import app.skiin.group.MyPlace
import app.skiin.group.NameFirst
import app.skiin.group.NameFor
import app.skiin.group.WalkieCard
import app.skiin.nav.FriendDest
import app.skiin.net.Api
import app.skiin.rec.PlaceState
import app.skiin.rec.RecState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** "הקבוצה שלי" with the server behind it. The event line is open only while this screen is. */
@Composable
fun GroupRoute(state: ShellState) {
    val context = LocalContext.current
    val ui by GroupRepo.state.collectAsStateWithLifecycle()
    val rec by RecState.status.collectAsStateWithLifecycle()
    val place by PlaceState.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // The action cut to give a name (spec 10, rule 2): kept as its key in the saved state of this screen, which
    // lives on while "הדמות שלי" covers it. Back here, with a name, the action goes on; without one, nothing does.
    var nameFor by rememberSaveable { mutableStateOf<String?>(null) }
    var resume by remember { mutableStateOf<NameFor?>(null) }
    LaunchedEffect(Unit) {
        val asked = nameFor ?: return@LaunchedEffect
        nameFor = null
        // "שמור" of the avatar screen tells the group's state the name before it closes (MyAvatar.save)
        resume = NameFirst.resume(asked, GroupRepo.state.value.myName)
    }
    var joining by remember { mutableStateOf<Triple<GroupView, Boolean, String?>?>(null) }
    var joinCode by remember { mutableStateOf("") }
    val generic = stringResource(R.string.grp_error)
    val offlineText = stringResource(R.string.grp_offline_first)

    HoldGroupLine(always = true)
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = System.currentTimeMillis()
        }
    }

    fun run(block: suspend () -> Unit) {
        scope.launch {
            busy = true
            error = null
            try {
                block()
            } catch (f: Api.Fail) {
                // the account moved to another phone: the shell says so, and the next tap offers a new account
                error = if (app.skiin.group.ParkedRules.moved(f.status, f.code)) null else f.he.ifEmpty { if (f.status == 0) offlineText else generic }
            } finally {
                busy = false
            }
        }
    }

    val fix = rec.lastFix
    val me = MyPlace(fix?.lat, fix?.lon, place.atSite(now), rec.running)
    val inviteTitle = ui.group?.name ?: ""
    GroupScreen(
        ui, me, now, busy = busy, error = error,
        walkie = { WalkieCard(ui, openSettings = { state.go(Dest.Settings) }) },
        act = GroupActions(
            back = { state.back() },
            needName = { what, then ->
                if (!NameFirst.needed(ui.myName)) then() else {
                    nameFor = what.key
                    state.go(Dest.Avatar(nameFirst = true, nameNeeded = true))
                }
            },
            create = { name -> run { GroupRepo.create(context, name); GroupLine.restart(context) } },
            haveCode = { code ->
                run {
                    joinCode = code
                    joining = GroupRepo.preview(context, code)
                }
            },
            invite = {
                run {
                    val code = try {
                        GroupRepo.invite(context)
                    } catch (f: Api.Fail) {
                        if (f.status == 0) ui.group?.invite ?: throw f else throw f
                    }
                    val text = context.getString(R.string.grp_invite_text, inviteTitle, code)
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(send, context.getString(R.string.grp_invite)))
                }
            },
            setHidden = { on -> run { GroupRepo.setHidden(context, on) } },
            leave = { run { GroupRepo.leave(context) } },
            rename = { name -> run { GroupRepo.rename(context, name) } },
            remove = { id -> run { GroupRepo.remove(context, id) } },
            retry = { GroupLine.restart(context) },
            removedSeen = { GroupRepo.seenRemoved() },
            showOnMap = { m ->
                state.map.focusFriend = m.id
                state.go(Dest.DevMap)
            },
            navigateTo = { m, p ->
                state.nav.pickFriend(FriendDest.of(m, p, context.getString(R.string.friends_no_name)))
                state.go(Dest.NavPlan)
            },
        ),
        resume = resume,
        resumed = { resume = null },
    )
    joining?.let { (g, full, leaves) ->
        JoinAsk(g, full, leaves, join = {
            joining = null
            run {
                GroupRepo.join(context, joinCode)
                GroupLine.restart(context)               // a new group: a new event line
            }
        }, notNow = { joining = null })
    }
}

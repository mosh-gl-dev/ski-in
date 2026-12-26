package app.skiin.group

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.Prefs
import app.skiin.R
import app.skiin.onboard.PermAndroid
import app.skiin.ui.Card
import app.skiin.ui.IconDef
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.PillButton
import app.skiin.ui.RowLine
import app.skiin.ui.Tag
import app.skiin.ui.TextLink
import app.skiin.ui.Txt
import kotlinx.coroutines.delay

/** Why the talk button is switched off, in the order of spec 05. */
enum class WalkieBlock { Off, Alone, Offline }

/** The switch "ווקי-טוקי" in settings first, then nobody to talk to, then no reception. */
fun walkieBlock(walkieOn: Boolean, ui: GroupUi): WalkieBlock? = when {
    !walkieOn -> WalkieBlock.Off
    (ui.group?.members?.size ?: 0) <= 1 -> WalkieBlock.Alone
    ui.offline -> WalkieBlock.Offline
    else -> null
}

class WalkieActions(
    val down: () -> Unit = {},
    /** How far below the first touch the finger is, in dp. */
    val move: (Float) -> Unit = {},
    val up: () -> Unit = {},
    val retry: () -> Unit = {},
    val delete: () -> Unit = {},
    val play: () -> Unit = {},
    val openSettings: () -> Unit = {},
    val micSettings: () -> Unit = {},
)

/**
 * The walkie-talkie card of "הקבוצה שלי", with [Walkie] behind it: asks for the microphone on the first press,
 * explains a refusal with a way to Android's page of the app, and follows the settings switch. [openSettings]
 * opens the app's settings screen ("הפעל בהגדרות").
 */
@Composable
fun WalkieCard(ui: GroupUi, openSettings: () -> Unit) {
    val context = LocalContext.current
    val w by Walkie.state.collectAsStateWithLifecycle()
    var walkieOn by remember { mutableStateOf(Prefs(context).walkie) }
    var explain by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    /** [SystemClock.elapsedRealtime] of the clock's last step while recording. */
    var tick by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) { Walkie.attach(context) }
    // back from Android's settings or from the app's own: the permission or the switch may have changed
    LifecycleResumeEffect(Unit) {
        walkieOn = Prefs(context).walkie
        if (!walkieOn) Walkie.switchedOff()
        if (hasMic(context)) explain = false
        onPauseOrDispose {}
    }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(15_000)
        }
    }
    LaunchedEffect(w.talk, w.recSince) {
        while (w.talk == Talk.Recording) {
            tick = SystemClock.elapsedRealtime()
            delay(200)
        }
    }
    // a step from before this recording began reads 0:00, so a new recording never opens on the last one's time
    val recMs = if (w.talk == Talk.Recording && tick >= w.recSince) tick - w.recSince else 0L
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) {
            Prefs(context).addDenial(Manifest.permission.RECORD_AUDIO)
            explain = true
        }
    }

    WalkieCardView(
        w, walkieBlock(walkieOn, ui), now, recMs, explain,
        WalkieActions(
            down = {
                when {
                    hasMic(context) -> Walkie.down()
                    // spec 05: after a refusal the press explains, and Android is not asked again
                    Prefs(context).denials(Manifest.permission.RECORD_AUDIO) > 0 -> explain = true
                    else -> ask.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            move = Walkie::move, up = Walkie::up, retry = Walkie::retry, delete = Walkie::delete, play = Walkie::playOrStop,
            openSettings = openSettings,
            micSettings = { context.startActivity(PermAndroid.appSettings(context)) },
        ),
    )
}

private fun hasMic(c: Context) = ContextCompat.checkSelfPermission(c, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/**
 * Everything the card draws, from its inputs alone (so a screenshot can draw every state): the round button of at
 * least 88 dp (gloves), the lines under it, the microphone explanation and the "הודעה אחרונה" strip.
 * [recMs] is the running clock while recording.
 */
@Composable
fun WalkieCardView(w: WalkieUi, block: WalkieBlock?, nowMs: Long, recMs: Long, explainMic: Boolean, act: WalkieActions) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 12.dp) {
        Column(
            Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TalkButton(w, block, act)
            Lines(w, block, recMs, act)
        }
        if (explainMic && block == null) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.AmberSoft),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Txt(stringResource(R.string.walkie_mic_why), 13.5f, Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp), color = Ink.Amber, line = 19f)
                TextLink(stringResource(R.string.walkie_mic_settings), act.micSettings, color = Ink.Amber, underline = true)
            }
        }
        val last = w.last
        if (last != null && block != WalkieBlock.Off) {
            RowLine()
            LastStrip(last, w.playing, nowMs, act.play)
        }
    }
}

@Composable
private fun TalkButton(w: WalkieUi, block: WalkieBlock?, act: WalkieActions) {
    val recording = w.talk == Talk.Recording
    val busy = w.speaking != null && !recording
    val (bg, fg) = when {
        block != null -> Ink.Chip to Ink.Dim
        recording -> Ink.Bad to Ink.Text
        w.talk == Talk.Asking || w.talk == Talk.Sending -> Ink.PrimarySoft to Ink.Primary
        busy -> Ink.Chip to Ink.Dim
        else -> Ink.Primary to Ink.OnPrimary
    }
    val enabled = rememberUpdatedState(block == null)
    val actions = rememberUpdatedState(act)
    val label = stringResource(R.string.walkie_talk)
    Box(
        Modifier.size(RING).clip(CircleShape).background(if (recording) Ink.BadSoft else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(BUTTON).clip(CircleShape).background(bg).holdToTalk(enabled, actions)
                .semantics { contentDescription = label; role = Role.Button },
            contentAlignment = Alignment.Center,
        ) { LineIcon(if (busy && block == null) Icons.Speaker else WalkieIcons.Mic, 40.dp, fg) }
    }
}

/**
 * Press and hold: down, every move (as dp below the first touch) and up go to [actions]. A touch taken away (the
 * card left the screen, the window lost focus) counts as letting go. Nothing happens while [enabled] is false.
 * The keys stay the same for the card's life, so a new frame of the running clock never cuts a press short.
 */
private fun Modifier.holdToTalk(enabled: State<Boolean>, actions: State<WalkieActions>) = pointerInput(Unit) {
    awaitEachGesture {
        val first = awaitFirstDown()
        first.consume()
        val live = enabled.value
        if (live) actions.value.down()
        try {
            while (true) {
                val ev = awaitPointerEvent()
                val c = ev.changes.firstOrNull { it.id == first.id }
                ev.changes.forEach { it.consume() }                // the page does not scroll under a held button
                if (c == null || !c.pressed) break
                if (live) actions.value.move((c.position.y - first.position.y).toDp().value)
            }
        } finally {
            if (live) actions.value.up()
        }
    }
}

@Composable
private fun Lines(w: WalkieUi, block: WalkieBlock?, recMs: Long, act: WalkieActions) {
    when (block) {
        WalkieBlock.Off -> {
            Txt(stringResource(R.string.walkie_off), 15f, color = Ink.Dim, weight = 700)
            TextLink(stringResource(R.string.walkie_turn_on), act.openSettings)
            return
        }
        WalkieBlock.Alone -> {
            Txt(stringResource(R.string.walkie_alone), 14.5f, color = Ink.Dim, align = TextAlign.Center)
            return
        }
        WalkieBlock.Offline -> {
            Txt(stringResource(R.string.walkie_no_signal), 14.5f, color = Ink.Amber, weight = 700, align = TextAlign.Center)
            return
        }
        null -> {}
    }
    when {
        w.talk == Talk.Recording -> {
            Txt(WalkieRules.clock(recMs), 30f, weight = 900, line = 34f)
            Txt(stringResource(R.string.walkie_release), 15f, weight = 700)
            Txt(stringResource(R.string.walkie_slide), 12.5f, color = Ink.Dim)
        }
        w.talk == Talk.Asking -> Txt(stringResource(R.string.walkie_asking), 15f, color = Ink.Dim, weight = 700)
        w.talk == Talk.Sending -> Txt(stringResource(R.string.walkie_sending), 15f, color = Ink.Dim, weight = 700)
        w.speaking != null -> Txt(
            if (w.speaking.isEmpty()) stringResource(R.string.walkie_speaking_someone) else stringResource(R.string.walkie_speaking, w.speaking),
            16f, color = Ink.PrimaryText, weight = 800, align = TextAlign.Center,
        )
        w.talk != Talk.Failed -> {
            Txt(stringResource(R.string.walkie_talk), 18f, weight = 800)
            Txt(stringResource(R.string.walkie_to_all), 13.5f, color = Ink.Dim)
        }
    }
    if (w.talk == Talk.Failed) {
        Txt(stringResource(R.string.walkie_failed), 15f, color = Ink.Bad, weight = 800)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton(stringResource(R.string.walkie_send_again), Ink.PrimarySoft, Ink.PrimaryText, act.retry)
            PillButton(stringResource(R.string.walkie_delete), Ink.Chip, Ink.Text, act.delete)
        }
    }
    w.note?.let { n ->
        val text = stringResource(
            when (n) {
                WalkieNote.NoSignal -> R.string.walkie_no_signal
                WalkieNote.TooShort -> R.string.walkie_too_short
                WalkieNote.Cancelled -> R.string.walkie_cancelled
                WalkieNote.MicBusy -> R.string.walkie_mic_busy
                WalkieNote.Error -> R.string.walkie_error
            },
        )
        Txt(text, 13.5f, color = if (n == WalkieNote.NoSignal) Ink.Amber else Ink.Dim, weight = 600, align = TextAlign.Center)
    }
}

/** "הודעה אחרונה": who, how long ago, how long; and the button that plays it or stops it. */
@Composable
private fun LastStrip(l: LastVoice, playing: Boolean, nowMs: Long, play: () -> Unit) {
    val playLabel = stringResource(if (playing) R.string.walkie_stop else R.string.walkie_play)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(if (playing) Ink.Primary else Ink.PrimarySoft)
                .clickable(role = Role.Button, onClick = play).semantics { contentDescription = playLabel },
            contentAlignment = Alignment.Center,
        ) { LineIcon(if (playing) WalkieIcons.Stop else WalkieIcons.Play, 20.dp, if (playing) Ink.OnPrimary else Ink.Primary) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val name = l.name.ifEmpty { if (l.mine) stringResource(R.string.walkie_me) else "" }
            Txt(if (name.isEmpty()) stringResource(R.string.walkie_last) else stringResource(R.string.walkie_last_from, name), 14.5f, weight = 700, maxLines = 1)
            val ago = when (val a = WalkieRules.ago((nowMs - l.t).coerceAtLeast(0))) {
                WalkieRules.Ago.Now -> stringResource(R.string.walkie_now)
                is WalkieRules.Ago.Minutes -> stringResource(R.string.walkie_min_ago, a.n)
                is WalkieRules.Ago.Hours -> stringResource(R.string.walkie_hours_ago, a.n)
            }
            Txt(ago + " · " + WalkieRules.clock(l.ms.toLong()), 12.5f, color = Ink.Dim, maxLines = 1)
        }
        if (!l.heard && !l.mine && !playing) Tag(stringResource(R.string.walkie_unheard), Ink.AmberSoft, Ink.Amber)
    }
}

/** Icons the design canvas has none of (ui.Icons belongs to the screen session): the same 24-box line style. */
private object WalkieIcons {
    val Mic = IconDef("M12 3a3 3 0 0 0-3 3v6a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3zM5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3M8.5 21h7")
    val Play = IconDef("M8 5.5v13l10.5-6.5z", filled = true)
    val Stop = IconDef("M7 7h10v10H7z", filled = true)
}

/** The talk button: spec 05 asks for 88 dp at least, so that it works with gloves. */
private val BUTTON = 96.dp
/** The red ring round it while it records. */
private val RING = 116.dp

package app.skiin.nav

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.ContextCompat
import app.skiin.core.Rules
import app.skiin.core.nav.VoicePrompt
import app.skiin.group.VoiceTurns
import java.util.Locale

/**
 * The voice of guidance: Android's own speech engine with its Hebrew (he-IL) voice, so it works with no
 * reception. A prompt is played as navigation guidance on the media volume, which Android sends to an earphone
 * when one is connected (wired, Bluetooth, a helmet's speakers) and to the phone's speaker otherwise. While it
 * speaks, other apps' music is asked to duck, and gets the sound back the moment the prompt ends.
 * Nothing is said when the user switched the prompts off, when the phone is silent, on vibrate or on "do not
 * disturb", during a call, or when the phone has no Hebrew voice. A prompt is said at its moment or not at all:
 * one that could not begin within [Rules.NAV_PROMPT_LATE_MS] is dropped, and one that a call interrupts is not
 * finished afterwards. [onChange] is called on the main thread whenever [mode] or [block] may have changed.
 * With the walkie-talkie (rule 14, through [VoiceTurns]): while "לחץ ודבר" is held a prompt is shown only and never
 * said, not even afterwards, and one being spoken when the hold begins stops; a voice message waits for a prompt
 * being spoken, which is why every start and end of a prompt is told to [VoiceTurns].
 * Everything here runs on the main thread; the speech engine's own callbacks are posted to it.
 */
class NavVoice(
    context: Context,
    private val words: NavWords,
    private val enabled: () -> Boolean,
    private val onChange: () -> Unit,
) : Speaker {
    private val app = context.applicationContext
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val notifications = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .setOnAudioFocusChangeListener({ change -> if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) cut() }, main)
        .build()

    private var tts: TextToSpeech? = null
    /** Null until the speech engine has answered; then whether it has a Hebrew voice. */
    private var hebrew: Boolean? = null
    /** A prompt that came before the engine answered (the opening one, as a rule). */
    private var waiting: String? = null
    private var waitingSinceMs = 0L
    private var spoken = 0
    private var closed = false

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = onChange()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = onChange()
    }
    private val ringer = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onChange()
    }
    private val giveBack = Runnable {
        audio.abandonAudioFocusRequest(focus)
        VoiceTurns.guidanceEnded()
    }
    /** "לחץ ודבר" began to be held: the prompt being spoken would go into the recording, so it stops. */
    private val holdStarted: () -> Unit = { main.post { cut() } }

    init {
        try {
            tts = TextToSpeech(app) { status -> main.post { ready(status) } }
        } catch (t: Throwable) {
            Log.e("SkiIn", "no speech engine", t)
            hebrew = false
        }
        audio.registerAudioDeviceCallback(devices, main)
        val modes = IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION).apply { addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED) }
        ContextCompat.registerReceiver(app, ringer, modes, ContextCompat.RECEIVER_NOT_EXPORTED)
        VoiceTurns.onHold(holdStarted)
    }

    private fun ready(status: Int) {
        val t = tts
        if (closed || t == null) return
        hebrew = status == TextToSpeech.SUCCESS && try {
            t.isLanguageAvailable(HEBREW) >= TextToSpeech.LANG_AVAILABLE && t.setLanguage(HEBREW) >= TextToSpeech.LANG_AVAILABLE
        } catch (_: Throwable) {
            false
        }
        if (hebrew == true) {
            t.setAudioAttributes(attrs)
            // a voice that is on the phone, so that the mountain's poor reception does not silence the prompts
            try {
                t.voices?.filter { it.locale.language == HEBREW.language || it.locale.language == OLD_HEBREW }
                    ?.firstOrNull { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
                    ?.let { t.voice = it }
            } catch (_: Throwable) {
            }
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) = ended(utteranceId)

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = ended(utteranceId)
                override fun onStop(utteranceId: String?, interrupted: Boolean) = ended(utteranceId)
            })
            // the engine took its time: a prompt whose moment has passed is not said late
            waiting?.takeIf { SystemClock.elapsedRealtime() - waitingSinceMs <= Rules.NAV_PROMPT_LATE_MS }?.let { speak(it) }
        }
        waiting = null
        onChange()
    }

    private val earphone: Boolean
        get() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in EARPHONES }

    /** Silent, vibrate or "נא לא להפריע" (rule 14). */
    private val phoneSilent: Boolean
        get() = audio.ringerMode != AudioManager.RINGER_MODE_NORMAL || try {
            notifications.currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }
        } catch (_: Throwable) {
            false
        }

    private val inCall: Boolean
        get() = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION || audio.mode == AudioManager.MODE_RINGTONE

    override val mode: VoiceMode get() = VoiceMode.of(enabled(), hebrew != false, phoneSilent, earphone)

    override val block: VoiceBlock?
        get() = when {
            !enabled() -> null
            hebrew == false -> VoiceBlock.NO_VOICE
            phoneSilent -> VoiceBlock.SILENT_PHONE
            else -> null
        }

    /** Speaks one prompt now, in place of one that is still being spoken. A prompt whose time is during a call is never said. */
    override fun say(prompt: VoicePrompt) {
        if (closed || mode == VoiceMode.OFF || inCall || !VoiceTurns.guidanceMaySpeak()) return
        val text = words.prompt(prompt)
        if (hebrew == null) {
            waiting = text
            waitingSinceMs = SystemClock.elapsedRealtime()
        } else speak(text)
    }

    private fun speak(text: String) {
        val t = tts ?: return
        if (mode == VoiceMode.OFF || inCall || !VoiceTurns.guidanceMaySpeak()) return
        // whoever does not let the sound go (a call that is ringing or going on) is not spoken over
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        val id = "nav-" + (++spoken)
        if (t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id) != TextToSpeech.SUCCESS) {
            audio.abandonAudioFocusRequest(focus)
            VoiceTurns.guidanceEnded()                                 // a prompt this one replaced was cut by the flush
            return
        }
        VoiceTurns.guidanceStarted()
        // should the engine never report the end, the music still gets its sound back
        main.removeCallbacks(giveBack)
        main.postDelayed(giveBack, Rules.NAV_PROMPT_MAX_MS * 2)
    }

    /** Called on the engine's thread when a prompt ended; a prompt that was replaced by a newer one does not give the sound back. */
    private fun ended(id: String?) {
        main.post {
            if (id == "nav-$spoken") {
                main.removeCallbacks(giveBack)
                audio.abandonAudioFocusRequest(focus)
                VoiceTurns.guidanceEnded()
            }
        }
    }

    /** Something took the sound away for good or for a while (a call): the prompt stops, and is not said again. */
    private fun cut() {
        if (closed) return
        try { tts?.stop() } catch (_: Throwable) {}
        main.removeCallbacks(giveBack)
        audio.abandonAudioFocusRequest(focus)
        VoiceTurns.guidanceEnded()
    }

    /** Guidance is over. A prompt being spoken (the arrival one) is cut. */
    fun close() {
        if (closed) return
        closed = true
        VoiceTurns.offHold(holdStarted)
        main.removeCallbacks(giveBack)
        try { audio.unregisterAudioDeviceCallback(devices) } catch (_: Throwable) {}
        try { app.unregisterReceiver(ringer) } catch (_: Throwable) {}
        try { tts?.stop(); tts?.shutdown() } catch (_: Throwable) {}
        tts = null
        audio.abandonAudioFocusRequest(focus)
        VoiceTurns.guidanceEnded()
    }

    private companion object {
        val HEBREW = Locale("he", "IL")
        /** The language code Java gave Hebrew before it was renamed; some engines still report it. */
        const val OLD_HEBREW = "iw"

        /** "אוזנייה": any personal audio device, wired or Bluetooth, the speakers of a helmet included. */
        val EARPHONES: Set<Int> = buildSet {
            add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
            add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            add(AudioDeviceInfo.TYPE_USB_HEADSET)
            if (Build.VERSION.SDK_INT >= 28) add(AudioDeviceInfo.TYPE_HEARING_AID)
            if (Build.VERSION.SDK_INT >= 31) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }
}

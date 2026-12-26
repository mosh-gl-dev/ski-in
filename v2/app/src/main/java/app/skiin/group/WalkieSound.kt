package app.skiin.group

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import java.io.File

/** The vibrations of the walkie-talkie (spec 05): each one says something different to a gloved hand. */
enum class Buzz(val pattern: LongArray) {
    /** The floor was given and the recording runs. */
    Start(longArrayOf(0, 40)),
    /** Someone else speaks: nothing is recorded. */
    Busy(longArrayOf(0, 60, 90, 60)),
    /** The 25th second: five seconds are left. */
    Warn(longArrayOf(0, 250)),
    /** A message came while the phone is silent (rule 14): one vibration and no sound. */
    Arrived(longArrayOf(0, 200)),
}

/**
 * What the walkie-talkie asks of the phone itself: the vibrator, and whether sound may be played now. The silent
 * check is the one of the guidance voice (nav.NavVoice), so that both follow rule 14 alike.
 */
class WalkiePhone(context: Context) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val notifications = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") (app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)

    /** Silent, vibrate or "נא לא להפריע" (rule 14). */
    val silent: Boolean
        get() = audio.ringerMode != AudioManager.RINGER_MODE_NORMAL || try {
            notifications.currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }
        } catch (_: Throwable) {
            false
        }

    /** During a call the app plays nothing (rule 14). */
    val inCall: Boolean
        get() = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION || audio.mode == AudioManager.MODE_RINGTONE

    fun buzz(b: Buzz) {
        val v = vibrator ?: return
        try {
            if (v.hasVibrator()) v.vibrate(VibrationEffect.createWaveform(b.pattern, -1))
        } catch (t: Throwable) {
            Log.w("SkiIn", "walkie: no vibration", t)
        }
    }
}

/**
 * The microphone: AAC in an MPEG-4 file, mono, 32 kbit/s, which every Android version from 8 plays (Ogg/Opus would
 * be smaller but the phones before Android 10 cannot play it). 30 seconds come to about 120 kB.
 */
class WalkieRecorder(private val context: Context) {
    private var rec: MediaRecorder? = null

    /** False when the microphone could not be opened (another app holds it, or the permission went away). */
    fun start(file: File): Boolean {
        file.parentFile?.mkdirs()
        file.delete()
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(SAMPLE_RATE)
            r.setAudioEncodingBitRate(BIT_RATE)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
            rec = r
            true
        } catch (t: Throwable) {
            Log.w("SkiIn", "walkie: microphone", t)
            r.release()
            file.delete()
            false
        }
    }

    /** Ends the file; false when it holds no sound (Android refuses to stop a recorder that got nothing yet). */
    fun stop(): Boolean {
        val r = rec ?: return false
        rec = null
        return try {
            r.stop()
            true
        } catch (_: RuntimeException) {
            false
        } finally {
            r.release()
        }
    }

    companion object {
        const val MIME = "audio/mp4"
        private const val SAMPLE_RATE = 22_050
        private const val BIT_RATE = 32_000
    }
}

/**
 * Plays one message file on the media volume, so it comes out of an earphone when one is connected and out of the
 * speaker otherwise. Other apps' music is asked to duck while it plays. A short loss of the sound (the guidance
 * voice, rule 14) pauses the message and it goes on from the same point; a lasting loss (a call, another player)
 * stops it. [onEnd] is called on the main thread when it stopped for any reason, with true when it played to its end.
 */
class WalkiePlayer(context: Context, private val onEnd: (completed: Boolean) -> Unit) {
    private val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        // the listener below pauses for the guidance voice: Android is not to duck the message by itself instead
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> stop()
                // the guidance voice asks for a duck; Android does not duck speech by itself, and two voices at once
                // cannot be understood, so the message waits for it (rule 14) in both cases
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                    player?.takeIf { it.isPlaying }?.let { it.pause(); paused = true }
                AudioManager.AUDIOFOCUS_GAIN -> if (paused) {
                    paused = false
                    player?.start()
                }
            }
        }, main)
        .build()
    private var player: MediaPlayer? = null
    private var paused = false

    val playing: Boolean get() = player != null

    /** False when the file cannot be played or the sound is not given (a call is ringing or going on). */
    fun play(file: File): Boolean {
        stop()
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        val p = MediaPlayer()
        return try {
            p.setAudioAttributes(attrs)
            p.setDataSource(file.absolutePath)
            p.setOnCompletionListener { stop(completed = true) }
            p.setOnErrorListener { _, _, _ -> stop(); true }
            p.prepare()
            p.start()
            player = p
            true
        } catch (t: Throwable) {
            Log.w("SkiIn", "walkie: cannot play", t)
            p.release()
            audio.abandonAudioFocusRequest(focus)
            false
        }
    }

    fun stop() = stop(completed = false)

    private fun stop(completed: Boolean) {
        val p = player ?: return
        player = null
        paused = false
        try { p.stop() } catch (_: Throwable) {}
        p.release()
        audio.abandonAudioFocusRequest(focus)
        onEnd(completed)
    }
}

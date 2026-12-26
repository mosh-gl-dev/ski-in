package app.skiin.site

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.skiin.Prefs
import app.skiin.R
import app.skiin.settings.NoteChannels
import app.skiin.settings.NoteSwitch
import app.skiin.ui.MainActivity
import java.util.Calendar

/**
 * The notification "שאלה מהשרת" (spec 10, rule 8; spec 11): the phone makes it itself from what came in the site
 * channel, never through a push service. The text is the server's question, the buttons its answers; a button
 * answers without opening the app, and the body opens the map with the question's card. One at a time, under its own
 * tag; it goes when the question is answered or closes. Channel "שאלות על מצב מסלול", the name of its switch.
 * Not shown in the quiet hours (22:00 to 07:00) and not without Android's notification permission.
 */
object SiteNotes {
    const val ACTION_ANSWER = "app.skiin.site.ANSWER"
    const val EXTRA_QUESTION = "q"
    const val EXTRA_ANSWER = "a"
    const val EXTRA_WEIGHT = "w"
    const val EXTRA_CLOSES = "c"

    /** The body's intent: the same extra as the walkie's note, with its own value (MainActivity routes it). */
    const val EXTRA_OPEN = "app.skiin.open"
    const val OPEN_MAP_QUESTION = "site_question"
    private const val ACTION_OPEN = "app.skiin.action.OPEN_SITE_QUESTION"
    private const val REQUEST_OPEN = 60
    private const val REQUEST_ANSWER = 61

    private const val TAG = "site-question"
    private const val ID = 1
    private val CHANNEL = NoteSwitch.Questions.channel
    /** Android shows three buttons at most: a fourth answer ("לא יודע" of the colour question) is on the card only. */
    private const val MAX_BUTTONS = 3

    private var shownFor: String? = null
    @Volatile private var registered = false

    private fun manager(c: Context) = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /**
     * Android would show it: the permission, the app's notifications on, and this channel not blocked in the system
     * settings (rule 8: a blocked channel is a switch that is off). Else the question is not counted as shown.
     */
    fun allowed(c: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return try {
            val m = manager(c)
            m.areNotificationsEnabled() && m.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        } catch (_: Throwable) {
            false
        }
    }

    /** Rule 8: from 22:00 to 07:00 on the phone's clock. */
    fun quietNow(nowMs: Long = System.currentTimeMillis()): Boolean {
        val h = Calendar.getInstance().apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY)
        return h >= SiteRules.QUIET_FROM_H || h < SiteRules.QUIET_TO_H
    }

    /**
     * The answer buttons reach [Receiver] while the app's process lives (the recording keeps it alive at the site).
     * TODO(manifest): declare Receiver in AndroidManifest.xml (exported=false) so a button works after the process died.
     */
    private fun register(c: Context) {
        if (registered) return
        synchronized(this) {
            if (registered) return
            ContextCompat.registerReceiver(c.applicationContext, Receiver(), IntentFilter(ACTION_ANSWER), ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }
    }

    fun show(c: Context, q: Question, weight: Int): Boolean {
        // the switch is also SiteChannel's first gate (it shows no card either); this keeps the notification honest alone
        if (!Prefs(c).note(NoteSwitch.Questions) || !allowed(c)) return false
        return try {
            register(c)
            NoteChannels.ensure(c, NoteSwitch.Questions)
            val open = PendingIntent.getActivity(
                c, REQUEST_OPEN,
                Intent(c, MainActivity::class.java).setAction(ACTION_OPEN).putExtra(EXTRA_OPEN, OPEN_MAP_QUESTION)
                    .putExtra(EXTRA_QUESTION, q.id).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val b = NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_rec)
                .setContentTitle(q.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(q.text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setTimeoutAfter((q.closes - System.currentTimeMillis()).coerceAtLeast(1_000L))
                .setOnlyAlertOnce(true)
            val buttons = if (q.answers.size > MAX_BUTTONS) q.answers.filter { it.key != "unknown" }.take(MAX_BUTTONS) else q.answers
            buttons.forEachIndexed { i, a ->
                val pi = PendingIntent.getBroadcast(
                    c, REQUEST_ANSWER + i,
                    Intent(ACTION_ANSWER).setPackage(c.packageName).putExtra(EXTRA_QUESTION, q.id).putExtra(EXTRA_ANSWER, a.key)
                        .putExtra(EXTRA_WEIGHT, weight).putExtra(EXTRA_CLOSES, q.closes),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                b.addAction(0, a.he, pi)
            }
            manager(c).notify(TAG, ID, b.build())
            shownFor = q.id
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** Takes the notification away; with [id], only when it is that question's. */
    fun hide(c: Context, id: String? = null) {
        if (id != null && shownFor != null && shownFor != id) return
        try { manager(c).cancel(TAG, ID) } catch (_: Throwable) {}
        shownFor = null
    }

    /** For MainActivity: the tap of the notification's body (not the same intent given again from the recent apps). */
    fun opensQuestion(intent: Intent?): Boolean =
        intent != null && intent.getStringExtra(EXTRA_OPEN) == OPEN_MAP_QUESTION &&
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

    /** An answer button of the notification. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action != ACTION_ANSWER) return
            val q = i.getStringExtra(EXTRA_QUESTION) ?: return
            val a = i.getStringExtra(EXTRA_ANSWER) ?: return
            SiteChannel.answered(c, q, a, i.getIntExtra(EXTRA_WEIGHT, 1), i.getLongExtra(EXTRA_CLOSES, 0L), fromCard = false)
        }
    }
}

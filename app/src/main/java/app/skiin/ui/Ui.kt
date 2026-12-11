package app.skiin.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.view.View
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.skiin.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small helpers shared by the ui screens. */
internal object Ui {

    /** The UI is Hebrew: force RTL even when the phone language is LTR. */
    fun forceRtl(activity: Activity) {
        try {
            activity.window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        } catch (_: Throwable) {
        }
    }

    /** Same for a dialog window (call after show()). */
    fun <T : Dialog> rtl(dialog: T): T {
        try {
            dialog.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
        } catch (_: Throwable) {
        }
        return dialog
    }

    /** Pads [root] by the system bars / cutout (targetSdk 35 draws edge-to-edge on Android 15+). */
    fun applySystemBarInsets(root: View) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    fun toast(context: Context, text: CharSequence, long: Boolean = false) {
        try {
            Toast.makeText(context.applicationContext, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
        }
    }

    /** "3 seconds ago" style text for a wall-clock timestamp (0 = never). */
    fun age(context: Context, timeMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (timeMs <= 0L) return context.getString(R.string.ui_age_never)
        val d = (nowMs - timeMs).coerceAtLeast(0L) / 1000L
        return when {
            d < 2L -> context.getString(R.string.ui_age_now)
            d < 60L -> context.getString(R.string.ui_age_sec, d)
            d < 3600L -> context.getString(R.string.ui_age_min, d / 60L)
            d < 48L * 3600L -> context.getString(R.string.ui_age_hour, d / 3600L, (d % 3600L) / 60L)
            else -> context.getString(R.string.ui_age_days, d / 86400L)
        }
    }

    /** Duration text ("9 min", "1 h 5 min"). */
    fun duration(context: Context, durationMs: Long): String {
        val min = (durationMs.coerceAtLeast(0L) + 30_000L) / 60_000L
        return if (min < 60L) context.getString(R.string.ui_dur_min, min)
        else context.getString(R.string.ui_dur_hour, min / 60L, min % 60L)
    }

    fun clock(timeMs: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(timeMs))

    fun stamp(timeMs: Long): String = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date(timeMs))
}

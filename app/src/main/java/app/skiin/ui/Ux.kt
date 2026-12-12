package app.skiin.ui

import android.animation.LayoutTransition
import android.content.Context
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import app.skiin.R
import app.skiin.stats.StatsActivity

/**
 * Small pieces of the shared interaction language (every screen uses the same ones):
 * haptic ticks on key actions, the sheet transition, and the entry point of the statistics.
 * The visual tokens live in res/values (colors.xml, dimens.xml, themes.xml).
 */
object Ux {

    /** Light tick: a control was used (dock button, chip, row). */
    fun tick(v: View?) {
        try {
            v?.performHapticFeedback(
                if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_PRESS else HapticFeedbackConstants.VIRTUAL_KEY,
            )
        } catch (_: Throwable) {
        }
    }

    /** Firmer tick: something happened on the map or to the recording (flew to a skier, started, stopped). */
    fun confirm(v: View?) {
        try {
            v?.performHapticFeedback(
                if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS,
            )
        } catch (_: Throwable) {
        }
    }

    /** Shows or hides a sheet / panel with the shared slide-and-fade. */
    fun showSheet(v: View, show: Boolean) {
        if (show == (v.visibility == View.VISIBLE)) return
        try {
            v.clearAnimation()
            if (show) {
                v.visibility = View.VISIBLE
                v.startAnimation(AnimationUtils.loadAnimation(v.context, R.anim.sheet_in))
            } else {
                v.visibility = View.GONE
            }
        } catch (_: Throwable) {
            v.visibility = if (show) View.VISIBLE else View.GONE
        }
    }

    /** Lets the children of [group] glide when one of them changes its size (expanding pills). */
    fun animateLayout(group: ViewGroup) {
        try {
            val t = LayoutTransition()
            t.enableTransitionType(LayoutTransition.CHANGING)
            t.setDuration(180L)
            group.layoutTransition = t
        } catch (_: Throwable) {
        }
    }

    /**
     * Entry point of the statistics (speeds, distance, vertical metres, runs ...): the main screen
     * calls this. [deviceId] = whose numbers to show first (default: this phone, or whoever has skied).
     * The 3D map opens the same screen for a result instead (a chosen run comes back to it).
     */
    fun openStats(context: Context, deviceId: String? = null) {
        try {
            context.startActivity(StatsActivity.intent(context, deviceId))
        } catch (_: Throwable) {
        }
    }
}

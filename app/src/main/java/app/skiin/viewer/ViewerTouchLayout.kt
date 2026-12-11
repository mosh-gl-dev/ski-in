package app.skiin.viewer

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.SeekBar
import com.google.android.material.slider.Slider

/**
 * Root of the viewer screen. It decides, once per gesture, who gets the fingers - and then gives ALL of
 * them to the same receiver, instead of letting Android split a two-finger gesture between the map and
 * whatever panel a thumb happens to rest on:
 *
 *  - the first finger lands on a real control (button, switch, slider, a clickable row): the controls
 *    get the gesture as usual. If a second finger then lands on the map while a button (not a slider)
 *    is held, the press is cancelled and the pair becomes a map gesture - a pinch that started with one
 *    finger on a button zooms instead of pressing it;
 *  - the first finger lands on the background of a translucent panel: the map gets the gesture, so
 *    drags, pinches, twists and tilts work right through the panels. Only a TAP there does nothing (it
 *    must neither place a map object under the panel nor count as half a double tap);
 *  - anywhere else: the map gets everything.
 */
class ViewerTouchLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    /** The map's gesture handler and the view its coordinates refer to (set by the activity). */
    internal var mapTouch: ViewerTouch? = null
    internal var mapView: View? = null

    /** The layer that holds every panel and control. */
    internal var overlay: View? = null

    private var owner = OWNER_NONE
    private var firstHit: View? = null
    private val loc = IntArray(2)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val touch = mapTouch
        val map = mapView
        if (touch == null || map == null) return super.dispatchTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                firstHit = null
                val kind = classify(ev.x, ev.y)
                if (kind == HIT_CONTROL) {
                    owner = OWNER_CONTROLS
                } else {
                    owner = OWNER_MAP
                    touch.tapsBlocked = kind == HIT_PANEL
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (owner == OWNER_CONTROLS && ev.pointerCount == 2 && !holdsDrag(firstHit)) {
                    val i = ev.actionIndex
                    if (classify(ev.getX(i), ev.getY(i)) != HIT_CONTROL) {
                        // one finger on a button, the other on the map: this is a map gesture
                        val cancel = MotionEvent.obtain(ev)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        owner = OWNER_MAP
                        touch.tapsBlocked = true
                        val other = if (i == 0) 1 else 0
                        val props = arrayOf(MotionEvent.PointerProperties().also { ev.getPointerProperties(other, it) })
                        val coords = arrayOf(MotionEvent.PointerCoords().also { ev.getPointerCoords(other, it) })
                        val down = MotionEvent.obtain(
                            ev.downTime, ev.eventTime, MotionEvent.ACTION_DOWN, 1, props, coords,
                            ev.metaState, ev.buttonState, ev.xPrecision, ev.yPrecision, ev.deviceId, ev.edgeFlags, ev.source, ev.flags,
                        )
                        toMap(touch, map, down)
                        down.recycle()
                    }
                }
            }
        }
        val handled = if (owner == OWNER_MAP) toMap(touch, map, ev) else super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            owner = OWNER_NONE
            firstHit = null
        }
        return handled
    }

    private fun toMap(touch: ViewerTouch, map: View, ev: MotionEvent): Boolean {
        val dx = (scrollX - map.left).toFloat()
        val dy = (scrollY - map.top).toFloat()
        if (dx == 0f && dy == 0f) return touch.onTouch(map, ev)
        val e = MotionEvent.obtain(ev)
        e.offsetLocation(dx, dy)
        try {
            return touch.onTouch(map, e)
        } finally {
            e.recycle()
        }
    }

    /** A control whose own drag must not be taken away by a second finger. */
    private fun holdsDrag(v: View?): Boolean {
        var p: View? = v
        while (p != null && p !== this) {
            if (p is Slider || p is SeekBar || p is EditText || p is AbsListView || p is ScrollView || p is HorizontalScrollView) return true
            p = p.parent as? View
        }
        return false
    }

    /** What is under (x, y) (coordinates of this layout): a control, the background of a panel, or the bare map. */
    private fun classify(x: Float, y: Float): Int {
        val root = overlay ?: return HIT_MAP
        getLocationOnScreen(loc)
        val sx = x + loc[0]
        val sy = y + loc[1]
        val hit = deepest(root, sx, sy) ?: return HIT_MAP
        var panel = false
        var v: View? = hit
        while (v != null && v !== root && v !== this) {
            if (isControl(v)) {
                firstHit = v
                return HIT_CONTROL
            }
            if (v.background != null) panel = true
            v = v.parent as? View
        }
        return if (panel) HIT_PANEL else HIT_MAP
    }

    private fun isControl(v: View): Boolean {
        if (!v.isEnabled) return v.isClickable
        return v.isClickable || v.isLongClickable || v is Slider || v is SeekBar || v is EditText || v is AbsListView ||
            (v is HorizontalScrollView && (v.canScrollHorizontally(1) || v.canScrollHorizontally(-1))) ||
            (v is ScrollView && (v.canScrollVertically(1) || v.canScrollVertically(-1)))
    }

    /** The deepest visible view of the tree under [v] that contains the screen point. */
    private fun deepest(v: View, sx: Float, sy: Float): View? {
        if (v.visibility != View.VISIBLE) return null
        v.getLocationOnScreen(loc)
        if (sx < loc[0] || sy < loc[1] || sx >= loc[0] + v.width || sy >= loc[1] + v.height) return null
        if (v is ViewGroup) {
            for (i in v.childCount - 1 downTo 0) {
                val d = deepest(v.getChildAt(i), sx, sy)
                if (d != null) return d
            }
        }
        return v
    }

    private companion object {
        const val OWNER_NONE = 0
        const val OWNER_MAP = 1
        const val OWNER_CONTROLS = 2
        const val HIT_MAP = 0
        const val HIT_PANEL = 1
        const val HIT_CONTROL = 2
    }
}

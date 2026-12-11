package app.skiin.avatar

import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.skiin.R
import com.google.android.material.button.MaterialButtonToggleGroup

/**
 * Avatar editor: live, slowly rotating 3D preview ([AvatarPreviewView], drag to spin) and big controls
 * for the mode (ski / snowboard) and the colour of jacket, pants, helmet, goggles, skis / board and
 * boots (12 swatches from [AvatarConfig.PALETTE] per part).
 *
 * Loads with `AvatarConfig.load(this)` and persists every change immediately with
 * `AvatarConfig.save(this, config)` - there is nothing to confirm, "done" just closes the screen.
 *
 * Launch with a plain `Intent(context, AvatarEditorActivity::class.java)`.
 */
class AvatarEditorActivity : AppCompatActivity() {

    private var config: AvatarConfig = AvatarConfig.DEFAULT
    private var part: AvatarConfig.Part = AvatarConfig.Part.JACKET

    private var preview: AvatarPreviewView? = null
    private var body: LinearLayout? = null
    private var previewFrame: View? = null
    private var panelScroll: ScrollView? = null
    private var partsScroll: HorizontalScrollView? = null
    private var modeGroup: MaterialButtonToggleGroup? = null
    private val chips = ArrayList<TextView>()
    private val swatches = ArrayList<SwatchView>()
    private var colorNames: Array<String> = emptyArray()
    private var bindingUi = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            // Hebrew UI: right-to-left even when the phone itself is set to English.
            window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        } catch (_: Throwable) {
        }
        setContentView(R.layout.activity_avatar_editor)

        config = AvatarConfig.load(this)
        val savedPart = savedInstanceState?.getInt(STATE_PART, 0) ?: 0
        part = AvatarConfig.Part.values().getOrElse(savedPart) { AvatarConfig.Part.JACKET }
        colorNames = try {
            resources.getStringArray(R.array.avatar_color_names)
        } catch (_: Throwable) {
            emptyArray()
        }

        preview = findViewById(R.id.avatar_preview)
        body = findViewById(R.id.avatar_body)
        previewFrame = findViewById(R.id.avatar_preview_frame)
        panelScroll = findViewById(R.id.avatar_panel_scroll)
        partsScroll = findViewById(R.id.avatar_parts_scroll)
        modeGroup = findViewById(R.id.avatar_mode_group)

        applyInsets(findViewById(R.id.avatar_root))
        buildPartChips(findViewById(R.id.avatar_parts))
        buildSwatches(findViewById(R.id.avatar_swatch_row1), findViewById(R.id.avatar_swatch_row2))

        findViewById<View>(R.id.avatar_done)?.setOnClickListener { finish() }
        findViewById<View>(R.id.avatar_random)?.setOnClickListener { v ->
            tick(v)
            change(AvatarConfig.random(config.mode))
        }
        findViewById<View>(R.id.avatar_reset)?.setOnClickListener { v ->
            tick(v)
            // Back to this device's built-in look (what other phones show for a never-edited avatar).
            val base = try {
                AvatarConfig.forDevice(app.skiin.data.DeviceIdentity.deviceId(this), null)
            } catch (_: Throwable) {
                AvatarConfig.DEFAULT
            }
            change(base.copy(mode = config.mode))
        }
        modeGroup?.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || bindingUi) return@addOnButtonCheckedListener
            val mode = if (checkedId == R.id.avatar_mode_board) AvatarConfig.Mode.SNOWBOARD else AvatarConfig.Mode.SKI
            if (mode != config.mode) change(config.copy(mode = mode))
        }

        applyOrientation(resources.configuration.orientation)
        preview?.setConfig(config, false)
        refreshUi()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_PART, part.ordinal)
    }

    override fun onResume() {
        super.onResume()
        preview?.onResume()
    }

    override fun onPause() {
        preview?.onPause()
        super.onPause()
    }

    /** The manifest lets this activity handle rotation itself, so the GL context survives it. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientation(newConfig.orientation)
    }

    // ---------------------------------------------------------------------- state

    /** Applies, shows and persists a new look. */
    private fun change(newConfig: AvatarConfig) {
        if (newConfig == config) return
        config = newConfig
        preview?.setConfig(newConfig, true)
        refreshUi()
        try {
            AvatarConfig.save(this, newConfig)
        } catch (t: Throwable) {
            Log.w(TAG, "saving avatar failed", t)
        }
    }

    private fun refreshUi() {
        bindingUi = true
        try {
            val wanted = if (config.mode == AvatarConfig.Mode.SNOWBOARD) R.id.avatar_mode_board else R.id.avatar_mode_ski
            modeGroup?.let { if (it.checkedButtonId != wanted) it.check(wanted) }
        } catch (_: Throwable) {
        } finally {
            bindingUi = false
        }

        val parts = AvatarConfig.Part.values()
        for (i in chips.indices) {
            val p = parts[i]
            val chip = chips[i]
            chip.text = partLabel(p)
            styleChip(chip, config.colorOf(p), p == part)
        }
        val current = config.colorOf(part) or 0xFF000000.toInt()
        for (i in swatches.indices) {
            val s = swatches[i]
            s.chosen = s.color == current
            val name = colorNames.getOrNull(i) ?: ""
            s.contentDescription = getString(R.string.avatar_color_desc, partLabel(part), name)
        }
    }

    private fun partLabel(p: AvatarConfig.Part): String = getString(
        when (p) {
            AvatarConfig.Part.JACKET -> R.string.avatar_part_jacket
            AvatarConfig.Part.PANTS -> R.string.avatar_part_pants
            AvatarConfig.Part.HELMET -> R.string.avatar_part_helmet
            AvatarConfig.Part.GOGGLES -> R.string.avatar_part_goggles
            AvatarConfig.Part.GEAR ->
                if (config.mode == AvatarConfig.Mode.SNOWBOARD) R.string.avatar_part_gear_board
                else R.string.avatar_part_gear_ski
            AvatarConfig.Part.BOOTS -> R.string.avatar_part_boots
        },
    )

    // ---------------------------------------------------------------------- views

    private fun buildPartChips(container: LinearLayout?) {
        container ?: return
        container.removeAllViews()
        chips.clear()
        for (p in AvatarConfig.Part.values()) {
            val chip = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(ContextCompat.getColor(context, R.color.skiin_text))
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(52)
                setPadding(dp(14), 0, dp(18), 0)
                compoundDrawablePadding = dp(10)
                isClickable = true
                isFocusable = true
                setOnClickListener { v ->
                    if (part != p) {
                        tick(v)
                        part = p
                        refreshUi()
                    }
                    scrollChipIntoView(v)
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            lp.marginStart = dp(4)
            lp.marginEnd = dp(4)
            container.addView(chip, lp)
            chips.add(chip)
        }
    }

    private fun styleChip(chip: TextView, color: Int, selected: Boolean) {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(26).toFloat()
            setColor(ContextCompat.getColor(this@AvatarEditorActivity, R.color.skiin_surface_high))
            if (selected) {
                setStroke(dp(2), ContextCompat.getColor(this@AvatarEditorActivity, R.color.skiin_primary))
            }
        }
        chip.background = bg
        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color or 0xFF000000.toInt())
            setStroke(dp(1), 0x55FFFFFF)
            setSize(dp(24), dp(24))
        }
        dot.setBounds(0, 0, dp(24), dp(24))
        chip.setCompoundDrawablesRelative(dot, null, null, null)
        chip.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        chip.isSelected = selected
        chip.alpha = if (selected) 1f else 0.82f
    }

    private fun scrollChipIntoView(chip: View) {
        val scroll = partsScroll ?: return
        try {
            val target = chip.left - (scroll.width - chip.width) / 2
            scroll.smoothScrollTo(target, 0)
        } catch (_: Throwable) {
        }
    }

    private fun buildSwatches(row1: LinearLayout?, row2: LinearLayout?) {
        swatches.clear()
        row1?.removeAllViews()
        row2?.removeAllViews()
        val palette = AvatarConfig.PALETTE
        val perRow = (palette.size + 1) / 2
        for (i in palette.indices) {
            val row = (if (i < perRow) row1 else row2) ?: continue
            val swatch = SwatchView(this)
            swatch.color = palette[i]
            swatch.setOnClickListener { v ->
                tick(v)
                change(config.with(part, palette[i]))
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            row.addView(swatch, lp)
            swatches.add(swatch)
        }
    }

    /** Portrait: preview on top, controls below. Landscape: side by side. */
    private fun applyOrientation(orientation: Int) {
        val b = body ?: return
        val frame = previewFrame ?: return
        val scroll = panelScroll ?: return
        try {
            if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
                b.orientation = LinearLayout.HORIZONTAL
                frame.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                scroll.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.15f)
            } else {
                b.orientation = LinearLayout.VERTICAL
                frame.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
                scroll.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
            b.requestLayout()
        } catch (t: Throwable) {
            Log.w(TAG, "applyOrientation failed", t)
        }
    }

    /** targetSdk 35 draws edge to edge: keep the content clear of the system bars and cutouts. */
    private fun applyInsets(root: View?) {
        root ?: return
        try {
            ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
                )
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            ViewCompat.requestApplyInsets(root)
        } catch (_: Throwable) {
        }
    }

    private fun tick(v: View) {
        try {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        } catch (_: Throwable) {
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private companion object {
        const val TAG = "AvatarEditor"
        const val STATE_PART = "avatar_part"
    }
}

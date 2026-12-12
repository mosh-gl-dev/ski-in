package app.skiin.ui

import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import app.skiin.R
import app.skiin.data.Prefs
import app.skiin.databinding.ActivityChecklistBinding
import app.skiin.databinding.ItemHealthBinding
import app.skiin.health.HealthChecks
import app.skiin.health.HealthFix
import app.skiin.health.HealthId
import app.skiin.health.HealthItem
import app.skiin.tracking.TrackingController
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Onboarding / health checklist: renders `HealthChecks.evaluate(this)` as rows with a green/red state
 * and a fix button, re-evaluated in onResume (and every 2 s while visible, because some switches can
 * be flipped from the notification shade without leaving the screen). Executes
 * [app.skiin.health.HealthFix] (permission requests, intents in try/catch, location-settings
 * resolution) and the manual "done" toggles.
 *
 * Tracking starts automatically as soon as the mandatory items (precise location, background
 * location, notifications) are green - during first-run onboarding and whenever tracking is enabled
 * but the service is down.
 *
 * Also opened by the "tracking is NOT working - tap to fix" notification through the manifest action
 * `app.skiin.action.FIX_TRACKING` (see data.Launcher.fixPendingIntent).
 */
class ChecklistActivity : AppCompatActivity() {

    private lateinit var b: ActivityChecklistBinding
    private val rows = HashMap<HealthId, ItemHealthBinding>()
    private val handler = Handler(Looper.getMainLooper())
    private var dialog: Dialog? = null

    // state of the permission request in flight
    private var pendingPermissions: Array<String> = emptyArray()
    private var pendingFallback: List<Intent> = emptyList()
    private var permissionRequestedAt = 0L

    /** ensureRunning is attempted at most once per onResume so a blocked start cannot spam events. */
    private var ensureTried = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
            val perms = pendingPermissions
            val fallback = pendingFallback
            pendingPermissions = emptyArray()
            pendingFallback = emptyList()
            try {
                val missing = perms.filter {
                    ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
                }
                if (missing.isNotEmpty()) {
                    // No dialog was shown (answer came back instantly) and no rationale is due:
                    // the permission is permanently denied, only the settings screen can help.
                    val instant = SystemClock.elapsedRealtime() - permissionRequestedAt < INSTANT_DENY_MS
                    val canAskAgain = missing.any { ActivityCompat.shouldShowRequestPermissionRationale(this, it) }
                    if (instant && !canAskAgain) openFirst(fallback)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "permission result handling failed", t)
            }
            render()
        }

    private val poller = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, POLL_MS)
        }
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.forceRtl(this)
        b = ActivityChecklistBinding.inflate(layoutInflater)
        setContentView(b.root)
        Ui.applySystemBarInsets(b.root)

        b.toolbar.setNavigationOnClickListener { finish() }
        b.btnContinue.setOnClickListener { onContinueClicked() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        ensureTried = false
        handler.removeCallbacks(poller)
        handler.post(poller)
    }

    override fun onPause() {
        handler.removeCallbacks(poller)
        // Leaving the first-run checklist with Back / the toolbar arrow although not everything is
        // green: with precise location granted a foreground service started NOW (app visible) keeps
        // sampling with the screen off, which is far better than a phone that records nothing all day.
        // The red rows and the main-screen banner keep nagging about the rest. Only when the user never
        // touched the tracking switch.
        try {
            val prefs = Prefs(this)
            if (isFinishing && !prefs.onboardingDone && !prefs.sp.contains(Prefs.K_TRACKING_ENABLED) && hasFine()) {
                TrackingController.start(this)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "start on leave failed", t)
        }
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try {
            dialog?.dismiss()
        } catch (_: Throwable) {
        }
        dialog = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // Result of the location-settings resolution dialog: just re-evaluate.
        if (requestCode == REQUEST_LOCATION_SETTINGS) render()
    }

    // ------------------------------------------------------------------ rendering

    private fun render() {
        if (isFinishing || isDestroyed) return
        val items: List<HealthItem> = try {
            HealthChecks.evaluate(this)
        } catch (t: Throwable) {
            Log.w(TAG, "evaluate failed", t)
            emptyList()
        }
        for (item in items) {
            try {
                bindRow(item)
            } catch (t: Throwable) {
                Log.w(TAG, "bindRow failed for ${item.id}", t)
            }
        }

        maybeStartTracking()

        val prefs = Prefs(this)
        val mandatory = mandatoryOk()
        val running = TrackingController.isRunning
        when {
            running && mandatory -> {
                b.status.setText(R.string.chk_status_running)
                b.status.setTextColor(ContextCompat.getColor(this, R.color.skiin_ok))
            }
            !mandatory -> {
                b.status.setText(R.string.chk_status_missing)
                b.status.setTextColor(ContextCompat.getColor(this, R.color.skiin_bad))
            }
            prefs.onboardingDone && !prefs.trackingEnabled -> {
                b.status.setText(R.string.chk_status_stopped)
                b.status.setTextColor(ContextCompat.getColor(this, R.color.skiin_warn))
            }
            else -> {
                b.status.setText(R.string.chk_status_not_running)
                b.status.setTextColor(ContextCompat.getColor(this, R.color.skiin_warn))
            }
        }
        b.intro.setText(if (isOnboarding()) R.string.chk_intro_onboarding else R.string.chk_intro)
        b.btnContinue.setText(
            when {
                !isOnboarding() -> R.string.chk_btn_close
                mandatory -> R.string.chk_btn_continue
                else -> R.string.chk_btn_skip
            }
        )
    }

    private fun bindRow(item: HealthItem) {
        var row = rows[item.id]
        if (row == null) {
            row = ItemHealthBinding.inflate(layoutInflater, b.rows, false)
            b.rows.addView(row.root)
            rows[item.id] = row
        }
        val colorRes = when {
            item.ok -> R.color.skiin_ok
            item.critical -> R.color.skiin_bad
            else -> R.color.skiin_warn
        }
        val color = ContextCompat.getColor(this, colorRes)
        // a tinted badge tells the state; only an open item gets a coloured frame
        row.state.setImageResource(if (item.ok) R.drawable.ic_check else R.drawable.ic_alert)
        row.state.imageTintList = android.content.res.ColorStateList.valueOf(color)
        row.state.backgroundTintList = android.content.res.ColorStateList.valueOf(
            ContextCompat.getColor(
                this,
                when {
                    item.ok -> R.color.skiin_ok_container
                    item.critical -> R.color.skiin_bad_container
                    else -> R.color.skiin_warn_container
                },
            ),
        )
        row.card.strokeColor = if (item.ok) ContextCompat.getColor(this, R.color.skiin_outline_soft) else color
        row.title.text = item.title
        row.explanation.text = item.explanation
        row.explanation.visibility = if (item.explanation.isBlank()) View.GONE else View.VISIBLE

        val hasFix = item.fixLabel.isNotBlank() && item.fix !is HealthFix.None
        val showFix = hasFix && (!item.ok || item.manual)
        row.fix.visibility = if (showFix) View.VISIBLE else View.GONE
        row.fix.text = item.fixLabel
        row.fix.setOnClickListener { onFixClicked(item) }

        row.done.visibility = if (item.manual) View.VISIBLE else View.GONE
        row.done.setOnCheckedChangeListener(null)
        row.done.isChecked = item.ok
        if (item.manual) {
            row.done.setOnCheckedChangeListener { _, checked ->
                try {
                    HealthChecks.setManualDone(this, item.id, checked)
                } catch (t: Throwable) {
                    Log.w(TAG, "setManualDone failed", t)
                }
                handler.post { render() }
            }
        }
        row.actions.visibility = if (showFix || item.manual) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ tracking start

    private fun isOnboarding(): Boolean =
        !Prefs(this).onboardingDone || intent?.getBooleanExtra(EXTRA_ONBOARDING, false) == true

    private fun hasFine(): Boolean = try {
        HealthChecks.hasFineLocation(this)
    } catch (_: Throwable) {
        false
    }

    /** The items without which all-day background tracking cannot work. */
    private fun mandatoryOk(): Boolean = try {
        HealthChecks.hasFineLocation(this) &&
            HealthChecks.hasBackgroundLocation(this) &&
            HealthChecks.hasNotificationPermission(this)
    } catch (_: Throwable) {
        false
    }

    private fun maybeStartTracking() {
        val prefs = Prefs(this)
        try {
            if (!prefs.onboardingDone) {
                // First run: tracking turns itself on the moment the mandatory items are green.
                if (mandatoryOk()) {
                    prefs.onboardingDone = true
                    val ok = TrackingController.start(this)
                    Ui.toast(this, getString(if (ok) R.string.chk_started_toast else R.string.main_start_failed), !ok)
                }
            } else if (prefs.trackingEnabled && !TrackingController.isRunning && !ensureTried && hasFine()) {
                // A fix was applied while tracking is supposed to be on: bring the service back.
                ensureTried = true
                TrackingController.ensureRunning(this, "checklist")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "start tracking failed", t)
        }
    }

    private fun onContinueClicked() {
        val prefs = Prefs(this)
        if (prefs.onboardingDone) {
            finish()
            return
        }
        // Onboarding not complete: let the user through, but say what it costs.
        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.chk_skip_title)
                .setMessage(R.string.chk_skip_msg)
                .setNegativeButton(R.string.chk_skip_no, null)
                .setPositiveButton(R.string.chk_skip_yes) { _, _ ->
                    prefs.onboardingDone = true
                    if (hasFine()) {
                        try {
                            TrackingController.start(this)
                        } catch (t: Throwable) {
                            Log.w(TAG, "start failed", t)
                        }
                    }
                    finish()
                }
                .create()
        )
    }

    // ------------------------------------------------------------------ fixes

    private fun onFixClicked(item: HealthItem) {
        if (item.id == HealthId.BACKGROUND_LOCATION && !item.ok) {
            if (!hasFine()) {
                Ui.toast(this, getString(R.string.chk_need_fine_first), true)
                return
            }
            // Step two of the two-step flow: explain what to pick on the system screen.
            showDialog(
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.chk_bg_title)
                    .setMessage(R.string.chk_bg_msg)
                    .setNegativeButton(R.string.ui_cancel, null)
                    .setPositiveButton(R.string.chk_bg_go) { _, _ -> runFix(item.fix) }
                    .create()
            )
            return
        }
        runFix(item.fix)
    }

    private fun runFix(fix: HealthFix) {
        try {
            when (fix) {
                is HealthFix.RequestPermissions -> {
                    if (fix.permissions.isEmpty()) {
                        openFirst(fix.fallback)
                    } else {
                        pendingPermissions = fix.permissions
                        pendingFallback = fix.fallback
                        permissionRequestedAt = SystemClock.elapsedRealtime()
                        try {
                            permissionLauncher.launch(fix.permissions)
                        } catch (t: Throwable) {
                            Log.w(TAG, "permission request failed", t)
                            openFirst(fix.fallback)
                        }
                    }
                }
                is HealthFix.OpenIntents -> openFirst(fix.intents)
                is HealthFix.ResolveLocationSettings -> {
                    try {
                        HealthChecks.resolveLocationSettings(this, REQUEST_LOCATION_SETTINGS)
                    } catch (t: Throwable) {
                        Log.w(TAG, "resolveLocationSettings failed", t)
                        openFirst(listOf(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)))
                    }
                }
                else -> {
                    // HealthFix.None: nothing to do
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "fix failed", t)
        }
    }

    /** Starts the first intent that works; the app-details screen is the universal fallback. */
    private fun openFirst(intents: List<Intent>) {
        for (intent in intents) {
            try {
                startActivity(intent)
                return
            } catch (t: Throwable) {
                Log.i(TAG, "intent not available: $intent (${t.javaClass.simpleName})")
            }
        }
        try {
            startActivity(HealthChecks.appDetailsIntent(this))
        } catch (t: Throwable) {
            Log.w(TAG, "cannot open app details", t)
            Ui.toast(this, getString(R.string.ui_cannot_open))
        }
    }

    private fun showDialog(d: Dialog) {
        try {
            dialog?.dismiss()
        } catch (_: Throwable) {
        }
        dialog = null
        if (isFinishing || isDestroyed) return
        try {
            d.show()
            Ui.rtl(d)
            dialog = d
        } catch (t: Throwable) {
            Log.w(TAG, "cannot show dialog", t)
        }
    }

    companion object {
        /** Boolean extra: opened as first-run onboarding (show "continue" that starts tracking when all critical rows are green). */
        const val EXTRA_ONBOARDING = "onboarding"

        private const val TAG = "SkiInChecklist"
        private const val REQUEST_LOCATION_SETTINGS = 4101
        private const val POLL_MS = 2000L
        private const val INSTANT_DENY_MS = 500L
    }
}

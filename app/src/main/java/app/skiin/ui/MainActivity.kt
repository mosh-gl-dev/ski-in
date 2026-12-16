package app.skiin.ui

import android.Manifest
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.res.ColorStateList
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.skiin.R
import app.skiin.avatar.AvatarEditorActivity
import app.skiin.data.AppDatabase
import app.skiin.data.DeviceIdentity
import app.skiin.data.Gap
import app.skiin.data.Gaps
import app.skiin.data.Prefs
import app.skiin.databinding.ActivityMainBinding
import app.skiin.databinding.DialogProgressBinding
import app.skiin.health.HealthChecks
import app.skiin.io.AutoBackup
import app.skiin.io.CsvExporter
import app.skiin.logic.LocationLogic
import app.skiin.logic.SamplingPolicy
import app.skiin.logic.Zone
import app.skiin.resorts.ResortBrowserActivity
import app.skiin.resorts.Resorts
import app.skiin.sync.SyncSettingsActivity
import app.skiin.tracking.TrackingController
import app.skiin.tracking.TrackingMode
import app.skiin.tracking.TrackingProblem
import app.skiin.universe.UniverseActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Launcher activity / main status screen.
 *
 * Shows: big status (TRACKING OK / PROBLEM), last fix age, points today / total, current accuracy,
 * mode (1 s / 15 s), battery-optimisation state, device nickname (editable), gaps > 2 min in the last
 * 24 h, and buttons: 3D view, Export, Import, Checklist, Avatar, Sync settings, Stop/Start (+ overflow
 * menu: last 100 events, generate / delete demo mountain).
 *
 * First launch: nickname prompt -> ChecklistActivity (onboarding), which starts tracking as soon as the
 * mandatory permissions are granted. Later launches call `TrackingController.ensureRunning(context, "app")`.
 * The screen refreshes once per second while visible; DB-backed numbers are re-read every few seconds
 * on a background thread.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val io: IoViewModel by viewModels()

    private val handler = Handler(Looper.getMainLooper())
    private val bg: ExecutorService =
        Executors.newSingleThreadExecutor { r -> Thread(r, "skiin-main-db").apply { isDaemon = true } }
    private val dbBusy = AtomicBoolean(false)
    private var tick = 0

    // values read from the DB on the background thread
    private var totalPoints = -1L
    private var todayPointsDb = -1L
    private var gaps: List<Gap>? = null

    private var openChecklistItems = 0
    private var shownStatusColor = 0
    private var pulse: ValueAnimator? = null
    private var batteryOk = false

    private var dialog: Dialog? = null
    private var progressDialog: AlertDialog? = null
    private var progressBinding: DialogProgressBinding? = null
    private var shownMessage: IoViewModel.State.Message? = null
    private var onboardingLaunched = false

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) io.importUris(uris)
        }

    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) io.export(IoViewModel.ExportTarget.DOWNLOADS)
            else Ui.toast(this, getString(R.string.io_storage_permission_needed), true)
        }

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000L)
        }
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.forceRtl(this)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        Ui.applySystemBarInsets(b.root)
        onboardingLaunched = savedInstanceState?.getBoolean(STATE_ONBOARDING_LAUNCHED, false) ?: false

        b.statLastFix.label.setText(R.string.main_lbl_last_fix)
        b.statAccuracy.label.setText(R.string.main_lbl_accuracy)
        b.statToday.label.setText(R.string.main_lbl_today)
        b.statTotal.label.setText(R.string.main_lbl_total)
        b.statMode.label.setText(R.string.main_lbl_mode)
        b.statBattery.label.setText(R.string.main_lbl_battery)
        b.statBackup.label.setText(R.string.main_lbl_backup)
        // tapping the backup row writes one right now (and proves that it works)
        b.statBackup.root.setOnClickListener {
            Ux.tick(it)
            backupNow()
        }
        LocationLogic.restore(this)
        b.fullRate.isChecked = LocationLogic.fullRateEverywhere(this)
        b.fullRate.setOnCheckedChangeListener { v, on ->
            if (v.isPressed) Ux.tick(v)
            LocationLogic.setFullRateEverywhere(this, on)
        }
        b.btnResorts.setOnClickListener {
            Ux.tick(it)
            open(ResortBrowserActivity::class.java)
        }
        // the index loads in the background (the tracking service usually has it already)
        Resorts.warm(this)

        b.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.menu_about -> open(AboutActivity::class.java)
                R.id.menu_events -> showEvents()
                R.id.menu_demo_generate -> io.demoGenerate()
                R.id.menu_demo_delete -> confirmDeleteDemo()
                else -> return@setOnMenuItemClickListener false
            }
            true
        }

        b.nickname.setOnClickListener {
            Ux.tick(it)
            showNicknameDialog(first = false)
        }
        b.banner.setOnClickListener {
            Ux.tick(it)
            openChecklist(onboarding = false)
        }
        b.btnChecklist.setOnClickListener {
            Ux.tick(it)
            openChecklist(onboarding = false)
        }
        // "the mountain": the universe, at the place where this phone is now
        b.btnViewer.setOnClickListener {
            Ux.tick(it)
            try {
                startActivity(Intent(this, app.skiin.planet.PlanetActivity::class.java).putExtra(app.skiin.planet.PlanetActivity.EXTRA_ME, true))
            } catch (t: Throwable) {
                Log.w(TAG, "cannot open my place in the universe", t)
                Ui.toast(this, getString(R.string.ui_cannot_open))
            }
        }
        // "edit the map": the list of all the sites, the chosen one opens in the 3D editor
        b.btnEditMap.setOnClickListener {
            Ux.tick(it)
            try {
                startActivity(Intent(this, ResortBrowserActivity::class.java).putExtra(ResortBrowserActivity.EXTRA_PICK_FOR_EDIT, true))
            } catch (t: Throwable) {
                Log.w(TAG, "cannot open the map editor", t)
                Ui.toast(this, getString(R.string.ui_cannot_open))
            }
        }
        b.btnUniverse.setOnClickListener {
            Ux.tick(it)
            open(app.skiin.globe.RegionGlobeActivity::class.java)
        }
        b.btnAvatar.setOnClickListener {
            Ux.tick(it)
            open(AvatarEditorActivity::class.java)
        }
        b.btnStats.setOnClickListener {
            Ux.tick(it)
            Ux.openStats(this)
        }
        b.btnSync.setOnClickListener {
            Ux.tick(it)
            open(SyncSettingsActivity::class.java)
        }
        b.btnExport.setOnClickListener {
            Ux.tick(it)
            chooseExportTarget()
        }
        b.btnImport.setOnClickListener {
            Ux.tick(it)
            pickImportFiles()
        }
        b.btnStartStop.setOnClickListener {
            Ux.confirm(it)
            onStartStopClicked()
        }

        b.footer.text = try {
            "v${app.skiin.data.BuildInfo.full}  ·  ${DeviceIdentity.shortId(this)}"
        } catch (_: Throwable) {
            ""
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                io.state.collect { renderIo(it) }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_ONBOARDING_LAUNCHED, onboardingLaunched)
    }

    override fun onStart() {
        super.onStart()
        tick = 0
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onResume() {
        super.onResume()
        val prefs = Prefs(this)
        if (!prefs.onboardingDone) {
            if (prefs.nickname.isBlank()) {
                showNicknameDialog(first = true)
            } else if (!onboardingLaunched) {
                openChecklist(onboarding = true)
            }
        } else if (prefs.trackingEnabled) {
            // Opening the app is the strongest "restart" signal we have (we are in the foreground,
            // so starting the foreground service is always allowed).
            try {
                TrackingController.ensureRunning(this, "app")
            } catch (t: Throwable) {
                Log.w(TAG, "ensureRunning failed", t)
            }
        }
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        setPulse(false)
        shownStatusColor = 0
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        dismissDialog()
        try {
            progressDialog?.dismiss()
        } catch (_: Throwable) {
        }
        progressDialog = null
        progressBinding = null
        try {
            bg.shutdownNow()
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 1 Hz refresh

    private fun refresh() {
        try {
            if (tick % CHECK_EVERY_TICKS == 0) refreshHealth()
            if (tick % DB_EVERY_TICKS == 0) refreshDbAsync(withGaps = tick % GAPS_EVERY_TICKS == 0)
            tick++
            render()
        } catch (t: Throwable) {
            Log.w(TAG, "refresh failed", t)
        }
    }

    private fun refreshHealth() {
        try {
            batteryOk = HealthChecks.isIgnoringBatteryOptimizations(this)
            openChecklistItems = HealthChecks.evaluate(this).count { it.critical && !it.ok }
        } catch (t: Throwable) {
            Log.w(TAG, "health evaluate failed", t)
        }
    }

    private fun refreshDbAsync(withGaps: Boolean) {
        if (!dbBusy.compareAndSet(false, true)) return
        val app = applicationContext
        try {
            bg.execute {
                var total = -1L
                var today = -1L
                var newGaps: List<Gap>? = null
                try {
                    val db = AppDatabase.get(app)
                    total = db.points().count()
                    today = db.points().countForDeviceSince(DeviceIdentity.deviceId(app), Gaps.startOfTodayMs())
                    if (withGaps) newGaps = Gaps.recentForThisDevice(app)
                } catch (t: Throwable) {
                    Log.w(TAG, "db refresh failed", t)
                } finally {
                    dbBusy.set(false)
                }
                val gapsResult = newGaps
                handler.post {
                    if (isDestroyed || isFinishing) return@post
                    if (total >= 0) totalPoints = total
                    if (today >= 0) todayPointsDb = today
                    if (gapsResult != null) gaps = gapsResult
                }
            }
        } catch (_: Throwable) {
            dbBusy.set(false) // executor already shut down
        }
    }

    private fun render() {
        // the map of the mountain is for who is (or was, in the last day) in a ski resort
        val lastResort = LocationLogic.lastInResortMs(this)
        val inDay = lastResort > 0L && System.currentTimeMillis() - lastResort < 24L * 3600_000L
        if ((b.btnViewer.visibility == View.VISIBLE) != inDay) b.btnViewer.visibility = if (inDay) View.VISIBLE else View.GONE
        val now = System.currentTimeMillis()
        val prefs = Prefs(this)
        val s = TrackingController.state.value
        val enabled = s.enabled || prefs.trackingEnabled
        val lastFix = maxOf(s.lastFixTimeMs, prefs.lastFixTimeMs)
        val healthy = try {
            TrackingController.isHealthy(this)
        } catch (_: Throwable) {
            false
        }

        // ---- big status
        val title: Int
        val sub: String
        val color: Int
        when {
            !prefs.onboardingDone && !enabled -> {
                title = R.string.main_status_setup
                sub = getString(R.string.main_sub_setup)
                color = R.color.skiin_warn
            }
            !enabled -> {
                title = R.string.main_status_off
                sub = getString(R.string.main_sub_off)
                color = R.color.skiin_warn
            }
            healthy && s.problem == TrackingProblem.NONE -> {
                title = R.string.main_status_ok
                sub = getString(R.string.main_sub_ok)
                color = R.color.skiin_ok
            }
            s.running && s.problem == TrackingProblem.NONE -> {
                // service alive, no complaint yet, but no fresh fix: still acquiring
                title = R.string.main_status_waiting
                sub = getString(R.string.main_sub_waiting)
                color = R.color.skiin_warn
            }
            else -> {
                title = R.string.main_status_problem
                sub = getString(
                    when (s.problem) {
                        TrackingProblem.NO_PERMISSION -> R.string.main_problem_no_permission
                        TrackingProblem.LOCATION_OFF -> R.string.main_problem_location_off
                        TrackingProblem.NO_FIX -> R.string.main_problem_no_fix
                        TrackingProblem.FGS_BLOCKED -> R.string.main_problem_fgs_blocked
                        TrackingProblem.NOT_RUNNING -> R.string.main_problem_not_running
                        TrackingProblem.STORAGE -> R.string.main_problem_storage
                        TrackingProblem.POWER_SAVE -> R.string.main_problem_power_save
                        else ->
                            if (!s.running) R.string.main_problem_not_running else R.string.main_problem_no_fix
                    }
                )
                color = R.color.skiin_bad
            }
        }
        val c = ContextCompat.getColor(this, color)
        b.statusTitle.setText(title)
        b.statusTitle.setTextColor(c)
        b.statusSub.text = sub
        // the badge: a tick while all is well (with a slow "live" ripple), a pulse while waiting, a warning otherwise
        if (color != shownStatusColor) {
            shownStatusColor = color
            val container = ContextCompat.getColor(
                this,
                when (color) {
                    R.color.skiin_ok -> R.color.skiin_ok_container
                    R.color.skiin_bad -> R.color.skiin_bad_container
                    else -> R.color.skiin_warn_container
                },
            )
            b.statusIcon.backgroundTintList = ColorStateList.valueOf(container)
            b.statusIcon.imageTintList = ColorStateList.valueOf(c)
            b.statusPulse.backgroundTintList = ColorStateList.valueOf(c)
            setPulse(color == R.color.skiin_ok)
        }
        b.statusIcon.setImageResource(
            when {
                color == R.color.skiin_ok -> R.drawable.ic_check
                title == R.string.main_status_waiting -> R.drawable.ic_pulse
                else -> R.drawable.ic_alert
            },
        )

        b.nickname.text = getString(R.string.main_nickname, DeviceIdentity.nickname(this))

        // ---- where we are relative to the ski areas (logic package), and what that does to the sampling
        val z = LocationLogic.state.value
        val zoneText: String? = when {
            !enabled -> null
            z.reason == SamplingPolicy.REASON_FULL_RATE && z.zone == Zone.INSIDE && !z.inResort -> getString(R.string.main_zone_full_rate)
            z.reason == SamplingPolicy.REASON_SKI_MOTION -> getString(R.string.main_zone_ski_motion)
            !z.known -> null
            z.inResort -> getString(R.string.main_zone_inside, z.resortName)
            z.zone == Zone.NEAR -> getString(R.string.main_zone_near, z.resortName, nearKm())
            z.zone == Zone.FAR -> getString(R.string.main_zone_far)
            else -> null
        }
        if (zoneText == null) {
            b.zoneLine.visibility = View.GONE
        } else {
            if (b.zoneLine.text.toString() != zoneText) b.zoneLine.text = zoneText
            b.zoneLine.visibility = View.VISIBLE
        }
        val idx = Resorts.peekIndex()
        if (idx != null && !resortsCounted) {
            resortsCounted = true
            b.resortsSub.text = getString(R.string.main_resorts_sub_n, formatCount(idx.size.toLong()))
        }

        // ---- banner
        if (openChecklistItems > 0) {
            b.banner.text = getString(R.string.main_banner_checklist, openChecklistItems)
            b.banner.visibility = View.VISIBLE
        } else {
            b.banner.visibility = View.GONE
        }

        // ---- tiles
        b.statLastFix.value.text = Ui.age(this, lastFix, now)
        b.statLastFix.value.setTextColor(
            ContextCompat.getColor(
                this,
                // (at rest and outside the ski areas there is one in ten minutes)
                if (enabled && (lastFix <= 0L || now - lastFix > maxOf(STALE_FIX_MS, 2 * z.intervalMs + 30_000L))) R.color.skiin_bad else R.color.skiin_text,
            )
        )

        val acc: Float? = s.lastAccuracyM ?: prefs.lastAccuracyM.takeIf { it >= 0f }
        b.statAccuracy.value.text =
            if (acc == null) getString(R.string.ui_dash)
            else getString(R.string.main_val_accuracy, String.format(Locale.US, "%.0f", acc))

        val today = maxOf(s.pointsToday, todayPointsDb)
        b.statToday.value.text = if (today < 0) getString(R.string.ui_dash) else formatCount(today)
        b.statTotal.value.text = if (totalPoints < 0) getString(R.string.ui_dash) else formatCount(totalPoints)

        val slow = if (s.running) !s.dense else prefs.currentIntervalMs >= TrackingMode.SLOW.intervalMs
        b.statMode.value.text = when {
            !enabled -> getString(R.string.ui_dash)
            s.running && z.known && z.zone == Zone.FAR -> getString(R.string.main_mode_far)
            s.running && z.known && z.zone == Zone.NEAR -> getString(R.string.main_mode_near)
            slow -> getString(R.string.main_mode_slow)
            else -> getString(R.string.main_mode_fast)
        }

        b.statBattery.value.setText(if (batteryOk) R.string.main_battery_ok else R.string.main_battery_bad)
        b.statBattery.value.setTextColor(
            ContextCompat.getColor(this, if (batteryOk) R.color.skiin_ok else R.color.skiin_bad)
        )

        // ---- the daily automatic backup (io.AutoBackup)
        if (!backupBusy) {
            val last = AutoBackup.lastBackupMs(this)
            b.statBackup.value.text = if (last <= 0L) getString(R.string.main_backup_never) else Ui.age(this, last, now)
            b.statBackup.value.setTextColor(
                ContextCompat.getColor(this, if (last > 0L && now - last > 3 * 24 * 3600_000L) R.color.skiin_warn else R.color.skiin_text)
            )
        }

        // ---- start / stop
        b.btnStartStop.setText(if (enabled) R.string.main_btn_stop else R.string.main_btn_start)
        b.btnStartStop.setIconResource(if (enabled) R.drawable.ic_stop else R.drawable.ic_play)

        // ---- gaps
        b.gaps.text = formatGaps(gaps, now)
    }

    /** The slow ripple behind the status badge: runs only while the recording is healthy. */
    private fun setPulse(on: Boolean) {
        pulse?.cancel()
        pulse = null
        val v = b.statusPulse
        if (!on) {
            v.visibility = View.INVISIBLE
            return
        }
        v.visibility = View.VISIBLE
        val a = ValueAnimator.ofFloat(0f, 1f)
        a.duration = 2200L
        a.repeatCount = ValueAnimator.INFINITE
        a.addUpdateListener {
            val t = it.animatedValue as Float
            v.scaleX = 0.84f + 0.30f * t
            v.scaleY = 0.84f + 0.30f * t
            v.alpha = 0.30f * (1f - t)
        }
        a.start()
        pulse = a
    }

    private fun formatCount(n: Long): String = String.format(Locale.US, "%,d", n)

    private var resortsCounted = false
    private var backupBusy = false

    /** Kilometres to the resort we are near, for the zone line. */
    private fun nearKm(): String {
        val km = LocationLogic.state.value.distanceKm
        return if (km < 0) "<15" else km.toString()
    }

    private fun backupNow() {
        if (backupBusy) return
        backupBusy = true
        b.statBackup.value.setText(R.string.main_backup_running)
        val app = applicationContext
        try {
            bg.execute {
                val name = AutoBackup.runNow(app)
                handler.post {
                    backupBusy = false
                    if (isDestroyed || isFinishing) return@post
                    Ui.toast(this, if (name != null) getString(R.string.main_backup_done, name) else getString(R.string.main_backup_failed), true)
                    render()
                }
            }
        } catch (_: Throwable) {
            backupBusy = false
        }
    }

    private fun formatGaps(list: List<Gap>?, now: Long): CharSequence {
        if (list == null) return getString(R.string.ui_dash)
        if (list.isEmpty()) return getString(R.string.main_gaps_none)
        val sb = StringBuilder()
        val newestFirst = list.asReversed()
        for ((i, g) in newestFirst.withIndex()) {
            if (i >= MAX_GAPS_SHOWN) {
                sb.append(getString(R.string.main_gaps_more, newestFirst.size - MAX_GAPS_SHOWN))
                break
            }
            val ongoing = now - g.endMs < 15_000L
            val end = if (ongoing) getString(R.string.main_gaps_now) else Ui.clock(g.endMs)
            sb.append(getString(R.string.main_gaps_item, Ui.clock(g.startMs), end, Ui.duration(this, g.durationMs)))
            sb.append('\n')
        }
        return sb.trimEnd()
    }

    // ------------------------------------------------------------------ navigation

    private fun open(cls: Class<*>) {
        try {
            startActivity(Intent(this, cls))
        } catch (t: Throwable) {
            Log.w(TAG, "cannot open $cls", t)
            Ui.toast(this, getString(R.string.ui_cannot_open))
        }
    }

    private fun openChecklist(onboarding: Boolean) {
        if (onboarding) onboardingLaunched = true
        try {
            startActivity(
                Intent(this, ChecklistActivity::class.java)
                    .putExtra(ChecklistActivity.EXTRA_ONBOARDING, onboarding)
            )
        } catch (t: Throwable) {
            Log.w(TAG, "cannot open checklist", t)
        }
    }

    // ------------------------------------------------------------------ start / stop

    private fun onStartStopClicked() {
        val prefs = Prefs(this)
        val enabled = TrackingController.state.value.enabled || prefs.trackingEnabled
        if (enabled) {
            showDialog(
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.main_stop_title)
                    .setMessage(R.string.main_stop_msg)
                    .setNegativeButton(R.string.main_stop_no, null)
                    .setPositiveButton(R.string.main_stop_yes) { _, _ ->
                        try {
                            TrackingController.stop(this)
                        } catch (t: Throwable) {
                            Log.w(TAG, "stop failed", t)
                        }
                        render()
                    }
                    .create()
            )
            return
        }
        val hasLocation = try {
            HealthChecks.hasFineLocation(this)
        } catch (_: Throwable) {
            false
        }
        if (!hasLocation) {
            Ui.toast(this, getString(R.string.main_need_location), true)
            openChecklist(onboarding = !prefs.onboardingDone)
            return
        }
        prefs.onboardingDone = true
        val started = try {
            TrackingController.start(this)
        } catch (t: Throwable) {
            Log.w(TAG, "start failed", t)
            false
        }
        if (!started) Ui.toast(this, getString(R.string.main_start_failed), true)
        render()
    }

    // ------------------------------------------------------------------ nickname

    private fun showNicknameDialog(first: Boolean) {
        if (dialog?.isShowing == true) return
        val pad = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 24f, resources.displayMetrics).toInt()
        val edit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            filters = arrayOf(InputFilter.LengthFilter(24))
            setSingleLine(true)
            setHint(R.string.main_nick_hint)
            textSize = 20f
            setText(Prefs(this@MainActivity).nickname)
            setSelection(text.length)
        }
        val frame = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(edit, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (first) R.string.main_nick_title_first else R.string.main_nick_title)
            .setMessage(R.string.main_nick_msg)
            .setView(frame)
            .setPositiveButton(R.string.main_nick_save, null)
            .setCancelable(!first)
        if (!first) builder.setNegativeButton(R.string.ui_cancel, null)
        val d = builder.create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        showDialog(d)
        // Override the click so an empty name keeps the dialog open.
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val name = edit.text?.toString()?.trim().orEmpty()
            if (name.isEmpty()) {
                edit.error = getString(R.string.main_nick_empty)
                return@setOnClickListener
            }
            try {
                DeviceIdentity.setNickname(this, name)
            } catch (t: Throwable) {
                Log.w(TAG, "setNickname failed", t)
            }
            try {
                d.dismiss()
            } catch (_: Throwable) {
            }
            render()
            if (first && !Prefs(this).onboardingDone && !onboardingLaunched) openChecklist(onboarding = true)
        }
        edit.requestFocus()
    }

    // ------------------------------------------------------------------ export / import

    private fun chooseExportTarget() {
        if (io.isBusy) return
        val items = arrayOf<CharSequence>(
            getString(R.string.io_export_choice_share),
            getString(R.string.io_export_choice_downloads),
        )
        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.io_export_title)
                .setItems(items) { _, which ->
                    if (which == 0) io.export(IoViewModel.ExportTarget.SHARE) else exportToDownloads()
                }
                .setNegativeButton(R.string.ui_cancel, null)
                .create()
        )
    }

    private fun exportToDownloads() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            try {
                storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } catch (t: Throwable) {
                Log.w(TAG, "permission request failed", t)
            }
            return
        }
        io.export(IoViewModel.ExportTarget.DOWNLOADS)
    }

    private fun pickImportFiles() {
        if (io.isBusy) return
        try {
            // Providers report .csv.gz with many different MIME types, so do not filter.
            importLauncher.launch(arrayOf("*/*"))
        } catch (t: Throwable) {
            Log.w(TAG, "no document picker", t)
            Ui.toast(this, getString(R.string.io_no_picker), true)
        }
    }

    private fun renderIo(state: IoViewModel.State) {
        when (state) {
            is IoViewModel.State.Idle -> hideProgress()
            is IoViewModel.State.Running -> showProgress(state)
            is IoViewModel.State.ShareReady -> {
                hideProgress()
                io.consume(state)
                Ui.toast(this, state.summary, true)
                try {
                    startActivity(CsvExporter.shareIntent(this, state.file))
                } catch (t: Throwable) {
                    Log.w(TAG, "share failed", t)
                    Ui.toast(this, getString(R.string.io_no_share_app), true)
                }
            }
            is IoViewModel.State.Message -> {
                hideProgress()
                if (shownMessage === state && dialog?.isShowing == true) return
                shownMessage = state
                showDialog(
                    MaterialAlertDialogBuilder(this)
                        .setTitle(state.title)
                        .setMessage(state.text)
                        .setPositiveButton(R.string.ui_ok) { _, _ -> io.consume(state) }
                        .setOnCancelListener { io.consume(state) }
                        .create()
                )
                // DB content changed (import / demo): refresh the numbers right away.
                tick = 0
            }
        }
    }

    private fun showProgress(state: IoViewModel.State.Running) {
        var d = progressDialog
        var pb = progressBinding
        if (d == null || pb == null || !d.isShowing) {
            pb = DialogProgressBinding.inflate(layoutInflater)
            d = MaterialAlertDialogBuilder(this)
                .setTitle(state.title)
                .setView(pb.root)
                .setCancelable(false)
                .setNegativeButton(R.string.ui_cancel) { _, _ -> io.cancel() }
                .create()
            try {
                d.show()
                Ui.rtl(d)
            } catch (t: Throwable) {
                Log.w(TAG, "cannot show progress", t)
                return
            }
            progressDialog = d
            progressBinding = pb
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        d.setTitle(state.title)
        d.getButton(AlertDialog.BUTTON_NEGATIVE)?.visibility = if (state.cancellable) View.VISIBLE else View.GONE
        pb.detail.text = state.detail
        if (state.total > 0) {
            pb.bar.isIndeterminate = false
            pb.bar.progress = ((state.done.coerceIn(0L, state.total) * 1000L) / state.total).toInt()
        } else {
            pb.bar.isIndeterminate = true
        }
    }

    private fun hideProgress() {
        try {
            progressDialog?.dismiss()
        } catch (_: Throwable) {
        }
        if (progressDialog != null) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        progressDialog = null
        progressBinding = null
    }

    // ------------------------------------------------------------------ debug menu

    private fun confirmDeleteDemo() {
        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dbg_demo_delete)
                .setMessage(R.string.dbg_demo_delete_confirm)
                .setNegativeButton(R.string.ui_cancel, null)
                .setPositiveButton(R.string.ui_delete) { _, _ -> io.demoDelete() }
                .create()
        )
    }

    private fun showEvents() {
        val app = applicationContext
        try {
            bg.execute {
                val text = try {
                    val events = AppDatabase.get(app).events().recent(100)
                    if (events.isEmpty()) {
                        getString(R.string.dbg_events_empty)
                    } else {
                        val sb = StringBuilder(events.size * 64)
                        for (e in events) {
                            sb.append(Ui.stamp(e.timeMs)).append("  ").append(e.type)
                            if (e.deviceId != DeviceIdentity.deviceId(app)) {
                                sb.append(" [").append(DeviceIdentity.shortOf(e.deviceId)).append(']')
                            }
                            if (e.detail.isNotEmpty()) sb.append("\n    ").append(e.detail)
                            sb.append('\n')
                        }
                        sb.toString()
                    }
                } catch (t: Throwable) {
                    "${t.javaClass.simpleName}: ${t.message ?: ""}"
                }
                handler.post {
                    if (isDestroyed || isFinishing) return@post
                    showEventsDialog(text)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "showEvents failed", t)
        }
    }

    private fun showEventsDialog(text: String) {
        val pad = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 16f, resources.displayMetrics).toInt()
        val tv = TextView(this).apply {
            this.text = text
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            textDirection = View.TEXT_DIRECTION_LTR
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.skiin_text))
            setPadding(pad, pad, pad, pad)
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dbg_events)
                .setView(scroll)
                .setPositiveButton(R.string.ui_ok, null)
                .create()
        )
    }

    // ------------------------------------------------------------------ dialogs

    /** Shows [d] as the single "current" dialog; it is dismissed with the activity (no window leaks). */
    private fun showDialog(d: Dialog) {
        dismissDialog()
        if (isFinishing || isDestroyed) return
        try {
            d.show()
            Ui.rtl(d)
            dialog = d
        } catch (t: Throwable) {
            Log.w(TAG, "cannot show dialog", t)
        }
    }

    private fun dismissDialog() {
        try {
            dialog?.dismiss()
        } catch (_: Throwable) {
        }
        dialog = null
    }

    private companion object {
        const val TAG = "SkiInMain"
        const val STATE_ONBOARDING_LAUNCHED = "onboardingLaunched"
        const val CHECK_EVERY_TICKS = 3
        const val DB_EVERY_TICKS = 5
        const val GAPS_EVERY_TICKS = 15
        const val STALE_FIX_MS = 120_000L
        const val MAX_GAPS_SHOWN = 20
    }
}

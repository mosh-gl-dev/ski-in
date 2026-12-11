package app.skiin.sync

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.skiin.R
import app.skiin.data.DeviceIdentity
import app.skiin.data.Prefs
import app.skiin.databinding.ActivitySyncSettingsBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings screen: server base URL + shared API key (empty URL = sync disabled), "test connection"
 * (GET /health + GET /latest), "sync now", last sync status, and the optional Firebase values
 * (projectId, applicationId, apiKey, senderId) with a "fetch from server" button (GET /config).
 * Saving calls `SyncEngine.reschedule(this)` and `PushWake.initIfConfigured(this)`.
 * Layout: res/layout/activity_sync_settings.xml, strings: res/values/strings_sync.xml.
 *
 * Launch with a plain `Intent(context, SyncSettingsActivity::class.java)`.
 */
class SyncSettingsActivity : AppCompatActivity() {

    private lateinit var b: ActivitySyncSettingsBinding
    private val main = Handler(Looper.getMainLooper())
    private var busy = false

    /** FCM values as last loaded from Prefs; lets us tell user edits from values fetched in the background. */
    private var fcmSnapshot: List<String> = listOf("", "", "", "")

    private val statusTicker = object : Runnable {
        override fun run() {
            refreshStatus()
            main.postDelayed(this, 5_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySyncSettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        // Hebrew UI: force RTL even on a phone whose system language is English.
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        applyInsets()

        if (savedInstanceState == null) loadFields() else fcmSnapshot = fcmFromPrefs(Prefs(this))

        b.syncSave.setOnClickListener { guarded { if (save()) toast(getString(R.string.sync_msg_saved)) } }
        b.syncTest.setOnClickListener { guarded { testConnection() } }
        b.syncNow.setOnClickListener { guarded { syncNow() } }
        b.syncReupload.setOnClickListener { guarded { confirmReupload() } }
        b.syncFcmFetch.setOnClickListener { guarded { fetchFcmConfig() } }
    }

    override fun onResume() {
        super.onResume()
        main.removeCallbacks(statusTicker)
        main.post(statusTicker)
    }

    override fun onPause() {
        main.removeCallbacks(statusTicker)
        super.onPause()
    }

    // ------------------------------------------------------------------ fields

    private fun loadFields() {
        val prefs = Prefs(this)
        b.syncUrl.setText(prefs.serverUrl)
        b.syncKey.setText(prefs.apiKey)
        b.syncWifiOnly.isChecked = prefs.getBoolean(SyncEngine.K_WIFI_ONLY, false)
        b.syncPullHistory.isChecked = prefs.getBoolean(SyncEngine.K_PULL_HISTORY, false)
        loadFcmFields(prefs)
    }

    private fun loadFcmFields(prefs: Prefs) {
        val values = fcmFromPrefs(prefs)
        b.syncFcmProject.setText(values[0])
        b.syncFcmAppId.setText(values[1])
        b.syncFcmApiKey.setText(values[2])
        b.syncFcmSender.setText(values[3])
        fcmSnapshot = values
    }

    private fun fcmFromPrefs(prefs: Prefs): List<String> =
        listOf(prefs.fcmProjectId, prefs.fcmApplicationId, prefs.fcmApiKey, prefs.fcmSenderId)

    private fun fcmFromFields(): List<String> = listOf(
        b.syncFcmProject.text?.toString()?.trim() ?: "",
        b.syncFcmAppId.text?.toString()?.trim() ?: "",
        b.syncFcmApiKey.text?.toString()?.trim() ?: "",
        b.syncFcmSender.text?.toString()?.trim() ?: "",
    )

    /** URL as typed, with "https://" added when the scheme is missing; "" when the field is empty. */
    private fun urlFromField(): String {
        var url = b.syncUrl.text?.toString()?.trim() ?: ""
        if (url.isNotEmpty() && !url.contains("://")) url = "https://$url"
        return url.trimEnd('/')
    }

    private fun keyFromField(): String = b.syncKey.text?.toString()?.trim() ?: ""

    private fun validUrl(url: String): Boolean =
        url.isEmpty() || ((url.startsWith("https://", true) || url.startsWith("http://", true)) && url.substringAfter("://").isNotEmpty())

    /** Plain http is only allowed by the network security config for the local machine (adb reverse / emulator). */
    private fun cleartextBlocked(url: String): Boolean {
        if (!url.startsWith("http://", true)) return false
        val host = url.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
        return host != "localhost" && host != "127.0.0.1" && host != "10.0.2.2"
    }

    /** Sets the field error and returns false when the URL cannot be used. */
    private fun checkUrl(url: String): Boolean {
        val error = when {
            !validUrl(url) -> R.string.sync_msg_bad_url
            cleartextBlocked(url) -> R.string.sync_msg_http_blocked
            else -> 0
        }
        b.syncUrlLayout.error = if (error != 0) getString(error) else null
        return error == 0
    }

    /** Validates and stores every field. @return false when the URL is unusable (nothing stored). */
    private fun save(): Boolean {
        val url = urlFromField()
        if (!checkUrl(url)) return false
        val prefs = Prefs(this)
        val urlChanged = url != prefs.serverUrl
        prefs.serverUrl = url
        prefs.apiKey = keyFromField()
        prefs.putBoolean(SyncEngine.K_WIFI_ONLY, b.syncWifiOnly.isChecked)
        prefs.putBoolean(SyncEngine.K_PULL_HISTORY, b.syncPullHistory.isChecked)
        // Write the Firebase values only when the user edited them: a sync pass may have fetched them
        // from the server in the background while this screen still shows the old (empty) fields.
        val fcm = fcmFromFields()
        if (fcm != fcmSnapshot) {
            prefs.fcmProjectId = fcm[0]
            prefs.fcmApplicationId = fcm[1]
            prefs.fcmApiKey = fcm[2]
            prefs.fcmSenderId = fcm[3]
            fcmSnapshot = fcm
        }
        if (b.syncUrl.text?.toString() != url) b.syncUrl.setText(url)
        // A different server knows nothing about what we already uploaded: start the cursors over.
        if (urlChanged) SyncEngine.resetCursors(this)

        val app = applicationContext
        io {
            SyncEngine.reschedule(app, true)
            PushWake.initIfConfigured(app)
            SyncEngine.kick(app)
        }
        refreshStatus()
        return true
    }

    // ------------------------------------------------------------------ actions

    private fun testConnection() {
        if (busy) return
        val url = urlFromField()
        if (url.isEmpty()) {
            showMessage(getString(R.string.sync_msg_need_url), false)
            return
        }
        if (!checkUrl(url)) return
        val key = keyFromField()
        val app = applicationContext
        setBusy(true, getString(R.string.sync_msg_testing))
        io {
            val backend = HttpBackend(url, key, DeviceIdentity.deviceId(app))
            val health = backend.get("/health")
            var text: String
            var good = false
            if (!health.ok) {
                text = getString(R.string.sync_msg_test_fail, health.describe())
            } else if (health.body.trim() != "ok") {
                // Something answers 200 but it is not our server (login page, captive portal ...).
                text = getString(R.string.sync_msg_test_not_skiin)
            } else {
                val latest = backend.get("/latest")
                if (latest.ok) {
                    val count = try {
                        JSONArray(latest.body.trim()).length()
                    } catch (_: Throwable) {
                        -1
                    }
                    if (count >= 0) {
                        text = getString(R.string.sync_msg_test_ok, count)
                        good = true
                    } else {
                        text = getString(R.string.sync_msg_test_not_skiin)
                    }
                } else if (latest.code == 401 || latest.code == 403) {
                    text = getString(R.string.sync_msg_test_bad_key)
                } else {
                    text = getString(R.string.sync_msg_test_fail, latest.describe())
                }
            }
            ui {
                setBusy(false, null)
                showMessage(text, good)
            }
        }
    }

    private fun syncNow() {
        if (busy) return
        if (!save()) return
        if (!Prefs(this).syncEnabled) {
            showMessage(getString(R.string.sync_msg_need_url), false)
            return
        }
        runSync()
    }

    private fun runSync() {
        val app = applicationContext
        setBusy(true, getString(R.string.sync_status_running))
        io {
            val r = SyncEngine.syncNow(app)
            val text = when {
                r.skipped && r.message == "busy" -> getString(R.string.sync_msg_sync_busy)
                r.skipped && r.message == "offline" -> getString(R.string.sync_msg_sync_offline)
                r.skipped && !r.ok -> getString(R.string.sync_msg_sync_wifi)
                r.ok -> getString(R.string.sync_msg_sync_ok, r.uploadedPoints, r.uploadedEvents, r.pulledPoints)
                else -> getString(R.string.sync_msg_sync_fail, r.message)
            }
            ui {
                setBusy(false, null)
                showMessage(text, r.ok && !r.skipped)
                refreshStatus()
            }
        }
    }

    private fun confirmReupload() {
        if (busy) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sync_reupload_title)
            .setMessage(R.string.sync_reupload_message)
            .setNegativeButton(R.string.sync_cancel, null)
            .setPositiveButton(R.string.sync_reupload_confirm) { _, _ ->
                guarded {
                    if (save() && Prefs(this).syncEnabled) {
                        SyncEngine.resetCursors(this)
                        runSync()
                    } else if (!Prefs(this).syncEnabled) {
                        showMessage(getString(R.string.sync_msg_need_url), false)
                    }
                }
            }
            .show()
    }

    private fun fetchFcmConfig() {
        if (busy) return
        if (!save()) return
        if (!Prefs(this).syncEnabled) {
            showMessage(getString(R.string.sync_msg_need_url), false)
            return
        }
        setBusy(true, getString(R.string.sync_msg_fcm_fetching))
        PushWake.fetchConfigAndInit(applicationContext) { ok ->
            if (isFinishing || isDestroyed) return@fetchConfigAndInit
            setBusy(false, null)
            if (ok) loadFcmFields(Prefs(this))
            showMessage(getString(if (ok) R.string.sync_msg_fcm_fetch_ok else R.string.sync_msg_fcm_fetch_fail), ok)
            refreshStatus()
        }
    }

    // ------------------------------------------------------------------ status

    /** Rebuilds the two status boxes; the DB part runs off the main thread. */
    private fun refreshStatus() {
        val app = applicationContext
        io {
            val prefs = Prefs(app)
            val lines = ArrayList<String>()
            if (!prefs.syncEnabled) {
                lines.add(getString(R.string.sync_status_disabled))
            } else {
                if (SyncEngine.isSyncing) lines.add(getString(R.string.sync_status_running))
                val lastOk = prefs.lastSyncOkMs
                lines.add(
                    if (lastOk > 0) getString(R.string.sync_status_last_ok, formatTime(lastOk))
                    else getString(R.string.sync_status_never)
                )
                val error = prefs.lastSyncError
                if (error.isNotEmpty()) lines.add(getString(R.string.sync_status_error, error))
                val pending = SyncEngine.pendingPoints(app)
                lines.add(
                    when {
                        pending <= 0 -> getString(R.string.sync_status_pending_none)
                        pending >= SyncEngine.BATCH_ROWS -> getString(R.string.sync_status_pending, "${SyncEngine.BATCH_ROWS}+")
                        else -> getString(R.string.sync_status_pending, pending.toString())
                    }
                )
            }
            val token = prefs.fcmToken
            val fcmError = prefs.getString(PushWake.K_FCM_ERROR, "")
            val fcm = when {
                !prefs.fcmConfigured -> getString(R.string.sync_fcm_status_off)
                token.isNotEmpty() -> getString(R.string.sync_fcm_status_ready, token.take(10))
                fcmError.isNotEmpty() -> getString(R.string.sync_fcm_status_error, fcmError)
                else -> getString(R.string.sync_fcm_status_waiting)
            }
            val status = lines.joinToString("\n")
            val stored = fcmFromPrefs(prefs)
            ui {
                b.syncStatus.text = status
                b.syncFcmStatus.text = fcm
                // values fetched in the background appear in the fields unless the user is editing them
                if (stored != fcmSnapshot && fcmFromFields() == fcmSnapshot) loadFcmFields(Prefs(this))
            }
        }
    }

    private fun formatTime(ms: Long): String = try {
        SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date(ms))
    } catch (_: Throwable) {
        ms.toString()
    }

    // ------------------------------------------------------------------ helpers

    private fun setBusy(value: Boolean, message: String?) {
        busy = value
        b.syncProgress.visibility = if (value) View.VISIBLE else View.INVISIBLE
        b.syncSave.isEnabled = !value
        b.syncTest.isEnabled = !value
        b.syncNow.isEnabled = !value
        b.syncReupload.isEnabled = !value
        b.syncFcmFetch.isEnabled = !value
        if (message != null) showMessage(message, true)
    }

    private fun showMessage(text: String, good: Boolean) {
        b.syncMessage.visibility = View.VISIBLE
        b.syncMessage.text = text
        b.syncMessage.setTextColor(getColor(if (good) R.color.skiin_text else R.color.skiin_bad))
    }

    private fun toast(text: String) {
        try {
            Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
        }
    }

    /** Edge-to-edge (forced on Android 15+): keep the content clear of the system bars and the keyboard. */
    private fun applyInsets() {
        val root = b.syncRoot
        val left = root.paddingLeft
        val top = root.paddingTop
        val right = root.paddingRight
        val bottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom)
            insets
        }
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.w(TAG, "action failed", t)
        }
    }

    /** Runs [block] on a short-lived daemon thread; exceptions are swallowed. */
    private fun io(block: () -> Unit) {
        try {
            Thread({
                try {
                    block()
                } catch (t: Throwable) {
                    Log.w(TAG, "background action failed", t)
                    ui { setBusy(false, null) }
                }
            }, "skiin-sync-ui").apply { isDaemon = true }.start()
        } catch (t: Throwable) {
            Log.w(TAG, "could not start thread", t)
        }
    }

    /** Posts [block] to the main thread unless the activity is gone. */
    private fun ui(block: () -> Unit) {
        main.post {
            if (isFinishing || isDestroyed) return@post
            try {
                block()
            } catch (t: Throwable) {
                Log.w(TAG, "ui update failed", t)
            }
        }
    }

    companion object {
        private const val TAG = "SkiInSyncUi"
    }
}

package app.skiin.sync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.skiin.data.DeviceIdentity
import app.skiin.data.EventLog
import app.skiin.data.EventType
import app.skiin.data.Prefs
import app.skiin.tracking.TrackingController
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject

/**
 * Optional Firebase Cloud Messaging wake-up WITHOUT google-services.json.
 *
 * The manifest removes FirebaseInitProvider and sets firebase_messaging_auto_init_enabled=false, so
 * Firebase does nothing until [initIfConfigured] builds FirebaseOptions from Prefs
 * (fcmProjectId, fcmApplicationId, fcmApiKey, fcmSenderId) and creates the DEFAULT FirebaseApp.
 * After init the registration token is fetched asynchronously, stored in Prefs.fcmToken and uploaded
 * to the server (POST /token) by the next sync pass.
 *
 * If the values are absent, FCM is simply skipped. Nothing here throws or blocks.
 */
object PushWake {

    private const val TAG = "SkiInPush"

    /** Last FCM problem for the settings screen ("" = none). Role-private pref key. */
    const val K_FCM_ERROR = "sync_fcm_error"

    private val lock = Any()

    /**
     * Called from Application.onCreate on every process start (fast, no network on the calling thread)
     * and again from SyncSettingsActivity after the config changed. Also re-arms the periodic sync worker.
     * @return true when a FirebaseApp exists after the call
     */
    @JvmStatic
    fun initIfConfigured(context: Context): Boolean {
        val app = try {
            context.applicationContext ?: return false
        } catch (_: Throwable) {
            return false
        }
        // Piggyback: (re)arm the periodic sync worker on every process start, off the calling thread.
        try {
            SyncEngine.executor.execute {
                try {
                    SyncEngine.reschedule(app)
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
        return try {
            synchronized(lock) { initLocked(app) }
        } catch (t: Throwable) {
            Log.w(TAG, "Firebase init failed", t)
            rememberError(app, "${t.javaClass.simpleName}: ${t.message ?: ""}")
            false
        }
    }

    private fun initLocked(app: Context): Boolean {
        val prefs = Prefs(app)
        val existing = FirebaseApp.getApps(app).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
        if (!prefs.fcmConfigured) return existing != null

        val projectId = prefs.fcmProjectId
        val applicationId = prefs.fcmApplicationId
        val apiKey = prefs.fcmApiKey
        // mobilesdk_app_id looks like "1:<senderId>:android:<hash>" - derive the sender when it was not entered
        val senderId = prefs.fcmSenderId.ifBlank { applicationId.split(':').getOrNull(1) ?: "" }

        if (existing != null) {
            val o = existing.options
            val same = o.applicationId == applicationId && o.apiKey == apiKey &&
                (o.projectId ?: "") == projectId && (o.gcmSenderId ?: "") == senderId
            if (same) {
                requestToken(app)
                return true
            }
            // The user changed the values: rebuild the default app (the process lives all day, so we
            // cannot wait for a restart). The old token belongs to the old project.
            try {
                existing.delete()
                prefs.fcmToken = ""
            } catch (t: Throwable) {
                Log.w(TAG, "could not replace FirebaseApp; new values apply after restart", t)
                return true
            }
        }

        val builder = FirebaseOptions.Builder()
            .setProjectId(projectId)
            .setApplicationId(applicationId)
            .setApiKey(apiKey)
        if (senderId.isNotBlank()) builder.setGcmSenderId(senderId)
        FirebaseApp.initializeApp(app, builder.build())
        Log.i(TAG, "FirebaseApp initialised for project $projectId")
        requestToken(app)
        return true
    }

    /** Asks FCM for the registration token on a background thread; the answer arrives asynchronously. */
    private fun requestToken(app: Context) {
        try {
            SyncEngine.executor.execute {
                try {
                    val fm = FirebaseMessaging.getInstance()
                    fm.isAutoInitEnabled = true
                    fm.token.addOnCompleteListener { task ->
                        try {
                            if (task.isSuccessful) {
                                val token = task.result
                                if (!token.isNullOrBlank()) onToken(app, token)
                            } else {
                                val e = task.exception
                                Log.w(TAG, "FCM token request failed", e)
                                rememberError(app, "${e?.javaClass?.simpleName ?: "error"}: ${e?.message ?: ""}")
                            }
                        } catch (t: Throwable) {
                            Log.w(TAG, "token callback failed", t)
                        }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "FCM token request failed", t)
                    rememberError(app, "${t.javaClass.simpleName}: ${t.message ?: ""}")
                }
            }
        } catch (_: Throwable) {
        }
    }

    /** Stores a (new) registration token; the next sync pass uploads it. Never throws. */
    internal fun onToken(context: Context, token: String) {
        try {
            val app = context.applicationContext
            val prefs = Prefs(app)
            if (prefs.fcmToken != token) prefs.fcmToken = token
            if (prefs.getString(K_FCM_ERROR, "").isNotEmpty()) prefs.putString(K_FCM_ERROR, "")
            SyncEngine.kick(app)
        } catch (t: Throwable) {
            Log.w(TAG, "onToken failed", t)
        }
    }

    /** POST /token when the token (or the server) changed since the last successful upload. Blocking. */
    internal fun uploadTokenIfNeeded(context: Context, backend: HttpBackend) {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val token = prefs.fcmToken
        if (token.isBlank()) return
        val mark = "${prefs.serverUrl}|$token"
        if (prefs.getString(SyncEngine.K_TOKEN_SENT, "") == mark) return
        val json = JSONObject()
            .put("deviceId", DeviceIdentity.deviceId(app))
            .put("token", token)
            .put("nickname", DeviceIdentity.nickname(app))
            .toString()
        val r = backend.postJson("/token", json)
        if (r.ok) prefs.putString(SyncEngine.K_TOKEN_SENT, mark) else Log.w(TAG, "token upload: ${r.describe()}")
    }

    /**
     * GET /config -> Prefs (only when the server really has a Firebase client config). Blocking.
     * @return true when usable values were stored
     */
    internal fun fetchConfigBlocking(context: Context, backend: HttpBackend): Boolean {
        val r = backend.get("/config")
        if (!r.ok) {
            Log.w(TAG, "config fetch: ${r.describe()}")
            return false
        }
        val o = JSONObject(r.body)
        val projectId = o.optString("projectId", "").trim()
        val applicationId = o.optString("applicationId", "").trim()
        val apiKey = o.optString("apiKey", "").trim()
        val senderId = o.optString("senderId", "").trim()
        if (projectId.isEmpty() || applicationId.isEmpty() || apiKey.isEmpty()) return false
        val prefs = Prefs(context.applicationContext)
        prefs.fcmProjectId = projectId
        prefs.fcmApplicationId = applicationId
        prefs.fcmApiKey = apiKey
        prefs.fcmSenderId = senderId
        return true
    }

    /**
     * Fetches GET /config from the server (background thread), stores the values in Prefs and then calls
     * [initIfConfigured]. [onDone] is invoked on the main thread with the result. Never throws.
     */
    @JvmStatic
    fun fetchConfigAndInit(context: Context, onDone: ((Boolean) -> Unit)? = null) {
        val main = Handler(Looper.getMainLooper())
        fun finish(ok: Boolean) {
            if (onDone == null) return
            try {
                main.post {
                    try {
                        onDone(ok)
                    } catch (t: Throwable) {
                        Log.w(TAG, "onDone failed", t)
                    }
                }
            } catch (_: Throwable) {
            }
        }
        try {
            val app = context.applicationContext
            Thread({
                var ok = false
                try {
                    val prefs = Prefs(app)
                    if (prefs.syncEnabled) {
                        val backend = HttpBackend(prefs.serverUrl, prefs.apiKey, DeviceIdentity.deviceId(app))
                        ok = fetchConfigBlocking(app, backend) && initIfConfigured(app)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "fetchConfigAndInit failed", t)
                }
                finish(ok)
            }, "skiin-fcm-config").apply { isDaemon = true }.start()
        } catch (t: Throwable) {
            finish(false)
        }
    }

    private fun rememberError(app: Context, text: String) {
        try {
            Prefs(app).putString(K_FCM_ERROR, text.take(200))
        } catch (_: Throwable) {
        }
    }
}

/**
 * Receives FCM messages. A high-priority data message {"cmd":"wake"} logs a PUSH_WAKE event and calls
 * `TrackingController.ensureRunning(applicationContext, "push")` (high-priority FCM grants a temporary
 * foreground-service-start allowance), then `SyncEngine.kick(applicationContext)`.
 * onNewToken: store in Prefs.fcmToken; the next sync pass uploads it. Everything guarded with try/catch.
 */
class PushWakeService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        try {
            val cmd = message.data["cmd"] ?: return
            if (cmd != "wake") return
            val app = applicationContext
            val highPriority = try {
                message.priority == RemoteMessage.PRIORITY_HIGH
            } catch (_: Throwable) {
                false
            }
            EventLog.log(app, EventType.PUSH_WAKE, if (highPriority) "high" else "normal (deprioritised)")
            try {
                TrackingController.ensureRunning(app, "push")
            } catch (t: Throwable) {
                Log.w("SkiInPush", "ensureRunning failed", t)
            }
            try {
                SyncEngine.kick(app)
            } catch (_: Throwable) {
            }
        } catch (t: Throwable) {
            Log.w("SkiInPush", "onMessageReceived failed", t)
        }
    }

    override fun onNewToken(token: String) {
        try {
            PushWake.onToken(applicationContext, token)
        } catch (t: Throwable) {
            Log.w("SkiInPush", "onNewToken failed", t)
        }
    }
}

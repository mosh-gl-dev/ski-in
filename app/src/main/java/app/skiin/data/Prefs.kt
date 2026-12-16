package app.skiin.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Typed wrapper around the single SharedPreferences file "skiin_prefs".
 * Cheap to construct (`Prefs(context)` / `Prefs.get(context)`); all writes use apply().
 *
 * NOTE for tracking: do not write a pref on every 1 Hz fix. Heartbeats ([lastFixTimeMs],
 * [serviceHeartbeatMs]) should be persisted at most every ~10 s; live values go through
 * TrackingController.state.
 */
class Prefs(context: Context) {

    val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- identity
    /** Random UUID generated once. Use [DeviceIdentity.deviceId] instead of reading this directly. */
    var deviceIdRaw: String
        get() = sp.getString(K_DEVICE_ID, "") ?: ""
        set(v) = sp.edit().putString(K_DEVICE_ID, v).apply()

    /** User-editable nickname, e.g. "Moshe", "Bag 2". Empty until the user sets it. */
    var nickname: String
        get() = sp.getString(K_NICKNAME, "") ?: ""
        set(v) = sp.edit().putString(K_NICKNAME, v.trim()).apply()

    /** avatar.AvatarConfig JSON of THIS device ("" = default avatar). */
    var avatarJson: String
        get() = sp.getString(K_AVATAR_JSON, "") ?: ""
        set(v) = sp.edit().putString(K_AVATAR_JSON, v).apply()

    /** When nickname / avatar last changed (travels with the identity card). */
    var identityUpdatedMs: Long
        get() = sp.getLong(K_IDENTITY_UPDATED, 0L)
        set(v) = sp.edit().putLong(K_IDENTITY_UPDATED, v).apply()

    // ---------------------------------------------------------------- tracking
    /**
     * The master switch. false until onboarding turns it on; then stays true until the user
     * explicitly presses Stop. Every guard (boot, alarm, worker, push) checks this flag.
     */
    var trackingEnabled: Boolean
        get() = sp.getBoolean(K_TRACKING_ENABLED, false)
        set(v) = sp.edit().putBoolean(K_TRACKING_ENABLED, v).commit().let { }

    /** Set once the user went through the checklist the first time. */
    var onboardingDone: Boolean
        get() = sp.getBoolean(K_ONBOARDING_DONE, false)
        set(v) = sp.edit().putBoolean(K_ONBOARDING_DONE, v).apply()

    /** UTC ms (System.currentTimeMillis at receipt) of the last stored fix. 0 = never. */
    var lastFixTimeMs: Long
        get() = sp.getLong(K_LAST_FIX, 0L)
        set(v) = sp.edit().putLong(K_LAST_FIX, v).apply()

    /** UTC ms of the last "service is alive" heartbeat written by TrackingService. */
    var serviceHeartbeatMs: Long
        get() = sp.getLong(K_SERVICE_HEARTBEAT, 0L)
        set(v) = sp.edit().putLong(K_SERVICE_HEARTBEAT, v).apply()

    /** Last horizontal accuracy in metres, -1 if unknown. */
    var lastAccuracyM: Float
        get() = sp.getFloat(K_LAST_ACC, -1f)
        set(v) = sp.edit().putFloat(K_LAST_ACC, v).apply()

    /** Current sampling interval in ms (1000 .. 600000). */
    var currentIntervalMs: Long
        get() = sp.getLong(K_INTERVAL, 1000L)
        set(v) = sp.edit().putLong(K_INTERVAL, v).apply()

    /** "fused" / "gps" / "" - which source is active. */
    var activeSource: String
        get() = sp.getString(K_SOURCE, "") ?: ""
        set(v) = sp.edit().putString(K_SOURCE, v).apply()

    // ---------------------------------------------------------------- health checklist
    /** User confirmed the OEM battery step manually. */
    var oemStepDone: Boolean
        get() = sp.getBoolean(K_OEM_DONE, false)
        set(v) = sp.edit().putBoolean(K_OEM_DONE, v).apply()

    /** User confirmed the "lock the app in recents" tip. */
    var recentsLockDone: Boolean
        get() = sp.getBoolean(K_RECENTS_DONE, false)
        set(v) = sp.edit().putBoolean(K_RECENTS_DONE, v).apply()

    // ---------------------------------------------------------------- export
    var lastExportMs: Long
        get() = sp.getLong(K_LAST_EXPORT, 0L)
        set(v) = sp.edit().putLong(K_LAST_EXPORT, v).apply()

    // ---------------------------------------------------------------- sync
    /** Base URL of the server, e.g. "https://ski.example.com". Empty = sync disabled (default). */
    var serverUrl: String
        get() = sp.getString(K_SERVER_URL, null) ?: app.skiin.BuildConfig.DEFAULT_SERVER_URL   // saved "" = the user switched sync off
        set(v) = sp.edit().putString(K_SERVER_URL, v.trim().trimEnd('/')).apply()

    /** Shared API key sent with every request. */
    var apiKey: String
        get() = sp.getString(K_API_KEY, null) ?: app.skiin.BuildConfig.DEFAULT_API_KEY
        set(v) = sp.edit().putString(K_API_KEY, v.trim()).apply()

    val syncEnabled: Boolean get() = serverUrl.isNotBlank()

    /** Last uploaded points.id (advanced only on HTTP 2xx). */
    var syncPointCursor: Long
        get() = sp.getLong(K_SYNC_POINT_CURSOR, 0L)
        set(v) = sp.edit().putLong(K_SYNC_POINT_CURSOR, v).apply()

    /** Last uploaded events.id. */
    var syncEventCursor: Long
        get() = sp.getLong(K_SYNC_EVENT_CURSOR, 0L)
        set(v) = sp.edit().putLong(K_SYNC_EVENT_CURSOR, v).apply()

    /** Last uploaded map_edits.id. */
    var syncMapEditCursor: Long
        get() = sp.getLong(K_SYNC_MAPEDIT_CURSOR, 0L)
        set(v) = sp.edit().putLong(K_SYNC_MAPEDIT_CURSOR, v).apply()

    /** Server-side row id cursor for GET /points?sinceId= (pull of other devices' history). */
    var syncPullCursor: Long
        get() = sp.getLong(K_SYNC_PULL_CURSOR, 0L)
        set(v) = sp.edit().putLong(K_SYNC_PULL_CURSOR, v).apply()

    var lastSyncOkMs: Long
        get() = sp.getLong(K_LAST_SYNC_OK, 0L)
        set(v) = sp.edit().putLong(K_LAST_SYNC_OK, v).apply()

    /** Human-readable last sync error, "" when the last attempt succeeded. */
    var lastSyncError: String
        get() = sp.getString(K_LAST_SYNC_ERR, "") ?: ""
        set(v) = sp.edit().putString(K_LAST_SYNC_ERR, v).apply()

    // ---------------------------------------------------------------- push (FCM without google-services.json)
    var fcmProjectId: String
        get() = sp.getString(K_FCM_PROJECT, "") ?: ""
        set(v) = sp.edit().putString(K_FCM_PROJECT, v.trim()).apply()

    /** Firebase "mobilesdk_app_id", e.g. 1:1234567890:android:abcdef. */
    var fcmApplicationId: String
        get() = sp.getString(K_FCM_APP_ID, "") ?: ""
        set(v) = sp.edit().putString(K_FCM_APP_ID, v.trim()).apply()

    var fcmApiKey: String
        get() = sp.getString(K_FCM_API_KEY, "") ?: ""
        set(v) = sp.edit().putString(K_FCM_API_KEY, v.trim()).apply()

    var fcmSenderId: String
        get() = sp.getString(K_FCM_SENDER, "") ?: ""
        set(v) = sp.edit().putString(K_FCM_SENDER, v.trim()).apply()

    /** Current FCM registration token ("" = none). */
    var fcmToken: String
        get() = sp.getString(K_FCM_TOKEN, "") ?: ""
        set(v) = sp.edit().putString(K_FCM_TOKEN, v).apply()

    val fcmConfigured: Boolean
        get() = fcmProjectId.isNotBlank() && fcmApplicationId.isNotBlank() && fcmApiKey.isNotBlank()

    // ---------------------------------------------------------------- generic (viewer / ui settings)
    fun getString(key: String, def: String = ""): String = sp.getString(key, def) ?: def
    fun putString(key: String, value: String) = sp.edit().putString(key, value).apply()
    fun getInt(key: String, def: Int = 0): Int = sp.getInt(key, def)
    fun putInt(key: String, value: Int) = sp.edit().putInt(key, value).apply()
    fun getLong(key: String, def: Long = 0L): Long = sp.getLong(key, def)
    fun putLong(key: String, value: Long) = sp.edit().putLong(key, value).apply()
    fun getFloat(key: String, def: Float = 0f): Float = sp.getFloat(key, def)
    fun putFloat(key: String, value: Float) = sp.edit().putFloat(key, value).apply()
    fun getBoolean(key: String, def: Boolean = false): Boolean = sp.getBoolean(key, def)
    fun putBoolean(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()

    fun registerListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        sp.registerOnSharedPreferenceChangeListener(l)

    fun unregisterListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        sp.unregisterOnSharedPreferenceChangeListener(l)

    companion object {
        const val FILE = "skiin_prefs"

        const val K_DEVICE_ID = "device_id"
        const val K_NICKNAME = "nickname"
        const val K_AVATAR_JSON = "avatar_json"
        const val K_IDENTITY_UPDATED = "identity_updated_ms"
        const val K_TRACKING_ENABLED = "tracking_enabled"
        const val K_ONBOARDING_DONE = "onboarding_done"
        const val K_LAST_FIX = "last_fix_time_ms"
        const val K_SERVICE_HEARTBEAT = "service_heartbeat_ms"
        const val K_LAST_ACC = "last_accuracy_m"
        const val K_INTERVAL = "current_interval_ms"
        const val K_SOURCE = "active_source"
        const val K_OEM_DONE = "oem_step_done"
        const val K_RECENTS_DONE = "recents_lock_done"
        const val K_LAST_EXPORT = "last_export_ms"
        const val K_SERVER_URL = "server_url"
        const val K_API_KEY = "api_key"
        const val K_SYNC_POINT_CURSOR = "sync_point_cursor"
        const val K_SYNC_EVENT_CURSOR = "sync_event_cursor"
        const val K_SYNC_MAPEDIT_CURSOR = "sync_mapedit_cursor"
        const val K_SYNC_PULL_CURSOR = "sync_pull_cursor"
        const val K_LAST_SYNC_OK = "last_sync_ok_ms"
        const val K_LAST_SYNC_ERR = "last_sync_error"
        const val K_FCM_PROJECT = "fcm_project_id"
        const val K_FCM_APP_ID = "fcm_application_id"
        const val K_FCM_API_KEY = "fcm_api_key"
        const val K_FCM_SENDER = "fcm_sender_id"
        const val K_FCM_TOKEN = "fcm_token"

        @JvmStatic
        fun get(context: Context): Prefs = Prefs(context)
    }
}

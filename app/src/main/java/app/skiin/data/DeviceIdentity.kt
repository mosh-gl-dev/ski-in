package app.skiin.data

import android.content.Context
import android.os.Build
import java.util.UUID

/**
 * Identity of this installation: a random UUID generated once + a user-editable nickname
 * + the avatar config JSON. Travels in the export header and the sync payload.
 */
object DeviceIdentity {

    /** deviceId reserved for synthetic demo data. */
    const val DEMO_DEVICE_ID = "demo"

    /** True for every synthetic demo device ("demo", "demo-2", ...). Demo data never leaves the phone. */
    fun isDemo(deviceId: String): Boolean = deviceId == DEMO_DEVICE_ID || deviceId.startsWith("$DEMO_DEVICE_ID-")

    @Volatile
    private var cachedId: String? = null

    /** Stable random UUID (generated and persisted on first call). Thread-safe. */
    @JvmStatic
    fun deviceId(context: Context): String {
        cachedId?.let { return it }
        synchronized(this) {
            cachedId?.let { return it }
            val prefs = Prefs(context)
            var id = prefs.deviceIdRaw
            if (id.isBlank()) {
                id = UUID.randomUUID().toString()
                // commit synchronously: this value must never be generated twice
                prefs.sp.edit().putString(Prefs.K_DEVICE_ID, id).commit()
            }
            cachedId = id
            return id
        }
    }

    /** First 8 characters of the UUID, used in file names and compact UI. */
    @JvmStatic
    fun shortId(context: Context): String = shortOf(deviceId(context))

    @JvmStatic
    fun shortOf(deviceId: String): String = deviceId.take(8)

    /** Nickname, or the phone model if the user has not set one yet. Never blank. */
    @JvmStatic
    fun nickname(context: Context): String =
        Prefs(context).nickname.ifBlank { Build.MODEL ?: "phone" }

    /** Sets the nickname and refreshes the identity card (prefs + devices table, async). */
    @JvmStatic
    fun setNickname(context: Context, nickname: String) {
        val prefs = Prefs(context)
        prefs.nickname = nickname
        prefs.identityUpdatedMs = System.currentTimeMillis()
        persistSelfAsync(context)
    }

    /** Avatar JSON of this device ("" = default). */
    @JvmStatic
    fun avatarJson(context: Context): String = Prefs(context).avatarJson

    /** Stores the avatar JSON and refreshes the identity card (prefs + devices table, async). */
    @JvmStatic
    fun setAvatarJson(context: Context, json: String) {
        val prefs = Prefs(context)
        prefs.avatarJson = json
        prefs.identityUpdatedMs = System.currentTimeMillis()
        persistSelfAsync(context)
    }

    /** Identity card of this device as it should be exported / uploaded. */
    @JvmStatic
    fun self(context: Context): DeviceEntity {
        val prefs = Prefs(context)
        return DeviceEntity(
            deviceId = deviceId(context),
            nickname = nickname(context),
            avatarJson = prefs.avatarJson,
            updatedMs = prefs.identityUpdatedMs,
        )
    }

    /** Nickname safe for use inside a file name (letters/digits/_/-, max 24 chars, never empty). */
    @JvmStatic
    fun fileSafeNickname(context: Context): String {
        val cleaned = nickname(context).map { c ->
            if (c.isLetterOrDigit() || c == '-' || c == '_') c else '_'
        }.joinToString("").trim('_').take(24)
        return cleaned.ifBlank { "device" }
    }

    /** Writes this device's card into the devices table on the shared IO executor; never throws. */
    @JvmStatic
    fun persistSelfAsync(context: Context) {
        val app = context.applicationContext
        try {
            AppDatabase.ioExecutor.execute {
                try {
                    AppDatabase.get(app).devices().upsert(self(app))
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }
}

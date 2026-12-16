# SkiIn - contracts between roles

Source of truth = the stub files on disk (each has KDoc describing expected behaviour). This file is the index.
Package root: `app.skiin` (`app/src/main/java/app/skiin`). Build: Gradle 9.3.1, AGP 8.12.0, Kotlin 2.1.20, KSP 2.1.20-2.0.1, JDK 17, compileSdk/targetSdk 35, minSdk 26, ViewBinding on, `android.nonTransitiveRClass=true` (use `app.skiin.R` for own resources, `com.google.android.material.R` for Material ones).

## Rules for everybody

1. **Never write `/**` or `/*` inside a comment** (e.g. `ui/**`): Kotlin comments nest, the file stops compiling ("Unclosed comment"). Write `ui/..` or "the ui package".
2. All DAO methods are **blocking** (no `suspend`). Call them from a background thread / `Dispatchers.IO`. Room throws on the main thread.
3. `data`, `tracking`, `health`, `io` must not import `ui` or `viewer` (nor `avatar`). To open the app use `data.Launcher`. `tracking -> sync.SyncEngine.kick` and `sync -> tracking.TrackingController.ensureRunning` are the only allowed cross links.
4. Only SCAFFOLD/INTEGRATE edit Gradle files, `AndroidManifest.xml`, `data/..`, `SkiInApp.kt`. Everything the manifest references already exists; **class names and packages below are fixed**.
5. Do not run Gradle during the Implement phase.
6. Strings: Hebrew, in your own file. `strings.xml` (UI), `strings_tracking.xml` (TRACKING: tracking + health), `strings_viewer.xml`, `strings_avatar.xml`, `strings_sync.xml`. Names must be unique across files: prefix them (`trk_`, `health_`, `viewer_`, `avatar_`, `sync_`). Existing names that must stay: `app_name`, `title_checklist`, `title_viewer`, `title_avatar`, `title_sync_settings`, `channel_tracking_name`, `channel_alerts_name`.
7. Layout stubs exist for `activity_main`, `activity_checklist`, `activity_viewer3d`, `activity_avatar_editor`, `activity_sync_settings` (owner replaces them; extra layouts must be prefixed per role: `item_`, `dialog_` for UI, `viewer_`, `avatar_`, `sync_`).
8. Shared resources (read-only). Design tokens live in ONE place and every screen uses them (never hard-code a colour, a radius or a button look): colours in `values/colors.xml` (`skiin_bg, skiin_surface, skiin_surface_high, skiin_surface_top, skiin_outline(_soft), skiin_primary(_container), skiin_on_primary, skiin_secondary, skiin_text, skiin_text_dim, skiin_text_faint, skiin_ok / skiin_bad / skiin_warn (+ `_container`), skiin_glass*`), spacing / radii / the 48dp touch minimum in `values/dimens.xml`, text styles `SkiIn.Text.*`, button styles `SkiIn.Button.Primary / Tonal / Outlined / Text / Dock`, `SkiIn.Card`, `SkiIn.Tile*` in `values/themes.xml`, icons `drawable/ic_*.xml` (24dp, 2dp strokes, tinted by the view; no emoji as icons in new UI), map colours in `viewer/MapPalette.kt`, haptics / sheet transition / statistics entry point in `ui/Ux.kt` (`Ux.tick`, `Ux.confirm`, `Ux.showSheet`, `Ux.openStats`); themes `Theme.SkiIn` (Material3 dark, NoActionBar) and `Theme.SkiIn.Immersive` (viewer); drawable `ic_stat_skiin` (notification small icon); FileProvider authority `app.skiin.fileprovider` (`${applicationId}.fileprovider`), path `cache/exports/`.
9. RTL: `supportsRtl=true`, but layout direction follows the DEVICE locale. Activities that must be RTL on an English phone set `window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL` in onCreate. Use start/end, not left/right.

## data (SCAFFOLD, fully implemented)

```kotlin
// Entities.kt
@Entity("points")  data class PointEntity(id: Long = 0, deviceId: String, timeMs: Long, elapsedRealtimeNs: Long = 0,
    lat: Double, lon: Double, alt: Double? = null, mslAlt: Double? = null, hAcc: Double? = null, vAcc: Double? = null,
    speed: Double? = null, speedAcc: Double? = null, bearing: Double? = null, provider: String = "",
    pressureHpa: Double? = null, battery: Int? = null, isMock: Boolean = false)      // UNIQUE(deviceId,timeMs), INDEX(timeMs)
@Entity("events")  data class EventEntity(id: Long = 0, deviceId: String, timeMs: Long, type: String, detail: String = "") // UNIQUE(deviceId,timeMs,type)
@Entity("devices") data class DeviceEntity(deviceId: String /*PK*/, nickname: String = "", avatarJson: String = "", updatedMs: Long = 0)
@Entity("map_edits") data class MapEditEntity(id: Long = 0, editId: String /*UUID, UNIQUE*/, deviceId: String, timeMs: Long, kind: String,
    lat: Double, lon: Double, radiusM: Double? = null, heightDeltaM: Double? = null, geometry: String = "", note: String = "", deleted: Boolean = false)
object EventType { SERVICE_START, SERVICE_STOP, BOOT, WATCHDOG_RESTART, TASK_REMOVED, PROVIDER_DISABLED, PROVIDER_ENABLED, PERMISSION_LOST,
    MODE_CHANGE, NO_FIX_TIMEOUT, LOW_MEMORY, EXPORT, IMPORT, FGS_START_BLOCKED, SOURCE_FALLBACK, DB_ERROR, USER_START, USER_STOP, PUSH_WAKE, SYNC_ERROR, ERROR }
object MapEditKind { TREE, ROCK, HILL, VALLEY, HEIGHT, NOTE }
data class PointLite(id, deviceId, timeMs, lat, lon, alt: Double?, mslAlt: Double?, hAcc: Double?, speed: Double?, bearing: Double?)
data class DeviceSummary(deviceId, pointCount: Long, firstTimeMs: Long, lastTimeMs: Long)
data class Gap(startMs: Long, endMs: Long) { val durationMs }

// Daos.kt  (all blocking)
interface PointDao {
    fun insert(point: PointEntity): Long                    // -1 = duplicate ignored
    fun insertAll(points: List<PointEntity>): List<Long>    // one transaction; -1 per duplicate
    fun count(): Long;  fun countSince(sinceMs: Long): Long
    fun countForDevice(deviceId: String): Long;  fun countForDeviceSince(deviceId: String, sinceMs: Long): Long
    fun countFiltered(maxHAcc: Double): Long;  fun maxId(): Long
    fun lastPoint(): PointEntity?;  fun lastPointForDevice(deviceId: String): PointEntity?
    fun lastPointsForDevice(deviceId: String, n: Int): List<PointEntity>   // newest first
    fun latestPerDevice(): List<PointEntity>
    fun pageAfter(afterId: Long, limit: Int): List<PointEntity>            // id > afterId ASC; empty = done
    fun pageAfterForDevice(deviceId: String, afterId: Long, limit: Int): List<PointEntity>
    fun litePageAfter(afterId: Long, limit: Int): List<PointLite>
    fun litePageAfterFiltered(afterId: Long, limit: Int, maxHAcc: Double): List<PointLite>
    fun timesSince(deviceId: String, sinceMs: Long): List<Long>
    fun deviceSummaries(): List<DeviceSummary>
    fun deleteByDevice(deviceId: String): Int
}
interface EventDao { insert(e): Long; insertAll(list): List<Long>; count(): Long; pageAfter(afterId, limit); pageAfterForDevice(deviceId, afterId, limit);
    recent(limit): List<EventEntity> /*newest first*/; since(sinceMs); deleteByDevice(deviceId): Int }
interface DeviceDao { upsert(d); get(deviceId): DeviceEntity?; all(): List<DeviceEntity>; delete(deviceId): Int }
interface MapEditDao { insert(e): Long; insertAll(list); upsert(e): Long; get(editId): MapEditEntity?; allActive(); pageAfter(afterId, limit); countActive(): Long; deleteByDevice(deviceId): Int }

// AppDatabase.kt  (skiin.db, WAL, version 1, NO destructive migration)
AppDatabase.get(context): AppDatabase        // singleton; .points() .events() .devices() .mapEdits()
AppDatabase.ioExecutor: ExecutorService      // shared single thread for small fire-and-forget writes
db.upsertDeviceIfNewer(deviceId, nickname, avatarJson, updatedMs)
db.upsertMapEditIfNewer(edit): Boolean
db.runInTransaction { ... }                  // Room built-in, for batches

// Prefs.kt   Prefs(context) / Prefs.get(context); file "skiin_prefs"
var nickname, avatarJson, identityUpdatedMs
var trackingEnabled (default false, commit()), onboardingDone
var lastFixTimeMs, serviceHeartbeatMs, lastAccuracyM: Float (-1 = unknown), currentIntervalMs (1000/15000), activeSource ("fused"/"gps")
var oemStepDone, recentsLockDone, lastExportMs
var serverUrl, apiKey; val syncEnabled; var syncPointCursor, syncEventCursor, syncMapEditCursor, syncPullCursor, lastSyncOkMs, lastSyncError
var fcmProjectId, fcmApplicationId, fcmApiKey, fcmSenderId, fcmToken; val fcmConfigured
getString/putString/getInt/putInt/getLong/putLong/getFloat/putFloat/getBoolean/putBoolean(key, ...)   // role-private settings: prefix keys ("viewer_...")
registerListener / unregisterListener; val sp: SharedPreferences; key constants Prefs.K_*

// DeviceIdentity.kt
DeviceIdentity.deviceId(context): String;  shortId(context);  shortOf(deviceId)   // first 8 chars
DeviceIdentity.nickname(context): String   // never blank (falls back to Build.MODEL)
DeviceIdentity.setNickname(context, nickname);  avatarJson(context);  setAvatarJson(context, json)
DeviceIdentity.self(context): DeviceEntity;  fileSafeNickname(context);  persistSelfAsync(context)
DeviceIdentity.DEMO_DEVICE_ID = "demo"

// EventLog.kt - never throws, async, any thread
EventLog.log(context, type: String, detail: String = "");  EventLog.error(context, where: String, t: Throwable)

// Gaps.kt
Gaps.compute(timesAsc: List<Long>, minGapMs = 120_000, windowStartMs = 0, windowEndMs = 0): List<Gap>
Gaps.recentForThisDevice(context, windowMs = 24h, minGapMs = 2min): List<Gap>   // blocking
Gaps.startOfTodayMs(): Long

// Launcher.kt - generic PendingIntents (no ui dependency)
Launcher.pendingIntent(context, requestCode = 1): PendingIntent?      // opens the launcher activity
Launcher.fixPendingIntent(context, requestCode = 2): PendingIntent?   // opens ChecklistActivity via action "app.skiin.action.FIX_TRACKING"
Launcher.launchIntent(context): Intent?

// CsvFormat.kt - the one line format for export, import and sync
// H,<ver>,<deviceId>,<nickname>,<exportTimeMs>,<appVersion>
// D,<deviceId>,<nickname>,<avatarJson>,<updatedMs>
// P,<deviceId>,<timeMs>,<elapsedRealtimeNs>,<lat>,<lon>,<alt>,<mslAlt>,<hAcc>,<vAcc>,<speed>,<speedAcc>,<bearing>,<provider>,<pressureHpa>,<battery>,<isMock 0|1>
// E,<deviceId>,<timeMs>,<type>,<detail>
// M,<editId>,<deviceId>,<timeMs>,<kind>,<lat>,<lon>,<radiusM>,<heightDeltaM>,<geometry>,<note>,<deleted 0|1>
// nulls = empty; text RFC-4180 quoted; '#' lines and blank lines ignored; lat/lon 7 decimals, others <= 3.
CsvFormat.VERSION = 1; FILE_EXTENSION = ".csv.gz"; MIME_TYPE = "application/gzip"
CsvFormat.encodeHeader(sb, deviceId, nickname, exportTimeMs, appVersion); encodeDevice(sb, d); encodePoint(sb, p); encodeEvent(sb, e); encodeMapEdit(sb, m)  // no '\n' appended
CsvFormat.headerLine(...), deviceLine(d), pointLine(p), eventLine(e), mapEditLine(m): String
CsvFormat.decode(line): CsvFormat.Record?   // null = bad line; never throws
sealed class CsvFormat.Record { Header(version, deviceId, nickname, exportTimeMs, appVersion); Device(device); Point(point); Event(event); MapEdit(edit); Blank; Unknown(type) }
CsvFormat.exportFileName(fileSafeNickname, deviceIdShort, timeMs): String   // skiin_<nick>_<id8>_<yyyyMMdd_HHmm>.csv.gz
CsvFormat.split(line): ArrayList<String>; text(sb, s); fixed(sb, v, decimals)
```

## tracking + health (TRACKING role) - stubs

```kotlin
enum class TrackingMode(val intervalMs: Long) { FAST(1000), SLOW(15000), IDLE(600000) }
enum class TrackingProblem { NONE, NOT_RUNNING, NO_PERMISSION, LOCATION_OFF, NO_FIX, FGS_BLOCKED }
data class TrackingState(enabled: Boolean, running: Boolean, mode: TrackingMode, source: String, lastFixTimeMs: Long,
                         lastAccuracyM: Float?, pointsToday: Long, problem: TrackingProblem)
object TrackingController {
    val state: StateFlow<TrackingState>
    val isRunning: Boolean
    fun start(context): Boolean                      // user/onboarding: enabled=true + start FGS + arm watchdogs
    fun stop(context)                                // user: enabled=false + stop + cancel watchdogs
    fun ensureRunning(context, reason: String): Boolean   // guards: boot/alarm/worker/push/app
    fun onAppStart(context)                          // called by SkiInApp.onCreate on every process start
    fun isHealthy(context, maxFixAgeMs = 120_000): Boolean
    internal fun update(transform: (TrackingState) -> TrackingState)
}
class TrackingService : Service { ACTION_START, ACTION_STOP, EXTRA_REASON }
class BootReceiver : BroadcastReceiver
class WatchdogReceiver : BroadcastReceiver { ACTION_WATCHDOG; schedule(context, delayMs = 10 min); cancel(context) }
class WatchdogWorker : Worker { UNIQUE_NAME; schedule(context); cancel(context) }
object Notifications { CHANNEL_TRACKING, CHANNEL_ALERTS, ID_ONGOING = 1001, ID_PROBLEM = 1002; ensureChannels(context); showProblem(context, problem); cancelProblem(context) }

enum class HealthId { FINE_LOCATION, BACKGROUND_LOCATION, NOTIFICATIONS, BATTERY_OPTIMIZATION, LOCATION_SERVICES, OEM_BATTERY, RECENTS_LOCK }
sealed class HealthFix { object None; class RequestPermissions(permissions: Array<String>, fallback: List<Intent>); class OpenIntents(intents: List<Intent>); object ResolveLocationSettings }
data class HealthItem(id: HealthId, title: String, explanation: String, ok: Boolean, critical: Boolean, fixLabel: String, fix: HealthFix, manual: Boolean = false)
object HealthChecks {
    fun evaluate(context): List<HealthItem>          // 7 rows, HealthId order
    fun allCriticalOk(context): Boolean
    fun hasFineLocation(context); hasBackgroundLocation(context); hasNotificationPermission(context); isIgnoringBatteryOptimizations(context); isLocationEnabled(context): Boolean
    fun resolveLocationSettings(activity: Activity, requestCode: Int)
    fun setManualDone(context, id: HealthId, done: Boolean)
    fun oemIntents(context): List<Intent>;  fun appDetailsIntent(context): Intent
}
```
Other tracking classes (LocationSource, AdaptiveRate, ...) are private to the role. The manifest has no `<queries>`; OEM deep links use explicit components inside try/catch (startActivity works without package visibility; `resolveActivity` does not - do not rely on it).

## io + ui (UI role) - stubs

```kotlin
fun interface IoProgress { fun onProgress(done: Long, total: Long) }      // io/CsvExporter.kt
object CsvExporter {                                                      // blocking, never throws
    data class Result(file: File?, points: Long, events: Long, bytes: Long, error: String?) { val ok }
    fun fileName(context): String
    fun writeTo(context, out: OutputStream, progress: IoProgress? = null): Result
    fun exportToCache(context, progress: IoProgress? = null): Result      // cacheDir/exports/<fileName>
    fun saveToDownloads(context, file: File): Uri?
    fun shareIntent(context, file: File): Intent
}
object CsvImporter {                                                      // blocking, never throws
    data class Summary(inserted: Long, duplicates: Long, badLines: Long, events: Long, devices: Int, mapEdits: Long, error: String?) { val ok; operator plus }
    fun importStream(context, input: InputStream, progress: IoProgress? = null): Summary
    fun importUri(context, uri: Uri, progress: IoProgress? = null): Summary
}
class MainActivity : AppCompatActivity          // launcher
class ChecklistActivity : AppCompatActivity { EXTRA_ONBOARDING }
```
MainActivity launches the other screens with plain intents: `Viewer3DActivity`, `AvatarEditorActivity`, `SyncSettingsActivity`; debug menu calls `DemoData.generate/delete` off the main thread.

## viewer (VIEWER role) - stubs

```kotlin
class Viewer3DActivity : AppCompatActivity      // theme Theme.SkiIn.Immersive, handles its own config changes
object DemoData { DEMO_DEVICE_ID = "demo"; fun generate(context): Int; fun delete(context): Int }   // blocking
```
Avatars: one per device at `points().latestPerDevice()` + `RemoteDevices.latest` (newest wins), config = `AvatarConfig.forDevice(deviceId, avatarJson)` where avatarJson comes from `devices()` / RemoteDevice; own device: `AvatarConfig.load(context)`.

## avatar (AVATAR role)

```kotlin
data class AvatarConfig(mode: Mode = SKI, jacket: Int, pants: Int, helmet: Int, goggles: Int, gear: Int, boots: Int) {   // ARGB ints; implemented baseline
    enum class Mode { SKI, SNOWBOARD }
    fun toJson(): String                         // {"m":"ski"|"board","j":"#RRGGBB","p":..,"h":..,"g":..,"s":..,"b":..}
    companion { DEFAULT; PALETTE: IntArray (12); fromJson(json: String?, fallback = DEFAULT); forDevice(deviceId, json: String?); load(context); save(context, config) }
}
class SkierRenderer {                             // GL thread only, one instance per GL context
    fun onSurfaceCreated()
    fun draw(viewProj: FloatArray /*16, column-major*/, worldPos: FloatArray /*x east, y north, z up, metres; feet*/, headingDeg: Float /*0 = north, clockwise*/,
             scaleMeters: Float /*character height; the viewer always passes 1.75*/, config: AvatarConfig, lightDir: FloatArray /*towards the light*/,
             slopeX: Float = 0f, slopeY: Float = 0f /*ground slope the figure leans with*/,
             groundSlopeX: Float = slopeX, groundSlopeY: Float = slopeY /*true ground slope, for the flat shadows*/,
             ground: Ground? = null /*when given, the shadows are draped over the real surface*/)
    fun interface Ground { fun z(x: Float, y: Float): Float }   // ground height in the space of worldPos, NaN = unknown
    fun release()
}
class AvatarEditorActivity : AppCompatActivity
```
GL state contract for `draw`: entry = DEPTH_TEST on, depth mask on, BLEND off, CULL_FACE off; draw restores exactly that, unbinds buffers, disables its attrib arrays and POLYGON_OFFSET_FILL. The caller re-binds its own program afterwards.

## sync (SYNC role) - stubs

```kotlin
data class SyncResult(ok: Boolean, uploadedPoints: Long, uploadedEvents: Long, pulledPoints: Long, message: String)
object SyncEngine { fun kick(context); fun syncNow(context): SyncResult /*blocking*/; fun reschedule(context) }
class SyncWorker : Worker { UNIQUE_PERIODIC, UNIQUE_ONESHOT }
class HttpBackend(baseUrl: String, apiKey: String) { data class Response(code: Int, body: String) { val ok }; get(path); postGzip(path, bytes); postJson(path, json) }   // internal, free to change
data class RemoteDevice(deviceId, nickname, avatarJson, lat: Double, lon: Double, alt: Double?, bearing: Double?, timeMs: Long)
object RemoteDevices { val latest: StateFlow<List<RemoteDevice>>; fun start(context); fun stop() }
object PushWake { fun initIfConfigured(context): Boolean; fun fetchConfigAndInit(context, onDone: ((Boolean) -> Unit)? = null) }
class PushWakeService : FirebaseMessagingService      // {"cmd":"wake"} -> TrackingController.ensureRunning(ctx, "push")
class SyncSettingsActivity : AppCompatActivity
```
Firebase: `firebase-messaging` (BOM 34.18.0) without the google-services plugin. The manifest REMOVES `FirebaseInitProvider` and sets `firebase_messaging_auto_init_enabled=false`; nothing initialises Firebase until `PushWake.initIfConfigured` calls `FirebaseApp.initializeApp(context, FirebaseOptions)`. `SkiInApp.onCreate` calls it on every process start (so the default app exists before `PushWakeService` receives a message). `usesCleartextTraffic=true` so a LAN `http://` test server works.
Suggested server endpoints are listed in `sync/HttpBackend.kt` (POST /batch, GET /latest, /points, /config, /health, POST /token); SYNC owns both sides and may change them.

## App start order (`SkiInApp.onCreate`, every process start, each step in try/catch)

1. `DeviceIdentity.persistSelfAsync(this)`
2. `TrackingController.onAppStart(this)`
3. `PushWake.initIfConfigured(this)`

`SyncEngine.reschedule` is NOT called from app start by SCAFFOLD; SYNC should call it from `PushWake.initIfConfigured` or ask INTEGRATE to add it.

## Map edit mode (requested by the owner, not part of the v1 screens)

The owner wants an "edit map" mode: pick a tool (tree, hill, valley, height brush ...), tap/draw on the map, and have each user's suggestion recorded; one author = taken as is, several authors = all considered. Only the data layer exists for it today: `MapEditEntity` / `MapEditDao` / `AppDatabase.upsertMapEditIfNewer`, CSV record `M`, `Prefs.syncMapEditCursor`. Exporter, importer and sync should already carry `M` records so the feature can be added later without a migration or format change.

## Integration notes (INTEGRATE)

- **Map edit mode** lives in the viewer: `viewer/EditController.kt` (palette + interaction), `viewer/EditData.kt` (pure: kinds, storage codec, geometry, `EditConsensus.merge`), `viewer/MapEdits.kt` (`EditModel`: meshes), `viewer/EditGl.kt` (catalogue, pins). No schema change: new kinds (`AREA`, `LIFT`, `STATION`, `PYLON`, `POI`, `PISTE`, `VOTE`) use the existing columns, see the table at the top of `EditData.kt` (`geometry` = `lat,lon;lat,lon`, `note` = `~t=sub~n=name~x=text~r=target`; a note without a leading `~` is plain text). `MapEditKind` in `data/Entities.kt` still lists only the first kinds; the viewer's `EditKind` is the full list. Every change is written as `mapEdits().upsert(copy(id = 0))` with a fresh `timeMs`; a withdrawal is a tombstone row (`deleted = true`); a vote is its own row with the deterministic id `v:<voter>:<target editId>`. Records travel as `M` lines in export, import and sync (`upsertMapEditIfNewer`). Height suggestions are built into the surface: `TerrainBuilder.build(snapshot, HeightOverlay)`. JVM tests: `app/src/test/java/app/skiin/viewer/EditConsensusTest.kt` (`gradlew :app:testDebugUnitTest`).
- **Map editor interaction** (`viewer/`): `EditController` (tools, tool sheet, snackbar, selection, handle drags, long press, coach), `EditOverlayView` (screen-space layer right above the GL surface: handles, brush ring, magnifier, quick menu, magnet marks; draws only, takes no touches), `EditOps.kt` (pure, JVM-tested in `EditOpsTest`: `StrokeOps` loop / join / covered / erase, `EditSnap` lift and piste magnets), `EditIcons` (the drawn icon family: tool tiles, quick menu, action bar AND the pin atlas of `PinGl` - one path list per key such as `area:forest`, `poi:wc`, `lift:chair`; no emoji), `EditCull.kt` (`CullRanges`: the baked edit buffers are ordered by 240 m ground cell and only the cells in view are drawn). Touch: `ViewerTouch.Host.grabStart / onGrab` (a finger that lands on something the host owns: a handle, the open quick menu) and `holdStart / onHold` (long press) are routed to `EditController`; a second finger always cancels them and starts a map gesture. `ViewerCamera.project` is the inverse of the pick ray (current camera). The hint pill and the action bar of the selection are the LAST children of `viewer_overlay` (so `ViewerTouchLayout` sees them above the top row); the hint has a background and is not clickable = "panel". `EditController.Host` additionally supplies `liftTraces()` (the `GridSnapshot.lifts` of the last terrain build), `pisteField(x, y)` (from `TerrainMesh.tex`: 1 on the centre line of a recorded run, 0 off the runs), `metresPerPx()`, `surface()`. Prefs: `viewer_edit_recents`, `viewer_edit_coach_done`. Test hooks (debug provider): `edit` (`EditController.debugInfo`), `coachOff`, `lifts`, `project`; view ids created in code are listed in `values/ids_viewer.xml`.
- **Buildings** (`viewer/Buildings.kt`, pure Kotlin, JVM-tested in `BuildingSpecTest`). One building = one `map_edits` row: `kind = BUILDING`, `lat / lon` = the middle of the footprint, `geometry` = the JSON of `BuildingSpec`, `note` = the usual meta text with `t` = type and `n` = name, `radiusM / heightDeltaM` unused. No schema change, the CSV line is the ordinary `M` record (the JSON is RFC-4180 quoted like every text field). App versions that do not know the kind skip the row (their `EditConsensus.merge` and `findNear` only act on known kinds; the list shows it as "other").

  ```kotlin
  data class BuildingSpec(
      val type: String = "house",        // BuildingType: house | hut | hotel | station | shed   (unknown -> house)
      val widthM: Float = 10f,           // along the front, MIN_SIDE_M (3) .. MAX_SIDE_M (80)
      val lengthM: Float = 8f,           // front to back, same limits
      val floors: Int = 2,               // MIN_FLOORS (1) .. MAX_FLOORS (8); a floor is about 3 m, a station hall 5.5 m
      val roof: String = "gable",        // RoofType: gable | hip | flat | shed                   (unknown -> preset of the type)
      val wallColor: Int = 0x8A5A3C,     // 0xRRGGBB (of the upper floors where the type has a stone / plastered ground floor)
      val roofColor: Int = 0x4E3B30,     // 0xRRGGBB where the snow does not cover it
      val rotationDeg: Float = 180f,     // compass bearing the FRONT (the door) faces, clockwise from north, 0 .. 360
      val name: String = "",             // optional, at most MAX_NAME (60) characters, no line breaks
  ) {
      fun sanitized(): BuildingSpec      // every value forced into its legal range; never throws, never NaN
      fun toJson(): String               // {"v":1,"type":"house","width":10,"length":9,"floors":2,"roof":"gable","wallColor":"#8A5A3C","roofColor":"#4E3B30","rotation":135,"name":"Chalet Anna"}
      fun applyTo(row: MapEditEntity): MapEditEntity   // kind, geometry and the t / n of the note; position and the rest stay
      fun footprint(x, y, grow = 0f): FloatArray; fun covers(x, y, px, py, margin): Boolean
      val floorM; val wallM; val heightM; val reachM
      companion {
          fun fromJson(json: String?): BuildingSpec?   // lenient: every key optional (missing -> preset of the type), numbers may be quoted,
                                                       // colours may lack '#', unknown keys and nested values are skipped; null only when the
                                                       // text is not a JSON object; the result is sanitized
          fun fromRow(row): BuildingSpec; fun of(json, meta): BuildingSpec   // never throw: a row without JSON is the preset of its type; a name in the note wins
          fun preset(type): BuildingSpec               // what a tap with the tool makes
          fun liftStation(role, rotationDeg)           // the little hall at the ends of a drawn lift and of an old STATION record
          val WALL_COLORS; val ROOF_COLORS             // the swatches of the editor (any colour is legal in the data)
      }
  }
  object BuildingMesh { const val SEAT = 0.42f; const val MAX_DIG_M = 2.9f; fun bake(out: MeshBuilder, spec, x, y, ground: (Float, Float) -> Float, exag: Float) }
  ```

  `BuildingSpec` is the single entry point for a later "building from a photo" feature: something that looks at a picture only has to answer with that JSON (`fromJson` + `sanitized` make any answer safe to draw), then `spec.copy(rotationDeg = ..).applyTo(row)` and the ordinary `mapEdits().upsert`. Nothing of that feature (no network, no AI) exists yet. The 3D model is a pure function of the spec (`BuildingMesh.bake`: flat-shaded triangles x, y, z, rgba baked into the `solids` buffer of `EditModel.Scene`, so any number of buildings is one draw call; on a slope the floor lies `SEAT` of the way from the lowest to the highest corner of the footprint, at most `MAX_DIG_M` under the uphill snow). Consensus (`EditConsensus.merge`): buildings of DIFFERENT authors within `CLUSTER_BUILDING_M` (25 m) are one building at the weighted mean position whose spec is taken WHOLE from the suggestion with the most voices (the newest on a tie; `MPoint.spec`), its name by majority; one author's buildings merge only within 3 m. `EditConsensus.findNear` finds a building by its footprint. `EditModel.Scene.labels` = the names of the named buildings (a second `ResortLabelGl` in the renderer, redrawn only when a name or its place changes). In the editor: tools `build:<type>` (`EditCatalog.BUILDINGS`), handles `H_MOVE`, `H_RADIUS` index 0 (width) / 1 (length), `H_ROTATE`; the options row `viewer_edit_build` (`viewer_build_minus / plus / roof / wall / tiles / back`, choices `viewer_opt_0..3`). A single TREE / ROCK may carry its size (height / width, metres) in `radiusM` (null = the usual size; `EditConsensus.propSizeOf`, `MPoint.sizeM`).
- **Finding the editor** (`viewer/`): the floating button `viewer_btn_edit` ("add to the map", hidden in edit mode and while a run is on show) calls `EditController.setEditMode(true)`, which opens the picker (`openSheet(-1)`: `MAIN_TILES` as big `EditArt` pictures + the categories). `ViewerExtras.OPEN_EDIT` (card on the main screen) does the same once the terrain is loaded. A long press on the NORMAL map goes through `ViewerTouch.Host.holdStart` -> `EditController.holdStart`: `setEditMode(true, quiet = true)` + the quick menu (`QUICK_MENU` + "more"), `autoEntered` = the editor closes again with the menu when nothing is chosen; `Host.canQuickAdd()` vetoes it (loading, empty map, a run on show). *Far markers*: `PinGl` draws, besides the place pins, a marker of constant screen size for every BUILDING (a round badge per `BuildingType`, atlas cells `PinGl.CELL_BUILDING + index`) and every single TREE (a green dot, `CELL_TREE`): a pin whose last float is above 1.5 carries the size of the thing in metres there and is shown only while the thing is smaller than `EditModel.FAR_MARK_DP` on screen (`uFar`). A tree / rock placed with its tool still in the hand does NOT move the camera; a jump from the list frames a thing of true size with the same `reveal`. `Host.reveal(x, y, sizeM, clearBottomDp)` flies the camera until a placed / selected object of true size is about `REVEAL_DP` tall, moves over it when it lies under the panels, and steps back when it covers more than 62 % of the free screen. `EditController.harness` (debug provider method `harness`, arg `on` / `off`) switches the flight, the guide and the long press on the normal map off for the gesture harness. The guide: `EditGuideView` (three animated steps), shown once (`viewer_edit_coach_done`) and by `viewer_btn_help`. `EditController.tolerance()` = a fingertip on the ground (21 dp, at least 2 m); `EditConsensus.bodyRadius` lets a touch on the body of a tree / rock / pylon select it up close. Debug: `VIEWER_EDITS --es cmd buildings / unbuild` (example buildings of the device `demo`, ids `dbg-demo-*`), `debugInfo` reports `selRot / selW / selL / selFloors / selRoof`, `repeat`, `hint`, `snack`.
- `DeviceIdentity.isDemo(deviceId)` is true for `demo` and every id starting with `demo-` (`demo-2`, `demo-friend1` ...); the exporter skips all of them. Sync uploads only this device's own points and events, and ALL map edits except those of demo devices (`SyncEngine` filters the page; the cursor still moves past them).
- Viewer touch routing: the root of `activity_viewer3d` is `viewer.ViewerTouchLayout`. It hands every finger of a gesture to ONE receiver: the map (`ViewerTouch`) unless the first finger landed on a real control. Panels must NOT be `clickable` (that would turn their whole background into a control); a view with a background that is not a control counts as "panel" (gestures pass, taps do nothing).
- Camera: a pan keeps the eye's height above the ground under the pivot (`ViewerCamera.solvePan` / `followHeight`); `setBounds` + `setMaxDistance` (set in `Viewer3DActivity.handleLoaded` / `fit`) keep the view near the data. `pickGoal` is the one terrain pick (gestures and map edits).
- Manifest: `USE_EXACT_ALARM` + `SCHEDULE_EXACT_ALARM` (maxSdk 32) for the watchdog alarm; cleartext HTTP is allowed only for `127.0.0.1` / `localhost` / `10.0.2.2` (`res/xml/network_security_config.xml`). A real server must be HTTPS.
- **True scale, people markers, pale pistes, the ambient crowd** (viewer):
  - *True scale.* Everything that stands in the world has its real size and nothing grows with the distance: a character is `ViewerRenderer.AVATAR_M` = 1.75 m (`SkierRenderer.draw(scaleMeters = 1.75)`; not drawn at all under 2.5 px), the props are sized by `EditModel.TREE_M / ROCK_M / PYLON_M / STATION_M`, cables are hairlines and pylons / station frames grow to their real thickness up close (`LiftGl.draw(..., structM)`: segments with a width factor above 1 are solid, `STRUCT_HALF_M` metres per unit of factor; a factor under 0.4 is a plain stroke without the dark rim). `ViewerCamera.MIN_DIST` = 8 m, `MIN_RANGE` = 5 m. Flying to a skier (`Viewer3DActivity.flyToAvatar`) first stops `AVATAR_CONTEXT_M` = 280 m away, tilted at least `AVATAR_TILT_DEG` = 66 degrees from straight down (the surroundings in the picture); a second tap on the same skier, or a view that is already that close, ends `AVATAR_VIEW_M` = 26 m away.
  - *Markers of the real people*: `viewer/PeopleGl.kt` (replaces `LabelGl`). `ViewerRenderer.setPeople(List<PeopleGl.Spec>)` (colour = the jacket of the avatar; the list dots and the skier card use the same colour), per frame `people.add(id, px, py, cw, figurePx, distance, occluded, stale)` + `flush`, which lays out bubbles / stems / name tags / the close-up name chip / merged bubbles with a "+N" badge / edge markers and reports the tap areas: `ViewerRenderer.hitRects / hitIds / hitKinds` (`PeopleGl.KIND_PERSON / KIND_CLUSTER / KIND_EDGE`; at least 48 dp). `AvatarInst.timeMs` (0 = never stale; demo devices) dims a marker after `STALE_MS`; a person more than `OFF_MAP_M` outside the drawn surface gets no marker. `ViewerRenderer.peopleEdges` (false in the map editor) switches the edge markers off; `labelSafeTop / labelSafeBottom` keep the edge markers clear of the controls (`Viewer3DActivity.updateSafeArea`, also when the skier card is up: `ViewerStats.Host.onCardChanged`).
  - *Pale pistes*: all constants in `MapPalette` (`PISTE_WASH`, `SLOW_WASH`, `EDGE_INK`, `EDGE_FADE_FROM`, `LINE_INK`, `LINE_HALF_DP`, `LINE_FADE_FROM / RATE`); the terrain shader, the hand-drawn pistes (`EditModel`) and the legend read them. `MapPalette.SNOW_SHADE / SNOW_SUN` = the light of the snow (shade stays bright and blue). The lifts of the official layer are `ResortScene.COL_LIFT` = the amber of `MapPalette.LIFT`. The A channel of the piste texture is still "distance from the centre line"; the shader turns it into a hairline of constant width on screen.
  - *Ambient crowd*: `viewer/AmbientSim.kt` (pure, JVM-tested in `AmbientSimTest`: `AmbLine` / `AmbSource` = the polylines of one layer, `AmbPath`, `AmbientWorld.build(sources)` = network + one closed-form tour per skier, `skier(i, tSeconds, AmbState)`, `carrier(lift, k, tSeconds, AmbState)`; no state, no allocation per call), `viewer/AmbientTrace.kt` (`AmbientTrace.trace(PisteField, HeightFn)` walks the centre lines of the recorded runs out of the piste texture; `fromTerrain(mesh)`, `fromResort(scene, surface, bias, mesh)`; `AmbientHub` collects the three sources - terrain thread: `setTerrain / setResort`, `ViewerRenderer.setEdits` -> `setEdits(scene.amb)` - and rebuilds `world` on its own thread when a signature changes), `viewer/AmbientGl.kt` (hand-made instancing: `BATCH` copies of every little mesh in one static buffer, per-figure data in uniform arrays; meshes in `AmbientMeshes`). New data it needs: `TerrainMesh.liftLines` (x, y, cable altitude of every detected lift), `ResortScene.Line.liftType`, `EditModel.Scene.amb`. Renderer: `ambientOn` (pref `viewer_show_ambient`, default true; off = carriers stand still, no skiers), `ambientFrozen` (test harness), `ambientClock`, `Host.requestRenderIn(delayMs)` = the only source of continuous rendering (only while the crowd is on, not frozen and the activity is resumed; every frame under 0.5 m of ground per pixel, every 20 ms up to 2.5, about 15 a second beyond). Debug provider method `ambient` (args `freeze`, `run`, `on`, `off`, `lines`, `friends`, `goto_<skier>_<dist>_<az>_<tilt>` with a negative skier = "the first one in leg type n", `lift_<n>_...`); the same over adb: `am broadcast -a app.skiin.debug.VIEWER_CAM --es ambient <arg>`. `open` takes a resort id as `arg`. The gesture harness freezes the crowd at its start and restarts it at its end.
- **Skier statistics** live in `stats/` (no schema change, nothing new in the database): `SkiStats.kt` (pure: `TrackBuffer` cleaning, `SkiStats.analyze` -> `DayStats` with `Segment`s RUN / LIFT / REST and a flat `DaySummary`; `SkiStats.allTime`), `StatsRepo.kt` (blocking, call on `StatsRepo.exec`: `index`, `day`, `summary`; memory cache + SharedPreferences file `skiin_stats`, key `s|<deviceId>|<dayStartMs>`, value tagged with the row count and last fix time; bump `DaySummary.VERSION` when the algorithm changes), `StatsActivity` (open with `Ux.openStats(context, deviceId?)`; with `EXTRA_FOR_RESULT` a chosen run comes back as the result `EXTRA_RUN_*`), `StatsChartView`, `StatsFmt` (numbers are wrapped in LTR isolates). In the viewer: `viewer/ViewerStats.kt` (live readout, skier card, run trail + replay; the trail is a `RibbonBuilder.joined` band drawn by a second `LiftGl`, the replayed skier is `ViewerRenderer.ghost`). `Viewer3DActivity` accepts the `EXTRA_RUN_*` extras to open directly on a run. JVM tests: `app/src/test/java/app/skiin/stats/SkiStatsTest.kt`. Strings: `strings_stats.xml` (prefix `stats_`).
- **Public resort data** lives in `resorts/` (pure Kotlin except `Resorts.kt` and the browser): `ResortIndex` (`read(gzip stream)`, `around / locate / search / countries`, 1-degree grid, point in polygon), `ResortPack` + `ResortDetail` (one deflated blob per area, read by offset through `ResortPack.Source`), `ResortMatcher` (`nearest`, `name(lat, lon, from, to, lift)`), `Resorts` (assets `resorts_world.skibin` / `resorts_europe.skibin`, stored uncompressed: `androidResources.noCompress += "skibin"`; `peekIndex()` never blocks, `warm()` loads on a background thread, `index()` / `matcher()` / `detailedAt()` block; everything returns null instead of throwing). Assets are generated by `tools/build_resort_data.py` + `tools/pack_resorts.py` (format in the header of the latter). Screens: `resorts/ResortBrowserActivity` (strings `strings_resorts.xml`, prefix `resort_`, layouts `resort_*`), `ui/AboutActivity` (attribution). Open the map on a resort with the extra `Resorts.EXTRA_RESORT_ID`.
- **Location logic** lives in `logic/` (pure, JVM-tested in `ZoneLogicTest` / `ResortDataTest`): `ZoneClassifier`, `SkiMotion`, `SamplingPolicy` (zone INSIDE / NEAR / FAR = a FLOOR of 0 / 60 s / 10 min under the adaptive interval; every fix is recorded only while the phone moves AND the floor is 0, otherwise `tracking.PointFilter` keeps one in ten minutes (`TrackingState.dense`), owner's decision 2026-12-16; the zones are ordered from the densest to the sparsest and a move towards INSIDE needs no confirmation; fail open, and a fix vaguer than `MAX_ACC_M` is not a known position), `FixQuality`, `AltitudeBias`; `LocationLogic` is the Android bridge (`newPolicy`, `state: StateFlow<State>`, pref `logic_full_rate_everywhere`). The ONLY hooks in `tracking/` are in `TrackingService`: `policy` / `zoneFloorMs`, `intervalMs()` (replaces `mode.intervalMs` wherever updates are requested), `applyZone`, `zoneFailOpen`, `noFixTimeoutMs()` and `healthyFixAgeMs()` (used by `TrackingController.isHealthy / currentProblem`), and `Notifications.zoneText`. `Prefs.currentIntervalMs` now holds the interval really requested (1000 / 15000 / 60000 / 600000). `Gaps.compute(..., sparseAware = true)` reports only holes of more than 15 minutes.
- **Official layer in the viewer**: `viewer/ResortLayer.kt` (`ResortScene`: lines in frame coordinates, `seeds` = x, y, elevation of the official vertices, `geometry(surface, bias, mesh)` = ribbons + labels draped over a built surface; `ResortLabelGl`). `PointLoader.resortProvider / resortId / resortMode` find the scene of a frame; `LoadInfo.resort / resortOn / areaPoints`. `TerrainBuilder.build(snapshot, overlay, minCell, official, signature)` takes the seeds (recorded cells always win; `TerrainMesh.officialBias`). The renderer draws the layer with a third `LiftGl` (new `halfM / maxHalfDp / outline / alpha` parameters) before the lifts, blended, with a polygon offset. Prefs: `viewer_resort_layer` (0 auto, 1 on, 2 off).
- **Fix quality in the viewer**: `PointLoader` feeds every fix of a device through its own `FixQuality` before `HeightField.addFix(dev, x, y, z, t, hAcc, quality, liftHint)`; `PointLite` and the two lite queries also carry `isMock`; `PointDao.ellipsoidSample` is a read-only sample query (no schema change).
- **Safety nets**: `io/AutoBackup` (+ `AutoBackupWorker`, unique periodic work `skiin-auto-backup`, requires charging; prefs `backup_last_ms / backup_last_name`), scheduled from `SkiInApp.onCreate` (step 4). `SyncEngine.wifiOnly(prefs)` is the one place that reads the Wi-Fi-only setting. `HealthId.FREE_STORAGE` (row 8, not critical). `data/BuildInfo` (`BuildConfig.GIT_HASH`, `BUILD_TIME`) feeds the footer, the About screen and the `appVersion` field of the export header.

package app.skiin.shots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.remember
import app.skiin.core.day.DayTotals
import app.skiin.core.day.Estimated
import app.skiin.core.nav.Level
import app.skiin.core.nav.Plan
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.dev.DayRead
import app.skiin.dev.DayRow
import app.skiin.dev.DayScreen
import app.skiin.dev.DayView
import app.skiin.map.TopMap
import app.skiin.map.TopMapState
import app.skiin.map3d.MePosition
import app.skiin.nav.NavDraw
import app.skiin.nav.NavPickScreen
import app.skiin.nav.NavPlanActions
import app.skiin.nav.NavPlanScreen
import app.skiin.nav.NavPlanView
import app.skiin.nav.NavSite
import app.skiin.nav.NavTarget
import app.skiin.nav.TargetKind
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.Snapshot
import app.cash.paparazzi.SnapshotHandler
import app.cash.paparazzi.detectEnvironment
import app.skiin.home.DevSwitches
import app.skiin.home.HomeActions
import app.skiin.home.HomeAwayScreen
import app.skiin.home.HomePreview
import app.skiin.home.HomeResortScreen
import app.skiin.home.MoreActions
import app.skiin.home.MoreScreen
import app.skiin.onboard.MissingCard
import app.skiin.onboard.Perm
import app.skiin.onboard.PermState
import app.skiin.onboard.PermissionsScreen
import app.skiin.onboard.PrivacyScreen
import app.skiin.onboard.SplashScreen
import app.skiin.onboard.WelcomeScreen
import app.skiin.settings.RecRow
import app.skiin.settings.SettingsActions
import app.skiin.settings.SettingsFacts
import app.skiin.settings.SettingsScreen
import app.skiin.settings.SettingsValues
import app.skiin.ui.Bars
import app.skiin.ui.Ink
import app.skiin.ui.LocalBars
import app.skiin.ui.SkiInTheme
import app.skiin.ui.StripState
import app.skiin.ui.StripTone
import app.skiin.ui.Tab
import app.skiin.ui.TabBar
import com.android.resources.Density
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * A Paparazzi snapshot handler that writes every frame as <name>.png into the folder of the system property
 * skiin.shots, at full size. It is built by reflection because java.awt, which the handler interface names,
 * is not on the compile class path of an Android unit test (it is there when the test runs).
 */
private fun toFolder(): SnapshotHandler {
    val dir = File(System.getProperty("skiin.shots") ?: "build/shots").apply { mkdirs() }
    val write = Class.forName("javax.imageio.ImageIO")
        .getMethod("write", Class.forName("java.awt.image.RenderedImage"), String::class.java, File::class.java)
    val loader = SnapshotHandler::class.java.classLoader
    return Proxy.newProxyInstance(loader, arrayOf(SnapshotHandler::class.java)) { _, method, args ->
        if (method.name != "newFrameHandler") return@newProxyInstance null
        val file = File(dir, (args[0] as Snapshot).name + ".png")
        Proxy.newProxyInstance(loader, arrayOf(SnapshotHandler.FrameHandler::class.java)) { _, m, a ->
            if (m.name == "handle") write.invoke(null, a[0], "png", file)
            null
        }
    } as SnapshotHandler
}

/**
 * Draws every designed screen to PNG files on the PC, with no phone: the design's own frame, 390 dp wide at 2x.
 * A screen taller than the window is drawn in pieces of [PIECE] dp, named <screen>-1, -2, and so on, because
 * Paparazzi shrinks any picture longer than 1000 pixels. The pictures are for looking at beside the design
 * (docs/product/design/screens); nothing is compared automatically.
 */
class ScreenShots {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(
            screenWidth = 780, screenHeight = PIECE * 2, xdpi = 320, ydpi = 320, density = Density.XHIGH, softButtons = false,
        ),
        supportsRtl = true,
        // layoutlib of Paparazzi 1.3.5 is Android 14; telling it so keeps Compose off Android 15 calls
        environment = detectEnvironment().copy(compileSdkVersion = 34),
        snapshotHandler = toFolder(),
    )

    /** Draws [content] as a screen [height] dp tall, in pieces. The fake bars are those of the design frame. */
    private fun shoot(name: String, height: Int = 844, content: @Composable () -> Unit) {
        val pieces = (height + PIECE - 1) / PIECE
        for (i in 0 until pieces) {
            paparazzi.snapshot("$name-${i + 1}") {
                SkiInTheme {
                    CompositionLocalProvider(LocalBars provides Bars(44.dp, 12.dp)) {
                        Box(Modifier.fillMaxSize().background(Ink.Bg).clipToBounds()) {
                            Box(
                                Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                                    .requiredHeight(height.dp).offset(y = (-PIECE * i).dp),
                            ) { content() }
                        }
                    }
                }
            }
        }
    }

    private val tabsHome: @Composable () -> Unit = { TabBar(Tab.Home) {} }
    private val recording = StripState(StripTone.Recording, AnnotatedString("מקליט את יום הגלישה · אפשר לנעול ולשים בכיס"), "עצור")
    private val far = StripState(
        StripTone.Calm,
        buildAnnotatedString {
            withStyle(SpanStyle(color = Ink.Text, fontWeight = FontWeight.Bold)) { append("לא מקליט") }
            append(" · אתה רחוק מאתרי סקי")
        },
    )

    @Test
    fun splash() {
        shoot("Splash") { SplashScreen(progress = .6f, motion = false) }
        shoot("Splash-failed") { SplashScreen(progress = null, failed = true, motion = false) }
    }

    @Test
    fun welcome() = shoot("Welcome") { WelcomeScreen {} }

    @Test
    fun privacy() {
        shoot("Privacy", 1266) { PrivacyScreen(firstRun = true, onBack = {}, onAccept = {}, onTerms = {}) }
        shoot("Privacy-tall", 1688) { PrivacyScreen(firstRun = true, onBack = {}, onAccept = {}, onTerms = {}) }
        shoot("Privacy-again", 1266) { PrivacyScreen(firstRun = false, onBack = {}, onAccept = {}, onTerms = {}) }
    }

    @Test
    fun permissions() {
        fun screen(name: String, state: PermState, firstRun: Boolean = true) =
            shoot(name, 1266) { PermissionsScreen(state, firstRun, {}, {}, {}, {}, {}) }
        // the state of the design: the first is granted, the second is the current one
        screen("Permissions", PermState(granted = setOf(Perm.Fine)))
        screen("Permissions-start", PermState())
        screen("Permissions-coarse", PermState(coarseOnly = true, refused = setOf(Perm.Fine)))
        screen("Permissions-blocked", PermState(granted = setOf(Perm.Fine), refused = setOf(Perm.Always), blocked = setOf(Perm.Always)))
        screen("Permissions-skipped", PermState(granted = setOf(Perm.Fine), refused = setOf(Perm.Always), skipped = setOf(Perm.Always)))
        screen("Permissions-done", PermState(granted = Perm.entries.toSet()))
        screen("Permissions-again", PermState(granted = setOf(Perm.Fine, Perm.Notify)), firstRun = false)
        shoot("Permissions-missing", 422) {
            Box(Modifier.padding(16.dp)) { MissingCard(listOf(Perm.Always, Perm.Battery)) }
        }
    }

    @Test
    fun home() {
        shoot("Main") { HomeResortScreen(HomePreview.designed, recording, here = true, act = HomeActions(), tabs = tabsHome) }
        shoot("Main-empty") {
            HomeResortScreen(
                HomePreview.empty, StripState(StripTone.Warning, AnnotatedString("ההקלטה נעצרה · לא נשמר מסלול עד שתמשיך"), "המשך"),
                here = false, act = HomeActions(), tabs = tabsHome,
            )
        }
        shoot("Main-warning") {
            HomeResortScreen(
                HomePreview.designed.copy(group = HomePreview.designed.group?.copy(hidden = true)),
                StripState(StripTone.Warning, AnnotatedString("המיקום במכשיר כבוי · אין הקלטה"), onClick = {}),
                here = true, act = HomeActions(), tabs = tabsHome,
            )
        }
        shoot("HomeAway") { HomeAwayScreen(HomePreview.designed.copy(group = null), far, HomeActions(), tabsHome) }
        shoot("HomeAway-empty") { HomeAwayScreen(HomePreview.empty, far, HomeActions(), tabsHome) }
        // inside the recording range, before arriving at a resort
        shoot("HomeAway-checking") {
            HomeAwayScreen(
                HomePreview.empty,
                StripState(
                    StripTone.Calm,
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = Ink.Text, fontWeight = FontWeight.Bold)) { append("לא מקליט") }
                        append(" · בודקת רק אם הגעת לאתר")
                    },
                ),
                HomeActions(), tabsHome,
            )
        }
    }

    @Test
    fun more() {
        shoot("More") { MoreScreen(false, MoreActions(), DevSwitches()) { TabBar(Tab.More) {} } }
        shoot("More-long", 1266) { MoreScreen(false, MoreActions(), DevSwitches(inResort = true)) { TabBar(Tab.More) {} } }
    }

    @Test
    fun settings() {
        val version = "2.0-dev (200)"
        shoot("Settings", 2110) {
            SettingsScreen(
                SettingsValues(),
                SettingsFacts(RecRow.Recording, "אישגל", inGroup = true, maps = HomePreview.designed.maps, hasSkiDays = true, version = version),
                SettingsActions(),
            )
        }
        shoot("Settings-other", 2110) {
            SettingsScreen(
                SettingsValues(fullSampling = true, hideMe = true, language = "en"),
                SettingsFacts(RecRow.Stopped, "אישגל", inGroup = true, missingPerms = 2, version = version),
                SettingsActions(),
            )
        }
        shoot("Settings-new-user", 2110) { SettingsScreen(SettingsValues(), SettingsFacts(version = version), SettingsActions()) }
    }

    // ---- the map, the plan and the day screen, on the Ischgl map the app ships

    private val ischgl by lazy {
        val maps = File("src/main/assets/maps")
        NavSite.build(SiteDocParser.parse(File(maps, "3e67d6a45d39.doc.json").readText()), Heights.parse(File(maps, "3e67d6a45d39.heights.json").readText()))
    }
    private val planAt = 1_766_052_000_000L // 18.12.2026 10:00 UTC

    /** The first plan from the bottom of A1 that has three cards, or failing that the one with the most legs. */
    private fun samplePlan(level: Level): Triple<NavTarget, NavTarget, Plan> {
        val from = ischgl.target("lift:a1")!!
        val plans = ischgl.targets.filter { it.onMap && it.kind == TargetKind.FOOD }.map { to -> Triple(from, to, ischgl.planner.plan(from.end, to.end, level, planAt)) }
        return plans.maxWith(compareBy({ it.third.options.size }, { it.third.options.firstOrNull()?.route?.legs?.size ?: 0 }))
    }

    @Test
    fun navPlan() {
        for ((name, level) in listOf("NavPlan" to Level.UP_TO_RED, "NavPlan-blue" to Level.BLUE_ONLY)) {
            val (from, to, plan) = samplePlan(level)
            shoot(name, 1266) {
                NavPlanScreen(NavPlanView(from.title, true, to.title, level, plan, false, plan.options.firstOrNull { it.canOpen }, planAt), NavPlanActions())
            }
        }
        shoot("NavPlan-empty") { NavPlanScreen(NavPlanView(null, false, null, Level.UP_TO_RED, null, false, null, planAt), NavPlanActions()) }
        shoot("NavPick", 1688) { NavPickScreen("לאן?", ischgl.targets, withMe = true, onBack = {}, onMe = {}, onPick = {}) }
    }

    @Test
    fun topMap() {
        val (_, _, plan) = samplePlan(Level.UP_TO_RED)
        val route = NavDraw.of(plan.options.first().route)
        for ((name, whole) in listOf("TopMap" to true, "TopMap-route" to false)) shoot(name) {
            // placed before the first frame: a picture is one frame, and an effect would only run after it
            val state = remember {
                TopMapState().also {
                    it.size = IntSize(780, 844)
                    val b = route.bounds
                    if (whole) it.fit(ischgl.doc) else it.show(b[0] - 250, b[1] - 250, b[2] + 250, b[3] + 250)
                }
            }
            Box(Modifier.fillMaxSize().background(Ink.Snow)) {
                TopMap(ischgl.doc, state, MePosition(route.lines.first().xy[0].toDouble(), route.lines.first().xy[1].toDouble()), route, Modifier.fillMaxSize())
            }
        }
    }

    @Test
    fun day() {
        val h = 3_600_000L
        val t0 = planAt - 2 * h
        val rows = listOf(
            DayRow(true, t0, t0 + h / 6, listOf("A1"), "Silvrettabahn", null, false, 3600.0, 940.0, Estimated.NONE, false),
            DayRow(false, t0 + h / 6, t0 + h / 3, listOf("1", "4"), null, Grade.RED, false, 4200.0, 610.0, Estimated.PART, false),
            DayRow(true, t0 + h / 3, t0 + h / 2, emptyList(), null, null, false, 0.0, 330.0, Estimated.ALL, false),
            DayRow(false, t0 + h / 2, t0 + h, emptyList(), null, null, false, 0.0, 580.0, Estimated.NONE, true),
            DayRow(false, t0 + h, t0 + h * 5 / 4, listOf("22"), null, Grade.BLACK, false, 1800.0, 420.0, Estimated.NONE, false),
        )
        val totals = DayTotals(3, 2, 6000.0, 900.0, 1610.0, 3600.0, 0.0, 1270.0, 42 * 60_000L, 18 * 60_000L, emptyMap())
        shoot("DevDay", 1266) { DayScreen(DayView(listOf("2026-12-18.csv"), "2026-12-18.csv", false, DayRead(totals, rows, 12_840, 9_911, 180), null), {}, {}) }
        shoot("DevDay-files") { DayScreen(DayView(listOf("2026-12-18.csv", "2026-12-17.csv"), null, false, null, null), {}, {}) }
        shoot("DevDay-none") { DayScreen(DayView(emptyList(), null, false, null, null), {}, {}) }
    }

    /** "הגלישות שלי": the holidays, a holiday, a day's time line, the statistics and the import. See [HistoryShots]. */
    @Test
    fun history() = HistoryShots.all { name, height, content -> shoot(name, height, content) }

    private companion object {
        /** The height of one picture, dp. At 2x it is 844 pixels, which Paparazzi leaves unshrunk. */
        const val PIECE = 422
    }
}

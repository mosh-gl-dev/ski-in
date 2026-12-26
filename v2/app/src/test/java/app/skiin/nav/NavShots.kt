package app.skiin.nav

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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.Snapshot
import app.cash.paparazzi.SnapshotHandler
import app.cash.paparazzi.detectEnvironment
import app.skiin.R
import app.skiin.core.nav.GuideNotice
import app.skiin.core.nav.Level
import app.skiin.core.nav.NavRoute
import app.skiin.core.nav.Plan
import app.skiin.ui.Bars
import app.skiin.ui.DialogCard
import app.skiin.ui.DialogText
import app.skiin.ui.Ink
import app.skiin.ui.LocalBars
import app.skiin.ui.SkiInTheme
import com.android.resources.Density
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

private const val PIECE = 422

/** Writes every frame as <name>.png into the folder of the system property skiin.shots (as ScreenShots). */
private fun toShots(): SnapshotHandler {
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
 * Every state of the screens of navigation on the map of Ischgl, 390 dp wide at 2x, in pieces of [PIECE] dp
 * named nav-<state>-1, -2 and so on. The states of guidance are real ones: a made-up skier skis the route until
 * the state is reached. For looking at beside the designs NavPlan and NavGo; nothing is compared.
 */
class NavShots {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(
            screenWidth = 780, screenHeight = PIECE * 2, xdpi = 320, ydpi = 320, density = Density.XHIGH, softButtons = false,
        ),
        supportsRtl = true,
        environment = detectEnvironment().copy(compileSdkVersion = 34),
        snapshotHandler = toShots(),
    )

    private fun shoot(name: String, height: Int = 844, content: @Composable () -> Unit) {
        for (i in 0 until (height + PIECE - 1) / PIECE) {
            paparazzi.snapshot("nav-$name-${i + 1}") {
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

    private fun go(name: String, ui: GuideUi, voice: VoiceMode = ui.voice, note: VoiceBlock? = null, height: Int = GO) {
        val shown = GuideUi(ui.snap, ui.nowMs, voice, note, note, ui.simulated)
        shoot(name, height) { NavGoScreen(shown, Ischgl.doc, NavGoActions()) }
    }

    @Test
    fun guidance() {
        val route = Ischgl.sample()
        val lift = route.legs.indexOfFirst { it.isLift }
        val ski = route.legs.indices.first { it > lift && !route.legs[it].isLift }

        // riding a lift, the earphone connected: the state of the design
        val trip = Trip(route)
        go("go-1-lift-earphone", trip.until { it.snap.current == lift && it.snap.fraction > .45f }, VoiceMode.EARPHONE)
        go("go-2-ski-speaker", trip.until { it.snap.current == ski && it.snap.fraction > .4f }, VoiceMode.SPEAKER)
        go("go-3-last-leg", trip.until { it.snap.current == route.legs.lastIndex && it.snap.fraction > .5f }, VoiceMode.OFF)
        go("go-4-arrived", trip.until { it.snap.arrived }, VoiceMode.SPEAKER)

        // the very start, before the first position
        val fresh = Trip(route)
        go("go-5-start-no-position", fresh.session.ui)
        // no usable position for ten seconds
        fresh.step()
        fresh.now += app.skiin.core.Rules.NAV_NO_FIX_MS + 1000
        fresh.session.tick()
        go("go-6-searching", fresh.session.ui)
        // the phone has no Hebrew voice; the phone is silent and the control was tapped
        go("go-7-no-hebrew-voice", fresh.session.ui, VoiceMode.OFF, VoiceBlock.NO_VOICE)
        go("go-8-silent-phone", fresh.session.ui, VoiceMode.OFF, VoiceBlock.SILENT_PHONE)

        // a wrong turn: the new route, told for thirty seconds
        val wrong = Trip(Ischgl.ways().first { r -> r.legs.any { !it.isLift && it.meters >= app.skiin.core.Rules.NAV_SIM_DETOUR_MIN_LEG_M } }, detour = true)
        go("go-9-off-route", wrong.until { it.snap.notice == GuideNotice.OFF_ROUTE }, VoiceMode.OFF)

        // more legs than the strip shows
        val long = Trip(Ischgl.long(), Level.ANY)
        go("go-10-long", long.until { it.snap.current == 1 && it.snap.fraction > .3f }, VoiceMode.EARPHONE)
        go("go-11-long-later", long.until { it.snap.current == 3 && it.snap.fraction > .3f }, VoiceMode.EARPHONE)

        // "סיום הניווט" was tapped
        val ask = trip.session.ui
        shoot("go-12-end-ask") {
            Box(Modifier.fillMaxSize()) {
                NavGoScreen(GuideUi(fresh.session.ui.snap, ask.nowMs, VoiceMode.SPEAKER, null, null, false), Ischgl.doc, NavGoActions())
                Box(Modifier.fillMaxSize().background(Ink.Bg.copy(alpha = .7f)).padding(24.dp), contentAlignment = Alignment.Center) {
                    DialogCard(
                        stringResource(R.string.nav_end_ask), stringResource(R.string.nav_end), {},
                        dismiss = stringResource(R.string.nav_end_keep),
                    ) { DialogText(stringResource(R.string.nav_end_ask_body)) }
                }
            }
        }
    }

    /** The skier is seen at this place, off the route, and the time it takes to say so has passed. */
    private fun stand(trip: Trip, e: Float, n: Float): GuideUi {
        trip.now += 1000
        trip.session.onFix(app.skiin.core.nav.GuideFix(trip.now, e, n, 5f))
        trip.now += app.skiin.core.Rules.NAV_OFF_ROUTE_MS
        trip.session.guide.replan(trip.now, e, n)
        trip.session.tick()
        return trip.session.ui
    }

    /** Left the route where no way of the chosen level leads on: with a harder way to offer, and with none at all. */
    @Test
    fun guidanceBlocked() {
        val blue = Ischgl.ways(Level.BLUE_ONLY).filter { it.hardest == app.skiin.core.sitedoc.Grade.BLUE }
        val reds = Ischgl.ways(Level.ANY).flatMap { it.legs }.filter { !it.isLift && it.grade != app.skiin.core.sitedoc.Grade.BLUE && it.points.size >= 4 }
        var harder: GuideUi? = null
        search@ for (route in blue) for (leg in reds) {
            val mid = leg.points.size / 4 * 2
            val ui = stand(Trip(route, Level.BLUE_ONLY), leg.points[mid].toFloat(), leg.points[mid + 1].toFloat())
            if (ui.snap.blocked && ui.snap.harder != null) {
                harder = ui
                break@search
            }
        }
        checkNotNull(harder) { "no place on the map where only a harder way leads on" }
        go("go-13-blocked-harder", harder)
        // far from every run and lift: no way at all
        val start = Ischgl.sample().from
        var lost: GuideUi? = null
        search@ for (d in listOf(300f, 500f, 800f)) for ((x, y) in listOf(0f to -1f, 1f to 0f, -1f to 0f, 0f to 1f)) {
            val ui = stand(Trip(Ischgl.sample()), start.e + x * d, start.n + y * d)
            if (ui.snap.blocked && ui.snap.harder == null) {
                lost = ui
                break@search
            }
        }
        checkNotNull(lost) { "no place near the start that is far from every run" }
        go("go-14-blocked-no-way", lost)
    }

    private fun plan(name: String, level: Level, from: NavTarget?, to: NavTarget, plan: Plan, quick: Quick? = Quick.FOOD, pick: (Plan) -> app.skiin.core.nav.RouteOption? = { it.options.firstOrNull { o -> o.canOpen } }) {
        shoot(name) {
            NavPlanScreen(NavPlanView(from?.title, true, to.title, level, plan, false, pick(plan), Ischgl.NOW, quick), NavPlanActions())
        }
    }

    /** Guidance to a friend who moved: the strip "היעד זז, המסלול עודכן", and the row of the friend waiting there. */
    @Test
    fun guidanceToAFriend() {
        val site = Ischgl.site
        val huts = site.targets.filter { it.onMap && it.kind == TargetKind.FOOD }
        val dana = app.skiin.core.nav.NavEnd("Dana", "Dana", huts[0].end.e, huts[0].end.n)
        val other = huts.first { app.skiin.core.nav.SiteNet.dist(it.end.e, it.end.n, dana.e, dana.n) > 600f }
        val route = site.planner.plan(site.target("lift:a1")!!.end, dana, Level.ANY, Ischgl.NOW).options.first().route
        var now = Ischgl.NOW
        val session = GuideSession(
            app.skiin.core.nav.NavGuide(site.planner, route, Level.ANY, app.skiin.core.nav.OptionKind.EASIEST, toFriend = true), { now }, FakeSpeaker(),
        )
        session.start()
        now += 5_000
        session.onFriend(other.end.e, other.end.n)
        check(session.ui.snap.notice == GuideNotice.DEST_MOVED)
        val ui = GuideUi(session.ui.snap, session.ui.nowMs, VoiceMode.SPEAKER, null, null, false)
        shoot("go-15-friend-moved", GO + 300) { NavGoScreen(ui, Ischgl.doc, NavGoActions(), waiting = Waiting("dana", "Dana", 0)) }
        shoot("go-16-friends-waiting", GO + 300) { NavGoScreen(ui, Ischgl.doc, NavGoActions(), waiting = Waiting("noa", "נועה", 2)) }
    }

    @Test
    fun planning() {
        val site = Ischgl.site
        val a1 = site.target("lift:a1")!!
        val food = site.targets.filter { it.onMap && it.kind == TargetKind.FOOD }
        fun plans(level: Level) = food.map { it to site.planner.plan(a1.end, it.end, level, Ischgl.NOW) }
        // three cards and a way that fits the strip, as in the design; from my position, so guidance can start
        val (to, three) = plans(Level.UP_TO_RED).filter { (it.second.options.firstOrNull()?.route?.legs?.size ?: 99) <= 6 }
            .maxWith(compareBy({ it.second.options.size }, { it.second.options.first().route.legs.size }))
        plan("plan-1-three-cards", Level.UP_TO_RED, null, to, three)
        // the same from a chosen start: "ההנחיה מתחילה רק מהמיקום שלך"
        plan("plan-2-start-not-me", Level.UP_TO_RED, a1, to, three, quick = null)
        // a way longer than six legs: "+N"
        val (far, long) = plans(Level.ANY).maxBy { it.second.options.firstOrNull()?.route?.legs?.size ?: 0 }
        plan("plan-3-long", Level.ANY, null, far, long)
        // only blue chosen where no all-blue way exists
        plans(Level.BLUE_ONLY).firstOrNull { it.second.options.any { o -> o.tag == app.skiin.core.nav.OptionTag.NO_ALL_BLUE_WAY } }?.let { (t, p) ->
            plan("plan-4-no-blue-way", Level.BLUE_ONLY, null, t, p)
        }
        // the second card open
        plans(Level.ANY).firstOrNull { it.second.options.count { o -> o.canOpen } >= 2 }?.let { (t, p) ->
            plan("plan-5-second-open", Level.ANY, null, t, p) { it.options.filter { o -> o.canOpen }[1] }
        }
        shoot("plan-6-empty") { NavPlanScreen(NavPlanView(null, true, null, Level.UP_TO_RED, null, false, null, Ischgl.NOW), NavPlanActions()) }
        shoot("plan-7-no-position") { NavPlanScreen(NavPlanView(null, false, to.title, Level.UP_TO_RED, null, false, null, Ischgl.NOW), NavPlanActions()) }

        val lines = QuickLines.of(site, Quick.FOOD, a1.end, Level.UP_TO_RED, Ischgl.NOW)
        shoot("quick-1-food") { NavQuickScreen(stringResource(R.string.nav_quick_food_title), stringResource(R.string.nav_pick_food), null, lines, {}, {}) }
        shoot("quick-2-lifts") {
            NavQuickScreen(stringResource(R.string.nav_quick_lift_title), stringResource(R.string.nav_pick_lifts), null, QuickLines.of(site, Quick.LIFT, a1.end, Level.UP_TO_RED, Ischgl.NOW).take(9), {}, {})
        }
        shoot("quick-3-toilets-none") { NavQuickScreen(stringResource(R.string.nav_quick_toilets_title), stringResource(R.string.nav_quick_toilets), null, emptyList(), {}, {}) }
        shoot("quick-4-hotel") {
            NavQuickScreen(
                stringResource(R.string.nav_quick_hotel_title), stringResource(R.string.nav_quick_hotel_group), stringResource(R.string.nav_quick_hotel_sub),
                QuickLines.of(site, Quick.HOTEL, null, Level.UP_TO_RED, Ischgl.NOW).take(8), {}, {},
            )
        }
        val way = SimWay.of(site, null, null, Level.UP_TO_RED, Ischgl.NOW)
        shoot("sim-1") { NavSimScreen(NavSimView(false, way.from?.title, way.to?.title, way.route), {}, {}) }
    }

    /**
     * A friend of the group: the list of "חבר", the plan screen leading to a friend, guidance once the friend
     * stopped sharing, and the friends on the view from above (one marked, one with an old point).
     */
    @Test
    fun friends() {
        val site = Ischgl.site
        val doc = Ischgl.doc
        val a1 = site.target("lift:a1")!!
        val food = site.targets.filter { it.onMap && it.kind == TargetKind.FOOD }
        val now = Ischgl.NOW
        fun at(id: String, t: NavTarget, ageMs: Long) =
            app.skiin.map.MapFriendsTest.point(doc, id, t.end.e.toDouble(), t.end.n.toDouble(), now - ageMs)
        val members = listOf("me" to "משה", "dana" to "דנה", "yoav" to "יואב", "noa" to "נועה", "omer" to "עומר")
            .map { (id, name) -> app.skiin.group.Member(id, name, null, id == "omer") }
        val ui = app.skiin.group.GroupUi(
            loaded = true, me = "me", group = app.skiin.group.GroupView("g", "החבר׳ה באישגל", "me", members, null),
            points = mapOf("me" to at("me", a1, 0), "dana" to at("dana", food[0], 30_000), "yoav" to at("yoav", food[1], 6 * 60_000L)),
        )
        val lines = FriendTargets.lines(site, ui, a1.end, Level.UP_TO_RED, now, "חבר")
        shoot("friend-1-list") { NavFriendScreen(stringResource(R.string.nav_quick_friend_title), stringResource(R.string.nav_friend_group), lines, {}, {}) }

        val dana = FriendTargets.target(lines.first().dest!!, site)
        val plan = site.planner.plan(a1.end, dana.end, Level.UP_TO_RED, now)
        shoot("friend-2-plan") {
            NavPlanScreen(
                NavPlanView(null, true, dana.title, Level.UP_TO_RED, plan, false, plan.options.firstOrNull { it.canOpen }, now, Quick.FRIEND, friends = true),
                NavPlanActions(),
            )
        }
        val trip = Trip(plan.options.first { it.canOpen }.route)
        val going = trip.until { it.snap.current >= 0 && it.snap.fraction > .3f }
        shoot("friend-3-go-stopped", GO) {
            NavGoScreen(going, doc, NavGoActions(), stringResource(R.string.nav_friend_stopped, dana.title))
        }

        val marks = app.skiin.map.FriendMarks.of(ui, doc, now + 5 * 60_000L, "dana", "חבר") { "לפני $it דק׳" }
        // me and both friends in one piece of the screen, 780 px wide
        val es = listOf(a1, food[0], food[1]).map { it.end.e }
        val ns = listOf(a1, food[0], food[1]).map { it.end.n }
        val top = app.skiin.map.TopMapState().apply {
            scale = 780f / ((es.max() - es.min()).coerceAtLeast(ns.max() - ns.min()) * 1.4f)
            centre = androidx.compose.ui.geometry.Offset((es.max() + es.min()) / 2, -(ns.max() + ns.min()) / 2)
        }
        shoot("friend-4-top-map", PIECE) {
            Box(Modifier.fillMaxSize().background(Ink.Snow)) {
                app.skiin.map.TopMap(doc, top, app.skiin.map3d.MePosition(a1.end.e.toDouble(), a1.end.n.toDouble()), null, Modifier.fillMaxSize(), marks)
            }
        }
    }

    private companion object {
        /** The guidance screen is as tall as its design: 1243 dp. */
        const val GO = 1266
    }
}

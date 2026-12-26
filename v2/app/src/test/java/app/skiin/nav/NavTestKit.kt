package app.skiin.nav

import app.skiin.R
import app.skiin.core.nav.GuideFix
import app.skiin.core.nav.Level
import app.skiin.core.nav.NavGuide
import app.skiin.core.nav.NavRoute
import app.skiin.core.nav.RouteSim
import app.skiin.core.nav.VoicePrompt
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import java.io.File
import java.util.Locale

/** The texts of the strings files for a test without a phone: looked up by resource id, filled as Android fills them. */
object TestStrings {
    private val byName: Map<String, String> = File("src/main/res/values").listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }!!
        .flatMap { Regex("<string name=\"([^\"]+)\">(.*?)</string>").findAll(it.readText()).toList() }
        .associate { it.groupValues[1] to it.groupValues[2] }
    private val names: Map<Int, String> = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    fun text(id: Int, args: Array<out Any>): String = String.format(Locale.US, byName.getValue(names.getValue(id)), *args)

    val words = NavWords(::text)
}

/** Listens in place of the phone's voice. */
class FakeSpeaker(override var mode: VoiceMode = VoiceMode.SPEAKER, override var block: VoiceBlock? = null) : Speaker {
    val said = ArrayList<VoicePrompt>()

    override fun say(prompt: VoicePrompt) {
        said.add(prompt)
    }
}

/** The map of Ischgl that the app ships, read from the assets folder, and the ways the tests ski on it. */
object Ischgl {
    private val maps = File("src/main/assets/maps")
    val doc = SiteDocParser.parse(File(maps, "3e67d6a45d39.doc.json").readText())
    val site: NavSite = NavSite.build(doc, Heights.parse(File(maps, "3e67d6a45d39.heights.json").readText()))
    const val NOW = 1_766_052_000_000L // 18.12.2026 10:00 UTC

    /** The easiest ways from the bottom of A1 to every restaurant, at [level]. */
    fun ways(level: Level = Level.UP_TO_RED): List<NavRoute> {
        val from = site.target("lift:a1")!!
        return site.targets.filter { it.onMap && it.kind == TargetKind.FOOD }
            .mapNotNull { site.planner.plan(from.end, it.end, level, NOW).options.firstOrNull { o -> o.canOpen }?.route }
    }

    /** The way with the most legs that still fits the strip, and a lift and a run among them. */
    fun sample(): NavRoute = ways().filter { r -> r.legs.size <= 6 && r.legs.any { it.isLift } && r.legs.any { !it.isLift } }.maxBy { it.legs.size }

    /** The way with the most legs of all: more than the strip shows. */
    fun long(): NavRoute = ways(Level.ANY).maxBy { it.legs.size }
}

/** A guidance session skied by a made-up skier, one second a step, with its own clock. */
class Trip(val route: NavRoute, level: Level = Level.UP_TO_RED, detour: Boolean = false) {
    var now = Ischgl.NOW
    val speaker = FakeSpeaker()
    val sim = RouteSim(route, detour)
    val routes = ArrayList<NavRoute>()
    var published = 0
    val session = GuideSession(
        NavGuide(Ischgl.site.planner, route, level, app.skiin.core.nav.OptionKind.EASIEST), { now }, speaker,
        simulated = true, onRoute = { routes.add(it); sim.follow(it) }, publish = { published++ },
    )
    private val p = FloatArray(2)

    init {
        session.start()
    }

    /** One second of skiing. */
    fun step() {
        now += 1000
        sim.step(p)
        session.onFix(GuideFix(now, p[0], p[1], 5f))
    }

    /** Skis until [stop] says so; fails after six hours of skiing. */
    fun until(stop: (GuideUi) -> Boolean): GuideUi {
        repeat(6 * 3600) {
            step()
            if (stop(session.ui)) return session.ui
        }
        error("the trip never got there")
    }
}

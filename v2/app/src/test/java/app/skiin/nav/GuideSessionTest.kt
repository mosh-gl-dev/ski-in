package app.skiin.nav

import app.skiin.core.Rules
import app.skiin.core.nav.GuideFix
import app.skiin.core.nav.GuideNotice
import app.skiin.core.nav.Level
import app.skiin.core.nav.NavEnd
import app.skiin.core.nav.NavGuide
import app.skiin.core.nav.NavRoute
import app.skiin.core.nav.OptionKind
import app.skiin.core.nav.PromptKind
import app.skiin.core.nav.VoicePrompt
import app.skiin.core.rec.Fix
import app.skiin.core.sitedoc.Grade
import app.skiin.rec.RecStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The app's side of guidance without a phone: the wording, the voice states, the position adapter and a whole skied session. */
class GuideSessionTest {
    private val words = TestStrings.words
    private val legs = Ischgl.ways(Level.ANY).flatMap { it.legs }
    private val blue = legs.first { !it.isLift && it.grade == Grade.BLUE && it.sign.isNotEmpty() }
    private val red = legs.first { !it.isLift && it.grade == Grade.RED && it.sign.isNotEmpty() }
    private val lift = legs.first { it.isLift && it.sign.isNotEmpty() }
    private val to = Ischgl.sample().to
    private val place = to.nameHe ?: to.name

    @Test
    fun thePromptsAreWordedAsTheTableOfTheSpec() {
        val b = "מסלול ${blue.sign}, כחול"
        val r = "מסלול ${red.sign}, אדום"
        val l = "רכבל ${lift.sign}"
        assertEquals(b, words.leg(blue))
        assertEquals(r, words.leg(red))
        assertEquals(l, words.leg(lift))
        val said = linkedMapOf(
            "מתחילים. $b. ואז $l" to VoicePrompt(PromptKind.START, blue, lift, to),
            "מתחילים. $b. היעד: $place" to VoicePrompt(PromptKind.START, blue, null, to),
            "בסוף המסלול, $l" to VoicePrompt(PromptKind.RUN_END_LIFT, blue, lift),
            "בסוף המסלול, $l. תור של כ-8 דקות" to VoicePrompt(PromptKind.RUN_END_LIFT, blue, lift, queueMinutes = 8),
            "בהתפצלות, $b" to VoicePrompt(PromptKind.RUN_END_RUN, red, blue),
            "בסוף הרכבל, $r" to VoicePrompt(PromptKind.LIFT_END_RUN, lift, red),
            "בסוף המסלול, היעד: $place" to VoicePrompt(PromptKind.LAST_LEG_END, blue, destination = to),
            "בסוף הרכבל, היעד: $place" to VoicePrompt(PromptKind.LAST_LEG_END, lift, destination = to),
            "יצאת מהמסלול. מסלול חדש: $r. ואז $l" to VoicePrompt(PromptKind.OFF_ROUTE_NEW, red, lift, to),
            "$l עמוס. תור של כ-8 דקות" to VoicePrompt(PromptKind.LIFT_BUSY, lift, queueMinutes = 8),
            "$l נסגר ב-16:00" to VoicePrompt(PromptKind.LIFT_CLOSING, lift, clockMs = 1),
            "רכבל C1 סגור. מסלול חדש: $b. ואז $l" to VoicePrompt(PromptKind.CLOSED_NEW, blue, lift, to, closedSign = "C1"),
            "הגעת. $place" to VoicePrompt(PromptKind.ARRIVED, destination = to),
        )
        val report = StringBuilder()
        for ((expected, prompt) in said) {
            val text = words.prompt(prompt) { "16:00" }
            assertEquals(expected, text)
            // no left or right, no metres and no speed in anything that is said
            for (never in listOf("ימינה", "שמאלה", "מ׳", "מטר", "קמ״ש", "מהירות")) assertFalse("$text has $never", text.contains(never))
            report.append(prompt.kind).append(": ").append(text).append('\n')
        }
        assertEquals(PromptKind.entries.toSet(), said.values.map { it.kind }.toSet() + PromptKind.LIFT_END_LIFT)
        File("build").mkdirs()
        File("build/nav-words-report.txt").writeText(report.toString())
    }

    @Test
    fun theLockScreenLineNamesTheLegNowTheNextAndTheArrival() {
        val trip = Trip(Ischgl.sample())
        val legs = trip.route.legs
        assertEquals("עכשיו: ${words.leg(legs[0])} · ואז: ${words.leg(legs[1])} · הגעה ב-11:54", words.status(trip.session.ui.snap, "11:54"))
        val last = trip.until { it.snap.current == legs.lastIndex }
        assertEquals("עכשיו: ${words.leg(legs.last())} · ואז: היעד · הגעה ב-11:54", words.status(last.snap, "11:54"))
        val there = trip.until { it.snap.arrived }
        assertEquals("הגעת. $place", words.status(there.snap, "11:54"))
    }

    @Test
    fun theVoiceControlHasThreeStates() {
        assertEquals(VoiceMode.EARPHONE, VoiceMode.of(enabled = true, hasVoice = true, phoneSilent = false, earphone = true))
        assertEquals(VoiceMode.SPEAKER, VoiceMode.of(enabled = true, hasVoice = true, phoneSilent = false, earphone = false))
        // switched off, no Hebrew voice, or a silent phone: off, whatever is connected
        for (earphone in listOf(true, false)) {
            assertEquals(VoiceMode.OFF, VoiceMode.of(enabled = false, hasVoice = true, phoneSilent = false, earphone = earphone))
            assertEquals(VoiceMode.OFF, VoiceMode.of(enabled = true, hasVoice = false, phoneSilent = false, earphone = earphone))
            assertEquals(VoiceMode.OFF, VoiceMode.of(enabled = true, hasVoice = true, phoneSilent = true, earphone = earphone))
        }
    }

    private fun fix(lat: Double, lon: Double, provider: String = "gps", hAcc: Float? = 6f) =
        Fix(Ischgl.NOW, 0, lat, lon, null, hAcc, null, null, null, null, provider, null, null, false)

    @Test
    fun aRecordedFixBecomesAPositionOnTheSiteMap() {
        val doc = Ischgl.doc
        val lat = doc.originLat + 0.01
        val lon = doc.originLon - 0.02
        val g = RecFeed.of(fix(lat, lon), doc, 77)
        assertEquals(77, g.tMs)
        assertEquals(doc.east(lon).toFloat(), g.e, 0f)
        assertEquals(doc.north(lat).toFloat(), g.n, 0f)
        assertEquals(1112f, g.n, 1f)
        assertTrue(g.usable)
        // only a satellite fix that says how accurate it is can move guidance on
        assertFalse(RecFeed.of(fix(lat, lon, provider = "network"), doc, 77).usable)
        assertFalse(RecFeed.of(fix(lat, lon, hAcc = null), doc, 77).usable)
        assertFalse(RecFeed.of(fix(lat, lon, hAcc = Rules.USABLE_ACCURACY_M + 1), doc, 77).usable)
        // a fix taken long before now (the one the recording still holds after minutes without satellites) only moves the marker
        val age = Rules.NAV_FIX_MAX_AGE_MS * 1_000_000L
        assertTrue(RecFeed.of(fix(lat, lon), doc, 77, uptimeNs = age).usable)
        val old = RecFeed.of(fix(lat, lon), doc, 77, uptimeNs = age + 1)
        assertFalse(old.usable)
        assertEquals(g.e, old.e, 0f)
    }

    @Test
    fun theRecordingFeedsEveryNewFixOnceAndNothingWhileStopped() = runBlocking {
        val doc = Ischgl.doc
        val status = MutableStateFlow(RecStatus(running = false, lastFix = fix(doc.originLat, doc.originLon)))
        val feed = RecFeed(doc, status) { 0L }
        val got = ArrayList<Float>()
        val job = launch(Dispatchers.Unconfined) { feed.fixes.collect { got.add(it.n) } }
        yield()
        assertTrue("a fix of a stopped recording is not a position", got.isEmpty())
        val a = fix(doc.originLat + 0.001, doc.originLon)
        status.value = RecStatus(running = true, lastFix = a)
        yield()
        status.value = RecStatus(running = true, lastFix = a, satsUsed = 9) // the same fix, another count of satellites
        yield()
        status.value = RecStatus(running = true, lastFix = fix(doc.originLat + 0.002, doc.originLon))
        yield()
        job.cancel()
        assertEquals(listOf(111.2f, 222.4f), got)
    }

    @Test
    fun aSessionFedPositionsWalksEveryLegSpeaksAndEnds() {
        val trip = Trip(Ischgl.sample())
        val legs = trip.route.legs
        assertEquals(listOf(PromptKind.START), trip.speaker.said.map { it.kind })
        assertEquals(0, trip.session.ui.snap.current)
        assertTrue(trip.session.ui.simulated)
        val seen = ArrayList<Int>()
        val there = trip.until {
            if (seen.lastOrNull() != it.snap.current) seen.add(it.snap.current)
            it.snap.arrived
        }
        assertEquals("every leg was the current one, in order", legs.indices.toList(), seen)
        assertEquals(0, there.snap.remaining.minutes)
        val kinds = trip.speaker.said.map { it.kind }
        assertEquals(1, kinds.count { it == PromptKind.START })
        assertEquals(1, kinds.count { it == PromptKind.ARRIVED })
        assertEquals(PromptKind.ARRIVED, kinds.last())
        // the end of the last leg is told once per stage (300 m and 50 m before it on a run, once on a lift)
        val lastEnd = trip.speaker.said.filter { it.kind == PromptKind.LAST_LEG_END }.map { it.stage }
        assertTrue(lastEnd.isNotEmpty() && lastEnd == lastEnd.distinct())
        // every leg change was announced before it happened: a prompt names each leg after the first as the next one
        for (i in 1 until legs.size) assertTrue("leg $i was never announced", trip.speaker.said.any { it.second === legs[i] })
        assertTrue(trip.routes.isEmpty())
        assertTrue(trip.published > seen.size)
        // "הגעת" stays for its ten seconds, then guidance is over
        assertTrue(trip.session.tick())
        trip.now += Rules.NAV_ARRIVED_SHOW_MS
        assertFalse(trip.session.tick())
        File("build").mkdirs()
        File("build/nav-session-report.txt").writeText(
            "route ${legs.joinToString(" ") { it.sign.ifEmpty { "?" } }}: ${legs.size} legs, planned ${trip.route.totalMinutes} min, " +
                "skied in ${(trip.now - Rules.NAV_ARRIVED_SHOW_MS - Ischgl.NOW) / 1000} s, prompts ${kinds.size}: ${kinds.joinToString(" ")}\n",
        )
    }

    @Test
    fun aWrongTurnGivesANewRouteFromWhereTheSkierIsAndTellsItOnce() {
        val route = Ischgl.ways().first { r -> r.legs.any { !it.isLift && it.meters >= Rules.NAV_SIM_DETOUR_MIN_LEG_M } }
        val trip = Trip(route, detour = true)
        val off = trip.until { it.snap.notice == GuideNotice.OFF_ROUTE }
        assertEquals(1, trip.routes.size)
        assertSame(trip.routes[0], off.snap.route)
        assertEquals(0, off.snap.current)
        assertFalse(off.snap.blocked)
        // the new route starts where the skier stands, within the distance a place is snapped to a run
        val from = off.snap.route.from
        assertTrue(Math.hypot((from.e - off.snap.meE).toDouble(), (from.n - off.snap.meN).toDouble()) <= Rules.RUN_SNAP_M)
        assertEquals(route.to.e, off.snap.route.to.e, 0f)
        assertEquals(1, trip.speaker.said.count { it.kind == PromptKind.OFF_ROUTE_NEW })
        // the made-up skier follows the new route to the same destination, and nothing more is replanned
        val there = trip.until { it.snap.arrived }
        assertNull(there.snap.notice)
        assertEquals(1, trip.routes.size)
        assertEquals(1, trip.speaker.said.count { it.kind == PromptKind.OFF_ROUTE_NEW })
        assertEquals(1, trip.speaker.said.count { it.kind == PromptKind.ARRIVED })
        File("build/nav-session-report.txt").appendText(
            "wrong turn on ${route.legs.joinToString(" ") { it.sign.ifEmpty { "?" } }}: new route ${off.snap.route.legs.joinToString(" ") { it.sign.ifEmpty { "?" } }}, " +
                "arrived after ${(trip.now - Ischgl.NOW) / 1000} s\n",
        )
    }

    @Test
    fun thePhoneWithoutAHebrewVoiceSaysSoOnceAndAgainOnATap() {
        val trip = Trip(Ischgl.sample())
        assertNull(trip.session.ui.voiceNote)
        // the engine answers a moment after the start: no Hebrew voice
        trip.speaker.mode = VoiceMode.OFF
        trip.speaker.block = VoiceBlock.NO_VOICE
        trip.session.voiceChanged()
        assertEquals(VoiceBlock.NO_VOICE, trip.session.ui.voiceNote)
        assertEquals(VoiceMode.OFF, trip.session.ui.voice)
        trip.session.dismissNote()
        trip.step()
        assertNull("the note does not come back by itself", trip.session.ui.voiceNote)
        trip.session.voiceChanged(showWhy = true)
        assertEquals(VoiceBlock.NO_VOICE, trip.session.ui.voiceNote)
        // a silent phone says why only when the control is tapped, and the note leaves with the reason
        trip.session.dismissNote()
        trip.speaker.block = VoiceBlock.SILENT_PHONE
        trip.session.voiceChanged()
        assertNull(trip.session.ui.voiceNote)
        trip.session.voiceChanged(showWhy = true)
        assertEquals(VoiceBlock.SILENT_PHONE, trip.session.ui.voiceNote)
        trip.speaker.block = null
        trip.speaker.mode = VoiceMode.EARPHONE
        trip.session.voiceChanged()
        assertNull(trip.session.ui.voiceNote)
        assertEquals(VoiceMode.EARPHONE, trip.session.ui.voice)
    }

    @Test
    fun theQuickListsAreSortedByMinutesAndTheSimulationHasAWay() {
        val site = Ischgl.site
        val from = site.target("lift:a1")!!
        val food = QuickLines.of(site, Quick.FOOD, from.end, Level.UP_TO_RED, Ischgl.NOW)
        assertTrue(food.size >= 5)
        assertTrue(food.all { it.target.kind == TargetKind.FOOD && it.target.onMap })
        val minutes = food.filter { it.reachable }.map { it.minutes!! }
        assertEquals(minutes.sorted(), minutes)
        assertTrue("a place with no way comes last", food.dropWhile { it.reachable }.none { it.reachable })
        val lifts = QuickLines.of(site, Quick.LIFT, from.end, Level.UP_TO_RED, Ischgl.NOW)
        assertTrue(lifts.all { it.target.kind == TargetKind.LIFT } && lifts.size <= Rules.NAV_QUICK_SHOWN)
        assertEquals(lifts.mapNotNull { it.minutes }.sorted(), lifts.mapNotNull { it.minutes })
        // the map of Ischgl has no toilets yet: the list is empty and the screen says so
        assertTrue(QuickLines.of(site, Quick.TOILETS, from.end, Level.UP_TO_RED, Ischgl.NOW).isEmpty())
        // without a start the places come as they are, with no minutes
        assertTrue(QuickLines.of(site, Quick.FOOD, null, Level.UP_TO_RED, Ischgl.NOW).all { it.minutes == null && it.reachable })
        assertTrue(QuickLines.of(site, Quick.HOTEL, from.end, Level.UP_TO_RED, Ischgl.NOW).none { it.target.kind == TargetKind.LIFT })

        val way = SimWay.of(site, null, null, Level.UP_TO_RED, Ischgl.NOW)
        assertNotNull(way.route)
        assertTrue(way.route!!.legs.size >= 3)
        assertEquals(TargetKind.LIFT, way.from!!.kind)
        assertEquals(TargetKind.FOOD, way.to!!.kind)
        val chosen = SimWay.of(site, from, food.first().target, Level.UP_TO_RED, Ischgl.NOW)
        assertSame(food.first().target, chosen.to)
        assertEquals(food.first().minutes, chosen.route!!.totalMinutes)
        File("build/nav-quick-report.txt").writeText(
            "food ${food.size} (nearest ${food.first().target.title} ${food.first().minutes} min), lifts ${lifts.size}, " +
                "simulated way ${way.from!!.title} -> ${way.to!!.title}: ${way.route!!.legs.size} legs, ${way.route!!.totalMinutes} min\n",
        )
    }

    @Test
    fun swappingFromMyPositionMakesThePlaceIStandAtTheDestination() {
        val site = Ischgl.site
        val model = NavModel()
        model.use(site, Ischgl.NOW)
        val food = site.targets.first { it.kind == TargetKind.FOOD && it.onMap }
        model.pickTo(food, Quick.FOOD)
        assertEquals(Quick.FOOD, model.quick)
        val here = NavTarget("here", TargetKind.OTHER, "כאן", null, site.target("lift:a1")!!.end, true)
        model.swap(here)
        assertSame(food, model.from)
        assertSame(here, model.to)
        assertNull("the marked chip goes with the destination it marked", model.quick)
        model.swap()
        assertSame(here, model.from)
        assertSame(food, model.to)
        // a destination picked from the full list marks no chip
        model.pickTo(food)
        assertNull(model.quick)
    }

    @Test
    fun guidanceToAFriendFollowsThemWhenTheyMoveFarAndArrivesWhereTheyAreNow() {
        val site = Ischgl.site
        val start = site.target("lift:a1")!!.end
        val huts = site.targets.filter { it.onMap && it.kind == TargetKind.FOOD }
        // Dana stands at the first restaurant
        val dana = NavEnd("Dana", "Dana", huts[0].end.e, huts[0].end.n)
        // a second restaurant more than 200 m from the first, that a way leads to
        val other = huts.first { app.skiin.core.nav.SiteNet.dist(it.end.e, it.end.n, dana.e, dana.n) > 600f }
        val route = site.planner.plan(start, dana, Level.ANY, Ischgl.NOW).options.first().route
        var now = Ischgl.NOW
        val speaker = FakeSpeaker()
        val routes = ArrayList<NavRoute>()
        val session = GuideSession(
            NavGuide(site.planner, route, Level.ANY, OptionKind.EASIEST, toFriend = true), { now }, speaker, onRoute = { routes.add(it) },
        )
        session.start()
        // a few metres: nothing changes
        now += 5_000
        session.onFriend(dana.e + 20f, dana.n)
        assertTrue(routes.isEmpty())
        assertNull(session.ui.snap.notice)
        // she went to the other restaurant: a new route there, shown and not said
        now += 5_000
        session.onFriend(other.end.e, other.end.n)
        assertEquals(1, routes.size)
        assertEquals(GuideNotice.DEST_MOVED, session.ui.snap.notice)
        assertEquals(other.end.e, session.ui.snap.route.to.e, 0.01f)
        assertEquals("Dana", session.ui.snap.route.to.nameHe)
        assertEquals(listOf(PromptKind.START), speaker.said.map { it.kind })
        // standing 20 m from her is arriving, wherever the route is
        now += 5_000
        session.onFix(GuideFix(now, other.end.e + 20f, other.end.n, 5f))
        assertTrue(session.ui.snap.arrived)
        assertEquals(PromptKind.ARRIVED, speaker.said.last().kind)
    }

    @Test
    fun theFriendWhoComesToWhereIStandIsSaidAsAnArrival() {
        val site = Ischgl.site
        val start = site.target("lift:a1")!!.end
        val hut = site.targets.first { it.onMap && it.kind == TargetKind.FOOD }
        val route = site.planner.plan(start, NavEnd("Dana", "Dana", hut.end.e, hut.end.n), Level.ANY, Ischgl.NOW).options.first().route
        var now = Ischgl.NOW
        val speaker = FakeSpeaker()
        val session = GuideSession(NavGuide(site.planner, route, Level.ANY, OptionKind.EASIEST, toFriend = true), { now }, speaker)
        session.start()
        now += 1_000
        session.onFix(GuideFix(now, start.e, start.n, 5f))
        assertFalse(session.ui.snap.arrived)
        // I wait at the lift and no position of mine comes; she skis down to 25 m from me
        now += 3_000
        session.onFriend(start.e, start.n + 25f)
        assertTrue(session.ui.snap.arrived)
        assertEquals(PromptKind.ARRIVED, speaker.said.last().kind)
        assertEquals(1, speaker.said.count { it.kind == PromptKind.ARRIVED })
    }
}

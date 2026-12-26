package app.skiin.core.sites

import app.skiin.core.Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** The recording's state machine on made-up journeys (spec 10, rule 6). */
class RecMachineTest {
    private val cat = Places.catalog
    private val machine = RecMachine(cat)
    private val min = 60_000L

    /** A journey: remembers the state and the clock, and what each step reported. */
    private inner class Trip(var mem: RecMem = RecMem(), var now: Long = 1_800_000_000_000L, var cfg: RecCfg = RecCfg()) {
        val notes = ArrayList<RecNote>()

        fun send(e: RecEvent, afterMin: Int = 0): Trip {
            now += afterMin * min
            val s = machine.step(mem, e, now, cfg)
            mem = s.mem
            notes.addAll(s.notes)
            return this
        }

        fun at(p: Pair<Double, Double>, afterMin: Int = 0, acc: Float = 10f, open: Boolean = false, speed: Float? = null) =
            send(RecEvent.Position(p.first, p.second, acc, speed, open, usable = acc <= Rules.USABLE_ACCURACY_M), afterMin)

        val mode get() = mem.mode
    }

    private val ischgl = Places.ischgl
    private val centre = ischgl.lat to ischgl.lon
    private val beyond = Places.eastOf(ischgl, 101.0)

    private fun recordingAtIschgl() = Trip().at(Places.village).send(RecEvent.Opened)

    @Test
    fun drivingToIschglArrivingSkiingLeavingAndComingBack() {
        val t = Trip()
        assertEquals(RecMode.Sleeping, t.at(Places.ocean).mode)
        assertEquals(RecMode.Checking, t.at(Places.landeck, 360).mode)
        assertEquals("", t.mem.anchor)
        assertTrue(t.notes.isEmpty())

        assertEquals(RecMode.Waiting, t.at(Places.village, 15).mode)
        assertEquals(listOf<RecNote>(RecNote.Arrived(Places.ISCHGL)), t.notes)
        assertEquals(Places.ISCHGL, t.mem.anchor)
        // more checks at the site do not announce the arrival again
        assertEquals(RecMode.Waiting, t.at(Places.village, 15).mode)
        assertEquals(1, t.notes.size)

        assertEquals(RecMode.Recording, t.send(RecEvent.Opened, 5).mode)
        assertEquals(RecMode.Recording, t.at(centre, 30).mode)
        // the hotel down the valley is outside the area and inside the range: it goes on recording
        assertEquals(RecMode.Recording, t.at(Places.landeck, 300).mode)
        assertEquals(0L, t.mem.outsideSinceMs)

        // 101 km away: nothing for ten minutes, then it stops itself
        assertEquals(RecMode.Recording, t.at(beyond, 120).mode)
        assertEquals(RecMode.Recording, t.at(beyond, 9).mode)
        assertEquals(1, t.notes.size)
        t.at(beyond, 1)
        assertEquals(RecNote.Ended(Places.ISCHGL), t.notes.last())
        assertFalse(t.mem.recording)
        assertEquals("", t.mem.anchor)

        // back: a new stay, a new arrival, and one opening starts it
        assertEquals(RecMode.Waiting, t.at(Places.village, 600).mode)
        assertEquals(RecNote.Arrived(Places.ISCHGL), t.notes.last())
        assertEquals(RecMode.Recording, t.send(RecEvent.Opened).mode)
    }

    @Test
    fun oneJumpOutsideTheRangeDoesNotStopASkiDay() {
        val t = recordingAtIschgl()
        t.at(beyond, 10)
        assertTrue(t.mem.outsideSinceMs > 0)
        t.at(centre, 9)
        assertEquals(0L, t.mem.outsideSinceMs)
        t.at(beyond, 9)
        assertEquals(RecMode.Recording, t.at(beyond, 9).mode)
        assertTrue(t.notes.none { it is RecNote.Ended })
    }

    @Test
    fun farFromEverySiteItEndsAsleep() {
        val t = recordingAtIschgl()
        t.at(Places.ocean, 600)
        assertEquals(RecMode.Sleeping, t.at(Places.ocean, 10).mode)
        assertEquals(RecNote.Ended(Places.ISCHGL), t.notes.last())
        // and asleep nothing changes, whatever comes
        assertEquals(RecMode.Sleeping, t.at(Places.ocean, 360).mode)
        assertEquals(RecMode.Sleeping, t.send(RecEvent.Opened).mode)
        assertEquals(RecMode.Sleeping, t.send(RecEvent.Resume).mode)
        assertEquals(RecMode.Sleeping, t.send(RecEvent.Stop).mode)
    }

    @Test
    fun twoResortsNearEachOtherMoveTheAnchorWithoutAnotherOpening() {
        val other = cat.nearest(ischgl.lat, ischgl.lon, 12).first { it.id != Places.ISCHGL && cat.siteAt(it.lat, it.lon)?.id == it.id }
        assertTrue(other.centreDistM(ischgl.lat, ischgl.lon) < 40_000)
        val t = recordingAtIschgl()
        t.at(other.lat to other.lon, 60)
        assertEquals(RecMode.Recording, t.mode)
        assertEquals(other.id, t.mem.anchor)
        assertEquals(RecNote.AnchorMoved(other.id), t.notes.last())
        // the range is now measured from the new anchor: 101 km from Ischgl on the far side is still inside it
        fun empty(p: Pair<Double, Double>) = cat.siteAt(p.first, p.second) == null
        val side = if (other.lon > ischgl.lon) 1.0 else -1.0
        val away = (101..106).map { Places.eastOf(ischgl, side * it) }.first { empty(it) && other.inRange(it.first, it.second) }
        t.at(away, 60)
        assertEquals(RecMode.Recording, t.at(away, 30).mode)
        assertEquals(other.id, t.mem.anchor)
        assertEquals(0L, t.mem.outsideSinceMs)
        // and 101 km from the new anchor it ends
        val gone = (101..120).map { Places.eastOf(other, it.toDouble()) }.first { empty(it) }
        t.at(gone, 60)
        t.at(gone, 10)
        assertEquals(RecNote.Ended(other.id), t.notes.last())
    }

    @Test
    fun aRestartedPhoneComesBackToTheStateItWasIn() {
        val t = recordingAtIschgl().at(centre, 30)
        val saved = t.mem.encode()
        assertFalse("no position in what is saved", saved.contains("46.9") || saved.contains("47.0") || saved.contains("10.3"))
        val back = Trip(RecMem.decode(saved), t.now + 3 * min)
        assertEquals(t.mem, back.mem)
        assertEquals(RecMode.Recording, back.send(RecEvent.Tick).mode)
        assertEquals(Places.ISCHGL, back.mem.anchor)
        assertEquals(Places.ISCHGL, back.mem.siteNow(back.now))
        // every other state comes back the same way
        for (mode in RecMode.entries) {
            val m = RecMem(mode = mode, anchor = if (mode == RecMode.Sleeping || mode == RecMode.Checking) "" else Places.ISCHGL, stoppedMs = 5, reminded = true)
            assertEquals(m, RecMem.decode(m.encode()))
        }
        assertEquals(RecMem(), RecMem.decode(null))
        assertEquals(RecMem(), RecMem.decode("rubbish"))
        assertEquals(RecMem(), RecMem.decode("1|Nowhere||0|0|0|0||0||0"))
    }

    @Test
    fun aStopByHandLastsUntilContinueOrTheEndOfTheStay() {
        val t = recordingAtIschgl()
        assertEquals(RecMode.Stopped, t.send(RecEvent.Stop, 60).mode)
        assertEquals(t.now, t.mem.stoppedMs)
        // nothing starts it again: not a check at the site, not opening the app, not a restart
        assertEquals(RecMode.Stopped, t.at(centre, 15).mode)
        assertEquals(RecMode.Stopped, t.send(RecEvent.Opened).mode)
        assertEquals(RecMode.Stopped, Trip(RecMem.decode(t.mem.encode()), t.now).send(RecEvent.Tick).mode)
        assertEquals(RecMode.Stopped, t.at(Places.landeck, 15).mode)
        assertEquals(RecMode.Recording, t.send(RecEvent.Resume).mode)
        assertEquals(0L, t.mem.stoppedMs)

        // stopped, then out of the range: the stay and the stop end together, at the first check
        t.send(RecEvent.Stop)
        assertEquals(RecMode.Checking, t.at(beyond, 15).mode)
        assertEquals(RecNote.Left(Places.ISCHGL), t.notes.last())
        assertEquals(0L, t.mem.stoppedMs)
        assertEquals(RecMode.Waiting, t.at(Places.village, 600).mode)
        assertEquals(RecMode.Recording, t.send(RecEvent.Opened).mode)
    }

    @Test
    fun waitingForTheAppEndsWhenThePhoneLeavesTheRange() {
        val t = Trip().at(Places.village)
        assertEquals(RecMode.Waiting, t.at(Places.landeck, 15).mode)
        assertEquals(RecMode.Sleeping, t.at(Places.ocean, 600).mode)
        assertEquals("", t.mem.anchor)
        assertEquals(RecMode.Sleeping, t.send(RecEvent.Opened).mode)
    }

    @Test
    fun arrivingWithTheAppOpenStartsAtOnce() {
        assertEquals(RecMode.Recording, Trip().at(Places.village, open = true).mode)
        // and waiting, the next check with the app open starts it too
        assertEquals(RecMode.Recording, Trip().at(Places.village).at(Places.village, 1, open = true).mode)
        // the other owner choice: start at the arrival itself
        assertEquals(RecMode.Recording, Trip(cfg = RecCfg(needsOpen = false)).at(Places.village).mode)
    }

    @Test
    fun aVaguePositionTellsTheRangeAndNeverASite() {
        val t = Trip()
        assertEquals(RecMode.Checking, t.at(Places.village, acc = 3_000f).mode)
        assertEquals("", t.mem.hereSite)
        // too vague even for the range: as if it never came
        assertEquals(RecMode.Sleeping, Trip().at(Places.village, acc = Rules.CHECK_RANGE_ACCURACY_M + 1).mode)
        // a plane over the site is in the range and not at the site
        assertEquals(RecMode.Checking, Trip().at(Places.village, speed = 230f).mode)
        assertEquals(RecMode.Waiting, Trip().at(Places.village, speed = 30f).mode)
        // a cell tower far outside the area does not take a recording skier out of the site
        val r = recordingAtIschgl()
        r.at(Places.landeck, 5, acc = 3_000f)
        assertEquals(Places.ISCHGL, r.mem.siteNow(r.now))
        // nor does a position that is fairly good and not usable, which before the recording was enough to arrive
        r.at(Places.landeck, 5, acc = 100f)
        assertEquals(Places.ISCHGL, r.mem.siteNow(r.now))
        assertEquals(RecMode.Waiting, Trip().at(Places.village, acc = 100f).mode)
    }

    @Test
    fun atTheSiteIsBelievedTenMinutesAndAsLongAsItRecords() {
        val t = Trip().at(Places.village)
        assertEquals(Places.ISCHGL, t.mem.siteNow(t.now + 10 * min))
        assertEquals("", t.mem.siteNow(t.now + 11 * min))
        assertEquals(Places.ISCHGL, t.mem.lastSite)
        t.send(RecEvent.Opened)
        assertEquals(Places.ISCHGL, t.mem.siteNow(t.now + 300 * min))
        // a good position outside the area says so at once
        t.at(Places.landeck, 20)
        assertEquals("", t.mem.siteNow(t.now))
        assertEquals(Places.ISCHGL, t.mem.lastSite)
    }

    @Test
    fun withoutPermissionOrLocationItIsBlockedAndComesBackByItself() {
        val t = recordingAtIschgl()
        t.cfg = RecCfg(canRecord = false)
        assertEquals(RecMode.Blocked, t.send(RecEvent.Tick).mode)
        t.cfg = RecCfg()
        assertEquals(RecMode.Recording, t.send(RecEvent.Tick).mode)
        // opening the app at the site without the permission is blocked too, and a stop by hand still works
        val w = Trip(cfg = RecCfg(canRecord = false)).at(Places.village).send(RecEvent.Opened)
        assertEquals(RecMode.Blocked, w.mode)
        assertEquals(RecMode.Stopped, w.send(RecEvent.Stop).mode)
    }

    @Test
    fun fullSamplingRecordsEverywhereUntilItIsSwitchedOff() {
        val t = Trip(cfg = RecCfg(fullSampling = true))
        assertEquals(RecMode.Recording, t.at(Places.ocean).mode)
        assertEquals("", t.mem.anchor)
        assertEquals(RecMode.Stopped, t.send(RecEvent.Stop).mode)
        assertEquals(RecMode.Recording, t.send(RecEvent.Resume).mode)
        t.at(Places.ocean, 30)
        assertEquals(RecMode.Recording, t.mode)
        // off: nothing records far away any more
        t.cfg = RecCfg()
        assertEquals(RecMode.Checking, t.send(RecEvent.Tick).mode)
        assertEquals(RecMode.Sleeping, t.at(Places.ocean, 1).mode)
        // on at a site: the anchor is kept, and it does not stop itself outside the range
        val s = Trip(cfg = RecCfg(fullSampling = true)).at(Places.village)
        assertEquals(Places.ISCHGL, s.mem.anchor)
        s.at(beyond, 60)
        assertEquals(RecMode.Recording, s.at(beyond, 60).mode)
        s.cfg = RecCfg()
        s.at(beyond, 1)
        assertEquals(RecNote.Ended(Places.ISCHGL), s.notes.last())
    }

    @Test
    fun checksAreSixHoursApartFarAwayAndFifteenMinutesInside() {
        assertEquals(6 * 60 * min, RecMachine.checkEveryMs(RecMode.Sleeping))
        for (m in RecMode.entries) if (m != RecMode.Sleeping) assertEquals(15 * min, RecMachine.checkEveryMs(m))
        val far = RecMem(lastCheckMs = 1000)
        assertFalse(RecMachine.checkOnOpen(far, 1000 + 29 * min))
        assertTrue(RecMachine.checkOnOpen(far, 1000 + 30 * min))
        val near = far.copy(mode = RecMode.Checking)
        assertFalse(RecMachine.checkOnOpen(near, 1000 + 59_000))
        assertTrue(RecMachine.checkOnOpen(near, 1000 + min))
        assertFalse(RecMachine.checkOnOpen(far.copy(mode = RecMode.Recording), 1000 + 600 * min))
        // a check without a position still counts as a check
        assertEquals(7L, machine.step(RecMem(), RecEvent.NoPosition, 7).mem.lastCheckMs)
    }

    @Test
    fun quietHoursAndTheReminderFollowTheClock() {
        val zone = ZoneId.of("Europe/Vienna")
        fun ms(h: Int, m: Int, day: Int = 16) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, zone).toInstant().toEpochMilli()
        assertTrue(RecClock.quiet(ms(22, 0), zone))
        assertTrue(RecClock.quiet(ms(6, 59), zone))
        assertFalse(RecClock.quiet(ms(7, 0), zone))
        assertFalse(RecClock.quiet(ms(21, 59), zone))
        assertEquals(ms(7, 0, 17), RecClock.quietEndMs(ms(23, 0), zone))
        assertEquals(ms(7, 0), RecClock.quietEndMs(ms(3, 0), zone))
        // stopped in the afternoon: reminded at 08:00 the next morning
        assertEquals(ms(8, 0, 17), RecClock.reminderMs(ms(15, 30), zone))
        assertEquals(ms(8, 0, 17), RecClock.reminderMs(ms(8, 0), zone))
        assertEquals(ms(8, 0), RecClock.reminderMs(ms(1, 0), zone))
        // the hour was missed with the phone off: late in the day it is shown at once, at night it waits for 08:00
        assertEquals(ms(8, 0, 17), RecClock.reminderDueMs(ms(15, 30), ms(7, 30, 17), zone))
        assertEquals(ms(8, 0, 17), RecClock.reminderDueMs(ms(15, 30), ms(12, 0, 17), zone))
        assertEquals(ms(8, 0, 18), RecClock.reminderDueMs(ms(15, 30), ms(23, 0, 17), zone))
        assertEquals(ms(8, 0, 18), RecClock.reminderDueMs(ms(15, 30), ms(2, 0, 18), zone))
    }
}

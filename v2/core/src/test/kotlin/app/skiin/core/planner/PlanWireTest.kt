package app.skiin.core.planner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * The saved plans and the server (spec 07: "בשמירה, התוכנית עצמה לגיבוי", "השמירה מסתנכרנת כשהקליטה חוזרת"): the body
 * of a plan, its way back to a phone, the merge with the shelf and the queue. Made-up names and prices.
 */
class PlanWireTest {
    private val d15 = LocalDate.of(2026, 12, 15)
    private val trip = Trip(site = "3e67d6a45d39", from = d15, to = d15.plusDays(1), skiDays = 2, adults = 2, children = 1, level = Level.BEGINNER)

    private fun item(id: String, kind: ItemKind, name: String, price: Int?, rating: Int? = null) =
        CommunityItem(id, kind, name, "", price, rating, null, null, "", false)

    private val page = CommunityPage(
        "3e67d6a45d39", "EUR", "rev7", 0, PassPrice(60, 30, "2026"),
        listOf(item("f1", ItemKind.FOOD, "Hut \"A\"", 20, 5), item("r1", ItemKind.RENT, "Ski Shop", 25)),
    )

    private fun body(): String {
        val plan = PlanBuilder.build(trip, page, emptyList(), null)
        return PlanWire.body(trip, plan.days, plan.gear, Budget.of(plan, trip), "Testberg", "Austria", page.currency, 1_798_275_600_000L, page.rev)
    }

    @Test
    fun theBodyHoldsEveryFieldThePageShows() {
        // the same text is the fixture of v2/server/tests/test_plan_wire.py, which renders the page from it
        assertEquals(
            """{"v":1,"site":"3e67d6a45d39","from":"2026-12-15","to":"2026-12-16","days":2,"adults":2,"children":1,""" +
                """"level":"beginner","saved":1798275600000,"rev":"rev7","site_name":"Testberg","country":"Austria",""" +
                """"cards":[{"date":"2026-12-15","lunch":"Hut \"A\""},{"date":"2026-12-16","lunch":"Hut \"A\""}],""" +
                """"gear":{"shop":"Ski Shop","price":25},""" +
                """"budget":{"pass":300,"rent":150,"food":120,"total":570,"partial":false,"currency":"EUR"}}""",
            body(),
        )
    }

    @Test
    fun whatNobodyKnowsIsLeftOutAndNoPositionIsSent() {
        val empty = CommunityPage.empty("3e67d6a45d39")
        val plan = PlanBuilder.build(trip, empty, emptyList(), null)
        val b = PlanWire.body(trip, plan.days, plan.gear, Budget.of(plan, trip), "", "", null, 5L, "")
        // the second fixture of v2/server/tests/test_plan_wire.py
        assertEquals(
            """{"v":1,"site":"3e67d6a45d39","from":"2026-12-15","to":"2026-12-16","days":2,"adults":2,"children":1,""" +
                """"level":"beginner","saved":5,"cards":[{"date":"2026-12-15"},{"date":"2026-12-16"}],"budget":{"partial":false}}""",
            b,
        )
        // no shop, no price, no name: the page says "אין מחיר עדיין" and "כל ההר" by itself
        assertFalse(b.contains("\"gear\""))
        assertFalse(b.contains("\"pass\""))
        assertFalse(b.contains("\"total\""))
        assertFalse(b.contains("\"currency\""))
        assertFalse(b.contains("\"site_name\""))
        assertTrue(b.contains("\"budget\":{\"partial\":false}"))
        assertTrue(b.contains("\"cards\":[{\"date\":\"2026-12-15\"},{\"date\":\"2026-12-16\"}]"))
        for (b2 in listOf(b, body())) {
            assertFalse(b2.contains("\"lat\""))
            assertFalse(b2.contains("\"lon\""))
        }
    }

    @Test
    fun aLongNameIsCutToWhatThePageShows() {
        val long = "x".repeat(200)
        val b = PlanWire.body(trip, emptyList(), null, null, long, long, null, 5L, "")
        assertTrue(b.contains("\"site_name\":\"" + "x".repeat(PlanWire.TEXT_MAX) + "\""))
        assertTrue(b.contains("\"country\":\"" + "x".repeat(PlanWire.TEXT_MAX) + "\""))
    }

    @Test
    fun thePlanComesBackAsItWasSaved() {
        val text = body()
        val back = PlanWire.read("3e67d6a45d39_2026-12-15", text, serverMs = 99L)!!
        assertEquals(trip, back.trip)
        assertEquals(1_798_275_600_000L, back.savedMs)
        assertEquals("rev7", back.rev)
        assertEquals(text, back.body)
        // and through the phone's file, cards and all
        assertEquals(back, PlanText.read(PlanText.write(back)))
        // a plan saved without its cards is sent as what the user set, and comes back the same
        val bare = PlanWire.read("3e67d6a45d39_2026-12-15", PlanWire.bare(SavedPlan(trip, 7L, "")), 99L)!!
        assertEquals(trip, bare.trip)
        assertEquals(7L, bare.savedMs)
    }

    @Test
    fun aPlanOfTheServerThatIsNotOursIsNotRead() {
        val text = body()
        assertNull(PlanWire.read("other_2026-12-15", text, 1L))                       // not the key the phone keeps it under
        assertNull(PlanWire.read("3e67d6a45d39_2026-12-15", "[1,2]", 1L))
        assertNull(PlanWire.read("3e67d6a45d39_2026-12-15", "not json", 1L))
        assertNull(PlanWire.read("x", "{}", 1L))                                      // no site and no day: no key
        // values outside the rules come back inside them, as from a file
        val wild = PlanWire.read("s_2026-12-15", """{"site":"s","from":"2026-12-15","to":"2027-12-15","days":400,"adults":99,"level":"x"}""", 42L)!!
        assertEquals(PlannerRules.MAX_RANGE_DAYS, wild.trip.rangeDays)
        assertEquals(PlannerRules.MAX_RANGE_DAYS, wild.trip.skiDays)
        assertEquals(PlannerRules.ADULTS_MAX, wild.trip.adults)
        assertEquals(Level.DEFAULT, wild.trip.level)
        assertEquals(42L, wild.savedMs)                                               // no "saved": the server's time
        // a value with a line break cannot add a line to the plan
        assertNull(PlanWire.read("s_2026-12-15", """{"site":"s\nfrom=2026-12-15"}""", 1L))
    }

    @Test
    fun onlyAKeyTheServerTakesIsSent() {
        assertEquals("3e67d6a45d39_2026-12-15", PlanWire.id(trip))
        assertNull(PlanWire.id(trip.copy(site = "a/b")))
        assertNull(PlanWire.id(trip.copy(site = "x".repeat(60))))
        assertNull(PlanWire.id(Trip(site = "s")))
    }

    private fun plan(site: String, saved: Long, body: String = "") = SavedPlan(Trip(site = site, from = d15), saved, "", body)
    private fun key(site: String) = "${site}_$d15"

    @Test
    fun aNewPhoneGetsThePlansOfTheAccount() {
        val m = PlanMerge.merge(emptyList(), listOf(plan("a", 10), plan("b", 20)))
        assertEquals(listOf(key("b"), key("a")), m.shelf.map { it.trip.saveKey })
        assertTrue(m.put.isEmpty())
        assertTrue(m.delete.isEmpty())
    }

    @Test
    fun aNewerLocalPlanIsNotOverwritten() {
        val mine = plan("a", 30, "mine")
        val m = PlanMerge.merge(listOf(mine, plan("c", 5)), listOf(plan("a", 10, "theirs"), plan("b", 20)))
        assertTrue(m.shelf.any { it === mine })
        assertEquals(listOf(key("a"), key("b"), key("c")), m.shelf.map { it.trip.saveKey })
        // my newer save and the plan the server never had are sent; nothing is deleted
        assertEquals(listOf(key("a"), key("c")), m.put)
        assertTrue(m.delete.isEmpty())
        // the other way: the server's later save replaces the phone's
        val older = PlanMerge.merge(listOf(plan("a", 10, "mine")), listOf(plan("a", 30, "theirs")))
        assertEquals("theirs", older.shelf.single().body)
        assertTrue(older.put.isEmpty())
        // the same save on both: nothing moves, and a file without cards takes the server's cards
        val same = PlanMerge.merge(listOf(plan("a", 10)), listOf(plan("a", 10, "cards")))
        assertEquals("cards", same.shelf.single().body)
        assertTrue(same.put.isEmpty())
    }

    @Test
    fun moreThanTenKeepTheTenSavedLast() {
        val local = (1..6).map { plan("l$it", 100L + it) }
        val server = (1..6).map { plan("s$it", 10L * it) }          // s1..s6 at 10..60: all older than the local ones
        val m = PlanMerge.merge(local, server)
        assertEquals(PlannerRules.SAVED_MAX, m.shelf.size)
        assertEquals(listOf(key("s1"), key("s2")), m.delete)        // the two oldest leave the server
        assertEquals(local.map { it.trip.saveKey }.toSet(), m.put.toSet())
    }

    @Test
    fun aPlanWhoseDeletionWaitsDoesNotComeBack() {
        val m = PlanMerge.merge(emptyList(), listOf(plan("a", 10), plan("b", 20)), deleting = setOf(key("a")))
        assertEquals(listOf(key("b")), m.shelf.map { it.trip.saveKey })
        assertTrue(m.delete.isEmpty())                               // its deletion is in the queue already
    }

    @Test
    fun theQueueKeepsOneOpAPlanAndSendsDeletionsFirst() {
        var q = PlanOps.add(emptyList(), OpKind.PUT, "a_2026-12-15")
        q = PlanOps.add(q, OpKind.PUT, "b_2026-12-15")
        q = PlanOps.add(q, OpKind.DELETE, "c_2026-12-15")
        q = PlanOps.add(q, OpKind.PUT, "a_2026-12-15")               // saved again: one op, the later one
        assertEquals(3, q.size)
        assertEquals(listOf("c_2026-12-15", "b_2026-12-15", "a_2026-12-15"), PlanOps.order(q).map { it.id })
        assertEquals(setOf("c_2026-12-15"), PlanOps.deleting(q))
        // a plan deleted and then saved again is sent, not deleted
        q = PlanOps.add(q, OpKind.PUT, "c_2026-12-15")
        assertTrue(PlanOps.deleting(q).isEmpty())
        // a key the server would refuse never waits
        assertEquals(q, PlanOps.add(q, OpKind.PUT, "a b"))
        assertEquals(q, PlanOps.parse(PlanOps.text(q)))
        assertTrue(PlanOps.parse("put\nzap a 1\nput a x\nput a/b 1\n").isEmpty())
    }

    @Test
    fun anOpSavedAgainWhileItWasSentStays() {
        val q = PlanOps.add(emptyList(), OpKind.PUT, "a_2026-12-15")
        val sent = q.single()
        val again = PlanOps.add(q, OpKind.PUT, "a_2026-12-15")
        assertNotNull(PlanOps.done(again, sent).singleOrNull())      // the later save still waits
        assertTrue(PlanOps.done(q, sent).isEmpty())
    }

    @Test
    fun whatAFailureMeansForTheQueue() {
        assertEquals(OpStep.STOP, PlanOps.after(0, "offline"))       // "השמירה מסתנכרנת כשהקליטה חוזרת"
        assertEquals(OpStep.STOP, PlanOps.after(401, "moved"))
        assertEquals(OpStep.STOP, PlanOps.after(429, "slow_down"))
        assertEquals(OpStep.STOP, PlanOps.after(503, "http_503"))
        assertEquals(OpStep.DROP, PlanOps.after(400, "bad_plan"))
        assertEquals(OpStep.DROP, PlanOps.after(413, "plan_too_big"))
        assertEquals(OpStep.FULL, PlanOps.after(409, "plans_full"))
    }

    private fun step(
        by: PassBy, account: String?, owner: String?, waiting: Boolean = true, consent: Boolean = false,
        onboardDone: Boolean = true, parked: Boolean = false, stopped: Boolean = false,
    ) = PlanPass.step(by, account, owner, waiting, consent, onboardDone, parked, stopped)

    @Test
    fun aSaveWithoutAnAccountIsSentLaterByTheOpenApp() {
        // the tap itself makes the account
        assertEquals(PassStep.SEND, step(PassBy.TAP, account = null, owner = null))
        // no reception then: the open app sends it later, by the consent of that tap
        assertEquals(PassStep.SEND, step(PassBy.SCREEN, account = null, owner = null, consent = true))
        // without such a save nothing makes an account, and the job never does
        assertEquals(PassStep.NOTHING, step(PassBy.SCREEN, account = null, owner = null, consent = false))
        assertEquals(PassStep.NOTHING, step(PassBy.JOB, account = null, owner = null, consent = true))
        // not before the first run ended, not on a parked phone, not with an empty queue
        assertEquals(PassStep.NOTHING, step(PassBy.SCREEN, account = null, owner = null, consent = true, onboardDone = false))
        assertEquals(PassStep.NOTHING, step(PassBy.SCREEN, account = null, owner = null, consent = true, parked = true))
        assertEquals(PassStep.NOTHING, step(PassBy.TAP, account = null, owner = null, parked = true))
        assertEquals(PassStep.NOTHING, step(PassBy.SCREEN, account = null, owner = null, waiting = false, consent = true))
        // a queue of an account that left the phone makes no new account by itself
        assertEquals(PassStep.NOTHING, step(PassBy.SCREEN, account = null, owner = "a1", consent = true))
    }

    @Test
    fun aQueueOfAnotherAccountIsNotSentBeforeTheMerge() {
        // written without an account, or under another one, and the phone got an account meanwhile
        assertEquals(PassStep.ADOPT, step(PassBy.SCREEN, account = "a2", owner = null))
        assertEquals(PassStep.ADOPT, step(PassBy.JOB, account = "a2", owner = "a1"))
        assertEquals(PassStep.ADOPT, step(PassBy.TAP, account = "a2", owner = "a1"))
        // its own queue goes as it is; an empty queue has nothing of anybody
        assertEquals(PassStep.SEND, step(PassBy.JOB, account = "a2", owner = "a2"))
        assertEquals(PassStep.SEND, step(PassBy.SCREEN, account = "a2", owner = "a1", waiting = false))
        assertEquals(PassStep.NOTHING, step(PassBy.JOB, account = "a2", owner = "a2", onboardDone = false))
        assertEquals(PassStep.NOTHING, step(PassBy.JOB, account = "a2", owner = "a2", parked = true))
    }

    @Test
    fun nothingGoesWhileEverythingIsDeleted() {
        for (by in PassBy.entries) {
            assertEquals(PassStep.NOTHING, step(by, account = "a1", owner = "a1", stopped = true))
            assertEquals(PassStep.NOTHING, step(by, account = null, owner = null, consent = true, stopped = true))
        }
        // a pass goes on only for the account it started with
        assertTrue(PlanPass.goesOn(start = "a1", now = "a1", stopped = false))
        assertFalse(PlanPass.goesOn(start = "a1", now = null, stopped = false))      // detached by "מחק הכול"
        assertFalse(PlanPass.goesOn(start = "a1", now = "a2", stopped = false))      // another account took its place
        assertFalse(PlanPass.goesOn(start = "a1", now = "a1", stopped = true))
        // only the first call of a pass without an account may make one
        assertTrue(PlanPass.goesOn(start = null, now = null, stopped = false))
        assertFalse(PlanPass.goesOn(start = null, now = "a2", stopped = false))
    }

    @Test
    fun aPlanThatIsLeftIsTriedAgainAlsoWhenAnItemWaitsForAName() {
        // the items wait for a display name (no retry of theirs) and a plan did not go: the job comes back
        assertTrue(PlanPass.jobRetries(plansLeft = true, itemsRetry = false))
        assertTrue(PlanPass.jobRetries(plansLeft = false, itemsRetry = true))
        assertFalse(PlanPass.jobRetries(plansLeft = false, itemsRetry = false))
    }

    @Test
    fun theMarkOfBroughtPlansEndsWhenTheAccountLeaves() {
        assertTrue(PlanPass.markHolds("a1", "a1"))
        assertFalse(PlanPass.markHolds("a1", "a2"))
        assertFalse(PlanPass.markHolds(null, "a1"))
        assertFalse(PlanPass.markHolds("a1", null))                  // moved away: it comes back with a pull
    }
}

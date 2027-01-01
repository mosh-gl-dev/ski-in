package app.skiin.core.planner

import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Lift
import app.skiin.core.sitedoc.Line
import app.skiin.core.sitedoc.Place
import app.skiin.core.sitedoc.Run
import app.skiin.core.sitedoc.SiteDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Spec 07, "תכנון טיול", its acceptance tests on the rules. Synthetic site, made-up names and prices. */
class PlannerTest {
    private val today = LocalDate.of(2026, 12, 1)
    private val d15 = LocalDate.of(2026, 12, 15)
    private val d17 = LocalDate.of(2026, 12, 17)

    @Test
    fun threeDaysGiveThreeSkiDays() {
        // "בחירת 15.12.2026 עד 17.12.2026 מציגה 'מתוך 3 ימים בתאריכים', 3 ימי גלישה"
        val t = Trip(site = "s").withFrom(d15, today).withTo(d17, today)
        assertEquals(3, t.rangeDays)
        assertEquals(3, t.skiDays)
        assertTrue(t.ready)
        assertEquals(listOf(d15, d15.plusDays(1), d17), t.skiDates())
    }

    @Test
    fun datesStayInsideTheRules() {
        val t = Trip().withFrom(LocalDate.of(2026, 11, 20), today)
        assertEquals(today, t.from)                                   // "'מתאריך' לא לפני היום"
        val back = Trip().withFrom(d15, today).withTo(LocalDate.of(2026, 12, 10), today)
        assertEquals(d15, back.to)                                    // "'עד תאריך' לא לפני 'מתאריך'"
        val long = Trip().withFrom(d15, today).withTo(d15.plusDays(40), today)
        assertEquals(PlannerRules.MAX_RANGE_DAYS, long.rangeDays)     // "טווח מרבי 21 יום"
        val moved = Trip().withFrom(d15, today).withTo(d17, today).withFrom(d17.plusDays(3), today)
        assertEquals(moved.from, moved.to)                            // moving "מתאריך" past "עד" moves "עד" along
    }

    @Test
    fun skiDaysFollowTheRange() {
        val t = Trip().withFrom(d15, today).withTo(d17, today).withSkiDays(2)
        assertEquals(2, t.skiDays)
        assertEquals(2, t.skiDates().size)                           // day card 3 goes
        assertEquals(3, t.withSkiDays(9).skiDays)                    // the "more" end is the range
        assertEquals(1, t.withTo(d15, today).skiDays)                // a shorter range lowers the value
        // a value equal to the whole range follows it when it grows
        val whole = Trip().withFrom(d15, today).withTo(d17, today)
        assertEquals(5, whole.withTo(d17.plusDays(2), today).skiDays)
    }

    @Test
    fun peopleLimits() {
        assertEquals(1, Trip().withAdults(0).adults)
        assertEquals(12, Trip().withAdults(40).adults)
        assertEquals(0, Trip().withChildren(-1).children)
        val t = Trip(site = "s").withFrom(d15, today).withTo(d17, today)
        assertFalse(t.withAdults(4).needsRebuild(t))                // only the budget changes
        assertTrue(t.copy(level = Level.BEGINNER).needsRebuild(t))
    }

    @Test
    fun levelsAsTheNavigationFilter() {
        assertFalse(Level.BEGINNER.allows(Grade.RED))
        assertTrue(Level.INTERMEDIATE.allows(Grade.RED))
        assertFalse(Level.INTERMEDIATE.allows(Grade.BLACK))
        assertTrue(Level.ADVANCED.allows(Grade.BLACK))
        assertEquals(Level.INTERMEDIATE, Level.of("nonsense"))
    }

    // ---- the plan

    private fun food(id: String, rating: Int, price: Int?, lat: Double, lon: Double) =
        CommunityItem(id, ItemKind.FOOD, "Hut $id", "", price, rating, lat, lon, "Dana", true)

    private fun page(items: List<CommunityItem>, pass: PassPrice? = null) = CommunityPage("s", "EUR", "r1", 20, pass, items)

    private val east = Area("lift:e", "East", 0.0, 0.0, mapOf(Grade.BLUE to 4))
    private val west = Area("lift:w", "West", 5_000.0, 0.0, mapOf(Grade.RED to 3, Grade.BLUE to 1))
    private val north = Area("lift:n", "North", 0.0, 5_000.0, mapOf(Grade.BLACK to 2))
    /** 1 degree is far: the tests place items in metres straight. */
    private val flat = PlanBuilder.Place { lat, lon -> lon to lat }

    @Test
    fun beginnerAreasAreBlueOnly() {
        val t = Trip(site = "s", level = Level.BEGINNER).withFrom(d15, today).withTo(d17, today)
        val plan = PlanBuilder.build(t, page(emptyList()), listOf(east, west, north), flat)
        for (d in plan.days) for (a in listOfNotNull(d.morning, d.afternoon)) assertEquals(Grade.BLUE, a.gradeFor(Level.BEGINNER))
        assertEquals("East", plan.days[0].morning!!.name)             // the easiest first
        assertTrue(plan.days.all { it.lunch == Lunch.NoneAtSite })
        assertEquals(0, plan.sourceItems)
    }

    @Test
    fun lunchIsNearAndDoesNotRepeat() {
        val t = Trip(site = "s", level = Level.ADVANCED).withFrom(d15, today).withTo(d17, today)
        val a = food("a", 5, 20, 100.0, 100.0)       // by East
        val b = food("b", 3, 30, 200.0, 0.0)         // by East
        val c = food("c", 4, null, 50_000.0, 50_000.0) // near nothing
        val plan = PlanBuilder.build(t, page(listOf(a, b, c)), listOf(east, west, north), flat)
        val lunches = plan.days.map { it.lunch }
        // day 1 skis East then West: the best rated near East
        assertEquals("a", (lunches[0] as Lunch.At).item.id)
        // day 2 skis North then East: a was used, so b
        assertEquals("b", (lunches[1] as Lunch.At).item.id)
        // day 3 skis West then North: nothing near
        assertEquals(Lunch.NoneHere, lunches[2])
    }

    @Test
    fun budgetDoublesWithThePeople() {
        // "שינוי מ-2 ל-4 מבוגרים מציג בכל שורת תקציב שיש לה מחיר סכום שהוא בדיוק פי 2"
        val t = Trip(site = "s").withFrom(d15, today).withTo(d17, today)
        val shop = CommunityItem("r", ItemKind.RENT, "Shop", "", 40, null, 0.0, 0.0, "Avi", false)
        val plan = PlanBuilder.build(t, page(listOf(food("a", 5, 25, 0.0, 0.0), shop)), listOf(east), flat)
        val two = Budget.of(plan, t)
        val four = Budget.of(plan, t.withAdults(4))
        assertNull(two.pass)                                       // no ski-pass price: "אין מחיר עדיין"
        assertTrue(two.partial)
        assertEquals(40 * 2 * 3, two.rent)
        assertEquals(25 * 2 * 3, two.food)
        assertEquals(two.rent!! * 2, four.rent)
        assertEquals(two.food!! * 2, four.food)
        assertEquals(two.rent!! + two.food!!, two.total)
    }

    @Test
    fun foodDoublesExactlyWhenTheAverageIsNotWhole() {
        // three restaurants over four days, 10, 10 and 11 a person: the average 10.33 is rounded before it is
        // multiplied, so 4 adults pay exactly twice what 2 do (unrounded: 83 against 165)
        val t = Trip(site = "s").withFrom(d15, today).withTo(d15.plusDays(3), today)
        val foods = listOf(food("a", 5, 10, 0.0, 0.0), food("b", 4, 10, 0.0, 0.0), food("c", 3, 11, 0.0, 0.0))
        val plan = PlanBuilder.build(t, page(foods), emptyList(), null)
        assertEquals(3, plan.restaurants.size)
        val two = Budget.of(plan, t)
        assertEquals(10 * 2 * 4, two.food)
        assertEquals(two.food!! * 2, Budget.of(plan, t.withAdults(4)).food)
    }

    @Test
    fun passPricePerAdultAndChild() {
        val t = Trip(site = "s").withFrom(d15, today).withTo(d17, today).withChildren(1)
        val plan = PlanBuilder.build(t, page(emptyList(), PassPrice(70, 40, "2026/27")), emptyList(), null)
        val b = Budget.of(plan, t)
        assertEquals(70 * 2 * 3 + 40 * 1 * 3, b.pass)
        assertTrue(b.partial)
        assertNull(Budget.of(PlanBuilder.build(t, page(emptyList()), emptyList(), null), t).total)  // no price at all
        // a child price is needed only when children come
        val noChild = PlanBuilder.build(t, page(emptyList(), PassPrice(70, null, "")), emptyList(), null)
        assertNull(Budget.of(noChild, t).pass)
        assertEquals(70 * 2 * 3, Budget.of(noChild, t.withChildren(0)).pass)
    }

    @Test
    fun gearIsTheCheapestShopWithAPrice() {
        val t = Trip(site = "s").withFrom(d15, today).withTo(d17, today)
        val shops = listOf(
            CommunityItem("1", ItemKind.RENT, "A", "", 50, null, null, null, "x", false),
            CommunityItem("2", ItemKind.RENT, "B", "", null, null, null, null, "x", false),
            CommunityItem("3", ItemKind.RENT, "C", "", 35, null, null, null, "x", false),
        )
        val plan = PlanBuilder.build(t, page(shops), emptyList(), null)
        assertEquals("C", plan.gear.shop!!.name)
        assertFalse(PlanBuilder.build(t, page(emptyList()), emptyList(), null).gear.anyShop)
        // the card needs the site only, not the dates
        assertEquals("C", PlanBuilder.gear(page(shops)).shop!!.name)
    }

    @Test
    fun areasFromADoc() {
        val doc = SiteDoc(
            "s", "k", "", "", 1, 47.0, 10.0, 3.0,
            runs = listOf(
                Run("run:a", null, "Blue one", Grade.BLUE, true, listOf(Line("a", intArrayOf(0, 1000, 0, 0)))),
                Run("run:b", null, "Red one", Grade.RED, true, listOf(Line("b", intArrayOf(5000, 1000, 5000, 0)))),
            ),
            lifts = listOf(
                Lift("lift:1", "1", "Valley", null, "gondola", 8, true, listOf(Line("l1", intArrayOf(0, 0, 0, 1000)))),
                Lift("lift:2", "2", "Ridge", null, "chair", 4, true, listOf(Line("l2", intArrayOf(5000, 0, 5000, 1000)))),
                Lift("lift:3", null, null, null, "chair", 4, true, listOf(Line("l3", intArrayOf(9000, 0, 9000, 900)))),
            ),
            places = listOf(Place("place:hut", "Hut", null, "restaurant", 100, 50)),
            otherKinds = emptyMap(),
        )
        val areas = Areas.of(doc)
        assertEquals(listOf("Valley", "Ridge"), areas.map { it.name })   // the unnamed lift is left out
        assertEquals(1, areas[0].grades[Grade.BLUE])
        val spots = MapSpots.of(doc)
        assertTrue(spots.any { it.kind == SpotKind.PLACE && it.name == "Hut" })
        val near = MapSpots.nearest(spots, 47.0 + 60 / 111_200.0, 10.0 + 100 / (111_320.0 * Math.cos(Math.toRadians(47.0))))
        assertEquals("Hut", near!!.name)
    }

    // ---- the text format and the shelf

    @Test
    fun planTextRoundTrip() {
        val t = Trip(site = "abc", level = Level.ADVANCED).withFrom(d15, today).withTo(d17, today).withSkiDays(2).withChildren(3)
        val back = PlanText.read(PlanText.write(SavedPlan(t, 1234L, "rev9")))!!
        assertEquals(t, back.trip)
        assertEquals(1234L, back.savedMs)
        assertEquals("rev9", back.rev)
        assertNull(PlanText.read("{\"json\":true}"))
        // values outside the rules come back inside them
        val bad = PlanText.read("skiin-plan/1\nfrom=2026-12-15\nto=2026-12-01\nadults=99\ndays=50\nunknown=1")!!
        assertNull(bad.trip.to)
        assertEquals(12, bad.trip.adults)
        assertEquals(0, bad.trip.skiDays)
    }

    @Test
    fun shelfKeepsTenAndOnePerKey() {
        fun plan(i: Int) = SavedPlan(Trip(site = "s$i", from = d15), savedMs = i.toLong())
        val ten = (1..10).map(::plan)
        val eleventh = plan(11)
        assertEquals(1L, PlanShelf.wouldDrop(ten, eleventh)!!.savedMs)
        val after = PlanShelf.save(ten, eleventh)
        assertEquals(10, after.size)
        assertEquals(11L, after.first().savedMs)
        // saving again under the same key replaces, drops nothing
        val again = SavedPlan(Trip(site = "s5", from = d15, adults = 3), savedMs = 20)
        assertNull(PlanShelf.wouldDrop(after, again))
        assertEquals(10, PlanShelf.save(after, again).size)
        assertTrue(PlanShelf.isSaved(after, plan(11).trip))
    }

    // ---- what skiers add

    @Test
    fun addFormRules() {
        val base = AddDraft(site = "s")
        assertFalse(AddRules.canSend(base))                                     // an empty form cannot be sent
        val one = base.copy(name = "A")
        assertEquals(AddError.NAME_LENGTH, AddRules.errors(one)[AddField.NAME])
        assertEquals(AddError.NAME_NO_LETTER, AddRules.errors(base.copy(name = "1234"))[AddField.NAME])
        // a restaurant with a name, a point and a rating, no price and no "what to order", is fine
        val ok = base.copy(name = "Hut", rating = 3, point = AddPoint(47.0, 10.0, "Valley"))
        assertTrue(AddRules.canSend(ok))
        assertNull(AddRules.price("0"))
        assertNull(AddRules.price("1000"))
        assertEquals(25, AddRules.price("25"))
        assertEquals(AddError.PRICE_RANGE, AddRules.errors(ok.copy(price = "1000"))[AddField.PRICE])
        // a tip needs a title and a detail, no point
        val tip = AddDraft(site = "s", kind = ItemKind.TIP, name = "Early", detail = "short")
        assertEquals(AddError.DETAIL_LENGTH, AddRules.errors(tip)[AddField.DETAIL])
        assertTrue(AddRules.canSend(tip.copy(detail = "Come before nine, the lift is empty")))
        // rent: title, point, price a day, detail optional
        assertEquals(listOf(AddField.NAME, AddField.POINT, AddField.PRICE, AddField.DETAIL), AddRules.fields(ItemKind.RENT))
        assertEquals(AddError.POINT_NEEDED, AddRules.errors(AddDraft("s", ItemKind.RENT, name = "Shop"))[AddField.POINT])
    }

    @Test
    fun duplicateWithin150m() {
        // "כשקיימת מסעדה מאושרת בשם 'Pardorama', הוספת 'pardo-rama' במרחק 100 מ׳ מציגה את השאלה; במרחק 200 מ׳ לא"
        val lat = 47.0
        val lon = 10.0
        val existing = CommunityItem("x", ItemKind.FOOD, "Pardorama", "", null, 4, lat, lon, "x", false)
        val m = 1 / 111_200.0
        val near = AddDraft("s", ItemKind.FOOD, name = "pardo-rama", point = AddPoint(lat + 100 * m, lon, ""))
        val far = near.copy(point = AddPoint(lat + 200 * m, lon, ""))
        assertNotNull(AddRules.duplicate(near, listOf(existing)))
        assertNull(AddRules.duplicate(far, listOf(existing)))
        assertNull(AddRules.duplicate(near.copy(kind = ItemKind.TIP), listOf(existing)))
    }

    @Test
    fun communityJson() {
        val text = """{"site":"s","currency":"EUR","rev":"r","points":20,"pass":{"adult":70,"child":null,"season":"2026/27","currency":"EUR"},
            "items":[{"id":"1","kind":"food","name":"Hut","detail":"soup","price":18,"rating":5,"lat":47.0,"lon":10.0,"by":"Dana","female":true},
                     {"id":"2","kind":"weird","name":"x"},{"id":"3","kind":"tip","name":"Early","detail":"Before nine","price":null,"rating":null,"lat":null,"lon":null,"by":"Avi","female":false}]}"""
        val p = CommunityJson.page(text)
        assertEquals(2, p.items.size)
        assertEquals(70, p.pass!!.adult)
        assertNull(p.pass!!.child)
        assertTrue(p.items[0].female)
        val mine = CommunityJson.minePending(
            """{"items":[{"id":"9","site":"s","kind":"tip","name":"Mine","detail":"Something long","status":"review"},
                {"id":"8","site":"s","kind":"tip","name":"Done","detail":"x","status":"approved"},
                {"id":"7","site":"other","kind":"food","name":"Else","detail":"","status":"review"}]}""", "s",
        )
        assertEquals(listOf("9"), mine.map { it.id })
        val merged = p.withMine(mine)
        // my pending tip stands first in the tips
        assertEquals(listOf("9", "3"), merged.of(ItemKind.TIP).map { it.id })
        assertTrue(merged.of(ItemKind.TIP)[0].pending)
    }

    @Test
    fun theDraftIsWrittenOnAChangeOnly() {
        // opened from another site's page and left at once: the draft on the phone stays
        val opened = Trip(site = "other")
        val gate = DraftGate(opened)
        assertFalse(gate.keeps(opened))
        assertFalse(gate.keeps(Trip(site = "other")))
        assertTrue(gate.keeps(opened.withAdults(3)))
        // back at the opened value after a change: that is a change too
        assertTrue(gate.keeps(opened))
    }
}

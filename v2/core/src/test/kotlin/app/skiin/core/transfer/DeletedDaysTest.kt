package app.skiin.core.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** A day deleted on the phone leaves the backup and does not come back (spec 10, rule 13). Made-up dates. */
class DeletedDaysTest {
    private val d15 = LocalDate.of(2030, 1, 15)
    private val d16 = LocalDate.of(2030, 1, 16)
    private val d17 = LocalDate.of(2030, 1, 17)

    @Test
    fun theDayBeingRecordedIsNotDeleted() {
        assertTrue(DeletedDays.blocked(listOf(d15, d16), recording = true, today = d16))
        // an older day goes while the recording runs, and today goes once the recording stopped
        assertFalse(DeletedDays.blocked(listOf(d15), recording = true, today = d16))
        assertFalse(DeletedDays.blocked(listOf(d15, d16), recording = false, today = d16))
        assertFalse(DeletedDays.blocked(emptyList(), recording = true, today = d16))
    }

    @Test
    fun nothingIsRememberedOnAPhoneWithoutAnAccount() {
        assertFalse(DeletedDays.remembered(hasAccount = false))
        assertTrue(DeletedDays.remembered(hasAccount = true))
    }

    @Test
    fun aRestoreDoesNotOfferADeletedDay() {
        val server = listOf(ExportDay(d15, "s", 1000), ExportDay(d16, "s", 1000), ExportDay(d17, "s", 1000))
        assertEquals(listOf(d15, d17), DeletedDays.offered(server, setOf(d16)).map { it.date })
        assertEquals(server, DeletedDays.offered(server, emptySet()))
    }

    @Test
    fun theServerIsToldAtOnceOnlyWithAnAccountAndSomethingToTell() {
        assertTrue(DeletedDays.sendsNow(onboardDone = true, hasAccount = true, waiting = true))
        assertFalse(DeletedDays.sendsNow(onboardDone = true, hasAccount = false, waiting = true))
        assertFalse(DeletedDays.sendsNow(onboardDone = true, hasAccount = true, waiting = false))
        assertFalse(DeletedDays.sendsNow(onboardDone = false, hasAccount = true, waiting = true))
    }

    @Test
    fun aSyncForgetsWhatItHandledAndKeepsWhatWasDeletedMeanwhile() {
        assertEquals(emptySet<LocalDate>(), DeletedDays.after(setOf(d15, d16), setOf(d15, d16)))
        assertEquals(setOf(d17), DeletedDays.after(setOf(d15, d17), setOf(d15)))
    }

    @Test
    fun aDeletedDayLeavesTheBackupAndIsNeitherSentNorBroughtDown() {
        // d15 was deleted here and is in the backup; d16 was deleted, recorded again since, and is in the backup too
        val phone = listOf(ExportDay(d16, "s", 600_000), ExportDay(d17, "s", 600_000))
        val server = listOf(ExportDay(d15, "s", 900_000), ExportDay(d16, "s", 7_200_000))
        val plan = SyncPlan.of(phone, { "x" }, emptyMap(), server, setOf(d15, d16))
        assertEquals(listOf(d15, d16), plan.remove)
        assertEquals(listOf(d17), plan.upload)
        assertTrue(plan.download.isEmpty())
        assertEquals(0, plan.same)
    }

    @Test
    fun aDeletedDayThatIsNotInTheBackupAsksNothingOfTheServer() {
        val plan = SyncPlan.of(emptyList(), { "" }, emptyMap(), listOf(ExportDay(d17, "s", 1000)), setOf(d15))
        assertTrue(plan.remove.isEmpty())
        assertEquals(listOf(d17), plan.download.map { it.first.date })
    }
}

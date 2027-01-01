package app.skiin.core.transfer

import org.junit.Assert.assertEquals
import org.junit.Test

class BackupCheckTest {
    private val day = TransferRules.BACKUP_EVERY_MS

    private fun next(
        onboardDone: Boolean = true, autoBackup: Boolean = true, wifi: Boolean = true, running: Boolean = false,
        deletePending: Boolean = false, since: Long = day,
    ) = BackupCheck.next(onboardDone, autoBackup, wifi, running, deletePending, since)

    @Test
    fun aDeletionThatWaitsGoesEvenWithTheBackupOffAndWithoutWifi() {
        // the state right after "כיבוי הגיבוי" answered "מחק מהשרת" without signal: the switch is off
        assertEquals(BackupStep.DeleteOnServer, next(autoBackup = false, deletePending = true))
        assertEquals(BackupStep.DeleteOnServer, next(autoBackup = false, wifi = false, deletePending = true, since = 0))
        // and it goes before any backup when the switch was turned on again
        assertEquals(BackupStep.DeleteOnServer, next(deletePending = true))
    }

    @Test
    fun nothingGoesBeforeTheFirstRunOrBesideAnotherFlow() {
        assertEquals(BackupStep.Nothing, next(onboardDone = false, deletePending = true))
        assertEquals(BackupStep.Nothing, next(running = true, deletePending = true))
        assertEquals(BackupStep.Nothing, next(onboardDone = false))
        assertEquals(BackupStep.Nothing, next(running = true))
    }

    @Test
    fun theBackupNeedsTheSwitchWifiAndADay() {
        assertEquals(BackupStep.Backup, next())
        assertEquals(BackupStep.Nothing, next(autoBackup = false))
        assertEquals(BackupStep.Nothing, next(wifi = false))
        assertEquals(BackupStep.Nothing, next(since = day - 1))
        assertEquals(BackupStep.Backup, next(since = day + 1))
    }
}

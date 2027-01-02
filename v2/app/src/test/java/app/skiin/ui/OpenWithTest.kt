package app.skiin.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** "פתח באמצעות" on an export file (spec 11): which intents lead to the import question, and what the manifest offers. */
class OpenWithTest {
    @Test
    fun onlyAViewOfAContentAddressIsAFileToImport() {
        assertTrue(OpenWith.accepts("android.intent.action.VIEW", "content"))
        // a plain path cannot be read without a storage permission, which the app does not ask for
        assertFalse(OpenWith.accepts("android.intent.action.VIEW", "file"))
        assertFalse(OpenWith.accepts("android.intent.action.VIEW", "https"))
        assertFalse(OpenWith.accepts("android.intent.action.VIEW", null))
        // the launcher, a notification, a share
        assertFalse(OpenWith.accepts("android.intent.action.MAIN", "content"))
        assertFalse(OpenWith.accepts("android.intent.action.SEND", "content"))
        assertFalse(OpenWith.accepts(null, "content"))
    }

    @Test
    fun aFileGivenAgainByTheRecentAppsListIsNotAskedAboutAgain() {
        val history = 0x00100000   // Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
        val newTask = 0x10000000   // Intent.FLAG_ACTIVITY_NEW_TASK, what a mail or chat app opens the file with
        assertFalse(OpenWith.fromHistory(0))
        assertFalse(OpenWith.fromHistory(newTask))
        assertTrue(OpenWith.fromHistory(history))
        assertTrue(OpenWith.fromHistory(newTask or history))
        // the check is really made where the file is taken, so onCreate and onNewIntent are both covered
        val taken = File("src/main/java/app/skiin/ui/MainActivity.kt").readText()
            .substringAfter("private fun openedFile(").substringBefore("importAsked++")
        assertTrue(taken.contains("OpenWith.fromHistory(intent.flags)"))
    }

    @Test
    fun anOpenedFileWaitsForARunningTransferInsteadOfBeingDropped() {
        // nothing runs: at once, whatever old result the transfer screen still shows (as picking in "ייבוא")
        assertTrue(OpenWith.handOver(running = false, waited = false, shown = false))
        assertTrue(OpenWith.handOver(running = false, waited = false, shown = true))
        // a sync or an export runs: the model would ignore the file, so it is kept
        assertFalse(OpenWith.handOver(running = true, waited = false, shown = false))
        assertFalse(OpenWith.handOver(running = true, waited = true, shown = true))
        // it ended and left its result: the file does not wipe it, and goes once it was closed
        assertFalse(OpenWith.handOver(running = false, waited = true, shown = true))
        assertTrue(OpenWith.handOver(running = false, waited = true, shown = false))
        // the address is not forgotten before the model was called
        val effect = File("src/main/java/app/skiin/ui/MainActivity.kt").readText()
            .substringAfter("LaunchedEffect(importAsked, shell.booted)").substringBefore("val insets")
        val handed = effect.indexOf("TransferModel.pickedForImport(")
        val forgot = effect.indexOf("if (importUri == uri) importUri = null")
        assertTrue(handed in 0 until forgot)
        assertFalse(effect.contains("importAsked = 0"))
    }

    @Test
    fun theManifestOffersTheAppForAnExportFile() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val filters = Regex("<intent-filter>(.*?)</intent-filter>", RegexOption.DOT_MATCHES_ALL).findAll(manifest)
            .map { it.groupValues[1] }.filter { it.contains("android.intent.action.VIEW") }
            // the link of the transfer QR (skiin://move) is another way in, not a file
            .filter { !it.contains("android:scheme=\"skiin\"") }.toList()
        assertEquals(2, filters.size)
        for (f in filters) {
            // without DEFAULT Android never lists the app in "פתח באמצעות"
            assertTrue(f.contains("android.intent.category.DEFAULT"))
            assertTrue(f.contains("android:scheme=\"content\""))
            assertFalse(f.contains("android:scheme=\"file\""))
        }
        // the type the export is saved with (transfer/TransferRoute.kt, MIME), and the ending of the file's name
        assertTrue(filters.any { it.contains("android:mimeType=\"application/octet-stream\"") })
        assertTrue(filters.any { it.contains("android:pathPattern=\".*\\\\.skiin\"") && it.contains("android:host=\"*\"") })
        assertTrue(File("src/main/java/app/skiin/transfer/TransferRoute.kt").readText().contains("MIME = \"application/octet-stream\""))
    }
}

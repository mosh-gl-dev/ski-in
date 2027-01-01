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
    fun theManifestOffersTheAppForAnExportFile() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val filters = Regex("<intent-filter>(.*?)</intent-filter>", RegexOption.DOT_MATCHES_ALL).findAll(manifest)
            .map { it.groupValues[1] }.filter { it.contains("android.intent.action.VIEW") }.toList()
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

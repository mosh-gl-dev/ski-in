package app.skiin.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AccountWipeTest {
    private fun put(root: File, path: String): File = File(root, path).also {
        it.parentFile?.mkdirs()
        it.writeText("x")
    }

    @Test
    fun wipeRemovesThePersonsFilesAndKeepsTheMaps() {
        val files = Files.createTempDirectory("skiin-files").toFile()
        val cache = Files.createTempDirectory("skiin-cache").toFile()
        try {
            val gone = listOf(
                put(files, "plans/draft.plan"), put(files, "plans/saved/ischgl_2030-01-01.plan"),
                put(files, "community/queue/abc.item"), put(files, "community/sent"), put(files, "community/ischgl.items"),
                put(files, "weather/ischgl.body"), put(files, "walkie/pending.m4a"), put(files, "edits/ischgl.ops.jsonl"),
                put(cache, "walkie/last"),
            )
            // nobody's: the downloaded maps and the anonymous segments queue
            val stay = listOf(
                put(files, "packs/at.pack"), put(files, "pack-index.json"), put(files, "segments/1.seg"),
                put(files, "maps/ischgl.doc.json"), put(cache, "other/file"),
            )
            assertTrue(WipeList.files(files, cache))
            for (f in gone) assertFalse(f.path, f.exists())
            for (name in WipeList.FILE_DIRS) assertFalse(name, File(files, name).exists())
            for (f in stay) assertTrue(f.path, f.isFile)
            // nothing to delete is no failure
            assertTrue(WipeList.files(files, null))
        } finally {
            files.deleteRecursively()
            cache.deleteRecursively()
        }
    }

    @Test
    fun wipeListNeverNamesTheMapsOrTheAnonymousQueue() {
        for (kept in listOf("packs", "maps", "segments")) assertFalse(kept in WipeList.FILE_DIRS)
        // the account's key and the request that waits must outlive the wipe; the anonymous tokens are nobody's
        for (kept in listOf("skiin.net", "skiin.account", "skiin.daytoken", "skiin.packs")) assertFalse(kept in WipeList.PREFS)
        assertTrue("plans" in WipeList.FILE_DIRS && "community" in WipeList.FILE_DIRS)
    }

    @Test
    fun pendingDeletesKeepEveryAccountOnce() {
        val a = OldAccount("https://s.example", "key-a")
        val b = OldAccount("http://127.0.0.1:8080", "key-b")
        assertEquals(listOf(a, b), PendingDeletes.decode(PendingDeletes.encode(listOf(a, b, a))))
        assertEquals(emptyList<OldAccount>(), PendingDeletes.decode(null))
        assertEquals(emptyList<OldAccount>(), PendingDeletes.decode(""))
        // lines that are no pair are dropped, the rest is kept
        assertEquals(listOf(a), PendingDeletes.decode("junk\n\tno-server\nhttps://x\t\n" + PendingDeletes.encode(listOf(a))))
    }

    @Test
    fun onlyAnAnswerThatEndsTheAccountClearsTheRequest() {
        assertTrue(PendingDeletes.gone(200))
        assertTrue(PendingDeletes.gone(204))
        // the server no longer knows the key: nothing is left to delete
        assertTrue(PendingDeletes.gone(401))
        assertTrue(PendingDeletes.gone(404))
        // no signal, a full day, a server failure: the request waits
        for (s in listOf(0, 403, 429, 500, 503)) assertFalse(PendingDeletes.gone(s))
    }
}

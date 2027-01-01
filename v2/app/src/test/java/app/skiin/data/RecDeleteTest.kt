package app.skiin.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

/** Deleting a day deletes its recording and nothing else (spec 10, rule 13). Made-up files with made-up lines. */
class RecDeleteTest {
    private val d15 = LocalDate.of(2030, 1, 15)
    private val d16 = LocalDate.of(2030, 1, 16)
    private val d17 = LocalDate.of(2030, 1, 17)

    private fun dir(vararg names: String): File {
        val dir = Files.createTempDirectory("rec").toFile()
        for (n in names) File(dir, n).writeText("P,1,0\n")
        return dir
    }

    @Test
    fun theDayGoesAndItsNeighboursStay() {
        val dir = dir("2030-01-15.csv", "2030-01-16.csv", "2030-01-17.csv.gz")
        try {
            assertTrue(RecDelete.day(dir, d16))
            // the store of processed days sees the day as gone and the others as they were
            assertEquals(listOf(d15, d17), RecFiles(dir).dates())
            assertNull(RecFiles(dir).file(d16))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun everyCopyOfTheDayGoes() {
        val dir = dir("2030-01-16.csv", "2030-01-16.csv.gz", "2030-01-16.csv.incoming", "2030-01-16.csv.part", "2030-01-17.csv")
        try {
            assertTrue(RecDelete.day(dir, d16))
            assertEquals(listOf("2030-01-17.csv"), dir.list().orEmpty().sorted())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aDayWithNoFileIsGoneAlreadyAndAMissingFolderIsNoError() {
        val dir = dir("2030-01-15.csv")
        try {
            assertTrue(RecDelete.day(dir, d16))
            assertEquals(listOf(d15), RecFiles(dir).dates())
            assertTrue(RecDelete.day(File(dir, "none"), d16))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aFolderNamedLikeTheDayIsNotTouched() {
        val dir = dir("2030-01-15.csv")
        try {
            File(dir, "2030-01-16.csv.d").mkdirs()
            assertTrue(RecDelete.day(dir, d16))
            assertTrue(File(dir, "2030-01-16.csv.d").isDirectory)
            assertFalse(File(dir, "2030-01-16.csv").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}

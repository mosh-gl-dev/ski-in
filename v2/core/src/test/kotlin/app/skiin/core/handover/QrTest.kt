package app.skiin.core.handover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The matrices below were made with another encoder (Nayuki's qrcodegen, its Python package), byte mode, with the
 * same text, level and mask: the code of this app must be the same module for module.
 */
class QrTest {
    private val uri = "skiin://move?code=12345678"

    @Test
    fun theTransferAddressAtLevelMWithTheMaskTheStandardPicks() {
        val q = Qr.encode(uri)
        assertEquals(2, q.version)
        assertEquals(25, q.size)
        assertEquals(MOVE_M_AUTO, q.rows())
        // the mask the penalty rules pick is 2
        assertEquals(MOVE_M_AUTO, Qr.encode(uri, Qr.Level.M, mask = 2).rows())
    }

    @Test
    fun aForcedMask() {
        assertEquals(MOVE_M_MASK0, Qr.encode(uri, Qr.Level.M, mask = 0).rows())
    }

    @Test
    fun levelL() {
        val q = Qr.encode(uri, Qr.Level.L)
        assertEquals(2, q.version)
        assertEquals(MOVE_L_AUTO, q.rows())
    }

    @Test
    fun theSmallestAndTheLargestVersion() {
        val one = Qr.encode("a", Qr.Level.L)
        assertEquals(1, one.version)
        assertEquals(ONE_LETTER_L, one.rows())
        val three = Qr.encode("x".repeat(40), Qr.Level.M)
        assertEquals(3, three.version)
        assertEquals(FORTY_X_M, three.rows())
    }

    @Test
    fun theVersionGrowsWithTheTextAndStopsAtThree() {
        assertEquals(14, Qr.capacity(1, Qr.Level.M))
        assertEquals(26, Qr.capacity(2, Qr.Level.M))
        assertEquals(42, Qr.capacity(3, Qr.Level.M))
        assertEquals(53, Qr.capacity(3, Qr.Level.L))
        assertEquals(1, Qr.encode("x".repeat(14)).version)
        assertEquals(2, Qr.encode("x".repeat(15)).version)
        assertEquals(2, Qr.encode("x".repeat(26)).version)
        assertEquals(3, Qr.encode("x".repeat(27)).version)
        assertEquals(3, Qr.encode("x".repeat(42)).version)
        assertTrue(runCatching { Qr.encode("x".repeat(43)) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(3, Qr.encode("x".repeat(53), Qr.Level.L).version)
        assertTrue(runCatching { Qr.encode("x".repeat(54), Qr.Level.L) }.exceptionOrNull() is IllegalArgumentException)
        // the length is counted in bytes: a Hebrew letter is two
        assertEquals(2, Qr.encode("א".repeat(8)).version)
        assertTrue(runCatching { Qr.encode(uri, mask = 8) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun everyCodeHasItsFindersItsTimingLineAndTheDarkModule() {
        for (text in listOf("a", uri, "x".repeat(40))) for (mask in 0..7) {
            val q = Qr.encode(text, mask = mask)
            val n = q.size
            for ((x, y) in listOf(0 to 0, n - 7 to 0, 0 to n - 7)) {
                assertTrue(q[x, y] && q[x + 6, y + 6] && q[x + 3, y + 3])
                assertFalse(q[x + 1, y + 1] || q[x + 5, y + 5])
            }
            for (i in 8 until n - 8) assertEquals(i % 2 == 0, q[i, 6])
            for (i in 8 until n - 8) assertEquals(i % 2 == 0, q[6, i])
            assertTrue(q[8, n - 8])
        }
    }

    @Test
    fun errorCorrectionBytesOfAKnownBlock() {
        // the example of the standard's tutorial texts: "HELLO WORLD" at 1-M, 16 data bytes and 10 correction bytes
        val data = intArrayOf(32, 91, 11, 120, 209, 114, 220, 77, 67, 64, 236, 17, 236, 17, 236, 17)
        assertEquals(listOf(196, 35, 39, 119, 235, 215, 231, 226, 93, 23), Qr.errorBytes(data, 10).toList())
    }

    private companion object {
        val MOVE_M_AUTO = listOf(
            "#######.....###...#######",
            "#.....#..###..###.#.....#",
            "#.###.#.#.#...###.#.###.#",
            "#.###.#.#..#.#.#..#.###.#",
            "#.###.#.#.....#.#.#.###.#",
            "#.....#.#...#..#..#.....#",
            "#######.#.#.#.#.#.#######",
            "........#.##..###........",
            "#.#####..#..##.#..#####..",
            "#..#.#.#.#.#..#.#..#.##..",
            ".#..####..##.#.###.#...##",
            "#.#.#...#...#...##.##..#.",
            ".#..###.#.#.##...##.###..",
            "####.#......#.#.##.#.##..",
            "#.#.#.###.#.##.######..##",
            "#...#.....#.#.#....##..#.",
            "#.###.#..#.#.#.########.#",
            "........#####.###...#.##.",
            "#######.......#.#.#.#####",
            "#.....#.####....#...##...",
            "#.###.#.#.#..#.######.#..",
            "#.###.#.#.###.#.###.#####",
            "#.###.#.#.#.#.#.#....##.#",
            "#.....#...##..#.######..#",
            "#######.#.#..#.#.########",
        )
        val MOVE_M_MASK0 = listOf(
            "#######..##.##.##.#######",
            "#.....#.###.#####.#.....#",
            "#.###.#..#........#.###.#",
            "#.###.#.....#..#..#.###.#",
            "#.###.#.###....#..#.###.#",
            "#.....#....#.#.#..#.....#",
            "#######.#.#.#.#.#.#######",
            "..........#.#####........",
            "#.#.#.#...#.###.#...#..#.",
            ".#.#.....#..###.###..####",
            ".###.#####.#.##..#.######",
            ".##.##.##..#.#..#.#.#...#",
            ".###.##..#..#######......",
            "..##...#...#.##.#.#..####",
            "#..#..##.#..###..###.####",
            ".#..##.#..##.##..##.#...#",
            "#.....#.#.##.##.#####...#",
            "........###..####...#.#.#",
            "#######..##....##.#.#..##",
            "#.....#..##.##..#...##.##",
            "#.###.#.##...##.######...",
            "#.###.#...#..##.#..####..",
            "#.###.#.##..#..#....#...#",
            "#.....#...#.###.#...##.#.",
            "#######.##...##.####...##",
        )
        val MOVE_L_AUTO = listOf(
            "#######...#..#.##.#######",
            "#.....#.###...##..#.....#",
            "#.###.#.#.....#...#.###.#",
            "#.###.#..#..#..#..#.###.#",
            "#.###.#.###.##.##.#.###.#",
            "#.....#.#.#.####..#.....#",
            "#######.#.#.#.#.#.#######",
            "........#.##..##.........",
            "##.#..##...###..#.###.##.",
            ".#...#...#.####.###..####",
            "....#.##...##.#.##..##.##",
            "#..#.#.########.###....##",
            ".####.#.#.#########......",
            "...##......#..#...##.#.##",
            "#..##.#..#.###....#####.#",
            ".##....#.###.##..##.#...#",
            "####.####.##..#.#####.#.#",
            "........#.##.#.##...#.###",
            "#######.##.....##.#.#..##",
            "#.....#...#.#...#...#####",
            "#.###.#...##.#..######.#.",
            "#.###.#.#.#..##.#..####..",
            "#.###.#..##.##.##..##.#.#",
            "#.....#.######..##...#...",
            "#######.#.#..##.####...##",
        )
        val ONE_LETTER_L = listOf(
            "#######..#.##.#######",
            "#.....#..###..#.....#",
            "#.###.#.##.##.#.###.#",
            "#.###.#..#.#..#.###.#",
            "#.###.#...#.#.#.###.#",
            "#.....#.....#.#.....#",
            "#######.#.#.#.#######",
            "........##.##........",
            "###.########.##...#..",
            "..#.##.#..#...#...##.",
            "....#.#####.#...#...#",
            "##.#.#...##...#...#..",
            "##..####....#.#.#.#.#",
            "........##.#.#.#.#.##",
            "#######.#..#.###.####",
            "#.....#.######.###...",
            "#.###.#.#.##.###.##.#",
            "#.###.#...#...#...##.",
            "#.###.#.##..#...#...#",
            "#.....#.##....#...##.",
            "#######.##..#.#.#.###",
        )
        val FORTY_X_M = listOf(
            "#######.....##.#.#.#..#######",
            "#.....#.##...#.#.#.#..#.....#",
            "#.###.#..###..#.#.#.#.#.###.#",
            "#.###.#..###..#.#.#.#.#.###.#",
            "#.###.#.#..###.#.#.#..#.###.#",
            "#.....#...#..#.#.#.#..#.....#",
            "#######.#.#.#.#.#.#.#.#######",
            "..........##.#.#.#.#.........",
            "#.#.#.#..###.#.#.#.#....#..#.",
            "#....#..#.....#.#.#.#.#..##.#",
            "..#.#.#.#####.#.#.#.#...#.###",
            ".#...#.###...#.#.#.#.#.##..#.",
            "#..#..#.#.##.#.#.#.#.###.#...",
            "#.#....##.#.#.#.#.#.#.#..##.#",
            "...##.###..##.#.#.#.#...#.###",
            "#.#....##.#.##.#.#.#.#.##..#.",
            ".....###.###..##.#.#.###.#...",
            "..#.##.##..##...#.#.#.#..##.#",
            "#.###.####...#..#.#.#...#.###",
            ".#.#...######..#.#.#.#.##..#.",
            "#.##.##.#.###..#.#.#######...",
            "........###.##..#.#.#...###.#",
            "#######..####.#.#.###.#.#.###",
            "#.....#...#..###.#..#...#..#.",
            "#.###.#.#...#.##.#..######...",
            "#.###.#..##...#.#.##....#####",
            "#.###.#.###.###.#.#..#.##.#.#",
            "#.....#..#####.#.#..####...#.",
            "#######.###.#.##.#.##.#..#.##",
        )
    }
}

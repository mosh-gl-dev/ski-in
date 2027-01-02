package app.skiin.handover

import app.skiin.account.OldAccount
import app.skiin.account.WipeList
import app.skiin.core.handover.MoveCode
import app.skiin.core.handover.Qr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveRulesTest {
    private val mine = OldAccount("https://s.example", "old-key")

    @Test
    fun onlyAnAccountThatNeverKeptAnythingIsEmpty() {
        assertTrue(AdoptRules.empty(name = 0, avatar = 0, group = 0, backupDays = 0, proposals = 0, points = 0))
        assertFalse(AdoptRules.empty(name = 1, avatar = 0, group = 0, backupDays = 0, proposals = 0, points = 0))
        assertFalse(AdoptRules.empty(name = 0, avatar = 1, group = 0, backupDays = 0, proposals = 0, points = 0))
        assertFalse(AdoptRules.empty(name = 0, avatar = 0, group = 1, backupDays = 0, proposals = 0, points = 0))
        assertFalse(AdoptRules.empty(name = 0, avatar = 0, group = 0, backupDays = 3, proposals = 0, points = 0))
        assertFalse(AdoptRules.empty(name = 0, avatar = 0, group = 0, backupDays = 0, proposals = 2, points = 0))
        assertFalse(AdoptRules.empty(name = 0, avatar = 0, group = 0, backupDays = 0, proposals = 0, points = 5))
    }

    @Test
    fun theAccountThePhoneHadIsDeletedOnlyWhenItWasFoundEmptyAndIsTheOneReplaced() {
        assertTrue(AdoptRules.dropsOld(checked = mine, replaced = mine, empty = true, newToken = "new-key"))
        // something is kept in it: it stays on the server
        assertFalse(AdoptRules.dropsOld(checked = mine, replaced = mine, empty = false, newToken = "new-key"))
        // the phone had no account
        assertFalse(AdoptRules.dropsOld(checked = null, replaced = null, empty = true, newToken = "new-key"))
        // another call made a different account between the check and the move: nothing is known about that one
        assertFalse(AdoptRules.dropsOld(checked = mine, replaced = OldAccount(mine.base, "other"), empty = true, newToken = "new-key"))
        assertFalse(AdoptRules.dropsOld(checked = null, replaced = mine, empty = true, newToken = "new-key"))
        // never the account that just moved in
        assertFalse(AdoptRules.dropsOld(checked = mine, replaced = mine, empty = true, newToken = mine.token))
    }

    @Test
    fun theQrIsDrawnInWholePixelsWithItsLightFrame() {
        val modules = Qr.encode(MoveCode.uri("12345678")).size
        assertEquals(25, modules)
        // 208 dp at 3 pixels a dp
        val px = 624
        val cell = QrLayout.cell(px, modules)
        assertEquals(18, cell)
        val start = QrLayout.start(px, modules)
        assertEquals(87, start)
        // the frame is at least the 4 modules the standard asks for, on both sides
        assertTrue(start >= QrLayout.QUIET * cell)
        assertTrue(px - (start + modules * cell) >= QrLayout.QUIET * cell)
        // a square too small for the code draws nothing
        assertEquals(0, QrLayout.cell(20, modules))
    }

    @Test
    fun deletingEverythingAlsoForgetsTheKeyACodeWasShownWith() {
        assertTrue("skiin.move" in WipeList.PREFS)
    }
}

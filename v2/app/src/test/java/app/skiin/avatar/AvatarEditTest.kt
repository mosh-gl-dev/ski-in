package app.skiin.avatar

import app.skiin.core.avatar.Age
import app.skiin.core.avatar.Avatar
import app.skiin.core.avatar.Gloves
import app.skiin.core.avatar.Helmet
import app.skiin.core.avatar.Jacket
import app.skiin.core.avatar.Lens
import app.skiin.core.avatar.Pants
import app.skiin.core.avatar.Skin
import app.skiin.core.avatar.Skis
import app.skiin.core.avatar.Who
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarEditTest {
    @Test fun aFirstOpeningShowsTheDefaultAndSavesIt() {
        val e = AvatarEdit.open("", null)
        assertEquals(Avatar.DEFAULT, e.avatar)
        assertFalse(e.dirty)                 // back leaves without a question
        assertTrue(e.needsSave)              // "שמור" keeps the default as the chosen figure
        assertTrue(e.nameOk)                 // no name is needed to save a figure
    }

    @Test fun nothingChangedNothingToSave() {
        val e = AvatarEdit.open("דנה", Avatar(jacket = Jacket.Red))
        assertFalse(e.dirty)
        assertFalse(e.needsSave)
        assertTrue(e.copy(avatar = e.avatar.copy(jacket = Jacket.Violet)).dirty)
        assertTrue(e.copy(name = "דנה כהן").dirty)
        assertFalse(e.copy(name = " דנה ").dirty)   // the spaces at the ends are cut
    }

    @Test fun theNameFollowsTheRule() {
        val e = AvatarEdit.open("", null)
        assertFalse(e.copy(name = "ד").nameOk)
        assertFalse(e.copy(name = "dana!").nameOk)
        assertTrue(e.copy(name = " Yoav-2 ").nameOk)
        assertEquals("Yoav-2", e.copy(name = " Yoav-2 ").nameToSave)
        // a saved name cannot be emptied
        assertFalse(AvatarEdit.open("דנה", null).copy(name = "  ").nameOk)
    }

    @Test fun aSavedNameThatBreaksTheRuleDoesNotBlockTheFigure() {
        // given in the group's dialog, which checked the length only
        val e = AvatarEdit.open("ג.ו", Avatar(jacket = Jacket.Red)).copy(avatar = Avatar(jacket = Jacket.Violet))
        assertTrue(e.nameOk)
        assertEquals("ג.ו", e.nameToSave)           // kept as it is, not emptied
        assertTrue(e.copy(name = " ג.ו ").nameOk)
        // once it is edited the rule holds again
        assertFalse(e.copy(name = "ג.וני").nameOk)
        assertEquals("", e.copy(name = "ג.וני").nameToSave)
        assertEquals("גוני", e.copy(name = "גוני").nameToSave)
        // and it still cannot be emptied
        assertFalse(e.copy(name = "").nameOk)
    }

    @Test fun everyChoiceHasAName() {
        val all = Who.entries + Age.entries + Skin.entries + Helmet.entries + Lens.entries + Jacket.entries +
            Gloves.entries + Pants.entries + Skis.entries
        for (c in all) assertTrue("$c", AvatarText.of(c) != 0)
    }
}

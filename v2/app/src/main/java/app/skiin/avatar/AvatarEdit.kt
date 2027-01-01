package app.skiin.avatar

import app.skiin.core.avatar.Avatar
import app.skiin.core.avatar.AvatarRules

/**
 * What the editor of "הדמות שלי" holds: the name being typed and the figure on the screen, next to what is saved.
 * Nothing is saved until "שמור" (spec 05), so this is all the screen's state. Plain Kotlin, tested on the PC.
 */
data class AvatarEdit(
    val name: String,
    val avatar: Avatar,
    val savedName: String,
    val savedAvatar: Avatar,
    /** No figure was ever saved: the screen shows the default one (spec 05, "פעם ראשונה"). */
    val neverSaved: Boolean = false,
) {
    /** "יש שינויים שלא נשמרו": back asks first. */
    val dirty: Boolean get() = name.trim() != savedName || avatar != savedAvatar

    /**
     * Whether "שמור" writes anything. Without changes it only goes back (spec 05, "אין שינויים"), except on a first
     * opening: the default figure saved as it is counts as a chosen figure from then on (it reaches the server and
     * the backup like any other). Not in the spec.
     */
    val needsSave: Boolean get() = dirty || neverSaved

    /**
     * Whether "השם שלי" may be saved as it is: empty while no name was ever saved (the name is required only before
     * a group or a contribution, spec 10 rule 2), else 2 to 16 letters, digits, spaces and hyphens. A saved name
     * cannot be emptied: the server keeps one. A saved name left as it is passes even when it breaks the rule (it
     * was given where only the length was checked): it must not block saving the figure.
     */
    val nameOk: Boolean get() = name.isBlank() && savedName.isEmpty() || AvatarRules.cleanName(name) != null || nameKept

    /**
     * [nameOk] for "שמור" of a screen opened to give a name ([needed]: before a group or a first contribution, spec
     * 10 rule 2): there an empty name is not enough, else the user would come back to the action still without one.
     */
    fun nameOkFor(needed: Boolean): Boolean = nameOk && (!needed || nameToSave.isNotEmpty())

    /** The name to save: cleaned, the saved one when it was not touched, or empty when none was given. */
    val nameToSave: String get() = AvatarRules.cleanName(name) ?: if (nameKept) savedName else ""

    /** The saved name was not changed. */
    private val nameKept: Boolean get() = savedName.isNotEmpty() && name.trim() == savedName

    companion object {
        /** The editor opened on what is saved; the figure of a first opening is the spec's default. */
        fun open(savedName: String, saved: Avatar?): AvatarEdit {
            val a = saved ?: Avatar.DEFAULT
            return AvatarEdit(savedName, a, savedName, a, neverSaved = saved == null)
        }
    }
}

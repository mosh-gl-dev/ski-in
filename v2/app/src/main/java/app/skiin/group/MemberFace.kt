package app.skiin.group

import androidx.compose.ui.graphics.Color
import app.skiin.avatar.MyAvatar
import app.skiin.core.avatar.Avatar
import app.skiin.map3d.FriendFace
import app.skiin.ui.FaceColors

/**
 * A member's figure: my own as this phone saved it (it may be ahead of the server's copy), else the nine values the
 * server gave (spec 05: "מצוירת מנתוני הדמות שלו ... ונשמרת במכשיר", the group view kept in [app.skiin.Prefs.groupCache]),
 * else, for one who never chose, a figure picked from the account id, the same on every phone. An unknown value
 * becomes its row's default ([Avatar.fromCodes]). I myself, before I ever chose, am the default figure (spec 05: it
 * is the one used until a figure is chosen): the same figure "הדמות שלי" opens with, not one picked from my id.
 */
fun avatarOf(m: Member): Avatar =
    MyAvatar.of(m.id) ?: Avatar.fromCodes(m.avatar) ?: if (MyAvatar.isMe(m.id)) Avatar.DEFAULT else Avatar.seeded(m.id)

/** The small round face: "רק מעיל, עור, קסדה ועדשה" (spec 05). */
fun faceOf(m: Member): FaceColors = faceOf(avatarOf(m))

fun faceOf(a: Avatar): FaceColors = FaceColors(Color(a.jacket.argb), Color(a.helmet.argb), Color(a.skin.argb), Color(a.lensSeen()))

/** The same four colours for a friend's marker on the mountain map and in the guidance ([app.skiin.map3d.Friend.face]). */
fun friendFaceOf(m: Member): FriendFace = friendFaceOf(avatarOf(m))

/** The four colours of the figure [a] for a marker on the map: a friend's, and the skier's own (MapScreen). */
fun friendFaceOf(a: Avatar): FriendFace = FriendFace(a.jacket.argb, a.helmet.argb, a.skin.argb, a.lensSeen())

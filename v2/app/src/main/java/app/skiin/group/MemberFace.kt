package app.skiin.group

import androidx.compose.ui.graphics.Color
import app.skiin.avatar.MyAvatar
import app.skiin.core.avatar.Avatar
import app.skiin.map3d.FriendFace
import app.skiin.ui.FaceColors

/**
 * A member's figure: my own as this phone saved it (it may be ahead of the server's copy), else the nine values the
 * server gave (spec 05: "מצוירת מנתוני הדמות שלו ... ונשמרת במכשיר", the group view kept in [app.skiin.Prefs.groupCache]),
 * else, for one who never saved a figure, the default figure (spec 05, "פעם ראשונה": it is the figure of whoever has
 * not saved one, the same one "הדמות שלי" opens with; the spec has no other figure for such a member, and the name
 * beside the face tells two of them apart). An unknown value becomes its row's default ([Avatar.fromCodes]).
 */
fun avatarOf(m: Member): Avatar = MyAvatar.of(m.id) ?: Avatar.fromCodes(m.avatar) ?: Avatar.DEFAULT

/** The small round face: "רק מעיל, עור, קסדה ועדשה" (spec 05). */
fun faceOf(m: Member): FaceColors = faceOf(avatarOf(m))

fun faceOf(a: Avatar): FaceColors = FaceColors(Color(a.jacket.argb), Color(a.helmet.argb), Color(a.skin.argb), Color(a.lensSeen()))

/** The same four colours for a friend's marker on the mountain map and in the guidance ([app.skiin.map3d.Friend.face]). */
fun friendFaceOf(m: Member): FriendFace = friendFaceOf(avatarOf(m))

/** The four colours of the figure [a] for a marker on the map: a friend's, and the skier's own (MapScreen). */
fun friendFaceOf(a: Avatar): FriendFace = FriendFace(a.jacket.argb, a.helmet.argb, a.skin.argb, a.lensSeen())

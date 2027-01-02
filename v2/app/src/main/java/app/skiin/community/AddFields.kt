package app.skiin.community

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.packs.QueueState
import app.skiin.core.planner.PlannerRules
import app.skiin.packs.PackText
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Txt
import app.skiin.ui.inkStyle

/**
 * A text field of the form, in the look of the app's [app.skiin.ui.TextInput], with its name over it and its error
 * under it. [onLeave] is called when the field loses the focus ("שגיאה ... אחרי שהמשתמש יוצא ממנו").
 */
@Composable
internal fun FormField(
    label: String, value: String, onChange: (String) -> Unit, max: Int, error: String?, onLeave: () -> Unit,
    lines: Int = 1, number: Boolean = false,
) {
    val shape = RoundedCornerShape(14.dp)
    var had by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Txt(label, 13.5f, color = Ink.Dim, weight = 700)
        BasicTextField(
            value,
            { v -> onChange((if (lines == 1) v.replace("\n", "") else v).take(max)) },
            Modifier.fillMaxWidth().heightIn(min = if (lines == 1) 52.dp else 104.dp).clip(shape).background(Ink.Bg)
                .border(1.dp, if (error != null) Ink.Bad else Ink.LineHi, shape).padding(14.dp)
                .onFocusChanged { f ->
                    if (f.isFocused) had = true else if (had) onLeave()
                }
                .semantics { contentDescription = label },
            singleLine = lines == 1,
            minLines = lines,
            keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
            textStyle = inkStyle(16f, 500),
            cursorBrush = SolidColor(Ink.Primary),
        )
        if (error != null) Txt(error, 12.5f, color = Ink.Bad)
    }
}

/** "הדירוג שלך": five snowflakes and "N מתוך 5". A second tap on the same one does not clear it. */
@Composable
internal fun RatingRow(rating: Int, onRate: (Int) -> Unit, error: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Txt(stringResource(R.string.add_rating), 13.5f, color = Ink.Dim, weight = 700)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (k in 1..PlannerRules.RATING_MAX) {
                val label = stringResource(R.string.add_rating_star, k)
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(role = Role.RadioButton) { onRate(k) }
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) { LineIcon(Icons.Star, 28.dp, if (k <= rating) Ink.Primary else Ink.LineHi) }
            }
            if (rating > 0) Txt(stringResource(R.string.add_rating_of, rating), 14f, Modifier.padding(start = 8.dp), weight = 700)
        }
        if (error != null) Txt(error, 12.5f, color = Ink.Bad)
    }
}

/** Where the download of the site's country map stands, as the form's "איפה על ההר" says it. */
enum class WhereLoad { RUNNING, PAUSED, STOPPED, WAITING_WIFI, FAILED, QUEUED }

/** What a tap on "איפה על ההר" does. */
enum class WhereTap {
    /** The map is on the phone: "בחירת נקודה" opens. */
    PICK,

    /** Spec 07: "מפת המדינה לא הורדה: לחיצה על 'איפה על ההר' מציגה שאלת הורדה עם הגודל ב-MB". */
    ASK,

    /** The download runs: nothing more to ask, the point is chosen when the map arrives. */
    WAIT,

    /** The download is queued and does not run (paused, failed, waits for Wi-Fi): "מפות ואחסון", where it is handled. */
    PACKS,
}

/** "איפה על ההר" of a site whose map is not on the phone (spec 07), apart from the screen, for the tests. */
object WhereRules {
    /**
     * Where the download of the country stands, null when none is queued: [state] of its queue item ([running]
     * when it is one of those that run now) and [percent] of its bytes. The same reading as the rows of "מפות
     * ואחסון".
     */
    fun load(state: QueueState?, running: Boolean, percent: Int): WhereLoad? = when {
        state == null -> null
        running -> WhereLoad.RUNNING
        state == QueueState.Paused -> WhereLoad.PAUSED
        state == QueueState.Failed -> WhereLoad.FAILED
        state == QueueState.WaitingWifi -> WhereLoad.WAITING_WIFI
        state == QueueState.NoSignal || state == QueueState.Backoff -> WhereLoad.STOPPED
        else -> if (percent > 0) WhereLoad.STOPPED else WhereLoad.QUEUED
    }

    fun tap(mapHere: Boolean, load: WhereLoad?): WhereTap = when {
        mapHere -> WhereTap.PICK
        load == null -> WhereTap.ASK
        load == WhereLoad.RUNNING -> WhereTap.WAIT
        else -> WhereTap.PACKS
    }

    /**
     * Does the form go on to "בחירת נקודה" by itself: the point was asked for ([wanted]) while the map was missing,
     * and the map is on the phone now. Not while a send is on its way ([busy]).
     */
    fun goOn(wanted: Boolean, mapHere: Boolean, busy: Boolean): Boolean = wanted && mapHere && !busy
}

/**
 * "איפה על ההר": the chosen place's name, or "בחר נקודה על המפה". Without the site's map the same button asks to
 * download it ([onPick] decides, WhereRules.tap), and under it stands why, or how far the download is ([load],
 * [percent]); [wanted] when the point was asked for and opens once the map is here.
 */
@Composable
internal fun WhereRow(
    near: String?, mapHere: Boolean, onPick: () -> Unit, error: String?,
    load: WhereLoad? = null, percent: Int = 0, wanted: Boolean = false,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Txt(stringResource(R.string.add_where), 13.5f, color = Ink.Dim, weight = 700)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(shape).background(Ink.SurfaceHi)
                .border(1.dp, if (error != null) Ink.Bad else Ink.LineHi, shape)
                .clickable(role = Role.Button, onClick = onPick).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LineIcon(Icons.Pin, 22.dp, Ink.Primary)
            Txt(near ?: stringResource(R.string.add_where_pick), 15f, Modifier.weight(1f), weight = if (near != null) 700 else 500, maxLines = 1)
            LineIcon(Icons.Chevron, 18.dp, Ink.Dim)
        }
        if (!mapHere) {
            val pct = PackText.percent(percent)
            val line = when (load) {
                null -> stringResource(R.string.w9_where_need_map)
                WhereLoad.RUNNING -> stringResource(R.string.w9_where_loading, pct)
                WhereLoad.PAUSED -> stringResource(R.string.pack_paused, pct)
                WhereLoad.STOPPED -> stringResource(R.string.pack_stopped, pct)
                WhereLoad.WAITING_WIFI -> stringResource(R.string.pack_waiting_wifi)
                WhereLoad.FAILED -> stringResource(R.string.pack_failed)
                WhereLoad.QUEUED -> stringResource(R.string.pack_queued)
            }
            Txt(line, 13f, color = if (load == WhereLoad.FAILED) Ink.Bad else Ink.Dim, line = 19f)
            if (wanted && load != null) Txt(stringResource(R.string.w9_where_opens), 13f, color = Ink.Dim, line = 19f)
        }
        if (error != null) Txt(error, 12.5f, color = Ink.Bad)
    }
}

/**
 * "כפתור 'בחר תמונות' ותמונות ממוזערות" (spec 07, the kind "תמונה"): the system picker and the camera, then the small
 * pictures of what was chosen; "לחיצה על תמונה מסירה אותה". [busy] while the chosen photos are being made small.
 */
@Composable
internal fun PhotosField(
    photos: List<PickedPhoto>, busy: Boolean, onGallery: () -> Unit, onCamera: () -> Unit, onRemove: (PickedPhoto) -> Unit,
) {
    val room = PhotoRules.room(photos.size) > 0 && !busy
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.w8_photo_label), 13.5f, Modifier.weight(1f), color = Ink.Dim, weight = 700)
            if (photos.isNotEmpty()) Txt(stringResource(R.string.w8_photo_count, photos.size, PhotoRules.MAX_PHOTOS), 13f, color = Ink.Dim)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PhotoButton(stringResource(R.string.w8_photo_pick), room, onClick = onGallery, modifier = Modifier.weight(1f))
            PhotoButton(stringResource(R.string.w8_photo_camera), room, onClick = onCamera, modifier = Modifier.weight(1f))
        }
        if (busy) Txt(stringResource(R.string.w8_photo_preparing), 13f, color = Ink.Dim)
        if (photos.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                photos.forEachIndexed { k, p ->
                    val label = stringResource(R.string.w8_photo_remove_cd, k + 1)
                    val shape = RoundedCornerShape(12.dp)
                    Box(
                        Modifier.size(88.dp).clip(shape).background(Ink.SurfaceHi).border(1.dp, Ink.LineHi, shape)
                            .clickable(role = Role.Button) { onRemove(p) }.semantics { contentDescription = label },
                    ) {
                        p.thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp).clip(CircleShape).background(Ink.Bg),
                            contentAlignment = Alignment.Center,
                        ) { LineIcon(Icons.Close, 12.dp, Ink.Text) }
                    }
                }
            }
            Txt(stringResource(R.string.w8_photo_remove_hint), 12.5f, color = Ink.Dim)
        }
        Txt(stringResource(R.string.w8_photo_privacy), 12.5f, color = Ink.Dim, line = 19f)
        Txt(stringResource(R.string.w8_photo_people), 12.5f, color = Ink.Dim, line = 19f)
    }
}

@Composable
private fun PhotoButton(text: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.heightIn(min = 52.dp).clip(shape).background(Ink.SurfaceHi).border(1.dp, Ink.LineHi, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(text, 15f, color = if (enabled) Ink.Primary else Ink.Dim, weight = 700, maxLines = 1) }
}

package app.skiin.community

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.planner.PlannerRules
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

/** "איפה על ההר": the chosen place's name, or "בחר נקודה על המפה"; without the site's map, why it cannot be chosen. */
@Composable
internal fun WhereRow(near: String?, mapHere: Boolean, onPick: () -> Unit, error: String?) {
    val shape = RoundedCornerShape(14.dp)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Txt(stringResource(R.string.add_where), 13.5f, color = Ink.Dim, weight = 700)
        if (!mapHere) {
            Txt(stringResource(R.string.add_where_no_map), 13.5f, color = Ink.Dim, line = 20f)
            return@Column
        }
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
        if (error != null) Txt(error, 12.5f, color = Ink.Bad)
    }
}

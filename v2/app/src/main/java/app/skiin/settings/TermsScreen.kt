package app.skiin.settings

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.ui.Card
import app.skiin.ui.Ink
import app.skiin.ui.Page
import app.skiin.ui.TopBar
import app.skiin.ui.Txt
import kotlinx.coroutines.launch

/** The terms document that ships with the app (spec 11, "תנאים"). */
object TermsRules {
    /** Not in the spec: the date of the shipped text, shown as "עודכן". Change it with [Rules.TERMS_VERSION]. */
    const val UPDATED = "2026-12-27"

    /** The sections, in order: heading and paragraph. */
    val SECTIONS = listOf(
        R.string.terms_h1 to R.string.terms_p1, R.string.terms_h2 to R.string.terms_p2,
        R.string.terms_h3 to R.string.terms_p3, R.string.terms_h4 to R.string.terms_p4,
        R.string.terms_h5 to R.string.terms_p5, R.string.terms_h6 to R.string.terms_p6,
        R.string.terms_h7 to R.string.terms_p7, R.string.terms_h8 to R.string.terms_p8,
    )
}

/**
 * "תנאי שימוש ופרטיות": the document with its date and a table of contents whose links jump to a section. It ships
 * with the app, so it shows without signal. A newer copy from the server is not fetched yet.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TermsScreen(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val marks = remember { TermsRules.SECTIONS.map { BringIntoViewRequester() } }
    val km = promiseKm(Rules.RECORDING_RANGE_KM)
    Page(gap = 16.dp) {
        TopBar(stringResource(R.string.set_terms), onBack)
        Txt(stringResource(R.string.terms_updated, TermsRules.UPDATED), 13f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim)
        Txt(stringResource(R.string.terms_draft), 13f, Modifier.padding(horizontal = 4.dp), color = Ink.Warn, line = 19f)
        Card(Modifier.fillMaxWidth(), pad = PaddingValues(vertical = 8.dp)) {
            Txt(stringResource(R.string.terms_toc), 13f, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = Ink.Dim, weight = 700)
            TermsRules.SECTIONS.forEachIndexed { i, (h, _) ->
                Txt(
                    "${i + 1}. " + stringResource(h), 15f,
                    Modifier.fillMaxWidth().heightIn(min = 44.dp)
                        .clickable(role = Role.Button) { scope.launch { marks[i].bringIntoView() } }
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    color = Ink.Primary, weight = 500,
                )
            }
        }
        TermsRules.SECTIONS.forEachIndexed { i, (h, p) ->
            Column(Modifier.fillMaxWidth().bringIntoViewRequester(marks[i]).padding(horizontal = 4.dp)) {
                Txt("${i + 1}. " + stringResource(h), 17f, Modifier.semantics { heading() }, weight = 800, line = 24f)
                val text = if (p == R.string.terms_p2) stringResource(p, km) else stringResource(p)
                Txt(text, 14.5f, Modifier.padding(top = 6.dp), color = Ink.Text, line = 22f)
            }
        }
    }
}

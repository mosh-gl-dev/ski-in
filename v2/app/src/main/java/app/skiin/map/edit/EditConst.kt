package app.skiin.map.edit

import app.skiin.core.sitedoc.ops.edit.EditConst as CoreConst

/**
 * Constants of the AI map edit on the screen side. The server address lives in one place only, core's
 * EditConst.BASE_URL; [BASE_URL] here is that same constant, so a later server swap is still a one-line change.
 */
object EditConst {
    /** The edit service (the PC harness through `adb reverse tcp:8787 tcp:8787` for now). */
    const val BASE_URL = CoreConst.BASE_URL

    // ---------------------------------------------------------------- files

    /** Assets of the edit rules (the other session ships them). Only rules.json is required. */
    const val ASSET_RULES = "edit/rules.json"
    const val ASSET_OPS_SCHEMA = "edit/ops_schema.json"
    const val ASSET_BATCH_SCHEMA = "edit/batch_schema.json"
    /** {"doc": "model-names/1", "names": [...]}: model names a prop or place may use. */
    const val ASSET_MODELS = "edit/models.json"

    /** The doc the map shows, as MapStore reads it: the asset, replaced by <external files>/maps/<site>.doc.json. */
    fun assetDoc(site: String) = "maps/$site.doc.json"
    fun assetHeights(site: String) = "maps/$site.heights.json"
    const val MAPS_DIR = "maps"
    fun docFileName(site: String) = "$site.doc.json"

    /** The personal layer (L3): filesDir/edits/<site>.ops.jsonl, one accepted batch per line. */
    const val PERSONAL_DIR = "edits"
    fun personalFileName(site: String) = "$site.ops.jsonl"

    // ---------------------------------------------------------------- behaviour

    /** How long "בטל שינוי אחרון" is offered after an accept. */
    const val UNDO_WINDOW_MS = 10_000L
    /** How often the base doc and the personal file are checked for a change (by content). */
    const val WATCH_MS = 1_500L
    /**
     * After the base doc changed, the folded doc is handed over a second time this long later: MapStore reloads the
     * pushed file on its own (every 0.7 s) and could otherwise draw it without the personal edits.
     */
    const val REEMIT_MS = 2_000L
    /**
     * After start, when the personal layer has edits, the folded doc is handed over again at these delays: on a
     * cold start MapStore's own first load (KeepMapLoaded) may land after EditMic's and draw the plain doc.
     */
    val START_REEMIT_MS = listOf(2_500L, 7_000L)
    /** A recognizer that comes back cancelled sooner than this never listened (shown as [EditTexts.SPEECH_DEAD]). */
    const val SPEECH_DEAD_MS = 1_200L
    /** Speech recognition language (RecognizerIntent.EXTRA_LANGUAGE). */
    const val SPEECH_LANG = "he-IL"

    // ---------------------------------------------------------------- look

    const val MIC_DP = 56
    /** The drawn size of a round chip; its touch target is [TOUCH_DP]. */
    const val CHIP_DP = 40
    /** The smallest touch target (Android accessibility: 48 dp). */
    const val TOUCH_DP = 48
    const val MIC_END_DP = 16
    /** Above the map screen's bottom row of pills (12 + 44 + 16). */
    const val MIC_BOTTOM_DP = 72
    const val SHEET_MARGIN_DP = 12
}

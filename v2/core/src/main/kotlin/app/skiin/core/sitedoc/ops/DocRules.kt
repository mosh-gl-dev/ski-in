package app.skiin.core.sitedoc.ops

/** tools/sitedoc/rules.json: what the JSON schema cannot say. The app ships a copy and passes its text to [parse]. */
@Suppress("UNCHECKED_CAST")
class DocRules(val raw: Map<String, Any?>) {

    private fun map(v: Any?): Map<String, Any?> = v as Map<String, Any?>
    private fun strs(v: Any?): List<String> = (v as List<*>).map { it as String }
    private fun d(v: Any?): Double = (v as Number).toDouble()

    val opsByKind: Map<String, List<String>> = map(raw["ops_by_kind"]).mapValues { strs(it.value) }
    val readOnlyKinds: List<String> = strs(raw["read_only_kinds"])
    val addKinds: List<String> = strs(raw["add_kinds"])
    val addNotYet: List<String> = strs(raw["add_not_yet"])
    val notYetOps: Map<String, String> = map(raw["not_yet_ops"]).mapValues { it.value as String }
    val pointKinds: List<String> = strs(raw["point_kinds"])
    val lineKinds: List<String> = strs(raw["line_kinds"])
    val propsByKind: Map<String, List<String>> = map(raw["props_by_kind"]).mapValues { strs(it.value) }
    val topLevelProps: List<String> = strs(raw["top_level_props"])
    val propTypes: Map<String, String> = map(raw["prop_types"]).mapValues { it.value as String }
    val textMax: Map<String, Int> = map(raw["text_max"]).mapValues { (it.value as Number).toInt() }
    val ranges: Map<String, Pair<Double, Double>> = map(raw["ranges"]).mapValues { (it.value as List<*>).let { r -> d(r[0]) to d(r[1]) } }
    val enums: Map<String, List<String>> = map(raw["enums"]).mapValues { strs(it.value) }
    val palette: Map<String, String> = map(raw["palette"]).mapValues { it.value as String }

    private val sp = map(raw["spatial"])
    private val bit = map(sp["amount_bit"])
    val siteEdgeKm = d(sp["site_edge_km"])
    val moveMaxM = d(sp["move_max_m"])
    val liftEndMoveMaxM = d(sp["lift_end_move_max_m"])
    val liftLenChangeMax = d(sp["lift_len_change_max"])
    val liftEndsMinM = d(sp["lift_ends_min_m"])
    val bitK = d(bit["k"])
    val bitMinM = d(bit["min_m"])
    val bitMaxM = d(bit["max_m"])
    val amountSome = d(sp["amount_some"])
    val amountLot = d(sp["amount_lot"])
    val amountMaxM = d(sp["amount_max_m"])
    val spanMDefault = d(sp["span_m_default"])
    val slopeStepM = d(sp["slope_step_m"])
    val slopeMin = d(sp["slope_min"])
    val besideDefault = sp["beside_default"] as String
    val pylonsAfterReshape: Any? = sp["pylons_after_reshape"]

    private val bt = map(raw["batch"])
    val maxOps = (bt["max_ops"] as Number).toInt()
    val maxRevert = (bt["max_revert"] as Number).toInt()
    val revertAlone = bt["revert_alone"] == true
    val replayOrphanCodes: List<String> = strs(bt["replay_orphan_codes"])

    private val dc = map(raw["diff_class"])
    val propsLive: Set<String> = strs(dc["PROPS_LIVE"]).toSet()
    val propsRebuild: Set<String> = strs(dc["PROPS_REBUILD"]).toSet()

    val errorCodes: Set<String> = map(raw["errors"]).keys

    companion object {
        fun parse(text: String) = DocRules(DocJson.parseObj(text))
    }
}

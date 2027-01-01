package app.skiin.core.sitedoc.ops.edit

/**
 * Constants of the AI map edit (one place, so a later server swap changes one line). The screen side
 * (app.skiin.map.edit) uses these too until they move to its own config.
 */
object EditConst {
    /**
     * Where the phone reaches the edit service. Dev transport A: the PC harness
     * (`python -I -X utf8 tools/ai/edit_harness.py serve --port 8787 [--dry]`) through `adb reverse tcp:8787 tcp:8787`.
     * Swap this for the real server later; nothing else holds the address.
     */
    const val BASE_URL = "http://127.0.0.1:8787"

    const val EDIT_PATH = "/edit"
    /** The Ski-In server (v2/server): the edit, and the submit after "אישור". */
    const val SERVER_EDIT_PATH = "/v1/edit"
    const val SERVER_SUBMIT_PATH = "/v1/edit/submit"
    /** Spec 10 ("מרחק למשקל 2 בתשובה"): within this many metres of a run's entry or a lift's bottom station, a report weighs 2. */
    const val WEIGHT2_M = 50.0
    /** Spec 10, "תוקף כרטיס הבנתי כך": a proposal can be approved for 10 minutes (the server's PENDING_MS). */
    const val PROPOSAL_VALID_MS = 10 * 60_000L
    /** Spec 10, rule 21 / spec 11: the proposer sees an undecided proposal dashed on the map for 30 days, then the mark goes. */
    const val PENDING_SHOWN_MS = 30L * 24 * 60 * 60_000L
    /** Spec 10, rule 18: within this many metres of a run or lift (or riding a lift leading to the run), a report weighs 1. */
    const val WEIGHT1_M = 300.0
    /** Spec 10, rule 18: only the last 30 minutes of the measured track count toward weight 2. */
    const val WEIGHT_WINDOW_MS = 30 * 60_000L
    const val HEALTH_PATH = "/health"

    const val CONNECT_TIMEOUT_MS = 3_000
    /** One turn can take two model calls (a validator retry) with adaptive thinking. */
    const val READ_TIMEOUT_MS = 60_000
    /**
     * GET /health: a short read timeout (the harness is single-threaded: while a turn runs, health waits for it,
     * and a health check must not hang for a minute).
     */
    const val HEALTH_TIMEOUT_MS = 3_000
    /**
     * The read timeout counts per read(), so a server or a half-dead tunnel that sends a byte now and then could hold
     * a call for ever. Every call also has a total deadline (connect + read timeout by default): a watchdog closes the
     * connection when it passes.
     */
    fun totalTimeoutMs(connectMs: Int, readMs: Int): Long = connectMs.toLong() + readMs

    /** The biggest answer body read (bytes). A real answer is a few kB; anything bigger is refused unread. */
    const val MAX_ANSWER_BYTES = 1 shl 20
    /** The longest text of the server shown to the user (reply_he, question_he), in code points. */
    const val REPLY_MAX = 300
    /** At most this many ask options are shown (only ids of the doc). */
    const val ASK_OPTIONS_MAX = 6
    /** A context point further than this from the site origin (metres) is no point (treated as unknown). */
    const val COORD_MAX_M = 1_000_000.0

    /** batch_schema.json properties (additionalProperties: false): only these keys of a personal line leave the phone. */
    val BATCH_KEYS = listOf("v", "batch", "site", "base_rev", "device", "seq", "t", "via", "req", "because", "ops", "res")
    /** batch_schema.json \$defs.res properties. */
    val RES_KEYS = listOf("id", "u", "at_m", "target")

    /** context.py's default camera span when the screen gives none (rules.json spatial.span_m_default). */
    const val SPAN_M_DEFAULT = 600.0

    /** The validation profile of the phone (rules.json not_yet_ops: terrain / clear_trees are NOT_YET here). */
    const val PROFILE = "phone"

    /** Who made a batch (batch_schema device); the phone has no stable device id in the doc yet. */
    const val DEVICE = "phone"

    /** batch_schema req: the user's words kept with a batch, cut as the harness cuts them. */
    /** The request text of a photo sent without words (the server uses the same). */
    const val PHOTO_SAY = "(תמונה)"
    val PHOTO_TYPES = setOf("image/jpeg", "image/png", "image/webp")
    /** Base64 characters at most (the server's limit; its body limit is 1.1 MB). */
    const val PHOTO_MAX_CHARS = 700_000
    /** The Ski-In server's body limit (v2/server web.py MAX_BODY), less a margin for the HTTP framing. */
    const val BODY_MAX = 1_090_000
    const val REQ_MAX = 300           // the Ski-In server takes 2-300 characters (v2/server README)
    const val REQ_MIN = 2
    /** Spec 10 rule 21 / spec 11: typed words are 5-300 characters; under 5 "שלח" stays off (an answer to a question excepted). */
    const val TYPED_MIN = 5

    /** context.py: finger candidates within this distance of a line (points use the same radius). */
    const val CAND_LINE_M = 80.0
    const val CAND_MAX = 6
    const val CAND_EXTRA_LIFTS = 4
    val CAND_KINDS = listOf("lift", "run", "seg", "place", "prop", "crowd", "note")

    /** File name of a site's personal layer inside the folder the app gives. */
    fun personalFileName(site: String) = "$site.personal.jsonl"
}

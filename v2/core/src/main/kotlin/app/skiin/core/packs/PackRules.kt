package app.skiin.core.packs

/**
 * Every number of the map downloads by country (spec 11, "מפות ואחסון" and "איפה אתה גולש בעיקר"; spec 10, rule 11),
 * once, by name. The downloader, the screens and their tests read them from here.
 */
object PackRules {
    /** The answer format of `GET /v1/maps/index` this app reads (v2/server/README.md, "Map packs per country"). */
    const val FORMAT = "skiin-maps/1"

    /**
     * The format of the catalogue bundled in the APK (assets/packs/index.json, written by
     * v2/tools/build_map_packs.py): the countries with their site count and size, for the first-run list offline.
     */
    const val CATALOG_FORMAT = "skiin-pack-catalog/1"

    /** Spec 10, rule 11: "רמת הפירוט ההתחלתית היא 'קלה'". */
    val DEFAULT_LEVEL = PackLevel.Light

    /**
     * The level "קלה" keeps every second node of the height grid, east and north (not in the spec; the same number
     * as LIGHT_EVERY in v2/server/skiin/maps.py).
     */
    const val LIGHT_EVERY = 2

    /** The step of the whole height grid, metres: a grid of another step is a thinned one already. */
    const val FULL_STEP_M = 100

    /** Spec 10, rule 11: "נדרש מקום פנוי של פי 1.5 מגודל ההורדה". */
    const val SPACE_FACTOR = 1.5

    /** Spec 10, rule 11: "עדכון מפה קטן לאתר, עד 1 MB, שנושא שינויים שהשרת פרסם, יורד בכל רשת ובלי שאלה". */
    const val SMALL_UPDATE_BYTES = 1_000_000L

    /** Spec 11: "שתי הורדות לכל היותר פועלות בו בזמן; השאר ממתינות בתור לפי סדר הלחיצה". */
    const val MAX_RUNNING = 2

    /** Spec 11: "הורדה נכשלה 3 פעמים: 'ההורדה לא הצליחה' עם 'נסה שוב'". */
    const val MAX_FAILS = 3

    /**
     * One MB as the screens count it (not in the spec): 1,000,000 bytes, the unit Android's own storage screens use,
     * so "פנויים במכשיר" agrees with the phone's settings.
     */
    const val MB = 1_000_000L
    const val GB = 1_000_000_000L

    /**
     * Spec 11, the globe: "עדכון קטלוג האתרים וגודלי החבילות, פעם ביום לכל היותר". The background check of the
     * index (and with it the update rules) runs at most this often.
     */
    const val INDEX_EVERY_MS = 24 * 3_600_000L

    /**
     * A screen that shows sizes and update badges ("מפות ואחסון", the first-run step, the download question) asks
     * for the index again when the kept one is older than this (not in the spec). The ETag makes an unchanged
     * index a 304 of a few bytes.
     */
    const val INDEX_SCREEN_MS = 60 * 60_000L

    /**
     * Spec 11: "אחרי חיבור ל-Wi-Fi ההורדה מתחילה בתוך 60 שניות בלי פעולה נוספת". While a download waits for Wi-Fi,
     * or for reception, the network is looked at this often (not in the spec, half the spec's minute).
     */
    const val NET_POLL_MS = 30_000L

    /** After a failed try, the next one waits this long, doubled per failure (not in the spec). */
    const val RETRY_FIRST_MS = 15_000L

    /** The progress notification and the screen are told of new bytes at most this often (not in the spec). */
    const val PROGRESS_EVERY_MS = 500L

    /** How long a file request may stay silent before it counts as cut (not in the spec). */
    const val CONNECT_MS = 15_000
    const val READ_MS = 30_000
}

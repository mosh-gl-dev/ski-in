package app.skiin.core

/**
 * Every number that changes behaviour, once, by name (spec: 10-rules-constants).
 * Screens and services read them from here and never hold a number of their own.
 */
object Rules {
    /** A position is usable when its reported accuracy is this good or better, in metres. */
    const val USABLE_ACCURACY_M = 25f

    /** Recording sample rate while moving. */
    const val SAMPLE_MOVING_MS = 1_000L

    /** A coarse position from the network is asked for this often. It is saved and never counts as usable. */
    const val NETWORK_FIX_MS = 30_000L

    /** An altitude-only record is written this often, with or without a position. */
    const val BARO_RECORD_MS = 5_000L

    /** Recording target: a usable position in at least this share of the 5-second windows. */
    const val TARGET_WINDOW_MS = 5_000L
    const val TARGET_WINDOW_SHARE = 0.90

    /** The service writes its state (screen, doze, power saving, satellites) this often. */
    const val HEARTBEAT_MS = 60_000L

    /** Buffered recording lines reach the disk at least this often. */
    const val FLUSH_MS = 5_000L

    // ---- shared by navigation (core/nav) and the reading of a day (core/day): one spec constant, one name.

    /** "מרחק הצמדה למסלול": a position this near a run's centre line is on it, metres. */
    const val RUN_SNAP_M = 45.0

    /** "מהירות שמתחתיה נחשב עצירה": 3 km/h, in m/s. Internal, never shown. */
    const val STOP_SPEED_MPS = 3 / 3.6

    /** "מהירות רכבל כשאין במפה זמן רכיבה" (spec 04, 13): drag lifts and carpets, and every other lift, m/s. */
    const val DRAG_LIFT_MPS = 2.5
    const val LIFT_MPS = 5.0

    // ---- navigation (core/nav). Spec names in Hebrew are those of the constants table.

    /** "קצב תכנון לגלישה": minutes for a kilometre of skiing, every grade. Internal, never shown. */
    const val NAV_PACE_MIN_PER_KM = 4.0

    /** "המתנה משוערת לכל רכבל": minutes; a busy lift's queue replaces it. */
    const val NAV_LIFT_WAIT_MIN = 4

    /** "סף רכבל עמוס": a queue of this many minutes or more makes a lift busy. */
    const val NAV_BUSY_QUEUE_MIN = 5

    /** "גיל מרבי למצב רכבלים בלי הערה": an older queue report is not counted. */
    const val NAV_STATUS_MAX_AGE_MS = 15 * 60_000L

    /** "אזהרת סגירה של רכבל": arriving this close before a lift closes is warned about. */
    const val NAV_CLOSING_WARN_MS = 30 * 60_000L

    /** "מרחק הצמדה של נקודה במפה למסלול או לתחנה", metres. */
    const val NAV_POINT_SNAP_M = 150f

    /** "סף סטייה ממסלול": farther than this from the current and the next leg, for this long. */
    const val NAV_OFF_ROUTE_M = 40f
    const val NAV_OFF_ROUTE_MS = 10_000L

    /** "מרחק הגעה ליעד", metres. Arriving at a friend is this far from their point now (spec 04, "הגעה"). */
    const val NAV_ARRIVE_M = 30f

    /** "חישוב מחדש כשחבר שמנווטים אליו זז": metres from the point the route leads to. */
    const val NAV_FRIEND_MOVED_M = 200f

    /**
     * Not in the spec: the shortest time between two new routes because the friend moved. A friend skiing away
     * passes 200 m every 20 to 40 seconds; without this the route and the strip "היעד זז" would change all the
     * time. A move inside this time is taken when it ends.
     */
    const val NAV_FRIEND_RETARGET_GAP_MS = 60_000L

    /** "מרחק מחכה ביעד": a friend this close to the destination, metres, is at it. */
    const val NAV_FRIEND_WAITING_M = 100.0

    /** "הנחיית קול ראשונה / שנייה לפני התפצלות או סוף קטע גלישה", metres along the run. */
    const val NAV_PROMPT_FIRST_M = 300f
    const val NAV_PROMPT_SECOND_M = 50f

    /** "הנחיית קול לפני סוף קטע רכבל", seconds before the station. */
    const val NAV_PROMPT_LIFT_S = 60f

    /** "זמן שבו אותה הנחיית קול אינה חוזרת". */
    const val NAV_PROMPT_REPEAT_MS = 60_000L

    /** "הצמדה רצופה לקטע הבא שמסמנת מעבר קטע". */
    const val NAV_NEXT_LEG_SNAP_MS = 10_000L

    /** "מרחק מתחנה תחתונה שמסמן הגעה לקטע רכבל"; inside it nobody is told they left the route. */
    const val NAV_STATION_M = 50f

    /** "התאמת גובה לקצה קטע בלי מיקום שמיש", metres. */
    const val NAV_ALT_MATCH_M = 45f

    /** "עלייה נטו שמסמנת עלייה לרכבל בלי מיקום שמיש", metres. */
    const val NAV_ALT_BOARD_RISE_M = 25f

    /** Spec 04: without a position a lift leg is done this far below its top station, metres. */
    const val NAV_ALT_LIFT_TOP_M = 5f

    /** "דיוק מיקום שנחשב אות חלש ... במשך 10 שניות": after this long without a usable position the altitude leads. */
    const val NAV_NO_FIX_MS = 10_000L

    /** "מספר קטעים מרבי שמוצג בבת אחת"; the rest goes into a "+N" cell. */
    const val NAV_LEGS_SHOWN = 6

    // Not in the spec: how the network of a site is put together.

    /** A network node every so many metres along a run. */
    const val NAV_NODE_STEP_M = 25f

    /** Two runs this close are one snow field: one can cross from one to the other, metres. */
    const val NAV_JOIN_RUN_M = 35f

    /** From a lift station one gets this far to a run or to another lift, metres. */
    const val NAV_JOIN_STATION_M = 100f

    /** Nobody crosses from one line to another when the ground there is more than this higher, metres. */
    const val NAV_JOIN_MAX_RISE_M = 10f

    /** Crossing between lines costs the router this much (never shown): seconds, plus metres at this pace. */
    const val NAV_JOIN_BASE_S = 10f
    const val NAV_JOIN_MPS = 1.0f

    /** A run piece is travelled against the way it was drawn only when the ground rises more than this along it, metres. */
    const val NAV_RUN_WRONG_WAY_M = 15f

    /** A lift's drawn start is its top only when the ground there is this much higher, metres. */
    const val NAV_LIFT_WRONG_WAY_M = 12f

    /** A run piece shorter than this is not a leg of its own when a neighbour leg is at least as hard, metres. */
    const val NAV_SHORT_PIECE_M = 150f

    /** A run piece shorter than this with no ski leg beside it (between two lifts, at the destination) is walked and is no leg, metres. */
    const val NAV_WALKED_PIECE_M = 75f

    /** A position counts for another leg than the current one only when it is this much nearer to it, metres. */
    const val NAV_CLEARLY_NEARER_M = 5f

    // ---- guidance while skiing (core/nav/NavGuide, app/nav)

    /** "משך הפס 'יצאת מהמסלול' ושאר ההודעות על שינוי במסלול הניווט". */
    const val NAV_NOTICE_MS = 30_000L

    /** "משך מסך 'הגעת'": after it guidance ends by itself. */
    const val NAV_ARRIVED_SHOW_MS = 10_000L

    /** "אורך מרבי של הנחיית קול". Other apps' music gets its sound back twice this long after a prompt began, should the speech engine never say it ended. */
    const val NAV_PROMPT_MAX_MS = 5_000L

    /** "מחיקת מסלול פעיל בלי תנועה": guidance ends by itself after this long without moving. */
    const val NAV_IDLE_END_MS = 3 * 3_600_000L

    /** Not in the spec: the lock-screen line of guidance shows a new arrival time at most this often. */
    const val NAV_NOTIFICATION_ETA_MS = 60_000L

    /** Not in the spec: guidance looks at the clock this often when no position arrives (notices end, "הגעת" ends). */
    const val NAV_TICK_MS = 1_000L

    // Not in the spec: the navigation simulation of More > "פיתוח" (core/nav/RouteSim).

    /** The simulated skier lives this many times faster than the clock on the wall. */
    const val NAV_SIM_SPEEDUP = 20

    /** Seconds the simulated skier stands at the bottom station before a lift moves. */
    const val NAV_SIM_QUEUE_S = 60

    /** The simulated positions are this far off the line, metres (one standard deviation), with this claimed accuracy. */
    const val NAV_SIM_NOISE_M = 2f
    const val NAV_SIM_ACCURACY_M = 5f

    /** The simulated wrong turn: on the first ski leg at least this long, this share of the way down, sideways at this pace, at most this long. */
    const val NAV_SIM_DETOUR_MIN_LEG_M = 600f
    const val NAV_SIM_DETOUR_AT = 0.4f
    const val NAV_SIM_DETOUR_MPS = 3f
    const val NAV_SIM_DETOUR_MAX_S = 40
    /** "התחל ניווט" and "סיום הניווט": the heights of the two buttons, in logical pixels (spec 10, navigation). */
    const val NAV_START_BUTTON_DP = 60
    const val NAV_END_BUTTON_DP = 56
    /** The quick destination lists show at most this many places, the nearest in minutes first. */
    const val NAV_QUICK_SHOWN = 30
    /** The guidance screen waits this long for guidance that was just asked for before it closes again. */
    const val NAV_START_WAIT_MS = 3_000L
    /** A voice prompt that could not begin this long after its moment is not said at all (the opening one is due "בתוך 3 שניות"). */
    const val NAV_PROMPT_LATE_MS = 3_000L
    /** A position this old is no longer where the skier is: it moves the marker and nothing else. */
    const val NAV_FIX_MAX_AGE_MS = 10_000L
    /**
     * Not in the spec (04, "רכבל או מסלול גלישה בהמשך שנסגר" gives no delay): a run or lift ahead must stay closed this
     * long, on the guidance clock, before it replaces the route, so a state that flaps (or yesterday's kept state that a
     * fresh one replaces a moment later) never re-plans on its own.
     */
    const val NAV_CLOSED_SETTLE_MS = 15_000L

    // ---- reading a recorded day (core/day). Spec 13-position-cleanup, "טבלת הקבועים של הניקוי", and the
    // run rules of 10-rules-constants. Speeds are thresholds of the computation only and are never shown.

    /** "דיוק מרבי למיקום לתצוגה בלבד", metres (with a measured speed). */
    const val DAY_DISPLAY_ACCURACY_M = 50f

    /** "הפרש זמן שנחשב כפילות". */
    const val DAY_DUPLICATE_MS = 500L

    /** "מהירות מרבית בין שתי נקודות": 120 km/h, in m/s. */
    const val DAY_MAX_SPEED_MPS = 120 / 3.6

    /** "מהירות מרבית ברכבל" and the top of "מהירות להצמדה לרכבל": 47 km/h, in m/s. */
    const val DAY_LIFT_MAX_SPEED_MPS = 47 / 3.6

    /** "מרווח הדיוק בבדיקת קפיצה": twice the sum of both accuracies plus this many metres. */
    const val DAY_JUMP_ACC_FACTOR = 2.0
    const val DAY_ACC_EXTRA_M = 5.0

    /** "תאוצה מרבית": m/s², between points at most so far apart in time and above this speed (43 km/h). */
    const val DAY_MAX_ACCEL_MPS2 = 14.0
    const val DAY_ACCEL_MAX_DT_MS = 5_000L
    const val DAY_ACCEL_MIN_SPEED_MPS = 43 / 3.6

    /** "זמן מרבי בין נקודות לבדיקת המהירות". */
    const val DAY_SPEED_CHECK_MAX_MS = 120_000L

    /** "זמן מרבי לאישור נקודה". */
    const val DAY_CONFIRM_MS = 10_000L

    /** "בדיקת משולש": the way through the middle points is this many times the direct one; "אורך מרבי של קפיצה שחוזרת". */
    const val DAY_TRIANGLE_RATIO = 5.0
    const val DAY_JUMP_MAX_POINTS = 4

    /** "סטייה בין גובה המפה לגובה הנקי שדוחה נקודה", metres. */
    const val DAY_MAP_ALT_REJECT_M = 60.0

    /** "נקודות עוקבות שקובעות מקום חדש": 5, or 3 over this long. */
    const val DAY_NEW_PLACE_POINTS = 5
    const val DAY_NEW_PLACE_FEW_POINTS = 3
    const val DAY_NEW_PLACE_FEW_MS = 10_000L

    /** "התאמה בין מהירות נמדדת למהירות שבין הנקודות": 30 percent or 18 km/h, the larger. */
    const val DAY_SPEED_MATCH_SHARE = 0.30
    const val DAY_SPEED_MATCH_MPS = 18 / 3.6

    /** "זמן בלי אות שאחריו המיקום מתייצב" and "משך ההתייצבות". */
    const val DAY_SETTLE_AFTER_MS = 30_000L
    const val DAY_SETTLE_MS = 3_000L

    /** "שינוי גובה מרבי", metres a second. */
    const val DAY_MAX_ALT_RATE_MPS = 10.0

    /** "התעלמות מגובה לווייני אחרי חזרת אות". */
    const val DAY_GPS_ALT_IGNORE_MS = 150_000L

    /** "סף צבירה של הפרש גובה", with and without a pressure sensor, metres. */
    const val DAY_ALT_COUNT_M = 5.0
    const val DAY_ALT_COUNT_NO_BARO_M = 10.0

    /** "תיקון קנה המידה של הגובה מול תחנות". */
    const val DAY_ALT_SCALE_MIN = 0.92
    const val DAY_ALT_SCALE_MAX = 1.08

    /** "מרחק מזערי לצבירת מרחק נמדד": the point's accuracy and at least this, metres. */
    const val DAY_MEASURED_STEP_M = 8.0

    /** "רדיוס כניסה לעמידה", "משך כניסה לעמידה", "מספר מיקומים מזערי לכניסה לעמידה". */
    const val DAY_STAND_ENTER_M = 20.0
    const val DAY_STAND_ENTER_MS = 20_000L
    const val DAY_STAND_MIN_POINTS = 2

    /** "רדיוס יציאה מעמידה": metres, or this many times the point's accuracy; "נקודות עוקבות לאישור יציאה". */
    const val DAY_STAND_EXIT_M = 30.0
    const val DAY_STAND_EXIT_ACC_FACTOR = 1.5
    const val DAY_STAND_EXIT_POINTS = 2

    /** "קצב גובה שמסיים עמידה" (also what keeps a stand from starting): m/s as the mean over this long. */
    const val DAY_MOVING_ALT_RATE_MPS = 0.3
    const val DAY_MOVING_ALT_MS = 30_000L

    /** "מרחק הצמדה לרכבל", "סטיית כיוון מרבית ברכבל". */
    const val DAY_LIFT_SNAP_M = 22.0
    const val DAY_LIFT_HEADING_DEG = 32.0

    /** "מרחק קצה של פער מקו רכבל או מתחנה" and "פתיחת רכיבה ליד תחנה": metres, and the seconds of matching points. */
    const val DAY_STATION_M = 50.0
    const val DAY_RIDE_OPEN_STATION_MS = 10_000L

    /** "פתיחת רכיבה באמצע הקו, בעלייה". */
    const val DAY_RIDE_OPEN_MID_MS = 30_000L
    const val DAY_RIDE_OPEN_MID_RISE_M = 10.0

    /** "פתיחת רכיבה בכיוון ההפוך באמצע הקו, ברכבל סגור". */
    const val DAY_RIDE_OPEN_DOWN_MS = 75_000L
    const val DAY_RIDE_OPEN_DOWN_M = 200.0

    /** "מרחק מהקו שמסיים רכיבה": metres, at this many points over this long; "חזרה לאחור שמסיימת רכיבה". */
    const val DAY_RIDE_LEAVE_M = 40.0
    const val DAY_RIDE_LEAVE_POINTS = 3
    const val DAY_RIDE_LEAVE_MS = 4_000L
    const val DAY_RIDE_BACK_M = 40.0

    /** "סטיית כיוון מרבית במסלול", "שיפוע מרבי לתנועה נגד כיוון המסלול". */
    const val DAY_RUN_HEADING_DEG = 70.0
    const val DAY_FLAT_SLOPE = 0.05

    /** "מעבר למסלול שכן": nearer by this much for this long; at the end of a run it is one price of a change. */
    const val DAY_RUN_SWITCH_M = 15.0
    const val DAY_RUN_SWITCH_MS = 10_000L

    /** "שינוי גובה נטו שמחליף מקטע ומסווג חור": metres up, metres down. */
    const val DAY_SEGMENT_UP_M = 25.0
    const val DAY_SEGMENT_DOWN_M = 20.0

    /** "קצב עלייה מזערי למקטע רכבל בלי רכיבה שנפתחה", m/s. */
    const val DAY_LIFT_MIN_CLIMB_MPS = 0.25

    /** "עצירה בלי מיקום": at least this long, less than the moving rate in every 30 s and than this in every 10 minutes. */
    const val DAY_STILL_MIN_MS = 60_000L
    const val DAY_STILL_RANGE_M = 9.0
    const val DAY_STILL_RANGE_MS = 600_000L

    /** "תנועה בלי גלישה": median below 7 km/h for this long with under half the points on a run; or few points near the map on flat ground. */
    const val DAY_WALK_SPEED_MPS = 7 / 3.6
    const val DAY_WALK_MIN_MS = 60_000L
    const val DAY_WALK_ON_RUN_SHARE = 0.5
    const val DAY_OFF_MAP_SHARE = 0.10
    const val DAY_OFF_MAP_M = 100.0
    const val DAY_SKI_SLOPE = 0.08

    /** "נסיעה ברכב": starts or ends this far from every run. */
    const val DAY_VEHICLE_FAR_M = 200.0

    /** "ירידה בלי מיקום שנספרת": ends this near a run or a station, no closed lift that fits within this of an end. */
    const val DAY_UNKNOWN_RUN_END_M = 100.0
    const val DAY_UNKNOWN_RUN_LIFT_M = 300.0

    /** "פער שמחובר בקו ישר ונחשב נמדד", "פער קצר על אותו רכבל או מסלול", "עלייה מותרת בפער קצר על אותו מסלול". */
    const val DAY_MEASURED_GAP_MS = 10_000L
    const val DAY_SHORT_GAP_MS = 60_000L
    const val DAY_SHORT_GAP_RISE_M = 5.0

    /** "התאמת גובה מוחלט לתחנת רכבל", "התאמת הפרש הגובה ברכיבה ובירידה משוערות": metres, or a share. */
    const val DAY_ALT_MATCH_M = 45.0
    const val DAY_DROP_MATCH_M = 30.0
    const val DAY_DROP_MATCH_SHARE = 0.15

    /** "קצב עלייה סביר ברכיבה משוערת", "משך רכיבה סביר", "הכרעה בין רכבל למסלול בירידה": against the map's ride. */
    const val DAY_RIDE_RATE_MIN = 0.6
    const val DAY_RIDE_RATE_MAX = 1.6
    const val DAY_RIDE_TIME_MIN = 0.5
    const val DAY_RIDE_TIME_MAX = 2.0
    const val DAY_RIDE_DOWN_TIME_MIN = 0.8
    const val DAY_RIDE_DOWN_TIME_MAX = 1.3

    /** "רכבל שטוח": a lift whose stations differ by less than this is never completed from the altitude, metres. */
    const val DAY_FLAT_LIFT_M = 25.0

    /** "משך מרבי של רכיבה משוערת", "משך מרבי של ירידה משוערת", "אורך מרבי של ירידה משוערת". */
    const val DAY_EST_RIDE_MAX_MS = 30 * 60_000L
    const val DAY_EST_RUN_MAX_MS = 10 * 60_000L
    const val DAY_EST_RUN_MAX_M = 3_000.0

    /** "מהירות ממוצעת סבירה בירידה משוערת": up to 86 km/h, in m/s (from the stop speed). */
    const val DAY_EST_RUN_MAX_SPEED_MPS = 86 / 3.6

    /** "מתחנה אל מיקום שמיש קרוב", "מסוף מסלול אל תחנה, בקו ישר". */
    const val DAY_STATION_HOP_M = 400.0
    const val DAY_STATION_HOP_MS = 180_000L
    const val DAY_RUN_END_TO_STATION_M = 100.0

    /** "דרך שנייה סבירה": leaves the shortest way by more than this, metres. */
    const val DAY_SECOND_PATH_M = 100.0

    /** "מרחק מרבי של דרך מנקודת עדות": this many times the point's accuracy. */
    const val DAY_EVIDENCE_ACC_FACTOR = 2.0

    /** "קטע שטוח שמתקדם בקצב אחיד", "תוספת פניות לאורך משוער של ירידה". */
    const val DAY_FLAT_UNIFORM_M = 150.0
    const val DAY_TURNS_FACTOR = 1.1

    /** "אורך מינימלי לירידה", "הפרש גובה מינימלי לירידה". */
    const val DAY_RUN_MIN_M = 300.0
    const val DAY_RUN_MIN_DROP_M = 50.0

    /** "אורך / משך מינימלי לירידה רצופה כשירה", "עצירה שמפצלת ירידה רצופה". */
    const val DAY_CONT_RUN_M = 800.0
    const val DAY_CONT_RUN_MS = 90_000L
    const val DAY_CONT_SPLIT_MS = 20_000L

    /** "משך מינימלי למנוחה", "מרחק לזיהוי מקום מנוחה". */
    const val DAY_REST_MIN_MS = 5 * 60_000L
    const val DAY_REST_PLACE_M = 100.0

    // Not in the spec: how a day reader ties the runs of a site together (the first app's values).

    /** A network node every so many metres along a run; two runs this close are one snow field. */
    const val DAY_NODE_STEP_M = 25.0
    const val DAY_JOIN_RUN_M = 38.0

    /** One does not cross to a run that lies this much higher, metres. */
    const val DAY_JOIN_UP_M = 12.0

    /** The barometer's level is tied to the map only with this many positions on runs. */
    const val DAY_LEVEL_MIN_POINTS = 10

    /** "שינוי גובה שמסיים עמידה, בלי חיישן לחץ": metres, lasting this long. */
    const val DAY_NO_BARO_MOVING_M = 25.0
    const val DAY_NO_BARO_MOVING_MS = 60_000L

    /** "חציון הגובה הלווייני בלי חיישן לחץ" (the altitude line takes the middle one of this many samples). */
    const val DAY_ALT_MEDIAN_POINTS = 5

    /** "נקודות לחציון של רמת הגובה ההתחלתית": this many first usable positions give an altitude even inside the ignore time. */
    const val DAY_FIRST_LEVEL_POINTS = 10

    /** "מדרגות גובה" of the cleanup report: a change of more than "שינוי גובה מרבי" metres within this long. */
    const val DAY_ALT_STEP_MS = 2_000L

    // Not in the spec: the day reader's own thresholds. Each is a default that waits for the owner.

    /** The boot clock fell back this much more than the wall clock did: a restart of the phone, not a late line. */
    const val DAY_RESTART_MS = 5_000L

    /** Altitude samples further apart than this are not smoothed together. */
    const val DAY_ALT_SMOOTH_MS = 30_000L

    /** A day with fewer pressure records than this is read from the satellites' altitude. */
    const val DAY_BARO_MIN_RECORDS = 20

    /** A pressure outside this is a broken sensor, hPa; a satellite altitude outside this is no altitude, metres. */
    const val DAY_PRESSURE_MIN_HPA = 300f
    const val DAY_PRESSURE_MAX_HPA = 1100f
    const val DAY_GPS_ALT_MIN_M = -500.0
    const val DAY_GPS_ALT_MAX_M = 9000.0

    /** Two positions closer than this give no direction of travel, metres. */
    const val DAY_HEADING_MIN_M = 3.0

    /** A ride opens although the altitude went this much the other way (the noise of the sensor), metres. */
    const val DAY_RIDE_OPEN_ALT_SLACK_M = 3.0

    /** A stop without a position is taken for one only when this share of it lies this near its usual height, metres. */
    const val DAY_STILL_CORE_M = 3.0
    const val DAY_STILL_CORE_SHARE = 0.6

    /** Two stops this close in time are one. */
    const val DAY_JOIN_STOPS_MS = 15_000L

    /** A climb starts and ends this far from the turn of the altitude (the queue is not the ride), metres. */
    const val DAY_CLIMB_EDGE_M = 5.0

    /** A position speaks for the start or the end of a climb while the altitude stays within this of it, metres. */
    const val DAY_ANCHOR_ALT_M = 15.0

    /** Two sections of a lift whose ends are this close are one line, metres. */
    const val DAY_LIFT_SECTIONS_MEET_M = 30.0

    /** Another run within reach for this long beside an estimated way makes the run unsure, metres. */
    const val DAY_BESIDE_RUN_M = 150.0

    /** A stretch shorter than this between two stops is nothing. */
    const val DAY_MIN_LEG_MS = 5_000L

    /** A run crossed for less than this is not named in a descent, metres (the first app's value). */
    const val DAY_MIN_RUN_PIECE_M = 90.0

    /** Walking or driving is told from skiing, and a climb off the lifts from a lift, only with this many positions. */
    const val DAY_MIN_CLASS_POINTS = 5

    /** The level takes one position per this long, so a long stand does not outweigh the day. */
    const val DAY_LEVEL_EVERY_MS = 5_000L

    /** The scale of the altitude is fitted only when the positions spread over this much height (standard deviation), metres. */
    const val DAY_LEVEL_SPREAD_M = 150.0

    /** The level is read every so long from the positions within this of that time, when there are this many. */
    const val DAY_LEVEL_STEP_MS = 30 * 60_000L
    const val DAY_LEVEL_WINDOW_MS = 45 * 60_000L
    const val DAY_LEVEL_KNOT_POINTS = 5

    /** A lift that only the altitude saw is believed only this near in time to a named lift or to a counted descent. */
    const val DAY_LONELY_LIFT_MS = 100 * 60_000L

    // ---- first screens (app.skiin.onboard, home, settings). Spec names in Hebrew are those of the constants table.

    /** "טווח ההקלטה", km as the crow flies from a resort's centre. The one distance the texts and the recording share. */
    const val RECORDING_RANGE_KM = 100

    /** "חלון 'היה באתר לאחרונה'": inside it the home screen is the one of a resort. */
    const val RECENT_RESORT_MS = 24 * 3_600_000L

    /** "בדיקה גסה מחוץ לטווח ההקלטה", hours. Also built into the privacy screen's first step. */
    const val COARSE_CHECK_HOURS = 6

    /** "זמן מרבי של מסך עלייה". */
    const val SPLASH_MAX_MS = 2_000L

    /** "סף הצגת פס ההתקדמות במסך עלייה": a load shorter than this shows no progress bar. */
    const val SPLASH_PROGRESS_AFTER_MS = 400L

    /** Spec 01, "מסך עלייה": the cabin goes up the lift line once in this long. */
    const val SPLASH_CABIN_CYCLE_MS = 2_800

    /** Spec 02: the first run has this many steps (the fourth is "איפה אתה גולש בעיקר"). */
    const val ONBOARDING_STEPS = 4

    /** Spec 02, "הרשאות": after this many refusals Android shows no more window and the card opens the settings. */
    const val PERMISSION_ASKS_BEFORE_SETTINGS = 2

    /** Not in the spec: a refusal that comes back faster than this was given by Android itself, with no window shown. */
    const val PERMISSION_INSTANT_REFUSAL_MS = 350L

    /** "המתנה לבדיקת מיקום בסיום ההרשאות". */
    const val ONBOARDING_LOCATION_WAIT_MS = 5_000L

    /** Spec 02: the version of the terms document that is packed in the app; saved with the user's consent. */
    const val TERMS_VERSION = 1

    /** Spec 03: the group strip shows this many figures; the rest is "+N". */
    const val GROUP_STRIP_FACES = 4

    /** "עיגול מטרים של ירידה מצטברת", m: how a day's or a holiday's total drop is shown. */
    const val DROP_ROUND_M = 10

    // ---- the map screen, the plan screen and the development screens (app.skiin.map, nav, dev). Not in the spec.

    /** How often the open map looks whether the edited map file changed (the quick edit loop). */
    const val MAP_RELOAD_CHECK_MS = 700L

    /** A route is shown on the map from this far out at least, so that a short one is not shown from too close, metres. */
    const val MAP_ROUTE_VIEW_MIN_M = 1_500.0

    /** The view from above: nothing is shown from nearer than this many metres across, and a shown rectangle takes this share of the screen. */
    const val MAP_TOP_MIN_SPAN_M = 200.0
    const val MAP_TOP_FILL = 0.92f

    /** The view from above: the zoom limits, in pixels per metre. */
    const val MAP_TOP_MIN_SCALE = 0.01f
    const val MAP_TOP_MAX_SCALE = 8f

    /** The view from above: lift codes, names of villages and peaks, and all other names appear from this zoom, pixels per metre. */
    const val MAP_TOP_LIFT_NAMES_FROM = 0.035f
    const val MAP_TOP_MAJOR_NAMES_FROM = 0.03f
    const val MAP_TOP_MINOR_NAMES_FROM = 0.12f

    /** The view from above: ground shown round a route, metres. */
    const val MAP_TOP_ROUTE_MARGIN_M = 250.0

    /** The day screen lists at most this many of the newest recorded days. */
    const val DEV_DAY_FILES_SHOWN = 30

    /** Not in the spec: how often an open screen reads the phone's state again (location switch, battery exemption). */
    const val PHONE_STATE_REFRESH_MS = 2_000L

    // ---- "הגלישות שלי": holidays, statistics and the day's time line (core/trips, app.skiin.history, stats, data).
    // Spec 06-history-stats and the constants table of 10-rules-constants.

    /** "ימים בלי ירידה שמותרים בתוך חופשה": calendar days with no descent between two ski days of one holiday. */
    const val TRIP_MAX_IDLE_DAYS = 3

    /** "ימים בלי ירידה שסוגרים חופשה": whole calendar days with no descent after the last ski day. */
    const val TRIP_CLOSE_AFTER_DAYS = 4

    /** "מרחק מרבי בין אתרים באותה חופשה", km from the site of the first day. */
    const val TRIP_MAX_SITE_KM = 100.0

    /** "תחילת עונה": the month a season starts in, on its first day (1 July). */
    const val SEASON_START_MONTH = 7

    /** "סף הצגת שלדים בקריאה מהטלפון": a load from the phone that takes longer shows grey skeletons. */
    const val SKELETON_AFTER_MS = 300L

    /** The height of Everest, metres: the strip "ירדת יותר מ-N פעמים את גובה האוורסט". */
    const val EVEREST_M = 8_849

    /** The line "מתוכם X ק״מ משוערים לפי המפה" is shown from this many estimated metres. */
    const val ESTIMATED_SHOWN_FROM_M = 100.0

    /** A rest this long that starts inside the lunch window is "הפסקת צהריים"; the window is minutes of the site's day (11:30 to 14:30). */
    const val LUNCH_MIN_MS = 30 * 60_000L
    const val LUNCH_FROM_MIN = 11 * 60 + 30
    const val LUNCH_TO_MIN = 14 * 60 + 30

    /** The day's time line: the first descents that are always shown, and the shortest row of others that folds. */
    const val TIMELINE_OPEN_RUNS = 2
    const val TIMELINE_FOLD_MIN_ROWS = 4

    /** The two middle hours under the day's strip are rounded to this many minutes. */
    const val STRIP_HOUR_ROUND_MIN = 5

    /** Day names ("היום הראשון") and counts ("שלושה ימים") are written in words up to this number. */
    const val WORDS_UP_TO = 10

    /** "לפי עונה" shows this many of the last seasons; more scroll sideways. */
    const val SEASONS_SHOWN = 5

    /**
     * The version of the cleanup rules a stored day was computed with. Raising it makes every stored day be
     * computed again from its raw recording on the next start.
     */
    const val DAY_RULES_VERSION = 1

    /** Not in the spec: a recording day belongs to a site when its positions are within the site's radius plus this, km. */
    const val DAY_SITE_MARGIN_KM = 5.0

    /** Not in the spec: how many usable positions of a day are looked at to find its site. */
    const val DAY_SITE_SAMPLE = 200

    // ---- recording that starts and stops by itself (core/sites, app.skiin.rec). Spec 10-rules-constants:
    // the glossary, the constants table and rule 6. The range itself is RECORDING_RANGE_KM above.

    /** "שולי שטח האתר": the area of a site is its outline and this much around it, km. */
    const val SITE_MARGIN_KM = 2

    /** "תוקף באתר": the last good position says "at the site" for this long when the recording is not active. */
    const val AT_SITE_VALID_MS = 10 * 60_000L

    /** "בדיקת הגעה בתוך טווח ההקלטה": the light check in the background, inside the range. */
    const val CHECK_IN_RANGE_MS = 15 * 60_000L

    /** "בדיקה גסה מחוץ לטווח ההקלטה": the only check far from the ski sites. The privacy screen shows its hours. */
    const val CHECK_FAR_MS = 6 * 3_600_000L

    /** "גיל בדיקה גסה שמונע בדיקה נוספת בפתיחת האפליקציה", far from the ski sites. */
    const val OPEN_CHECK_AFTER_MS = 30 * 60_000L

    /** "השהיה לפני עצירה עצמית מחוץ לטווח": this long outside the anchor's range, without a break. */
    const val SELF_STOP_AFTER_MS = 10 * 60_000L

    /** "אזורי גידור גאוגרפי רשומים בו-זמנית": the nearest sites that are watched at one time. */
    const val GEOFENCE_MAX = 100

    /** "חזרת שירות ההקלטה אחרי אתחול": the recording is back this soon after the first unlock. */
    const val BOOT_RESTART_MS = 60_000L

    /** "משך הצגת ההתראה ההקלטה נעצרה". */
    const val STOPPED_NOTE_MS = 10 * 60_000L

    /** "שעת התזכורת אחרי עצירה ידנית": 08:00, minutes of the day. */
    const val STOP_REMINDER_MIN = 8 * 60

    /** "שעות שקט להתראות": 22:00 to 07:00 of the phone's clock, minutes of the day. */
    const val QUIET_FROM_MIN = 22 * 60
    const val QUIET_TO_MIN = 7 * 60

    /** Owner decision (privacy screen, step 3): after an arrival the recording starts at the first opening of the app. False starts it at the arrival itself. */
    const val REC_START_NEEDS_OPEN = true

    /** Not in the spec: a check's position this accurate or better can tell that the phone is in the area of a site, metres. */
    const val CHECK_SITE_ACCURACY_M = 500f

    /** Not in the spec: a check's position this accurate or better can tell inside or outside the recording range, metres. */
    const val CHECK_RANGE_ACCURACY_M = 25_000f

    /** Not in the spec: a position moving faster than this (144 km/h: a plane, not a skier or a car) cannot tell a site, m/s. Internal, never shown. */
    const val SITE_MAX_SPEED_MPS = 40f

    /** Not in the spec: a check uses a position the phone already has when it is this fresh, and gives up waiting for one after the timeout. */
    const val CHECK_FIX_MAX_AGE_MS = 2 * 60_000L
    const val CHECK_FIX_TIMEOUT_MS = 20_000L

    /** Not in the spec: inside the range, opening the app runs a check when the last one is older than this. */
    const val OPEN_CHECK_GAP_MS = 60_000L

    /** Not in the spec: while recording, the place (site, range) is worked out from a usable position this often. */
    const val REC_PLACE_EVERY_MS = 10_000L

    // ---- anonymous segments (spec 12 "איך מיקומים נשמרים בלי קשר לאדם", spec 10 rule 19 and the constants table,
    // spec 13 "מה נשלח לשרת"). Code: core/segments, app/segments.

    /** "אורך מינימלי של מקטע אנונימי על מסלול": 50 % of the run's length, by the measured part alone. */
    const val SEG_RUN_MIN_SHARE = 0.5

    /**
     * Not in the spec: "the run's length" of that rule. A run of the map is often many pieces (variants, joins), so
     * it is the longest way down through its own pieces, chained where their ends are this close, metres.
     */
    const val SEG_RUN_ENDS_MEET_M = 30.0

    /** Spec 12 "מקטע מחוץ למפה": a continuous part of a descent at least this long... metres. */
    const val SEG_OFF_MAP_MIN_M = 300.0

    /** ...whose every position is farther than this from any marked run, metres. */
    const val SEG_OFF_MAP_RUN_M = 40.0

    /** "משבצת למקטע אנונימי מחוץ למפה": 200 x 200 m; one off-map segment a day per cell it starts in. */
    const val SEG_CELL_M = 200.0

    /** "משקל מרבי של מקטע אנונימי": 20 KB; counted as 20,000 bytes of the request body, so either reading of KB holds. */
    const val SEG_MAX_BODY_BYTES = 20_000

    /** "המתנת מקטע אנונימי בטלפון": 14 days, then dropped unsent and without a message (rule 9). */
    const val SEG_MAX_AGE_MS = 14 * 24 * 3_600_000L

    /** Rule 9: the first retry of the send queue after 30 s, each next one after twice as long, up to 15 minutes. */
    const val SEG_RETRY_FIRST_MS = 30_000L
    const val SEG_RETRY_MAX_MS = 15 * 60_000L

    /** Spec 12 "חלק היום": before 11:00 "am", 11:00 to 14:00 "mid", from 14:00 "pm", hours of the site's clock. */
    const val SEG_MID_FROM_HOUR = 11
    const val SEG_PM_FROM_HOUR = 14

    /** Not in the spec: a lift segment shorter than this (two positions at a station) proves nothing; metres. */
    const val SEG_LIFT_MIN_M = 50.0

    /**
     * Not in the spec: a descent or a ride counts as ended (rule 19: "sent at the end of the descent or the ride")
     * when something else followed it and at least this much recording came after its end.
     */
    const val SEG_SETTLE_MS = 60_000L

    /** Not in the spec: the day is read for segments at most this often after a change of what the skier does... */
    const val SEG_READ_GAP_MS = 60_000L

    /** ...and at least this often while recording at a site, when nothing changed. */
    const val SEG_READ_EVERY_MS = 10 * 60_000L

    /**
     * Not in the spec: after "quota_full" (the server's daily cap per site while the daily anonymous token of
     * spec 12 is not built) a segment waits this long; spec 12 has it sent with the next day's token.
     */
    const val SEG_QUOTA_WAIT_MS = 6 * 3_600_000L

    /**
     * Not in the spec: the heights POST /v1/segments takes (v2/server/skiin/mapfacts.py refuses a point outside
     * them as "bad_segment"); a segment's heights are kept inside, metres.
     */
    const val SEG_ALT_MIN_M = -500.0
    const val SEG_ALT_MAX_M = 9_000.0
}

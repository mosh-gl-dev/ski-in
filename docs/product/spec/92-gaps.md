# פערים מול האפיון (1.1.2027)

רשימת עבודה למפתחים: מה שהאפיון מבקש ועוד לא בנוי או לא מחובר, כפי שעלה בבדיקת הקוד של 1.1.2027 (החלטות 136 עד 144
ב-[architecture.md](../architecture.md)). הפריטים באנגלית או בעברית, כמו שנכתבו בבדיקה. פריט שנסגר נמחק מכאן.

## חשבון, הגדרות, ייצוא וגיבוי

- העברה בין טלפונים: קוד העברה בן 8 ספרות ו-QR בנויים (שרת ואפליקציה, שתי השורות ב"החשבון שלי", והודעת "החשבון עבר לטלפון אחר" בטלפון הישן); נבדק על מכשיר מול שרת מקומי. חסר: אמצעי שחזור (מספר טלפון + SMS) עדיין מוביל ל"בקרוב" ודורש ספק חיצוני; אין סורק QR בתוך האפליקציה (המצלמה של הטלפון פותחת את הקישור); אם השרת מופעל מחדש בין ההעברה לבין קבלת התשובה בטלפון החדש, החשבון נשאר בלי מפתח.
- נקודות הכניסה לחשבון (הקישור "יש לי כבר חשבון" בכניסה הראשונה, "שחזור מגיבוי" ב"החופשות שלי" הריק, זיהוי לפני שחזור, הורדת הימים אחרי העברה, "התחל חשבון חדש" לפני קבוצה או גיבוי) נבנו; על מכשיר נראה רק הקישור ב"החופשות שלי" הריק.
- עבודות רקע (`app.skiin.work`, WorkManager): גיבוי יומי (בדיקה כל 3 שעות ב-Wi-Fi, לא בזמן הקלטה), שליחת תור התרומות כשיש רשת, והמשך הורדת מפות כשהאפליקציה סגורה (ריצות של 9 דקות בשרשרת, בלי שירות קדמי). לא נבדק על מכשיר עם אפליקציה סגורה. "מתחיל תוך 60 שניות מ-Wi-Fi" לא מובטח: אנדרואיד מחליט מתי להריץ.
- נקודת המלון נשמרת בקובץ ובגיבוי לפי אתר (`HotelPoints`); מלון של אתר בלי יום גלישה בטלפון לא מגיע לגיבוי עד שיום באתר הזה עולה.
- "מה שמור עליי בשרת": הרשימה מלאה ככל שהמידע קיים. השרת שומר עכשיו אישור תנאים ותוכניות טיול (`/v1/me/terms`, `/v1/me/plans`), והאפליקציה שולחת אותם וקוראת את הספירות; "בטלפון בלבד" מוצג רק עד שהשליחה מצליחה (לא נבדק על מכשיר) (האפיון אומר שכן); השפה מוצגת רק כ"יש".
- מסך אישור המחיקה: השורה "אתה שותף רשום" בנויה אבל אין עדיין מצב שותף אמיתי שמדליק אותה. מסמך התנאים: גרסה חדשה יורדת מהשרת (`GET /v1/terms`, פעם ביום) והחלונית "עדכנו את התנאים" בנויה; לא נבדק בטלפון, ובשרת אין עדיין קובץ `terms.json` (הטקסט עדיין טיוטה שמחכה לעורך דין). "כתוב לנו" מושבת (CONTACT_EMAIL ריק).
- שרת: מחיקת חשבון רדום אחרי 24 חודשים בנויה; כשייבנו מספר שחזור ורישום שותף צריך להוסיף אותם לבדיקת הרדימות. שליחת התראה במייל דורשת הגדרות SMTP (החלטת בעלים).

נשאר אחרי התיקונים:

- net (optional): a public Api.detach(ctx) returning the old server+key would be cleaner than AccountData touching "skiin.net" by name; behaviour is already correct without it.
- site/community (optional): ItemQueue.dropped is not reset by the wipe (the counter is private set); an ItemQueue.clear() under its lock could reset it. Only affects a "dropped items" notice.
- group/rec (optional): Walkie and RecPlace may keep in-memory state of the deleted person until the process ends; their files and prefs are wiped, but they have no reset function to call.


- יחידות: טמפרטורה נשארת בצלזיוס ורוח בקמ״ש; שלג באינץ׳. צריך החלטת בעלים אם רוצים פרנהייט.

## הדמות שלי

- Nothing here was seen on a phone: GL preview, the 1 s fallback switch, drag versus page scroll inside the scrolling page, and the 68-72 % / 118-122 % screenshot checks are unverified.


## דף אתר, קהילה, מזג אוויר

- Map 'בחירת נקודה' mode (spec 07 'איפה על ההר') is built and seen on a phone: a crosshair on the map, 'בחר נקודה זו' returns the exact point and the nearest named element to the form. The same mode serves a start or a destination of a route ('בחר נקודה במפה' in the nav list; seen on a phone, a route was planned to the picked point). Missing: marking the hotel with it. The point can be chosen in 3D too (map3d ray-casts the ground under the screen centre; the camera reaches 2 km outside the lines); seen on a phone.
- Without the site's map the form's 'איפה על ההר' asks the app's one download question (size in MB, level), the download runs apart from the form and the pick map opens when the site's map arrives; seen on a phone. On a site made of far-apart parts the pick map opens between them with 'הנקודה מחוץ לשטח האתר' until the user moves it.
- Photo kind: built (picker or camera, downscale, EXIF dropped, server refuses a JPEG with GPS data, admin sees the photo, approved photos on the site page). The form and the empty section were seen on a phone; picking, sending and approval were not. Open: a batch of photos is one row each in 'התרומות שלי', queued photos are not previewed on the site page, photos cannot be reported; the camera result is lost if Android kills the app while the camera is open (the shot is recovered into the form's draft at the next opening); limits: 10 photos a day and 20 in review per account, 200 per site, 500 MB overall.
- 'התרומות שלי': המסך בנוי (כולל סיבת דחייה ומחיקת פריט שבבדיקה), נפתח מדף האתר ומ'ההצעות שלי' ב'דבר אל המפה', ומציג גם הצעות עריכת מפה עם מצב וסיבת דחייה. חסרים: התראה על אישור או דחייה, וספירת ההצעות ב'מה שמור עליי'.
- 'הצטרף לתוכנית השותפים' under the points line and the partner tab (my points row to 'התרומות שלי', 'מה להוסיף עכשיו' to the add form) are built and seen on a phone; the programme itself (presentation with the calculator, sign-up, board with share and worth, partner state from the server) is not.
- Site page: the piste colour bar is shown only for a site whose map is on the phone (measured on the map, always with 'החלוקה עוד לא אומתה': the server's catalogue has no colour lengths and no approval). 'דווח על פריט שגוי' (long press on an approved item) works end to end, seen on a phone against the local server; the admin sees the count and reasons. Photos cannot be reported yet.
- Weather, spec 12: the server refreshes by itself (sites with skiers every 28 minutes, the rest about once a day, see below); the history has the hourly sky 07:00-18:00 and closes holes of up to 7 days in the same call; a hole older than 7 days stays (needs the archive service, more calls); the admin live view has the weather now column and the alert after 3 hours. The app never calls the history endpoint (trip / day pages). No weather screen and no weather on the map; only the card on the site page and planner. 'About: weather source' link and the Open-Meteo licence check (free tier is non-commercial) are open.
- Admin health panel (spec 12): 7 of the 8 lines are measured (location delay, weather, nightly map update, error rate, free storage, response time, voice relay) with the 24-hour graph and the mail alert. Availability needs an outside checking service (owner decision). The graphs are kept in memory and restart with the server. The live list shows only sites that have skiers or points. The page was not opened in a browser.

## חבילות מפות ותכנון טיול

- Detail levels 'קלה'/'מלאה' are built end to end and seen on a phone (download at 'קלה', row menu 'עבור לרמה מלאה' with the add-on size, back to 'קלה' at once). The add-on is the fine height grid, not decorations: v2 draws no decorations, so the spec's 'מלאה: גם קישוטים' is not met. Opened again from 'מפות ואחסון', the picker of 'איפה אתה גולש בעיקר' does not change a country that is already on the phone. The row before a download shows the download size and after it the size on disk (4 MB, then 11 MB for France).
- Planner: saved plans go to the server with day cards, gear and budget, wait in a queue without reception, and the share text carries the link of the read-only page. Not seen on a phone. Open: no button to delete a saved plan or to stop sharing (the spec has none).
- The plan is built on the phone, so without the site's map on the phone there are no areas (spec: building must not require the country map); an approved tip does not affect the day order.
- Map 'צפייה' mode: built for the site page and the globe, and the map opened as 'חי' switches to it by itself when the position read at entry is outside the site or there is no location permission (rule 12), with the 'אין הרשאת מיקום' line; a plan opened from it only plans. The automatic switch was not seen on a phone. The data line (run and height), 'מרכז את המפה עליי' with follow, the four destination shortcuts and the visibility strip are built on the map in 'חי' only (spec 04 and rule 12: 'צפייה' has none of them); not seen on a phone (needs a phone inside a site). Missing: the lift in the data line and 'מיקום משוער' (no live reading of rides on the phone), follow from the moment the map opens, 'הקבוצה שלי' button, layers sheet, legend, 'ניווט פעיל' strip, 'ההקלטה נעצרה' strip.

נשאר אחרי התיקונים:


## נסיעות והיסטוריה

- אין מקור נתונים בברירת המחדל: v2 לא שומר נקודות רחוק מ-100 ק"מ מאתר העוגן (ראה ממצא 1), אז בבית ובשדה התעופה אין נקודות. ההקלטות של דצמבר עבדו כי האפליקציה הישנה דגמה בכל מקום. צריך החלטת בעלים: או להציג טיסות רק למי שהדליק "דגימה מלאה בכל מקום", או כלל פרטיות חדש
- אין החלטה ב-docs/product/architecture.md ואין סעיף באפיון 06 על טיסות וערים; כל הספים ב-TravelRules מסומנים "Not in the spec"

נשאר אחרי התיקונים:

- Finding 0, the data-source part: not a code fix. The recording still keeps no point farther than 100 km from a ski site, so for default users the travel section never appears; only recordings that hold the way (full sampling, manual recording, imported old-app days) show it.


## עריכת המפה

- סימון 'ממתין לאישור' (קו מקווקו ותווית) מצויר על ההצעות שלי בשני המבטים ויורד כשההצעה הוכרעה (`GET /v1/me/proposals`, נשאל בפתיחת מפה ובפתיחת 'התרומות שלי', לכל היותר פעם ב-10 דקות). חסר: ב'אושר חלקית' השרת לא אומר איזה חלק נדחה, ולכן כל הסימון יורד; הצעה שלא קיבלה פריט בתור מוכרעת בשרת כשהשינוי כבר במפה, כשהאובייקט ירד מהמפה, כשפריט של אותו שינוי הוכרע אחריה, או כשכלל הנעילה של 90 יום מחזיק אותה; רק הצעה שפחות מ-3 חשבונות הציעו נשארת 'בבדיקה' והסימון שלה יורד אחרי 30 יום. לא נראה על מכשיר עם הצעה אמיתית.
- מזג אוויר: הרענון העצמי של השרת לאתרים בלי גולשים הוא פעם ב-23.7 שעות ולא כל 3 שעות, כי 3,452 אתרים כל 3 שעות הם 27,616 קריאות ביום מול תקציב של 5,000. כדי לעמוד באפיון צריך תוכנית בתשלום של Open-Meteo (החלטת בעלים).
- מחיקת חופשה מוחקת גם הקלטות של ימים בלי גלישה שבין יום הגלישה הראשון לאחרון; ימי הנסיעה שלפני ואחרי נשארים בטלפון (הם לא מגובים).

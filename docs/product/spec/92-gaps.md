# פערים מול האפיון (1.1.2027)

רשימת עבודה למפתחים: מה שהאפיון מבקש ועוד לא בנוי או לא מחובר, כפי שעלה בבדיקת הקוד של 1.1.2027 (החלטות 136 עד 144
ב-[architecture.md](../architecture.md)). הפריטים באנגלית או בעברית, כמו שנכתבו בבדיקה. פריט שנסגר נמחק מכאן.

## חשבון, הגדרות, ייצוא וגיבוי

- העברה בין טלפונים: קוד העברה בן 8 ספרות ו-QR בנויים (שרת ואפליקציה, שתי השורות ב"החשבון שלי", והודעת "החשבון עבר לטלפון אחר" בטלפון הישן); נבדק על מכשיר מול שרת מקומי. חסר: אמצעי שחזור (מספר טלפון + SMS) עדיין מוביל ל"בקרוב" ודורש ספק חיצוני; "שחזור מגיבוי" על חשבון חדש וריק לא פותח לבד את זיהוי החשבון; ימי הגלישה לא יורדים לבד אחרי ההעברה (לוחצים "שחזר"); אין סורק QR בתוך האפליקציה (המצלמה של הטלפון פותחת את הקישור); בטלפון ישן שהחשבון שלו עבר, יצירת קבוצה או הדלקת גיבוי נכשלות בלי להציע "התחל חשבון חדש בטלפון הזה" (ההצעה קיימת רק ב"החשבון שלי"); אם השרת מופעל מחדש בין ההעברה לבין קבלת התשובה בטלפון החדש, החשבון נשאר בלי מפתח; פתיחת חשבונות חדשים בשרת לא מוגבלת לכתובת רשת.
- הקישור "יש לי כבר חשבון" במסך "מה האפליקציה עושה" והקישור "שחזור מגיבוי" ב"החופשות שלי" הריק לא קיימים.
- הגיבוי האוטומטי נבדק רק בעליית האפליקציה (LaunchedEffect(Unit) ב-AppShell), לא "פעם ביום אחרי סוף יום הגלישה". אין עבודה מתוזמנת. כרגע הוא גם לא רץ בכלל, ראו ממצא 1.
- קובץ הייצוא והגיבוי לא כוללים את נקודת המלון של כל חופשה (הדמות כבר בפנים).
- "מה שמור עליי בשרת": הרשימה מלאה ככל שהמידע קיים. אישור התנאים ותוכניות הטיול מוצגים כ"בטלפון בלבד", כי השרת עוד לא שומר אותם (האפיון אומר שכן); השפה מוצגת רק כ"יש".
- מסך אישור המחיקה: השורה "אתה שותף רשום" בנויה אבל אין עדיין מצב שותף אמיתי שמדליק אותה. מסמך התנאים: אין הורדת גרסה חדשה מהשרת ואין חלונית "עדכנו את התנאים". "כתוב לנו" מושבת (CONTACT_EMAIL ריק).
- שרת: מחיקת חשבון רדום אחרי 24 חודשים בנויה; כשייבנו מספר שחזור ורישום שותף צריך להוסיף אותם לבדיקת הרדימות. שליחת התראה במייל דורשת הגדרות SMTP (החלטת בעלים).

נשאר אחרי התיקונים:

- net (optional): a public Api.detach(ctx) returning the old server+key would be cleaner than AccountData touching "skiin.net" by name; behaviour is already correct without it.
- site/community (optional): ItemQueue.dropped is not reset by the wipe (the counter is private set); an ItemQueue.clear() under its lock could reset it. Only affects a "dropped items" notice.
- group/rec (optional): Walkie and RecPlace may keep in-memory state of the deleted person until the process ends; their files and prefs are wiped, but they have no reset function to call.


- יחידות: טמפרטורה נשארת בצלזיוס ורוח בקמ״ש; שלג באינץ׳. צריך החלטת בעלים אם רוצים פרנהייט.

## הדמות שלי

- Nothing here was seen on a phone: GL preview, the 1 s fallback switch, drag versus page scroll inside the scrolling page, and the 68-72 % / 118-122 % screenshot checks are unverified.


## דף אתר, קהילה, מזג אוויר

- Map 'בחירת נקודה' mode (spec 07 'איפה על ההר'): PointPick.chosen is never set by anything; the point is picked from a list of named lifts/runs/places, so a restaurant gets the exact coordinates of a lift station. No centring on my position.
- Without the site's map the form only shows a text (AddFields.kt WhereRow); spec asks for the download question with the size in MB. Food / rent / map-fix cannot be sent at all for a site whose map is not on the phone.
- Photo kind: the tile only shows 'soon' (AddInfoRoute.kt:177); no picker, no downscaling, no server support.
- Queue is not sent 'by itself when reception returns, also in the background' (spec 07, rule 9): ItemQueue.flush runs only when the site page, the planner or the add form is opened, or after another successful send. No worker, no connectivity trigger.
- 'התרומות שלי': המסך בנוי (כולל סיבת דחייה ומחיקת פריט שבבדיקה), נפתח מדף האתר ומ'ההצעות שלי' ב'דבר אל המפה', ומציג גם הצעות עריכת מפה עם מצב וסיבת דחייה. חסרים: הכניסה ממסכי השותפים, התראה על אישור או דחייה, וספירת ההצעות ב'מה שמור עליי'.
- 'הצטרף לתוכנית השותפים' link under the points line: not built. Entry to the add form from the partner board: not built.
- Site page: the map opens as the normal map, not in 'צפייה' mode (comment at SitePageRoute.kt:94); piste colour bar / 'החלוקה עוד לא אומתה' not shown; no 'report a wrong item'.
- Weather, spec 12: the server fetches only when a phone asks (no 30-min refresh for active sites / 3-hour for the rest), so the daily history has holes on days nobody opened the site; no hourly sky 07:00-18:00 in the history; no 'weather now' column in the admin live view and no alert after 3 hours without a fetch. The app never calls the history endpoint (trip / day pages). No weather screen and no weather on the map; only the card on the site page and planner. 'About: weather source' link and the Open-Meteo licence check (free tier is non-commercial) are open.

## חבילות מפות ותכנון טיול

- Nothing keeps a download alive outside the open app: no foreground service or WorkManager job, and the downloader is not started at boot or from the Application. Spec 11 asks that it continues in the background and starts by itself within 60 s of Wi-Fi.
- Detail levels 'קלה'/'מלאה' (picker in both screens, per-country level, add-on download, row menu 'עבור לרמה...') are not built; a tap on a downloaded row goes straight to the delete question.
- Planner share has no link and no read-only plan page on the server (plain text only); the string plan_share_offline is unused.
- Saved plans are not backed up or synced to the server (spec 07: 'בשמירה, התוכנית עצמה לגיבוי').
- The plan is built on the phone, so without the site's map on the phone there are no areas (spec: building must not require the country map); an approved tip does not affect the day order.
- The map screen has no 'צפייה' mode for a site opened from the globe or site page: it opens the full dev map (Dest.DevMap).

נשאר אחרי התיקונים:

- 2, the remaining part: downloads still stop when the process is frozen or killed, and the spec's 'starts within 60 s of Wi-Fi without any action' and 'continues in the background' are not guaranteed. That needs a dataSync foreground service or WorkManager (new manifest entries / dependency), which the task forbade. The ongoing progress notification can also stay at its last value after a kill until the next process start.
- Owner decision for finding 2: a dataSync foreground service or a WorkManager job with a network constraint, to meet the spec's background download checks.

## נסיעות והיסטוריה

- אין מקור נתונים בברירת המחדל: v2 לא שומר נקודות רחוק מ-100 ק"מ מאתר העוגן (ראה ממצא 1), אז בבית ובשדה התעופה אין נקודות. ההקלטות של דצמבר עבדו כי האפליקציה הישנה דגמה בכל מקום. צריך החלטת בעלים: או להציג טיסות רק למי שהדליק "דגימה מלאה בכל מקום", או כלל פרטיות חדש
- אין החלטה ב-docs/product/architecture.md ואין סעיף באפיון 06 על טיסות וערים; כל הספים ב-TravelRules מסומנים "Not in the spec"
- קרדיט ל-GeoNames (CC BY 4.0) חסר: Places.kt אומר "the About screen credits it", אבל אין GeoNames/OurAirports באף קובץ תחת v2/app/src/main, בזמן שהנתונים כבר נארזים ב-APK
- HistorySites.clear קיים ולא נקרא מאף מקום (ראה ממצא 2)

נשאר אחרי התיקונים:

- Finding 0, the data-source part: not a code fix. The recording still keeps no point farther than 100 km from a ski site, so for default users the travel section never appears; only recordings that hold the way (full sampling, manual recording, imported old-app days) show it.


## עריכת המפה

- סימון 'ממתין לאישור' (קו מקווקו ותווית) מצויר על ההצעות שלי בשני המבטים ויורד כשההצעה הוכרעה (`GET /v1/me/proposals`, נשאל בפתיחת מפה ובפתיחת 'התרומות שלי', לכל היותר פעם ב-10 דקות). חסר: ב'אושר חלקית' השרת לא אומר איזה חלק נדחה, ולכן כל הסימון יורד; הצעה שלא קיבלה פריט בתור מוכרעת בשרת כשהשינוי כבר במפה, כשהאובייקט ירד מהמפה, כשפריט של אותו שינוי הוכרע אחריה, או כשכלל הנעילה של 90 יום מחזיק אותה; רק הצעה שפחות מ-3 חשבונות הציעו נשארת 'בבדיקה' והסימון שלה יורד אחרי 30 יום. לא נראה על מכשיר עם הצעה אמיתית.
- מזג אוויר: הרענון העצמי של השרת לאתרים בלי גולשים הוא פעם ב-23.7 שעות ולא כל 3 שעות, כי 3,452 אתרים כל 3 שעות הם 27,616 קריאות ביום מול תקציב של 5,000. כדי לעמוד באפיון צריך תוכנית בתשלום של Open-Meteo (החלטת בעלים).
- מחיקת חופשה מוחקת גם הקלטות של ימים בלי גלישה שבין יום הגלישה הראשון לאחרון; ימי הנסיעה שלפני ואחרי נשארים בטלפון (הם לא מגובים).

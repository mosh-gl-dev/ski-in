# פערים מול האפיון (1.1.2027)

רשימת עבודה למפתחים: מה שהאפיון מבקש ועוד לא בנוי או לא מחובר, כפי שעלה בבדיקת הקוד של 1.1.2027 (החלטות 136 עד 144
ב-[architecture.md](../architecture.md)). הפריטים באנגלית או בעברית, כמו שנכתבו בבדיקה. פריט שנסגר נמחק מכאן.

## חשבון, הגדרות, ייצוא וגיבוי

- העברה בין טלפונים: קוד העברה בן 8 ספרות ו-QR בנויים (שרת ואפליקציה, שתי השורות ב"החשבון שלי", והודעת "החשבון עבר לטלפון אחר" בטלפון הישן); נבדק על מכשיר מול שרת מקומי. חסר: אמצעי שחזור (מספר טלפון + SMS) עדיין מוביל ל"בקרוב" ודורש ספק חיצוני; אין סורק QR בתוך האפליקציה (המצלמה של הטלפון פותחת את הקישור); אם השרת מופעל מחדש בין ההעברה לבין קבלת התשובה בטלפון החדש, החשבון נשאר בלי מפתח.
- נקודות הכניסה לחשבון (הקישור "יש לי כבר חשבון" בכניסה הראשונה, "שחזור מגיבוי" ב"החופשות שלי" הריק, זיהוי לפני שחזור, הורדת הימים אחרי העברה, "התחל חשבון חדש" לפני קבוצה או גיבוי) נבנו; על מכשיר נראה רק הקישור ב"החופשות שלי" הריק.
- עבודות רקע (`app.skiin.work`, WorkManager): גיבוי יומי (בדיקה כל 3 שעות ב-Wi-Fi, לא בזמן הקלטה), שליחת תור התרומות כשיש רשת, והמשך הורדת מפות כשהאפליקציה סגורה (ריצות של 9 דקות בשרשרת, בלי שירות קדמי). לא נבדק על מכשיר עם אפליקציה סגורה. "מתחיל תוך 60 שניות מ-Wi-Fi" לא מובטח: אנדרואיד מחליט מתי להריץ.
- נקודת המלון נשמרת בקובץ ובגיבוי לפי אתר (`HotelPoints`); מלון של אתר בלי יום גלישה בטלפון לא מגיע לגיבוי עד שיום באתר הזה עולה.
- "מה שמור עליי בשרת": הרשימה מלאה ככל שהמידע קיים. השרת שומר עכשיו אישור תנאים ותוכניות טיול (`/v1/me/terms`, `/v1/me/plans`), אבל האפליקציה עוד לא שולחת אותם ולא קוראת את הספירות החדשות, ולכן הם עדיין מוצגים כ"בטלפון בלבד" (האפיון אומר שכן); השפה מוצגת רק כ"יש".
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

- Map 'בחירת נקודה' mode (spec 07 'איפה על ההר') is built and seen on a phone: a crosshair on the map, 'בחר נקודה זו' returns the exact point and the nearest named element to the form. Missing: the same mode for the navigation destination. The point is chosen only on the view from above (no 3D in this mode) until map3d gives the ground point under the screen centre and wider camera limits.
- Without the site's map the form only shows a text (AddFields.kt WhereRow); spec asks for the download question with the size in MB. Food / rent / map-fix cannot be sent at all for a site whose map is not on the phone.
- Photo kind: the tile only shows 'soon' (AddInfoRoute.kt:177); no picker, no downscaling, no server support.
- 'התרומות שלי': המסך בנוי (כולל סיבת דחייה ומחיקת פריט שבבדיקה), נפתח מדף האתר ומ'ההצעות שלי' ב'דבר אל המפה', ומציג גם הצעות עריכת מפה עם מצב וסיבת דחייה. חסרים: הכניסה ממסכי השותפים, התראה על אישור או דחייה, וספירת ההצעות ב'מה שמור עליי'.
- 'הצטרף לתוכנית השותפים' link under the points line: not built. Entry to the add form from the partner board: not built.
- Site page: piste colour bar / 'החלוקה עוד לא אומתה' not shown; no 'report a wrong item'. (The map now opens in 'צפייה' mode, seen on a phone.)
- Weather, spec 12: the server fetches only when a phone asks (no 30-min refresh for active sites / 3-hour for the rest), so the daily history has holes on days nobody opened the site; no hourly sky 07:00-18:00 in the history; no 'weather now' column in the admin live view and no alert after 3 hours without a fetch. The app never calls the history endpoint (trip / day pages). No weather screen and no weather on the map; only the card on the site page and planner. 'About: weather source' link and the Open-Meteo licence check (free tier is non-commercial) are open.

## חבילות מפות ותכנון טיול

- Detail levels 'קלה'/'מלאה' (picker in both screens, per-country level, add-on download, row menu 'עבור לרמה...') are not built; a tap on a downloaded row goes straight to the delete question.
- Planner: the server saves plans (PUT /v1/me/plans/<id>) and serves a read-only page (/p/<link>); the app does not call them yet (save sync, share link, plan_share_offline), and its saved plan holds no day cards or budget to show there.
- The plan is built on the phone, so without the site's map on the phone there are no areas (spec: building must not require the country map); an approved tip does not affect the day order.
- Map 'צפייה' mode: built for the site page and the globe. Missing: the automatic switch from 'חי' to 'צפייה' when the phone is outside the site or has no location permission (rule 12), and view mode does not block 'התחל ניווט'.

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

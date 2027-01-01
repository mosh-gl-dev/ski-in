# פערים מול האפיון (1.1.2027)

רשימת עבודה למפתחים: מה שהאפיון מבקש ועוד לא בנוי או לא מחובר, כפי שעלה בבדיקת הקוד של 1.1.2027 (החלטות 136 עד 144
ב-[architecture.md](../architecture.md)). הפריטים באנגלית או בעברית, כמו שנכתבו בבדיקה. פריט שנסגר נמחק מכאן.

## חשבון, הגדרות, ייצוא וגיבוי

- העברה בין טלפונים לא קיימת: אין קוד העברה בן 8 ספרות, אין QR, אין אמצעי שחזור (מספר טלפון + SMS), ואין לכך נקודות קצה בשרת. שלוש השורות מובילות ל"בקרוב". לכן "שחזור מגיבוי" אחרי התקנה מחדש לא יכול להגיע לגיבוי של החשבון הקודם.
- הקישור "יש לי כבר חשבון" במסך "מה האפליקציה עושה" והקישור "שחזור מגיבוי" ב"החופשות שלי" הריק לא קיימים.
- יחידות: הבחירה משפיעה רק על שורת הדוגמה, על שורת ההגדרות ועל מסמך התנאים. שום מסך אחר (היסטוריה, סטטיסטיקות, ניווט, קבוצה, דף אתר) לא קורא ל-rememberUnits / Units, ולכן "רגל ומייל" לא משנה בהם דבר. גם "100 ק״מ" במסך הפרטיות לא מוצג כ-"62 מייל (100 ק״מ)".
- מחיקת יום או חופשה לא מחווטת: אין פעולת מחיקה בממשק, ו-TransferModel.kt:303 מעביר deleted = emptySet(), כך שיום שנמחק לעולם לא יוסר מהגיבוי.
- הגיבוי האוטומטי נבדק רק בעליית האפליקציה (LaunchedEffect(Unit) ב-AppShell), לא "פעם ביום אחרי סוף יום הגלישה". אין עבודה מתוזמנת. כרגע הוא גם לא רץ בכלל, ראו ממצא 1.
- קובץ הייצוא והגיבוי לא כוללים את 9 ערכי הדמות ואת נקודת המלון של כל חופשה (כתוב כך בהערה ב-SkiinFile.kt).
- פתיחת קובץ ‎.skiin מאפליקציה אחרת ("פתח באמצעות"): אין intent-filter במניפסט.
- "מה שמור עליי בשרת" חלקי: חסרים תרומות (פריטי קהילה), שפה, מצב "הסתר אותי", ווקי-טוקי, מתגי התראות כבויים, אישור התנאים ותוכניות טיול.
- מסך אישור המחיקה: אין שורת "אתה שותף רשום". מסמך התנאים: אין הורדת גרסה חדשה מהשרת ואין חלונית "עדכנו את התנאים". "כתוב לנו" מושבת (CONTACT_EMAIL ריק).
- השורה "תנאי שימוש ופרטיות" בהגדרות פותחת את מסך הפרטיות ולא את המסמך ישירות, בניגוד לאפיון 11.
- שרת: אין מחיקה אוטומטית של חשבון רדום אחרי 24 חודשים, ואין טיפול ב"מעותקי הגיבוי בתוך 30 יום" (לא מצאתי בקבצים שבתחום).

נשאר אחרי התיקונים:

- net (optional): a public Api.detach(ctx) returning the old server+key would be cleaner than AccountData touching "skiin.net" by name; behaviour is already correct without it.
- site/community (optional): ItemQueue.dropped is not reset by the wipe (the counter is private set); an ItemQueue.clear() under its lock could reset it. Only affects a "dropped items" notice.
- group/rec (optional): Walkie and RecPlace may keep in-memory state of the deleted person until the process ends; their files and prefs are wiped, but they have no reset function to call.

## הדמות שלי

- Friends on the mountain map are still plain jacket-colour dots: map/MapFriends.kt:69-72 builds Friend without face, and friendFaceOf (group/MemberFace.kt:23) has no caller, so Friends.kt drawFace never runs. Spec 05: after a save the figure updates on the mountain map.
- The skier's own marker on the map does not use the avatar, and no 3D figure stands on the map; the 3D skier exists only in the editor preview.
- Name-required flows do not open the avatar screen on the name field and return to the interrupted action (spec 05 / rule 2): creating or joining a group uses a small dialog (ui/GroupRoutes.kt:116, MyNameAsk) that checks length only; the first contribution (community/AddInfoRoute.kt) never goes to Dest.Avatar. nameFirst=true is used only from the Account screen.
- Avatar is not in backup / export / import (spec 05 'the figure is included in backup, export and import'): no reference to the avatar or myName anywhere under app/transfer or app/settings. Only the server's GET /v1/me restore exists.
- A name saved in the avatar screen is not written to GroupRepo.state.myName, and a name given in the group dialog (GroupRepo.setName) is not written to Prefs.myName/MyAvatar.name; each side catches up only at the next GET /v1/me.
- Deviation, marked 'Not in the spec' in code: a member who never saved is drawn with Avatar.seeded(id) (random gear colours) instead of the default figure, so my own face in the group list differs from the default figure the editor opens with until the first save.
- Server does not enforce the name character rule (letters, digits, space, hyphen); clean_name checks length only.
- Nothing here was seen on a phone: GL preview, the 1 s fallback switch, drag versus page scroll inside the scrolling page, and the 68-72 % / 118-122 % screenshot checks are unverified.

## דף אתר, קהילה, מזג אוויר

- Map 'בחירת נקודה' mode (spec 07 'איפה על ההר'): PointPick.chosen is never set by anything; the point is picked from a list of named lifts/runs/places, so a restaurant gets the exact coordinates of a lift station. No centring on my position.
- Without the site's map the form only shows a text (AddFields.kt WhereRow); spec asks for the download question with the size in MB. Food / rent / map-fix cannot be sent at all for a site whose map is not on the phone.
- Photo kind: the tile only shows 'soon' (AddInfoRoute.kt:177); no picker, no downscaling, no server support.
- Queue is not sent 'by itself when reception returns, also in the background' (spec 07, rule 9): ItemQueue.flush runs only when the site page, the planner or the add form is opened, or after another successful send. No worker, no connectivity trigger.
- 'התרומות שלי' screen: not built in the app; the server list exists (GET /v1/me/items) but does not return the rejection reason (community.py:252-262), which spec 11 says is shown to the sender. No push / notification on approve or reject ('[שם הפריט] לא אושר').
- Withdrawing a pending item: server only, no button in the app.
- 'הצטרף לתוכנית השותפים' link under the points line: not built. Entry to the add form from the partner board: not built.
- Ski-pass price on the site page (spec 11 acceptance: a price change in 'מחירי סקי-פס' shows on 'מידע על אתר'): the page ignores CommunityPage.pass; only the planner can use it.
- Site page: the map opens as the normal map, not in 'צפייה' mode (comment at SitePageRoute.kt:94); piste colour bar / 'החלוקה עוד לא אומתה' not shown; no 'report a wrong item'.
- Weather, spec 12: the server fetches only when a phone asks (no 30-min refresh for active sites / 3-hour for the rest), so the daily history has holes on days nobody opened the site; no hourly sky 07:00-18:00 in the history; no 'weather now' column in the admin live view and no alert after 3 hours without a fetch. The app never calls the history endpoint (trip / day pages). No weather screen and no weather on the map; only the card on the site page and planner. 'About: weather source' link and the Open-Meteo licence check (free tier is non-commercial) are open.
- Lift closing hours are dropped at the site's midnight (SiteRules.HOURS_KEEP_DAYS = 0), so the first morning without reception has no closing times although spec 04 wants the last saved ones.

## חבילות מפות ותכנון טיול

- ACCESS_NETWORK_STATE is not in the manifest, so Wi-Fi/cellular/offline detection does not work at all (see finding 1).
- Nothing keeps a download alive outside the open app: no foreground service or WorkManager job, and the downloader is not started at boot or from the Application. Spec 11 asks that it continues in the background and starts by itself within 60 s of Wi-Fi.
- Detail levels 'קלה'/'מלאה' (picker in both screens, per-country level, add-on download, row menu 'עבור לרמה...') are not built; a tap on a downloaded row goes straight to the delete question.
- No pack catalogue ships in the APK: spec 11 says the first-run list shows offline from the bundled catalogue with saved sizes; the code shows 'no list' until the server index was fetched once.
- Planner share has no link and no read-only plan page on the server (plain text only); the string plan_share_offline is unused.
- Saved plans are not backed up or synced to the server (spec 07: 'בשמירה, התוכנית עצמה לגיבוי').
- The plan is built on the phone, so without the site's map on the phone there are no areas (spec: building must not require the country map); an approved tip does not affect the day order.
- 'מתאריך לא לפני היום' is not applied to a reopened draft or saved plan whose dates have passed.
- The map screen has no 'צפייה' mode for a site opened from the globe or site page: it opens the full dev map (Dest.DevMap).

נשאר אחרי התיקונים:

- 2, the remaining part: downloads still stop when the process is frozen or killed, and the spec's 'starts within 60 s of Wi-Fi without any action' and 'continues in the background' are not guaranteed. That needs a dataSync foreground service or WorkManager (new manifest entries / dependency), which the task forbade. The ongoing progress notification can also stay at its last value after a kill until the next process start.
- Owner decision for finding 2: a dataSync foreground service or a WorkManager job with a network constraint, to meet the spec's background download checks.

## נסיעות והיסטוריה

- סיכום החופשה לא מציג טיסות, שדות תעופה או ערים: אין קריאה ל-Travel.events / TravelSummary.of, אין טעינה של places.bin באפליקציה, ואין מילים ב-HistoryWords.kt (ההערה ב-TravelSummary.kt מפנה אליו, אבל הוא לא שונה)
- אין מקור נתונים בברירת המחדל: v2 לא שומר נקודות רחוק מ-100 ק"מ מאתר העוגן (ראה ממצא 1), אז בבית ובשדה התעופה אין נקודות. ההקלטות של דצמבר עבדו כי האפליקציה הישנה דגמה בכל מקום. צריך החלטת בעלים: או להציג טיסות רק למי שהדליק "דגימה מלאה בכל מקום", או כלל פרטיות חדש
- אין החלטה ב-docs/product/architecture.md ואין סעיף באפיון 06 על טיסות וערים; כל הספים ב-TravelRules מסומנים "Not in the spec"
- קרדיט ל-GeoNames (CC BY 4.0) חסר: Places.kt אומר "the About screen credits it", אבל אין GeoNames/OurAirports באף קובץ תחת v2/app/src/main, בזמן שהנתונים כבר נארזים ב-APK
- HistorySites.clear קיים ולא נקרא מאף מקום (ראה ממצא 2)

נשאר אחרי התיקונים:

- Finding 0, the data-source part: not a code fix. The recording still keeps no point farther than 100 km from a ski site, so for default users the travel section never appears; only recordings that hold the way (full sampling, manual recording, imported old-app days) show it.
- Finding 2, the second half: a day already stored as SiteRef.NONE (computed before its pack was downloaded, or before this fix) is still not recomputed, because staleness is decided in data/HistoryStore.kt, outside my area.
- data/HistoryStore.kt owner: treat a stored day with SiteRef.NONE as stale when the set of maps on the phone or HistorySites changes (e.g. include the ids of sites() in the stamp, or bump such days), so days stored without a story before a pack was downloaded or before this fix are recomputed.

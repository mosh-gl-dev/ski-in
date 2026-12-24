# יקום צרפת: מצב העבודה

נכון ל-16.12.2026. המסמך נועד להמשיך את העבודה מכל מחשב.

## מה יש באפליקציה

`app/src/main/assets/planets/fr_22k.planet`: 97 אתרים ומרחבים, אחרי איחוד אתרים קרובים ובלי אתרים של פחות מ-5 ק"מ מסלולים.

האפייה כוללת את כל 325 אלף הבניינים, הרחובות והרכבלים של OpenStreetMap, את קובצי המחקר שכבר נכתבו, את התבליט העדין, ואת ציוני הדרך במקומם (`tools/reality/models.json`): אגוי דו מידי, סכר שבריל ואגוי פרסה בטין, כריסט־רואה, מצפה פיק דו מידי, מון ונטו, תנור השמש באודיו והגראן באלון.

## הסידור על הכוכב: לפי המפה, בלי רווחים גדולים (16.12.2026)

החלטת הבעלים: היקום הצרפתי מסודר כמו המפה האמיתית, רק מכווץ. זה שונה מאוסטריה ומאיטליה, שם הסידור חופשי.

- `tools/planet_layout.py` מקפל את מפת צרפת סביב כדור קטן: רשת משולשים בין אתרים שכנים שאסור לה להתקפל, קפיצים לפי הרווח במפה, ומצפן לכל אתר. הפירנאים, הווז' וקורסיקה עוברים לצד האחורי.
- הסידור שנבחר שמור ב-`tools/planet_layout_fr.json` (מקום וכיוון מזרח של כל אתר). האפייה משתמשת בו כל עוד השטח זהה (15,500 קמ"ר) וכל האתרים נמצאים בו. אתר חדש או שטח אחר: מחושב סידור חדש, ואפשר לשמור אותו עם `planet_layout.keep`.
- התוצאה: 80% מהשכנים במפה הם שכנים גם בכוכב, 4.3 ק"מ לשכן (חציון), ואין נקודה רחוקה מ-11.5 ק"מ מאתר. הים סביב קורסיקה ממלא את החלל הגדול (`ISLANDS` ב-`build_planet.py`).
- טיסה לאתר מסתיימת כשהצפון שלו למעלה (`PlanetCamera.flyTo(..., north)`).

## כללי החורף (רק לקבוצות שב-`WINTER` וב-`GREEN` של `build_planet.py`)

- אגמים מעל כ-1,300 מ' קפואים. נחלים מוסתרים מעל 1,300 מ', נהרות מעל 1,750 מ'.
- אין עצים מעל 2,200 מ' (2,400 מ' מדרום לקו 45.15).
- רחובות בכפרים גבוהים מכוסים שלג כבוש: מקטע `road_snow`, בית לכל נקודה של `road_pts`.
- מסלול novice מצויר ירוק, כמו במפות הצרפתיות (מחלקה 0 עם `line_kind` 1).

## מפתחות נוספים בקבצים הידניים

- `pistes`: צבע מסלול לפי המפה הרשמית כשהמפה הפתוחה טועה (`name`, `colour`, ואופציונלי `lat`, `lon`).
- `no_trees`: עיגולים (`lat`, `lon`, `km`) שאין בהם אף עץ.
- `new_lifts` מקבל `pylons` (מקומות העמודים) ו-`kind: zip` לאומגה.
- `pylon` ברכבל: צבע העמודים.
- בניין מתמונה: אם הגובה שנמדד חורג מאוד ממספר הקומות שנראה בתמונה, הקומות קובעות.

## ואל טורנס

נחקרה בניין אחרי בניין (כ-190 חזיתות): `trois_vallees~vt_west`, `~vt_east`, `~vt_mountain`. המודלים ב-`models_france.js` נמדדו על תצלום האוויר של IGN: קארון 3200, מגדלי הרכבל של סים קארון, המעבר הפנורמי, פוניטל פקלה (שתי התחנות), פאס נור, דו לאק ולה בי.
חסר: המתחם החדש מתחת לאלטפורה, שעוד אינו באף מפה.

ניסיון מהיר של כמה אתרים בלבד: `tools/build_planet.py fr --area 15500 --name fr_try --only trois_vallees,paradiski`, ואז `pack_planet.py fr_try` ו-`planet_view.py fr_try`. למחוק אחר כך את `fr_try.*` מ-`assets/planets`.

## מה נשאר, לפי הסדר

1. **OpenStreetMap לכל צרפת: נעשה.** הפלט ב-`data-sources/osm/sites/`. להרצה חוזרת:
   `PYTHONUTF8=1 data-sources/pyenv/Scripts/python tools/fetch_osm.py fr data-sources/osm/fr/*.osm.pbf`
   הקבצים: rhone-alpes, alpes_de_haute_provence, alpes_maritimes, hautes_alpes, vaucluse, ariege, aude, aveyron, gard, haute_garonne, hautes_pyrenees, lozere, pyrenees_atlantiques, pyrenees_orientales, cantal, haute_loire, puy_de_dome, bas_rhin, haut_rhin, vosges, doubs, jura, haute_saone, territoire_de_belfort, corse, piemonte, valle_aosta, switzerland.
2. **מחקר.** ההוראות ב-`data-sources/research/fr/BRIEF.md`, תסריט הסוכנים ב-`tools/workflows/france_research.js` (מקבל `{scratch, batches}`; לעדכן בו את נתיב הפרויקט). מפתח שיש לו כבר קובץ תקין מדולג.
   - נחקרו: chamonix, evasion_mont_blanc, passy, portes_du_soleil, sainte_foy, tignes_val_disere. האימות שלהם על ידי סוכן שני אולי לא הסתיים.
   - הבאים בתור: trois_vallees, paradiski, grand_massif, praz_de_lys, alpe_dhuez, col_dornon, deux_alpes, alpe_grand_serre. אחריהם שאר 83 המפתחות.
3. **תיקוני מפה:** להוסיף `new_lifts` לפי `map_errors` שבקובצי `data-sources/research/fr/out/`.
4. **אפייה:** `tools/build_planet.py fr --area 15500 --name fr_22k` (כ-15 דקות; השם נשאר מהגודל הקודם), ואז `tools/pack_planet.py fr_22k`, ולבסוף `tools/build_globe.py`.
5. **בדיקה:** `tools/planet_view.py` מצייר את היקום במחשב. לוודא שאוסטריה נאפית בלי שינוי. אחר כך לבנות, להתקין עם `install -r`, ולבדוק בטלפון מבט מקרוב, קצב ציור, רכבות ושמות הרכבלים.

נתוני הקרקע (`data-sources/ground`) והגבהים של IGN (`data-sources/ign`) שלמים לכל 97 האתרים ונמצאים בריפו.

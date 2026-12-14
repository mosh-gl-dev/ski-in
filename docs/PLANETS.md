# היקומים והגלובוס

כל אחת מ-31 הקבוצות הגאוגרפיות של אתרי הסקי מקבלת כוכב קטן ודמיוני משלה ("יקום"). בוחרים קבוצה על גלובוס של כדור הארץ, והיקום שלה נפתח. המסמך מתאר את הדרך מהנתונים ועד המסך, ואיך בודקים על טלפון.

## המצב היום

- אפויים שני יקומים: `at_20k` (אוסטריה, 20,000 קמ״ר) ו-`caucasus_5k` (קווקז, 5,000 קמ״ר).
- 29 הקבוצות האחרות לא נאפו, בהחלטה: קודם מסיימים את אלה עד הסוף. בגלובוס הן מציגות "עוד לא נבנה".
- הגלובוס מציג את כל 31 הקבוצות.

## מהנתונים אל האפליקציה

כל הכלים רצים מהשורש בצורה `python -I -X utf8 tools\<שם>.py`.

```
OpenSkiMap GeoJSON (1GB, לא בריפו)
  └─ groups_extract.py ─→ out/groups_cache.pkl
       └─ groups_sites.py ─→ out/sites.pkl
            └─ build_resort_groups.py ─→ out/site_feats.pkl, out/resort_groups.json,
                                         assets/resort_sites.json.gz
                 ├─ build_planet.py <group> ─→ universe/planet/<name>.json + .bin
                 │    └─ pack_planet.py <name> ─→ assets/planets/<name>.planet
                 └─ build_globe.py ─→ assets/globe/globe.webp, globe_id.png, globe.json

universe/planet/models_*.js ─ pack_models.py ─→ assets/planets/models.bin
```

`out` הוא `data-sources/openskimap/out`, ו-`assets` הוא `app/src/main/assets`. שלושת קובצי ה-`pkl` נמצאים בריפו, ולכן אפשר להתחיל ישר מ-`build_planet.py`.

### אפיית יקום

```powershell
python -I -X utf8 tools\build_planet.py at --area 20000 --name at_20k
python -I -X utf8 tools\pack_planet.py at_20k
```

- `group` הוא מזהה קבוצה מתוך `tools/resort_groups.json`.
- בלי `--area` השטח הוא פי 3 מהשטח האמיתי של הקבוצה, בין 4,000 ל-25,000 קמ״ר.
- האפייה לוקחת כדקה. `tools\planet_preview.py` מצייר תמונת תצוגה מקדימה.
- האפליקציה מוצאת את היקום של קבוצה לפי שדה הקבוצה שבתוך הקובץ (`Planet.groupOf`), לא לפי שם הקובץ.

### מודלים

הספריות `data-sources/universe/planet/models_*.js` הן three.js (r128): קישוטים, כלי טיס, ציוני דרך לכל הקבוצות. `pack_models.py` מריץ אותן ב-Edge בלי חלון וכותב את `models.bin` (171 מודלים, 71 אלף משולשים). קובצי `*_test.html` ו-`*_review.png` שלידן הם דפי בדיקה ותמונות ביקורת.

### גלובוס

`build_globe.py` צובע את מדינות Natural Earth (`data-sources/universe/globe/ne_50m_admin_0_countries.geojson`) לפי הקבוצה של האתרים שבהן. מדינות שמחולקות בין קבוצות (ארה״ב, קנדה, יפן, רוסיה) נצבעות לפי האתר הקרוב. התוצאה היא תמונה של 2048×1024, מפת מזהים באותו גודל (ערך הטקסל הוא מספר הקבוצה ועוד 1), וקובץ `globe.json` עם שמות, מיקום התווית, צבע ומספר האתרים.

## פורמט הקובץ `.planet`

`"SKPL"`, אורך ה-JSON, ה-JSON, ואחריו המקטעים. הקרקע שמורה כ-10 מעוינים של איקוסהדרון, כל אחד רשת מלאה. קודקוד הוא 20 בתים:

| בתים | תוכן |
|---|---|
| 12 | מיקום, שלושה float |
| 3 | נורמל, int8 |
| 1 | **שדה השלג**, 0 עד 127 (שלג מעל 0.5 בערך) |
| 3 | צבע |
| 1 | **שדה המים**, 128 הוא קו החוף |

צלע המשולש היא כ-230 מ׳ ביקום של 20,000 קמ״ר. כל פרט קטן מזה מגיע מה-shader.

## הקוד באפליקציה

`app/src/main/java/app/skiin/planet/`:

| קובץ | תפקיד |
|---|---|
| `PlanetActivity.kt` | המסך: חיפוש אתר ברשימה, טיסה לאתר, פרמטרי בדיקה |
| `PlanetData.kt` | קריאת הקובץ |
| `PlanetRenderer.kt` | כל הציור: קרקע, מים, כבישים ומכוניות, רכבלים, גולשים, כלי טיס, עננים |
| `PlanetCamera.kt` | המצלמה: בלי צפון, נוטה ככל שמתקרבים |
| `PlanetTouch.kt` | מחוות |
| `PlanetLabels.kt` | שמות האתרים |

`app/src/main/java/app/skiin/globe/`: `RegionGlobe.kt` (נתונים, ציור, תוויות) ו-`RegionGlobeActivity.kt` (חיפוש, בחירה, פתיחת היקום).

### הקרקע

תאורה לכל פיקסל, עם טקסטורת רעש תלת-ממדית של 64³ שנוצרת בטלפון (`noiseTexture()`). שלושה קני מידה של רעש נותנים כתמי אחו, קו שלג מפורץ וסלע במדרונות תלולים. שני קני המידה העדינים נדלקים רק מקרוב (`uDetail`), כי הם מה שעולה בזמן פריים.

### העננים

שתי קליפות כדוריות מעל הפסגה הגבוהה, שהצפיפות שלהן נדגמת מאותה טקסטורת רעש. הן מסתובבות לאט סביב היקום (`CLOUD_TURN`), מטילות צל על הקרקע, ונפתח בהן חור מעל נקודת המבט כשמתקרבים. הן מצוירות אחרונות, בלי כתיבה לעומק.

### המצלמה

- גרירה וצביטה מחזיקות את נקודת הקרקע התלת-ממדית שמתחת לאצבעות (`onBall`, `carry`).
- `pick()` צועד לאורך הקרן מעל פני השטח, ואז מדייק בחצייה.
- הזום הקרוב ביותר הוא רוחב תמונה של 0.7 ק״מ (`MIN_SPAN_KM`).

## בדיקה על טלפון

פתיחת יקום ישר על אתר, עם מונה פריימים:

```powershell
adb -s <serial> shell am start --activity-clear-top -n app.skiin/.planet.PlanetActivity `
  --es planet at_20k --es site 28e352089780 --ef dist 9 --ez hud true --ez bench true
adb -s <serial> logcat -d -s SkiInPlanet
```

**לא להוסיף `-S` ל-`am start`:** הוא עוצר את האפליקציה ואת ההקלטה.

| פרמטר | משמעות |
|---|---|
| `--es planet <name>` | שם קובץ היקום, בלי הסיומת |
| `--es site <id>` | אתר לטוס אליו. ארלברג `28e352089780`, קיצשטיינהורן `583f2dfaf5ac` |
| `--ef dist <km>` | מרחק המצלמה |
| `--es look "x,y,z"` | כיוון המבט כווקטור יחידה על הכדור |
| `--ez hud true` | שורת מצב על המסך |
| `--ez bench true` | זמני פריים ל-logcat |
| `--es pinch "x,y,factor"` | צביטה מתוסרטת סביב פיקסל. היומן מדפיס את הנקודה המוחזקת לפני ואחרי (adb לא יודע לשלוח שתי אצבעות) |

מסך ראשי: `adb -s <serial> shell am start -n app.skiin/.ui.MainActivity`.

את ה-shaders אפשר לקמפל בלי טלפון ב-Edge בלי חלון (WebGL2), כי הם GLSL ES 3.00.

## נמדד על Galaxy A16

| מצב | פריימים לשנייה |
|---|---|
| מרחוק (מרחק 70) | 51 עד 53 |
| זום בינוני (מרחק 12 עד 22) | 45 |
| מקרוב (מרחק 1.3 עד 5) | 68 עד 72 |

הזום הבינוני הוא הבעיה הפתוחה. מה שנשאר פתוח ומה שלא נבדק על טלפון רשום בסוף `CLAUDE.md`.

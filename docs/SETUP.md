# הקמה במחשב חדש

המסמך מסביר מה צריך כדי להמשיך לעבוד על Ski-In ממחשב אחר: מה להתקין, מה נמצא בריפו ומה לא, ואיך בונים ומריצים.

## מה להתקין

| כלי | בשביל מה | הערה |
|---|---|---|
| JDK 17 | בניית האפליקציה | `JAVA_HOME` צריך להצביע עליו |
| Android SDK (פלטפורמה 35) | בניית האפליקציה | הכי פשוט דרך Android Studio |
| adb (platform-tools) | התקנה על טלפון | מגיע עם ה-SDK |
| Python 3.12 עם `numpy`, `scipy`, `pillow` | כלי האפייה ב-`tools/` | רק אם אופים נתונים מחדש |
| Microsoft Edge | `tools/pack_models.py` | רק אם משנים מודלים תלת-ממדיים |
| Node 20 | השרת ב-`server/` | רק אם מריצים שרת, ראו `server/README.md` |

Gradle לא צריך להתקין: ה-wrapper מוריד את גרסה 9.3.1 בעצמו.

## צעדים ראשונים

```powershell
git clone https://github.com/mosh-gl-dev/ski-in.git SkiIn
cd SkiIn
```

ליצור קובץ `local.properties` בשורש (הוא לא בריפו) עם הנתיב ל-SDK:

```
sdk.dir=C\:\\Users\\<שם המשתמש>\\AppData\\Local\\Android\\Sdk
```

פתיחה ב-Android Studio יוצרת את הקובץ לבד.

בנייה:

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17.0.2"
.\gradlew.bat assembleDebug
.\gradlew.bat --stop
```

התוצאה: `app\build\outputs\apk\debug\app-debug.apk`.

התקנה על טלפון, תמיד מעל הגרסה הקיימת:

```powershell
adb devices
adb -s <serial> install -r app\build\outputs\apk\debug\app-debug.apk
```

**לא להסיר את האפליקציה, לא למחוק נתונים ולא להריץ `connectedAndroidTest`.** כל אלה מוחקים את הנקודות שהוקלטו. הכללים המלאים והתפקיד של כל טלפון נמצאים ב-`CLAUDE.md`.

## מה יש בריפו

| תיקייה | תוכן |
|---|---|
| `app/` | האפליקציה. הנכסים המוכנים נמצאים ב-`app/src/main/assets` ולכן אפשר לבנות בלי לאפות דבר |
| `gesturetest/` | בדיקת מחוות אמיתית על טלפון, ראו `README.md` |
| `server/` | שרת הסנכרון (Node, Dockerfile) |
| `tools/` | כלי האפייה ב-Python, ורשימת 31 הקבוצות (`resort_groups.json`, `resort_groups_overrides.json`) |
| `data-sources/` | חומרי הגלם והביניים של האפייה |
| `docs/` | המסמכים, צילומי מסך (`docs/screens`), רעיונות (`IDEAS.md`) |
| `gesture-report/` | הדוח האחרון של בדיקת המחוות, כולל צילומים |

מסמכים:

- `README.md`: האפליקציה מסך אחר מסך, שגרת הטיול, העריכה, איך מצוירת המפה.
- `CONTRACTS.md`: החוזים בין המודולים.
- `docs/PLANETS.md`: היקומים והגלובוס, מהאפייה ועד המסך.
- `CLAUDE.md`: ההקשר ל-Claude Code, כולל ההחלטות שהתקבלו והכללים לטלפונים. Claude Code קורא אותו לבד בתחילת כל שיחה.

## מה לא בריפו, ואיך משיגים

| מה | למה חסר | איך משיגים |
|---|---|---|
| `local.properties` | נתיב מקומי | ראו למעלה |
| קובצי `*.apk` | תוצר בנייה | `gradlew assembleDebug` |
| `data-sources/openskimap/*.geojson` (כ-1GB) | גדול מדי | להוריד את `ski_areas.geojson`, `lifts.geojson`, `runs.geojson` מ-https://tiles.openskimap.org/geojson/ |
| `data-sources/universe/planet/*.json`, `*.bin` | תוצר ביניים של `build_planet.py` | נוצר מחדש באפייה, כדקה ליקום |
| מפתחות חתימה (`*.jks`, `*.keystore`) | נמצא מחוץ לתיקיית הפרויקט | אין כרגע. הבנייה היא debug, והמפתח שלה נוצר לבד בכל מחשב |
| `data-sources/osm/*.osm.pbf`, `data-sources/osm/fr/` (כ-3.4GB) | גדול מדי | אוסטריה מ-Geofabrik, צרפת לפי מחוזות מ-https://download.openstreetmap.fr/extracts/ . הרשימה ב-`docs/FRANCE.md` |
| `data-sources/pyenv/` | סביבת Python | `python -m venv data-sources/pyenv` ואז `pip install numpy scipy pillow rasterio osmium` |
| מסד הנתונים של השרת | נתונים אישיים | נשאר במחשב שמריץ את השרת |

**שימו לב למפתח ה-debug:** בכל מחשב נוצר מפתח debug אחר, ולכן `install -r` של APK שנבנה במחשב החדש ייכשל על טלפון שהותקן מהמחשב הישן (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). הפתרון הוא להעתיק את `C:\Users\<שם המשתמש>\.android\debug.keystore` מהמחשב הישן לאותו מקום במחשב החדש, לפני הבנייה הראשונה. **לא להסיר את האפליקציה כדי "לפתור" את זה.**

קובצי הביניים `data-sources/openskimap/out/groups_cache.pkl`, `sites.pkl` ו-`site_feats.pkl` כן נמצאים בריפו, ולכן אפשר לאפות יקומים בלי להוריד את ה-GeoJSON. צריך אותו רק כדי לרענן את הנתונים מ-OpenSkiMap.

מפתח שרת הסנכרון, `server/.fly-api-key`, נמצא בריפו, ולכן בנייה במחשב חדש מתחברת לשרת לבד. לפני הפצה בחנות צריך להחליף אותו ולהוציא אותו מהריפו.

## הנתונים הנלווים למחשב הישן

שני דברים לא עוברים עם הריפו:

- הנקודות שהוקלטו נמצאות בטלפונים בלבד (ובשרת, אם הוגדר). ייצוא ואיחוד מתוארים ב-`README.md`.
- זיכרון השיחות של Claude Code במחשב הישן. מה שחשוב ממנו הועתק ל-`CLAUDE.md`.

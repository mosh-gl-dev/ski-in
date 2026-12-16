# יקום צרפת: מצב העבודה

נכון ל-16.12.2026. המסמך נועד להמשיך את העבודה מכל מחשב.

## מה יש באפליקציה

`app/src/main/assets/planets/fr_22k.planet`: 97 אתרים ומרחבים, אחרי איחוד אתרים קרובים ובלי אתרים של פחות מ-5 ק"מ מסלולים.

זו אפייה חלקית:

- רחובות, בתים ופרטי רכבלים מ-OpenStreetMap נכנסו רק באזור רון-אלפ.
- קובצי המחקר (`tools/reality/*.json` של צרפת) עוד לא נכנסו לאפייה.
- מודלי ציוני הדרך (Aiguille du Midi, הסכר בטין, Pic du Midi ועוד) ארוזים ב-`models.bin`, אבל לא הוצבו במפה.

## מה נשאר, לפי הסדר

1. **OpenStreetMap לכל צרפת.** להוריד את הקבצים ל-`data-sources/osm/fr/` ולהריץ:
   `PYTHONUTF8=1 data-sources/pyenv/Scripts/python tools/fetch_osm.py fr data-sources/osm/fr/*.osm.pbf`
   בלי זה האתרים שמחוץ לרון-אלפ כמעט ריקים. הריצה האחרונה נעצרה באמצע ולא כתבה דבר.
   הקבצים: rhone-alpes, alpes_de_haute_provence, alpes_maritimes, hautes_alpes, vaucluse, ariege, aude, aveyron, gard, haute_garonne, hautes_pyrenees, lozere, pyrenees_atlantiques, pyrenees_orientales, cantal, haute_loire, puy_de_dome, bas_rhin, haut_rhin, vosges, doubs, jura, haute_saone, territoire_de_belfort, corse, piemonte, valle_aosta, switzerland.
2. **מחקר.** ההוראות ב-`data-sources/research/fr/BRIEF.md`, תסריט הסוכנים ב-`tools/workflows/france_research.js` (מקבל `{scratch, batches}`; לעדכן בו את נתיב הפרויקט). מפתח שיש לו כבר קובץ תקין מדולג.
   - נחקרו: chamonix, evasion_mont_blanc, passy, portes_du_soleil, sainte_foy, tignes_val_disere. האימות שלהם על ידי סוכן שני אולי לא הסתיים.
   - הבאים בתור: trois_vallees, paradiski, grand_massif, praz_de_lys, alpe_dhuez, col_dornon, deux_alpes, alpe_grand_serre. אחריהם שאר 83 המפתחות.
3. **הצבת המודלים** ב-`places` או `props` בקובצי `tools/reality/<key>.json` (`model`, `scale`, `heading`, `up`), והוספת `new_lifts` לפי `map_errors` שבקובצי `data-sources/research/fr/out/`.
   נקודות שנבדקו: Aiguille du Midi `45.87872,6.88740`, סכר טין `45.49556,6.93308`, Aiguille Percée `45.48314,6.89351`, Christ-Roi `45.90270,6.80180`.
4. **אפייה:** `tools/build_planet.py fr --area 22000 --name fr_22k` (כ-7 דקות), ואז `tools/pack_planet.py fr_22k`, ולבסוף `tools/build_globe.py`.
5. **בדיקה:** `tools/planet_view.py` מצייר את היקום במחשב. לוודא שאוסטריה נאפית בלי שינוי. אחר כך לבנות, להתקין עם `install -r`, ולבדוק בטלפון מבט מקרוב, קצב ציור, רכבות ושמות הרכבלים.

נתוני הקרקע (`data-sources/ground`) והגבהים של IGN (`data-sources/ign`) שלמים לכל 97 האתרים ונמצאים בריפו.

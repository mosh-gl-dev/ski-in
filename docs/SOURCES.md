# מקורות: מאיפה כל פרט באתרים האמיתיים

המסמך מתעד מה נמצא ואיפה, עבור האתרים שנבנים "כמו במציאות" (`tools/site_reality.py`, רשימת `REAL`). כרגע: **אישגל–סמנאון** (אוסטריה/שווייץ) ו**גודאורי** (גאורגיה). נכון ל-15.12.2026.

## איך זה בנוי

| שכבה | מה יש בה | איפה |
|---|---|---|
| OpenSkiMap | קווי הרכבלים והמסלולים, סוג, מספר מושבים, מספרי מסלולים (`ref`) | `data-sources/openskimap/out`, `data-sources/osm/<אתר>_runs.json` |
| OpenStreetMap (Overpass) | עמודי רכבל אמיתיים, בתים, כבישים, נהרות, יער, תותחי שלג, גדרות מפולות, פסגות, מסעדות | `data-sources/osm/<אתר>.json`, השאילתות ב-`q_*.txt` |
| מחקר רשת | צבעים וצורות של קרונות וכיסאות, מצב עדכני של רכבלים, מבני ציון, מראה הכפר | `data-sources/research/<אתר>/*.json` (כל עובדה עם כתובות המקור) |
| אימות נגדי | סוכן נפרד בדק כל טענה מול מקורות בלתי תלויים | `data-sources/research/<אתר>/*_verify.json` |
| הכרעה ידנית | מה שנכנס בפועל לכוכב: צבע, סוג, שם עברי, מבנים | `tools/reality/<אתר>.json` |

שרת Overpass הראשי (overpass-api.de) חסם את הכתובת; הנתונים נמשכו משרת המראה maps.mail.ru. רישיון הנתונים: © OpenStreetMap contributors, ODbL; OpenSkiMap.

## אישגל – סמנאון

### מה נכנס לכוכב (`tools/reality/ischgl.json`)

| רכבל | שם עברי | הכרעה |
|---|---|---|
| A1 | סילברטה-באן | סוג: big, 24 מקומות, צבע `#17181b` |
| A2 | פרדאטשגראט-באן | סוג: big, 28 מקומות, צבע `#3b3f45` |
| A3 | פימבה-באן | סוג: gondola, 8 מקומות, צבע `#101113` |
| F2 | פרדורמה-באן | סוג: gondola, 4 מקומות, צבע `#c9ced4` |
| E5 | פיץ ואל גרונדה | סוג: tram, 150 מקומות, צבע `#d6dbe0` |
| L1 | טווינליינר | סוג: double, 180 מקומות, צבע `#24262b` |
| L2 | רכבל סמנאון | סוג: tram, 80 מקומות, צבע `#f4f6f8` |
| B1 | וליל | עם בועה, צבע `#69727b` |
| B2 | פלימיוך | עם בועה, צבע `#69727b` |
| B3 | אידיוך | עם בועה, צבע `#69727b` |
| B5 | זונן-באן | עם בועה, צבע `#69727b` |
| B8 | גראט-באן | עם בועה, צבע `#69727b` |
| C1 | הלבודן | עם בועה, צבע `#69727b` |
| C3 | זסגלון | עם בועה, צבע `#69727b` |
| C4 | נאכטוויידה | עם בועה, צבע `#69727b` |
| C5 | לנגה ואנד | עם בועה, צבע `#69727b` |
| D1 | פלינקופף | עם בועה, צבע `#69727b` |
| D2 | צבלאס | עם בועה, צבע `#69727b` |
| E1 | פצנאונר תאיה | עם בועה, צבע `#69727b` |
| E2 | הלשפיץ | עם בועה, צבע `#69727b` |
| E4 | גמפן-באן | עם בועה, צבע `#69727b` |
| F1 | וילילק | עם בועה, צבע `#69727b` |
| N2 | ויזניץ | עם בועה, צבע `#69727b` |
| N4 | וידריוך 1 | עם בועה, צבע `#69727b` |
| N6 | אלפ טרידה זאטל | עם בועה, צבע `#69727b` |
| O1 | גרייטשפיץ | עם בועה, צבע `#69727b` |
| O4 | וידריוך 2 | עם בועה, צבע `#69727b` |
| M2 | מולר-באן | עם בועה, צבע `#f08a1c` |
| N1 | פלימזאטל | עם בועה, צבע `#f08a1c` |
| C2 | הלקאר | 8 מקומות, בלי בועה |
| E3 | בודנאלפ | בלי בועה |
| M1 | גריוואלאה | בלי בועה |

### רכבלים A–D: מקורות לפי פריט

- **A1 Silvrettabahn**: [ischgl.com](https://www.ischgl.com/de/silvrettaseilbahnag/winter/bergbahnen-ueberblick/silvrettabahn) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-fun-d-silvrettabahn-doppelmayr-5628.html) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/5628/photos/r_956932aadcba2a65.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/5628/photos/r_090c5ed54b72a716.jpg) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena)
- **A2 Pardatschgratbahn**: [ischgl.com](https://www.ischgl.com/de/silvrettaseilbahnag/winter/bergbahnen-ueberblick/pardatschgratbahn) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-3s-pardatschgrat-doppelmayr-5252.html) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/5252/photos/r_3c76374d75c8e78b.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/5252/photos/r_c5378cac34684056.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/5252/photos/r_fa3da2928dd5ea8b.jpg) · [vtk-uct.ch](https://www.vtk-uct.ch/media/21956/10-14-ischgl-neue-3s-bahn-ohne-werbung-nr-157.pdf)
- **A3 Fimbabahn**: [ischgl.com](https://www.ischgl.com/de/silvrettaseilbahnag/winter/bergbahnen-ueberblick/fimbabahn) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tcd8-fimbabahn-doppelmayr-6997.html) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities)
- **B1 Velillbahn**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd6b-velillbahn-doppelmayr-5257.html) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena)
- **B2 Flimjochbahn**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd8b-flimjochbahn-doppelmayr-6205.html) · [ischgl.com](https://www.ischgl.com/de/silvrettaseilbahnag/winter/bergbahnen-ueberblick/flimjochbahn) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities) · [ischgl.com](https://www.ischgl.com/en/magazine/December-2025_bba_126303621)
- **B3 Idjochbahn**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd8b-idjochbahn-doppelmayr-954.html) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities) · [ischgl.com](https://www.ischgl.com/en/silvrettaseilbahnag/about-the-company/history)
- **B4 Greitspitzlift**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tke2-greitspitzlift-doppelmayr-970.html) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena)
- **B5 Sonnenbahn**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd6b-sonnenbahn-doppelmayr-4862.html) · [ischgl.com](https://www.ischgl.com/de/silvrettaseilbahnag/winter/bergbahnen-ueberblick/sonnenbahn) · [ischgl.com](https://www.ischgl.com/en/silvrettaseilbahnag/about-the-company/history)
- **B6 Übungslift Velill**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tke-ubungslift-velill-doppelmayr-9077.html) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities)
- **B7 Übungslift Viderböden**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tke-viderboden-doppelmayr-5633.html) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities)
- **B8 Gratbahn**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd6b-gratbahn-doppelmayr-956.html) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities)
- **B10 Förderband Viderböden**: [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena)
- **C1 Höllbodenbahn**: [ischgl.com](https://www.ischgl.com/en/silvrettaseilbahnag/winter/news-winter) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd8b-hollboden-doppelmayr-9371.html) · [ischgl.com](https://www.ischgl.com/en/magazine/December-2025_bba_126303621) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd8-hollbodenbahn-doppelmayr-4378.html)
- **C2 Höllkarbahn**: [ischgl.com](https://www.ischgl.com/en/silvrettaseilbahnag/winter/news-winter) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd6b-hollkarbahn-doppelmayr-4402.html)
- **C3 Sassgalunbahn**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd8b-sassgalun-doppelmayr-9413.html) · [ischgl.com](https://www.ischgl.com/en/silvrettaseilbahnag/winter/news-winter) · [ischgl.com](https://www.ischgl.com/en/magazine/December-2025_bba_126303621)
- **C4 Nachtweidebahn**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd6b-nachtweidebahn-doppelmayr-4974.html) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities)
- **C5 Lange Wandbahn**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd6b-lange-wand-doppelmayr-3891.html) · [ischgl.com](https://www.ischgl.com/de/silvrettaseilbahnag/winter/bergbahnen-ueberblick/lange-wand) · [newsroom.doppelmayr.com](https://newsroom.doppelmayr.com/en/doppelmayr/news/ischgl-new-6-seater-installation-lange-wand-at-2-850-m)
- **D1 Palinkopfbahn**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd6b-palinkopfbahn-doppelmayr-6923.html) · [ischgl.com](https://www.ischgl.com/de/silvrettaseilbahnag/winter/bergbahnen-ueberblick/palinkopfbahn) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities)
- **D2 Zeblasbahn**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd6b-zeblasbahn-doppelmayr-958.html) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-tsd6b-palinkopfbahn-doppelmayr-6923.html) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities)

### רכבלים E–P: מקורות לפי פריט

- **E1 Paznauner Thayabahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [lift-world.info](https://www.lift-world.info/en/lifts/1127/datas.htm) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-4874.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87101/)
- **E2 Höllspitzbahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [lift-world.info](https://www.lift-world.info/en/lifts/256/datas.htm) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87095/) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm)
- **E3 Bodenalpbahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [lift-world.info](https://www.lift-world.info/en/lifts/1121/datas.htm) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87097/)
- **E4 Gampenbahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [lift-world.info](https://www.lift-world.info/en/lifts/18726/datas.htm) · [remontees-mecaniques.net](https://remontees-mecaniques.net/bdd/reportage-tsd6b-gampenbahn-doppelmayr-6927.html) · [tt.com](https://www.tt.com/artikel/14544590/ischgl-investiert-25-mio-euro-in-das-skigebiet) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l105681/)
- **E5 Piz Val Grondabahn**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-5361.html) · [ischgl.com](https://www.ischgl.com/en/silvrettaseilbahnag/winter/facilities-at-a-glance/piz-val-gronda) · [lift-world.info](https://www.lift-world.info/en/lifts/17118/datas.htm) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l99717/) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena)
- **F1 Velilleckbahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [lift-world.info](https://www.lift-world.info/en/lifts/19017/datas.htm) · [remontees-mecaniques.net](https://remontees-mecaniques.net/bdd/reportage-tsd6b-velilleck-doppelmayr-7054.html) · [ischgl.com](https://www.ischgl.com/en/silvrettaseilbahnag/winter/facilities-at-a-glance/velilleckbahn) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l106078/)
- **F2 Pardoramabahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [lift-world.info](https://www.lift-world.info/en/lifts/14552/datas.htm) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-5632.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87105/)
- **G1 Übungslift Mathon**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [lift-world.info](https://www.lift-world.info/en/lifts/14744/datas.htm) · [remontees-mecaniques.net](https://remontees-mecaniques.net/bdd/reportage-tke2-1-ubungslift-mathon-doppelmayr-8559.html) · [skiresort.info](https://skiresort.info/ski-resort/mathon/ski-lifts/l87091)
- **G2 Schwarzwasserlift**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [lift-world.info](https://www.lift-world.info/en/lifts/1128/datas.htm) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87086/)
- **L1 Twinliner**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-4425.html) · [lift-world.info](https://www.lift-world.info/en/lifts/1134/datas.htm) · [ischgl.com](https://www.ischgl.com/en/silvrettaseilbahnag/winter/news-winter) · [ischgl.com](https://www.ischgl.com/en/silvrettaseilbahnag/winter/facilities-at-a-glance/twinliner-samnaun) · [doppelmayr.com](https://www.doppelmayr.com/en/news-en/twinliner-samnaun-new-cabins-and-control-system-conversion/) · [doppelmayr.com](https://www.doppelmayr.com/wp-content/uploads/celum/219437/219437_0_16.jpg)
- **L2 Luftseilbahn Samnaun**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [lift-world.info](https://www.lift-world.info/en/lifts/1133/datas.htm) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87113/) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-4425.html) · [alpintreff.de](https://www.alpintreff.de/2026/06/luftseilbahn-l2-in-samnaun-2026-im-sommerbetrieb/)
- **M1 Grivaleabahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [lift-world.info](https://www.lift-world.info/en/lifts/1130/datas.htm) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87112/) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm)
- **M2 Mullerbahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-3739.html) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87115/)
- **N1 Flimsattelbahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [remontees-mecaniques.net](https://remontees-mecaniques.net/bdd/reportage-tsd4b-flimsattelbahn-garaventa-963.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87110/) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm)
- **N2 Visnitzbahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [lift-world.info](https://www.lift-world.info/en/lifts/19055/datas.htm) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-7056.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l105731/)
- **N3 Milolift**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87114/) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l112819/)
- **N4 Viderjochbahn 1**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [remontees-mecaniques.net](https://remontees-mecaniques.net/bdd/reportage-tsd6b-viderjoch-i-garaventa-965.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87119/) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm)
- **N5 Alp Trider Ecklift**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87108/) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm)
- **N6 Alp Trida Sattelbahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-962.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87107/) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm)
- **O1 Greitspitzbahn**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-1064.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87117/) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm)
- **O2 Blais Grondalift**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87109/) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm)
- **O4 Viderjochbahn 2**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-966.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87120/) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm)
- **P1 Musellalift**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l87116/) · [lift-world.info](https://www.lift-world.info/en/lifts/resort/silvretta_arena/index.htm) · [samnaun.ch](https://samnaun.ch/en/ski-snowboard/childrens-area)
- **P2 Förderband Musella**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l112691/) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/ski-lifts/l112692/) · [samnaun.ch](https://samnaun.ch/en/ski-snowboard/childrens-area)
- **- Skyfly (zip line)**: [ischgl.com](https://www.ischgl.com/en/summer/skyfly) · [ischgl.com](https://ischgl.com/en/silvrettaseilbahnag/construction-blog/Construction-Ischgl-Skyfly_bba_174430?page=22)
- **- Dorftunnel moving walkways**: [service.ischgl.com](https://service.ischgl.com/en/silvrettaseilbahnag/about-the-company/history) · [winterfocus.com](https://winterfocus.com/ort/skifahren-in-ischgl/) · [structurae.net](https://structurae.net/products-services/construction-of-prenner-pedestrian-tunnel-in-ischgl-austria) · [structurae.net](https://structurae.net/structures/ischgl-pedestrian-tunnel) · [snowstash.com](https://snowstash.com/europe/austria/ischgl)

### הכפר והסביבה: מקורות לפי פריט

- **Silvrettabahn A1 valley station (Talstation)**: [openstreetmap.org](https://www.openstreetmap.org/node/247908090) · [tyrol.com](https://www.tyrol.com/activities/attractions/all-attractions/silvretta-sports-silvrettabahn-talstation-ski-rental-depot-shop-service) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_-_Silvrettabahn) · [openstreetmap.org](https://www.openstreetmap.org/node/689914190) · [openstreetmap.org](https://www.openstreetmap.org/node/8540462037)
- **Fimbabahn A3 valley station (Talstation)**: [openstreetmap.org](https://www.openstreetmap.org/node/247908235) · [remontees-mecaniques.net](https://remontees-mecaniques.net/bdd/reportage-tcd8-fimbabahn-doppelmayr-6997.html) · [ischgl.com](https://www.ischgl.com/en/silvrettaseilbahnag/winter/facilities-at-a-glance/fimbabahn) · [openstreetmap.org](https://www.openstreetmap.org/node/1503815659) · [openstreetmap.org](https://www.openstreetmap.org/way/137094180)
- **3-S Pardatschgratbahn A2 valley station (Talstation)**: [openstreetmap.org](https://www.openstreetmap.org/node/1560449011) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Talstation_Pardatschgratbahn_Ischgl.jpg) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:3-S_Pardatschgratbahn_-_Ischgl) · [tyrol.com](https://www.tyrol.com/activities/attractions/all-attractions/silvretta-sports-pardatschgratbahn-talstation-ski-rentaldepotshop-service) · [tyrol.com](https://www.tyrol.com/infrastructure/pardatschgratbahn-a2)
- **Dorftunnel (pedestrian village tunnel with moving walkways)**: [openstreetmap.org](https://www.openstreetmap.org/way/137094192) · [openstreetmap.org](https://www.openstreetmap.org/node/4692262967) · [openstreetmap.org](https://www.openstreetmap.org/way/246634986) · [remontees-mecaniques.net](https://remontees-mecaniques.net/bdd/reportage-tcd8-fimbabahn-doppelmayr-6997.html) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_town.jpg) · [archdaily.com](https://www.archdaily.com/596274/kulturzentrum-ischgl-parc-architekten)
- **Prennerpassage / Tunnel Prenner (pedestrian tunnel with escalators)**: [openstreetmap.org](https://www.openstreetmap.org/way/392973771) · [openstreetmap.org](https://www.openstreetmap.org/way/48086700) · [openstreetmap.org](https://www.openstreetmap.org/node/4352513996) · [structurae.net](https://structurae.net/products-services/construction-of-prenner-pedestrian-tunnel-in-ischgl-austria) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/arrival-parking/) · [structurae.net](https://structurae.net/structures/ischgl-pedestrian-tunnel)
- **Pedestrian underpass Silvrettaparkplatz - Silvrettabahn**: [openstreetmap.org](https://www.openstreetmap.org/way/104982395) · [openstreetmap.org](https://www.openstreetmap.org/way/468428343) · [openstreetmap.org](https://www.openstreetmap.org/way/1122411046)
- **Galfeisweg road tunnel**: [openstreetmap.org](https://www.openstreetmap.org/way/578843423)
- **Pfarrkirche St. Nikolaus (parish church)**: [openstreetmap.org](https://www.openstreetmap.org/way/209398939) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Pfarrkirche_Ischgl) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Kircheischgl1.jpg) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2020_(7) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_01.jpg) · [tyrol.com](https://www.tyrol.com/activities/attractions/all-attractions/parish-church-ischgl)
- **Kulturzentrum St. Nikolaus + Dorfplatz + 'Zugang Dorfmitte'**: [openstreetmap.org](https://www.openstreetmap.org/way/724799883) · [archdaily.com](https://www.archdaily.com/596274/kulturzentrum-ischgl-parc-architekten) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Ischgl) · [openstreetmap.org](https://www.openstreetmap.org/node/11446513112) · [openstreetmap.org](https://www.openstreetmap.org/way/246635003)
- **Kapelle Maria Schnee (Pasnatsch)**: [openstreetmap.org](https://www.openstreetmap.org/way/209395138) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Kapellemariaschnee1.jpg)
- **Kalvarienberg (calvary group)**: [openstreetmap.org](https://www.openstreetmap.org/way/1114014166) · [openstreetmap.org](https://www.openstreetmap.org/node/10191007060) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/Category:Kalvarienberg_Ischgl)
- **Silvretta Therme**: [openstreetmap.org](https://www.openstreetmap.org/way/993983268) · [outokumpu.com](https://www.outokumpu.com/en/expertise/2024/case-silvretta-therme) · [heinze.de](https://www.heinze.de/architekturobjekt/silvretta-therme-ischgl-at/13152489/) · [tt.com](https://www.tt.com/artikel/14780640/60-millionen-euro-fuer-neue-paznauner-therme-in-ischgl) · [ischgl.com](https://ischgl.com/en/plan-your-trip/ischgl-a-z/silvretta-therme-ice-rink_infra_100003826) · [openstreetmap.org](https://www.openstreetmap.org/way/1114014170)
- **Silvrettaparkplatz West (P1) and Ost (P2) - open car parks; 'Top of th**: [openstreetmap.org](https://www.openstreetmap.org/way/137093967) · [openstreetmap.org](https://www.openstreetmap.org/way/54793985) · [openstreetmap.org](https://www.openstreetmap.org/node/1210375008) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2020_(7) · [tips.at](https://www.tips.at/nachrichten/oesterreich/oesterreich-welt/743939-westlife-begeistern-16-000-fans-beim-skiopening-in-ischgl) · [tirol.at](https://www.tirol.at/aktivitaeten/events/alle-events/top-of-the-mountain-opening-concert)
- **Parking Lounge (multi-storey garage) + ski-bus terminal**: [openstreetmap.org](https://www.openstreetmap.org/way/437032293) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Parkhaus_in_Ischgl.jpeg) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/arrival-parking/) · [ischgl.com](https://www.ischgl.com/en/More/Directions/Parking) · [tyrol.com](https://tyrol.com/activities/attractions/all-attractions/parking-lounge)
- **Florianparkplatz P3 + Florian-Garage**: [openstreetmap.org](https://www.openstreetmap.org/way/724801945) · [openstreetmap.org](https://www.openstreetmap.org/node/3342750296) · [openstreetmap.org](https://www.openstreetmap.org/node/2143041226) · [cms.ischgl.com](https://cms.ischgl.com/el/parkgarage-florian_infra_100003269)
- **Trisanna river**: [openstreetmap.org](https://www.openstreetmap.org/relation/6476367) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Ischgl)
- **Fimbabach stream + red piste bridge at the Pardatschgratbahn**: [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Talstation_Pardatschgratbahn_Ischgl.jpg) · [openstreetmap.org](https://www.openstreetmap.org/way/56001413) · [openstreetmap.org](https://www.openstreetmap.org/way/475511749) · [openstreetmap.org](https://www.openstreetmap.org/way/137094180)
- **Bridges over the Trisanna**: [openstreetmap.org](https://www.openstreetmap.org/way/137093938) · [openstreetmap.org](https://www.openstreetmap.org/way/413708282) · [openstreetmap.org](https://www.openstreetmap.org/way/209399423) · [openstreetmap.org](https://www.openstreetmap.org/way/475490926) · [openstreetmap.org](https://www.openstreetmap.org/way/137093964) · [openstreetmap.org](https://www.openstreetmap.org/way/1114014170)
- **Haengebruecke Kitzloch (suspension bridge)**: [openstreetmap.org](https://www.openstreetmap.org/way/301022413)
- **Kuhstall (apres-ski bar)**: [openstreetmap.org](https://www.openstreetmap.org/node/689914191) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_kuhstall.jpg) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Kuhstall_Apres-ski_bar.jpg) · [sno.co.uk](https://www.sno.co.uk/blog/?p=7353) · [openstreetmap.org](https://www.openstreetmap.org/way/86669584)
- **Trofana Alm (apres-ski / restaurant-pizzeria / disco)**: [openstreetmap.org](https://www.openstreetmap.org/way/209395176) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_trofana.jpg) · [sno.co.uk](https://www.sno.co.uk/blog/?p=7353)
- **Schatzi Bar**: [openstreetmap.org](https://www.openstreetmap.org/node/611254721) · [sno.co.uk](https://www.sno.co.uk/blog/?p=7353)
- **Niki's Stadl**: [openstreetmap.org](https://www.openstreetmap.org/node/3342750294) · [sno.co.uk](https://www.sno.co.uk/blog/?p=7353)
- **Champagnerhuette / 'Romantic Huett'n' (Schlosshotel Romantica)**: [openstreetmap.org](https://www.openstreetmap.org/way/209395145) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_romantichutten.jpg) · [sno.co.uk](https://www.sno.co.uk/blog/?p=7353) · [openstreetmap.org](https://www.openstreetmap.org/way/209395171)
- **Nikos Hexenkueche (Witch's Kitchen)**: [openstreetmap.org](https://www.openstreetmap.org/node/4796374824) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_hexenkuche.jpg) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_-_Silvrettabahn) · [openstreetmap.org](https://www.openstreetmap.org/way/86669612)
- **fire & ice (bar / restaurant)**: [openstreetmap.org](https://www.openstreetmap.org/node/7104850253) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_fireandice.jpg) · [sno.co.uk](https://www.sno.co.uk/blog/?p=7353)
- **Kitzloch**: [openstreetmap.org](https://www.openstreetmap.org/node/1838724944) · [sno.co.uk](https://www.sno.co.uk/blog/?p=7353)
- **Nevada Alm (Hotel Nevada)**: [openstreetmap.org](https://www.openstreetmap.org/node/4757383630) · [openstreetmap.org](https://www.openstreetmap.org/way/173046702)
- **Wedl Alm**: [openstreetmap.org](https://www.openstreetmap.org/node/6797572649) · [sno.co.uk](https://www.sno.co.uk/blog/?p=7353)
- **Freeride**: [openstreetmap.org](https://www.openstreetmap.org/node/11443129515) · [sno.co.uk](https://www.sno.co.uk/blog/?p=7353)
- **Trofana Tenne (nightclub)**: [openstreetmap.org](https://www.openstreetmap.org/node/7022739182)
- **PostHoerndl (nightclub, Hotel Post)**: [openstreetmap.org](https://www.openstreetmap.org/node/8536922753)
- **Golden Eagle Pub (Hotel Goldener Adler)**: [openstreetmap.org](https://www.openstreetmap.org/node/4507296585) · [sno.co.uk](https://www.sno.co.uk/blog/?p=7353)
- **Pacha Ischgl (Hotel Madlein)**: [sno.co.uk](https://www.sno.co.uk/blog/?p=7353) · [openstreetmap.org](https://www.openstreetmap.org/node/1105445469)
- **Hotel Trofana Royal (5*)**: [openstreetmap.org](https://www.openstreetmap.org/way/209395179) · [openstreetmap.org](https://www.openstreetmap.org/way/209395148) · [openstreetmap.org](https://www.openstreetmap.org/way/974305067) · [openstreetmap.org](https://www.openstreetmap.org/way/974305065) · [guide.michelin.com](https://guide.michelin.com/us/en/hotels-stays/Ischgl-2/hotel-trofana-royal-resort-13883)
- **Elizabeth Arthotel**: [openstreetmap.org](https://www.openstreetmap.org/node/2234565918) · [guide.michelin.com](https://guide.michelin.com/en/hotels-stays/ischgl/elizabeth-arthotel-14514) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Talstation_Pardatschgratbahn_Ischgl.jpg)
- **Hotel Madlein (design hotel, Pacha club)**: [openstreetmap.org](https://www.openstreetmap.org/node/1105445469) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Ischgl)
- **Hotel Post**: [openstreetmap.org](https://www.openstreetmap.org/way/209398934) · [openstreetmap.org](https://www.openstreetmap.org/node/8536922755)
- **Hotel Yscla (Gasthof Yscla, Stueva restaurant)**: [openstreetmap.org](https://www.openstreetmap.org/way/86669622) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_town2.jpg)
- **Hotel Silvretta ('Sporthotel')**: [openstreetmap.org](https://www.openstreetmap.org/way/86669584) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_kuhstall.jpg)
- **Schlosshotel Ischgl (Romantica)**: [openstreetmap.org](https://www.openstreetmap.org/way/209395171) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_romantichutten.jpg)
- **Hotel Ferienglueck**: [openstreetmap.org](https://www.openstreetmap.org/way/86669612) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_hexenkuche.jpg)
- **Other mapped hotels along Dorfstrasse (west -> east)**: [openstreetmap.org](https://www.openstreetmap.org/#map=17/47.0110/10.2900) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_town.jpg)
- **sport + mode Zangerl**: [openstreetmap.org](https://www.openstreetmap.org/node/1838725449) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2009_town.jpg)
- **Bruendl Sports Ischgl Zentrum**: [openstreetmap.org](https://www.openstreetmap.org/way/246634729) · [openstreetmap.org](https://www.openstreetmap.org/node/1105445483)
- **Silvretta Sports - Shop Silvretta**: [openstreetmap.org](https://www.openstreetmap.org/node/8540462037)
- **Hervis Sport**: [openstreetmap.org](https://www.openstreetmap.org/node/6797487370)
- **Hangl's Sport & Mode / Hangl jewellery**: [openstreetmap.org](https://www.openstreetmap.org/node/9026299532) · [openstreetmap.org](https://www.openstreetmap.org/node/9016839653) · [openstreetmap.org](https://www.openstreetmap.org/node/8543457361)
- **MPREIS supermarket (+ Baguette bakery)**: [openstreetmap.org](https://www.openstreetmap.org/way/475486295) · [openstreetmap.org](https://www.openstreetmap.org/node/6276637081)
- **Billa supermarket**: [openstreetmap.org](https://www.openstreetmap.org/node/2411916186) · [openstreetmap.org](https://www.openstreetmap.org/node/4348671872)
- **Baeckerei Konditorei Kurz (bakery)**: [openstreetmap.org](https://www.openstreetmap.org/way/246635059) · [openstreetmap.org](https://www.openstreetmap.org/node/7022642549) · [openstreetmap.org](https://www.openstreetmap.org/node/8543457376)
- **Burger King**: [openstreetmap.org](https://www.openstreetmap.org/node/1123700992)
- **Plangger Delikatessen**: [openstreetmap.org](https://www.openstreetmap.org/node/9026299531)
- **BP petrol station**: [openstreetmap.org](https://www.openstreetmap.org/way/475487414)
- **Tourist office (TVB Paznaun-Ischgl) + Gemeinde information**: [openstreetmap.org](https://www.openstreetmap.org/node/4359828342) · [openstreetmap.org](https://www.openstreetmap.org/node/4348647060) · [openstreetmap.org](https://www.openstreetmap.org/way/173046572) · [openstreetmap.org](https://www.openstreetmap.org/way/85346031)
- **Seilbahnmuseum (cable-car museum)**: [openstreetmap.org](https://www.openstreetmap.org/node/4692262968) · [openstreetmap.org](https://www.openstreetmap.org/node/884479455) · [ischgl.com](https://www.ischgl.com/en/silvrettaseilbahnag/about-the-company/cablecarmuseum) · [openstreetmap.org](https://www.openstreetmap.org/way/155811399)
- **'Der Pionier' sculpture**: [openstreetmap.org](https://www.openstreetmap.org/node/12494472721) · [openstreetmap.org](https://www.openstreetmap.org/node/13614433193)
- **Walk of Lyrics**: [commons.wikimedia.org](https://commons.wikimedia.org/wiki/Category:Walk_of_Lyrics_(Ischgl)
- **Ski-bus stops in the village**: [openstreetmap.org](https://www.openstreetmap.org/node/1179306888) · [openstreetmap.org](https://www.openstreetmap.org/node/2389540149) · [openstreetmap.org](https://www.openstreetmap.org/node/10269857129) · [openstreetmap.org](https://www.openstreetmap.org/node/4352513996) · [openstreetmap.org](https://www.openstreetmap.org/node/2143041226) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Paznauntaler_No_10)
- **Hamlet Brand**: [openstreetmap.org](https://www.openstreetmap.org/node/7022790488) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_01.jpg) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Ischgl_2020_(7)
- **Samnaun Dorf - duty-free main street**: [openstreetmap.org](https://www.openstreetmap.org/node/73016628) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Blick_ins_Zentrum_-_panoramio.jpg) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Samnaun) · [swissinfo.ch](https://www.swissinfo.ch/eng/a-holiday-in-samnaun-is-anything-but-taxing/3184858) · [samnaun.ch](https://www.samnaun.ch/en/duty-free-shopping/history-samnaun)
- **Hangl's 'Samnaunia' shopping house (HANGL Sport & Mode / Parfuemerie &**: [openstreetmap.org](https://www.openstreetmap.org/way/289929657) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Samnaun_Dorf.jpg) · [samnaun.ch](https://www.samnaun.ch/sites/samnaun/files/2021-08/Einkaufsf%C3%BChrer%202020.pdf)
- **Zegg duty-free shops (Zegg Geschaefte / Arcada)**: [openstreetmap.org](https://www.openstreetmap.org/way/231192061) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Bijouterie_Zegg_mit_Piz_Ot_im_Hintergrund_-_panoramio.jpg) · [samnaun.ch](https://www.samnaun.ch/sites/samnaun/files/2021-08/Einkaufsf%C3%BChrer%202020.pdf) · [samnaun.ch](https://www.samnaun.ch/en/zegg-duty-free-arcada)
- **Other Samnaun Dorf places**: [openstreetmap.org](https://www.openstreetmap.org/#map=17/46.9438/10.3600) · [sno.co.uk](https://www.sno.co.uk/blog/?p=7353)
- **Samnaun-Ravaisch cable-car valley station (Twinliner double-decker + L**: [openstreetmap.org](https://www.openstreetmap.org/way/138957401) · [openstreetmap.org](https://www.openstreetmap.org/node/247909408) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/arrival-parking/) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Samnaun)
- **Ravaisch hamlet**: [openstreetmap.org](https://www.openstreetmap.org/node/1523296405) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Samnaun01.jpg)
- **Laret hamlet**: [openstreetmap.org](https://www.openstreetmap.org/node/289026827) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/File:Laret_2024a.jpg)
- **Compatsch: Pfarrkirche St. Jakob + village**: [openstreetmap.org](https://www.openstreetmap.org/way/138957205) · [commons.wikimedia.org](https://commons.wikimedia.org/wiki/Category:Katholische_Pfarrkirche_St._Jakob_(Kirchweg_16)
- **Plan hamlet + Talmuseum; Spissermuehle customs**: [openstreetmap.org](https://www.openstreetmap.org/node/363885444) · [openstreetmap.org](https://www.openstreetmap.org/node/1797002772) · [openstreetmap.org](https://www.openstreetmap.org/way/343224173) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Samnaun)

### ההר: מקורות לפי פריט

- **Bergrestaurant Idalp / Panorama Restaurant**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/mountain-restaurant-idalp-panorama-restaurant_infra_100003756) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/gastronomy/) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Alpenhaus**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/alpenhaus-mountain-restaurant_infra_100006380) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/gastronomy/)
- **Pardorama**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/pardorama-mountain-restaurant_infra_100005249) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/gastronomy/) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Vider Alp**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/vider-alp-lodge_infra_100002075) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/gastronomy/) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Bergrestaurant Höllboden**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/mountain-restaurant-hoellboden_infra_100002612) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/gastronomy/)
- **Bergrestaurant Schwarzwand**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/mountain-restaurant-schwarzwand_infra_100003275) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Paznauner Thaya (Taja)**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/paznauner-taja-lodge_infra_100001615) · [paznauner-taja.at: אפרה-סקי](https://paznauner-taja.at/apres-ski-winter/) · [wanderlog.com](https://wanderlog.com/place/details/2728898/paznauner-taja) · [openskimap.org](https://openskimap.org/) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Berggasthof Bodenalpe**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/mountain-restaurant-bodenalpe_infra_100004505) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Bergrestaurant Gampenalpe**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/mountain-restaurant-gampenalpe_infra_100003505) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/gastronomy/) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena)
- **Ischgl Slope Food**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/ischgl-slope-food_infra_100003089) · [openskimap.org](https://openskimap.org/)
- **Heidelberger Huette**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/heidelberger-huette-lodge_infra_100003126) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Fimbatal) · [summitpost.org](https://summitpost.org/piz-val-gronda/997363)
- **Restaurant Salaas**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/salaas-mountain-restaurant_infra_100006488) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/gastronomy/) · [openskimap.org](https://openskimap.org/)
- **Panorama Restaurant Sattel**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/panorama-restaurant-sattel_infra_100003894) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/gastronomy/) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Bergrestaurant Alp Trida (SB Dreilaendereck / La Marmotte / Heavens Do**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/alp-trida-mountain-restaurant_infra_100003389) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/gastronomy/) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Skihaus Alp Trida**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/skihaus-alp-trida-lodge_infra_100002977) · [graubuenden.ch](https://www.graubuenden.ch/en/lodging/bergrestaurant-skihaus-alp-trida) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Alp Bella**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/alp-bella-lodge_infra_100004230) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/gastronomy/) · [myswitzerland.com](https://www.myswitzerland.com/en/experiences/silvretta-arena-double-decker-cable-car/) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Schmuggler-Alm**: [samnaun.ch](https://www.samnaun.ch/en/erlebnis-restaurant-schmuggleralm) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/gastronomy/) · [openstreetmap.org](https://www.openstreetmap.org/) · [openskimap.org](https://openskimap.org/)
- **Ischgl Snowpark (two park areas + bag jump)**: [ischgl.com](https://www.ischgl.com/en/Active/Active-Winter/Skiing-in-Ischgl/Ischgl-Snowpark) · [samnaun.ch](https://samnaun.ch/en/jeepr-snowpark) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/slope-offering/) · [openskimap.org](https://openskimap.org/)
- **Funline 'Get stoked'**: [ischgl.com](https://www.ischgl.com/en/Active/Active-Winter/Skiing-in-Ischgl/Ischgl-Snowpark) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/test-result/snow-park/)
- **Speed measurement course (piste 8) and public race course (piste 12)**: [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/slope-offering/) · [openskimap.org](https://openskimap.org/)
- **Obstacle Freestyle park, Swiss side**: [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Schmugglerrunde (Smugglers' Circuit) - Gold / Silver / Bronze**: [ischgl.com](https://www.ischgl.com/en/Active/Active-Winter/Smugglers-Circuit)
- **Customs post in the ski area ('Austria's highest customs office')**: [5min.at](https://www.5min.at/5202312272153/deshalb-kontrollieren-zollbeamte-auf-oesterreichs-pisten/) · [tyrol.com](https://www.tyrol.com/activities/sport/skiing/longest-ski-slopes) · [openstreetmap.org](https://www.openstreetmap.org/)
- **State border AT/CH on the ridge**: [5min.at](https://www.5min.at/5202312272153/deshalb-kontrollieren-zollbeamte-auf-oesterreichs-pisten/) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [komoot.com](https://www.komoot.com/highlight/2589107)
- **'Eleven' - the 11 km run**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/slope-offering/) · [tyrol.com](https://www.tyrol.com/activities/sport/skiing/longest-ski-slopes) · [openskimap.org](https://openskimap.org/)
- **Piste 14a 'Lange Wand' - the steepest run**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/slope-offering/) · [ischgl.com](https://www.ischgl.com/en/leisure-cuisine/turs) · [openskimap.org](https://openskimap.org/)
- **Other black runs (ischgl.com code 'S')**: [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [openskimap.org](https://openskimap.org/)
- **Duty-Free Run (piste 80, with 81)**: [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/slope-offering/) · [samnaun.ch](https://www.samnaun.ch/en/erlebnis-restaurant-schmuggleralm) · [ischgl.com](https://www.ischgl.com/en/leisure-cuisine/turs) · [openskimap.org](https://openskimap.org/)
- **Valley runs to Ischgl: 1, 1a, 4/5, 7/7a**: [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/slope-offering/) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities) · [openskimap.org](https://openskimap.org/)
- **Valley run 60 to Samnaun-Laret / Compatsch**: [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/slope-offering/) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [openskimap.org](https://openskimap.org/)
- **Piste 42 Val Gronda and freeride terrain**: [snow-online.com](https://www.snow-online.com/ski-resort/ischgl_freeride.html) · [summitpost.org](https://summitpost.org/piz-val-gronda/997363) · [almenrausch.at](https://www.almenrausch.at/einkehr-uebernachtung/detail/heidelberger-huette-2264m-vom-piz-val-gronda/) · [openskimap.org](https://openskimap.org/)
- **Greitspitze (Greitspitz)**: [en.wikipedia.org](https://en.wikipedia.org/wiki/Greitspitz) · [Summitpost.org](https://Summitpost.org/greitspitze/152657) · [openstreetmap.org](https://www.openstreetmap.org/) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena)
- **Palinkopf**: [openstreetmap.org](https://www.openstreetmap.org/) · [ischgl.com](https://www.ischgl.com/en/leisure-cuisine/turs) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena)
- **Piz Val Gronda**: [summitpost.org](https://summitpost.org/piz-val-gronda/997363) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Pardatschgrat**: [komoot.com](https://www.komoot.com/highlight/6365952) · [tyrol.com](https://www.tyrol.com/activities/attractions/all-attractions/pardatschgrat-turs-selfie-spot) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena)
- **Other peaks framing the area**: [openstreetmap.org](https://www.openstreetmap.org/) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena)
- **Idjoch**: [openstreetmap.org](https://www.openstreetmap.org/) · [ischgl.com](https://www.ischgl.com/en/winter/silvretta-arena/open-facilities)
- **Viderjoch (Ausser Viderjoch) and Ischgl Photo Point**: [komoot.com](https://www.komoot.com/highlight/2589107) · [openstreetmap.org](https://www.openstreetmap.org/) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [openskimap.org](https://openskimap.org/)
- **Flimjoch (Flimsattel)**: [openstreetmap.org](https://www.openstreetmap.org/) · [5min.at](https://www.5min.at/5202312272153/deshalb-kontrollieren-zollbeamte-auf-oesterreichs-pisten/)
- **Alp Trider Sattel**: [openstreetmap.org](https://www.openstreetmap.org/) · [myswitzerland.com](https://www.myswitzerland.com/en/experiences/silvretta-arena-double-decker-cable-car/)
- **Zeblasjoch**: [openstreetmap.org](https://www.openstreetmap.org/) · [5min.at](https://www.5min.at/5202312272153/deshalb-kontrollieren-zollbeamte-auf-oesterreichs-pisten/)
- **Idalp (Idalpe) plateau**: [מצלמת panomax](https://ischgl.panomax.com/idalp) · [תמונת הרחבה, Wikimedia](https://commons.wikimedia.org/wiki/File:Overview_Idalp,_Ischgl,_2023.jpg) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [ischgl.com](https://www.ischgl.com/en/leisure-cuisine/turs) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Ischgl Stage (Top of the Mountain concerts)**: [ischgl.com](https://www.ischgl.com/en/events-experiences/tom-archive) · [tt.com](https://www.tt.com/artikel/15595182/18-000-auf-der-idalp-lenny-kravitz-rockte-in-ischgl-zum-saisonfinale) · [meinbezirk.at](https://www.meinbezirk.at/landeck/c-lokales/christina-aguilera-begeistert-19000-fans-auf-der-idalp_a8619410) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [paznaun-ischgl.com](https://www.paznaun-ischgl.com/en/events/top-of-the-mountain-closing-concert_event_42210615)
- **Speicherteich Viderboeden**: [ischgl.com](https://www.ischgl.com/en/plan-your-trip/ischgl-a-z/viderb-den-reservoir_infra_100002154) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Speicherteich Idalpe II (Velill)**: [openstreetmap.org](https://www.openstreetmap.org/) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena)
- **Reservoir behind Restaurant Schwarzwand**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Speichersee Viderjoch**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Silvretta_Arena) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Natural lakes near the ski area**: [openstreetmap.org](https://www.openstreetmap.org/) · [ischgl.com](https://www.ischgl.com/en/leisure-cuisine/turs)
- **TURS selfie / photo points**: [ischgl.com](https://www.ischgl.com/en/leisure-cuisine/turs)
- **Ischgl Skyfly**: [skiresort.com](https://www.skiresort.com/en/ski-resort/ischgl-samnaun-silvretta-arena/slope-offering/) · [openstreetmap.org](https://www.openstreetmap.org/)
- **Avalanche defences**: [openstreetmap.org](https://www.openstreetmap.org/) · [arc.lib.montana.edu](https://arc.lib.montana.edu/snow-science/item/2525) · [arc.lib.montana.edu](https://arc.lib.montana.edu/snow-science/objects/ISSW2024_O10.5.pdf) · [snow-online.com](https://www.snow-online.com/ski-resort/ischgl_freeride.html)
- **Fimba valley (Fimbatal / Val Fenga)**: [de.wikipedia.org](https://de.wikipedia.org/wiki/Fimbatal) · [openstreetmap.org](https://www.openstreetmap.org/)

### האתרים שמהם נלקח הכי הרבה (אישגל – סמנאון)

openstreetmap.org (154), ischgl.com (72), de.wikipedia.org (62), skiresort.com (48), remontees-mecaniques.net (42), commons.wikimedia.org (36), lift-world.info (25), openskimap.org (14), sno.co.uk (12), samnaun.ch (9), tyrol.com (8), structurae.net (4), 5min.at (4), tt.com (3), summitpost.org (3)

### מה האימות הנגדי תיקן

- `lifts_a_verify.json`: 57 טענות נבדקו (confirmed 39, unverifiable 12, wrong 6).
- `lifts_b_verify.json`: 39 טענות נבדקו (confirmed 30, unverifiable 5, wrong 4).
- `village_verify.json`: 28 טענות נבדקו (confirmed 22, wrong 4, unverifiable 2).
- `mountain_verify.json`: 25 טענות נבדקו (confirmed 19, unverifiable 3, wrong 3).

## גודאורי

### מה נכנס לכוכב (`tools/reality/gudauri.json`)

| רכבל | שם עברי | הכרעה |
|---|---|---|
| Goodaura | גודאורה | סוג: gondola, 10 מקומות, צבע `#d4d9dd` |
| Firni | פירני | סוג: gondola, 10 מקומות, צבע `#f1f3f4` |
| Kobi 1 | קובי 1 (טרוסו) | סוג: gondola, 10 מקומות, צבע `#f1f3f4` |
| Kobi 2 | קובי 2 | סוג: gondola, 10 מקומות, צבע `#f1f3f4` |
| Soliko | סוליקו | 6 מקומות, עם בועה, צבע `#a9c6dc` |
| Kudebi | קודבי | 6 מקומות, עם בועה, צבע `#a9c6dc` |
| Kikilo | קיקילו | 6 מקומות, עם בועה, צבע `#a9c6dc` |
| New Goodaura | ניו גודאורה | 6 מקומות, עם בועה, צבע `#a9c6dc` |
| Pirveli | פירוולי | 6 מקומות, בלי בועה |
| Shino | שינו | 6 מקומות, בלי בועה |
| Sadzele | סאדזלה (לא פועל) | 4 מקומות, עומד, לא פועל |
| Khada | חאדה | פורק, לא מצויר |
| Snow Park | סנו פארק | סוג: drag |
| Zuma | זומה |  |

### רכבלים: מקורות לפי פריט

- **Pirveli**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-8914.html) · [lift-world.info](https://lift-world.info/en/lifts/place/gudauri/index.htm) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/gudauri/ski-lifts/) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/8914/photos/1_7_3.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-6541.html)
- **Soliko**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-8920.html) · [lift-world.info](https://lift-world.info/en/lifts/place/gudauri/index.htm) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/8920/photos/1_5_1.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/8920/photos/1_35_31.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/8920/photos/1_41_37.jpg)
- **Kudebi**: [lift-world.info](https://lift-world.info/en/lifts/19764/datas.htm) · [skiresort.com](https://www.skiresort.com/en/ski-resort/gudauri/ski-lifts/) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/station-1074.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/gudauri/innovations/)
- **Sadzele**: [lift-world.info](https://lift-world.info/en/lifts/13218/datas.htm) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [en.wikipedia.org](https://en.wikipedia.org/wiki/Gudauri) · [de.wikipedia.org](https://de.wikipedia.org/wiki/Gudauri) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/station-1074.html) · [gudauri.com](https://gudauri.com/media/images/gudauri/articles/ski-lifts-map-gudauri-side-2026.jpg)
- **Snow Park**: [lift-world.info](https://lift-world.info/en/lifts/13228/datas.htm) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-6518.html) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [polis812.ru](https://polis812.ru/blog/chto-izmenilos-v-gudauri-k-sezonu-2026-2027/) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/6518/photos/r_c1a5a1a35596fc8d.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/6518/photos/r_6b5303c7a6da8677.jpg)
- **Khada**: [lift-world.info](https://lift-world.info/en/lifts/13227/datas.htm) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-6546.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/gudauri/innovations/) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [polis812.ru](https://polis812.ru/blog/chto-izmenilos-v-gudauri-k-sezonu-2026-2027/) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/6546/photos/r_75f976a1901aeb6c.jpg)
- **Shino**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-6517.html) · [doppelmayr.com](https://doppelmayr.com/tr/ueruenler/referans/6-cld-gudauri-lift-8) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/6517/photos/r_46b68405717b6523.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/6517/photos/r_5ca9b825e783abc7.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/6562/photos/r_82b6ab143216e95a.jpg)
- **Kikilo**: [lift-world.info](https://lift-world.info/en/lifts/23115/datas.htm) · [skiresort.com](https://www.skiresort.com/en/ski-resort/gudauri/ski-lifts/) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [gudauri.info](https://www.gudauri.info/blog/gudauri_two_new_cable_lifts_2024) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/station-1074.html)
- **New Goodaura**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-8722.html) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/8722/photos/1_31_27.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/8722/photos/1_4_1.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/8722/photos/1_28_24.jpg) · [skiresort.com](https://www.skiresort.com/en/ski-resort/gudauri/ski-lifts/) · [polis812.ru](https://polis812.ru/blog/chto-izmenilos-v-gudauri-k-sezonu-2026-2027/)
- **Goodaura**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-6562.html) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/6562/photos/r_0bad6712662c32f1.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/6562/photos/r_b4eca1d9a1530842.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/6562/photos/r_82b6ab143216e95a.jpg) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [gudauri.com](https://gudauri.com/about/ski-lifts.html)
- **Firni**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-8918.html) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/8918/photos/1_31_26.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/8918/photos/1_28_24.jpg) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/8918/photos/1_5_1.jpg) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [poma.net](https://poma.net/en/work/gudauri-kobi-valley-lift-georgia)
- **Kobi 1**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-9215.html) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/9215/photos/1_109_ok-106.JPG) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/9215/photos/1_108_ok-105.JPG) · [poma.net](https://poma.net/en/work/gudauri-kobi-valley-lift-georgia) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [gudauri.com](https://gudauri.com/media/images/gudauri/articles/ski-lifts-map-kobi-side-2026.jpg)
- **Kobi 2**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-9222.html) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/9215/photos/1_5_ok-2.jpg) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [polis812.ru](https://polis812.ru/blog/chto-izmenilos-v-gudauri-k-sezonu-2026-2027/)
- **Zuma**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-6499.html) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/gudauri/ski-lifts/) · [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/cache/reportages/6499/photos/r_7e7225432ed8cd34.jpg)
- **magic carpets**: [skiresort.com](https://www.skiresort.com/en/ski-resort/gudauri/ski-lifts/) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [polis812.ru](https://polis812.ru/blog/chto-izmenilos-v-gudauri-k-sezonu-2026-2027/)

### הכפר והסביבה: מקורות לפי פריט

- **Gudauri - overall structure**: [en.wikipedia.org](https://en.wikipedia.org/wiki/Gudauri) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/) · [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/) · [openstreetmap.org](https://www.openstreetmap.org/node/540059524)
- **Lower Gudauri / Old Gudauri**: [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/) · [tonkosti.ru](https://tonkosti.ru/%D0%93%D1%83%D0%B4%D0%B0%D1%83%D1%80%D0%B8) · [samokatus.ru](https://samokatus.ru/gudauri)
- **Upper Gudauri**: [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/) · [tonkosti.ru](https://tonkosti.ru/%D0%93%D1%83%D0%B4%D0%B0%D1%83%D1%80%D0%B8) · [samokatus.ru](https://samokatus.ru/hotels/place/cmoiuk9mh0007b1528b3pfyyo) · [openstreetmap.org](https://www.openstreetmap.org/node/540059524)
- **New Gudauri (neighbourhood)**: [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/) · [cbw.ge](https://cbw.ge/business/the-project-new-gudauri-to-complete-in-2024) · [bm.ge](https://bm.ge/en/news/red-co-opens-3-new-residential-complexes-with-investment-of-gel-85-mln-in-gudauri/99901) · [samokatus.ru](https://samokatus.ru/hotels/place/cmoiuk9mh0007b1528b3pfyyo) · [openstreetmap.org](https://www.openstreetmap.org/node/1709514024)
- **Atrium (apartment block)**: [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/) · [openstreetmap.org](https://www.openstreetmap.org/way/566438437)
- **Neo (apartment block)**: [openstreetmap.org](https://www.openstreetmap.org/way/566438436)
- **Loft 1 (apartment block)**: [openstreetmap.org](https://www.openstreetmap.org/way/667405544) · [expedia.com](https://www.expedia.com/cn/Kazbegi-Hotels-GUDAURI-LOFT.h31888945.Hotel-Information)
- **Loft 2 (apartment block)**: [openstreetmap.org](https://www.openstreetmap.org/way/667405545)
- **Block 1 / Block 2 / Block 3 / Block 4 / Block 5 (Redco blocks)**: [openstreetmap.org](https://www.openstreetmap.org/way/473280431) · [openstreetmap.org](https://www.openstreetmap.org/way/545678840) · [openstreetmap.org](https://www.openstreetmap.org/way/545676995) · [openstreetmap.org](https://www.openstreetmap.org/way/545678841) · [openstreetmap.org](https://www.openstreetmap.org/way/473280430)
- **Twins 1 and Twins 2 (apartment blocks)**: [openstreetmap.org](https://www.openstreetmap.org/way/896491551) · [openstreetmap.org](https://www.openstreetmap.org/way/896491552)
- **F1, F2, F3, F4 (Four Seasons blocks)**: [openstreetmap.org](https://www.openstreetmap.org/way/896491555) · [openstreetmap.org](https://www.openstreetmap.org/way/896491556) · [openstreetmap.org](https://www.openstreetmap.org/way/896491553) · [openstreetmap.org](https://www.openstreetmap.org/way/922938371) · [openstreetmap.org](https://www.openstreetmap.org/node/13380567733)
- **Alpic (apart-hotel)**: [openstreetmap.org](https://www.openstreetmap.org/way/896491536) · [korter.ge](https://korter.ge/en/alpic-gudauri)
- **Gudauri Palace**: [openstreetmap.org](https://www.openstreetmap.org/way/429427451)
- **Redco Hotel**: [openstreetmap.org](https://www.openstreetmap.org/way/896491541)
- **Riders House (hostel)**: [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/) · [openstreetmap.org](https://www.openstreetmap.org/node/12549099001)
- **MontiSio Boutique Hotel**: [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/)
- **Gudaura (Goodaura) gondola lower station + 'Gondola Tickets' office**: [openstreetmap.org](https://www.openstreetmap.org/node/1708889063) · [openstreetmap.org](https://www.openstreetmap.org/way/542272940) · [remontees-mecaniques.net](https://remontees-mecaniques.net/bdd/reportage-tsd6b-new-goodaura-doppelmayr-8722.html) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/)
- **Zuma beginner platter lift + (inactive) magic carpet**: [openstreetmap.org](https://www.openstreetmap.org/way/158817616) · [openstreetmap.org](https://www.openstreetmap.org/way/473280434)
- **New Gudauri Meetpoint + playground + ice bar**: [openstreetmap.org](https://www.openstreetmap.org/node/13380567732) · [openstreetmap.org](https://www.openstreetmap.org/way/1424906098) · [openstreetmap.org](https://www.openstreetmap.org/node/13941722196) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/)
- **New Gudauri minibus stop (marshrutka terminus)**: [openstreetmap.org](https://www.openstreetmap.org/node/12481647339) · [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/)
- **Spar (New Gudauri, two shops) + Carrefour + GPC pharmacy**: [openstreetmap.org](https://www.openstreetmap.org/node/10310432409) · [openstreetmap.org](https://www.openstreetmap.org/node/13380567735) · [openstreetmap.org](https://www.openstreetmap.org/node/13598810093) · [openstreetmap.org](https://www.openstreetmap.org/node/13382159833) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/)
- **New Gudauri ski-rental row**: [openstreetmap.org](https://www.openstreetmap.org/node/13382159838) · [openstreetmap.org](https://www.openstreetmap.org/node/13941722197) · [openstreetmap.org](https://www.openstreetmap.org/node/13382159834) · [openstreetmap.org](https://www.openstreetmap.org/node/13938347048) · [openstreetmap.org](https://www.openstreetmap.org/node/13936809521) · [openstreetmap.org](https://www.openstreetmap.org/node/13382159836)
- **New Gudauri restaurants and bars**: [openstreetmap.org](https://www.openstreetmap.org/node/13097397713) · [openstreetmap.org](https://www.openstreetmap.org/node/13382152683) · [openstreetmap.org](https://www.openstreetmap.org/node/13936809520) · [openstreetmap.org](https://www.openstreetmap.org/node/7116989087) · [openstreetmap.org](https://www.openstreetmap.org/way/1424986577) · [openstreetmap.org](https://www.openstreetmap.org/node/7085540886)
- **New Gudauri parking (underground entrances)**: [openstreetmap.org](https://www.openstreetmap.org/node/13942219404) · [openstreetmap.org](https://www.openstreetmap.org/node/12246016514) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/)
- **Marco Polo Hotel (Hotel Gudauri)**: [openstreetmap.org](https://www.openstreetmap.org/relation/2757362) · [ph.trip.com](https://ph.trip.com/hotels/gudauri-hotel-detail-2124895/marco-polo-hotel-gudauri/review.html) · [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/)
- **Helipad by Marco Polo**: [openstreetmap.org](https://www.openstreetmap.org/way/205359384) · [agenda.ge](https://agenda.ge/en/news/2017/28) · [dmo.ge](https://www.dmo.ge/en/news/two-companies-were-granted-permission-to-fly-in-winter-resort-zones) · [inyourpocket.com](https://www.inyourpocket.com/georgia/gudauri/venues/heliksir)
- **Pirveli chairlift lower station + ski pass office + rental**: [openstreetmap.org](https://www.openstreetmap.org/node/1708888800) · [openstreetmap.org](https://www.openstreetmap.org/way/205384531) · [openstreetmap.org](https://www.openstreetmap.org/way/205384530) · [openstreetmap.org](https://www.openstreetmap.org/way/158744059) · [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/)
- **Wissol petrol station + Smart supermarket + Dunkin' Donuts**: [openstreetmap.org](https://www.openstreetmap.org/way/1196723874) · [openstreetmap.org](https://www.openstreetmap.org/node/12370404038) · [openstreetmap.org](https://www.openstreetmap.org/node/11103888462) · [openstreetmap.org](https://www.openstreetmap.org/node/12864040320) · [de.wikivoyage.org](https://de.wikivoyage.org/wiki/Georgische_Heerstra%C3%9Fe)
- **Spar (Lower Gudauri)**: [openstreetmap.org](https://www.openstreetmap.org/node/10314884709) · [openstreetmap.org](https://www.openstreetmap.org/node/12178705855) · [openstreetmap.org](https://www.openstreetmap.org/node/11176460265) · [openstreetmap.org](https://www.openstreetmap.org/node/1815136110) · [openstreetmap.org](https://www.openstreetmap.org/node/12370404037)
- **Police station and Gudauri Public School**: [openstreetmap.org](https://www.openstreetmap.org/node/12370404031) · [openstreetmap.org](https://www.openstreetmap.org/node/12173686591)
- **Gudauri Church of the Ascension (Amaghlebis Eklesia)**: [travelguide.ge](https://travelguide.ge/en/what-to-do/gudauris-amaghlebis-eklesia/) · [openstreetmap.org](https://www.openstreetmap.org/way/205359383) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/)
- **Gudauri Lodge**: [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/) · [openstreetmap.org](https://www.openstreetmap.org/node/1203111916) · [openstreetmap.org](https://www.openstreetmap.org/node/5280161028)
- **Carpe Diem (hotel)**: [openstreetmap.org](https://www.openstreetmap.org/way/170364808) · [openstreetmap.org](https://www.openstreetmap.org/way/1139000712) · [advantour.com](https://www.advantour.com/rus/georgia/hotels/gudauri_hotel.htm) · [theculturetrip.com](https://www.theculturetrip.com/europe/georgia/articles/hotels-in-gudauri)
- **Soliko lower station / Pirveli upper station hub**: [openstreetmap.org](https://www.openstreetmap.org/node/2153735072) · [openstreetmap.org](https://www.openstreetmap.org/node/8620768498) · [openstreetmap.org](https://www.openstreetmap.org/way/207052126) · [openstreetmap.org](https://www.openstreetmap.org/way/170360798) · [openstreetmap.org](https://www.openstreetmap.org/way/170360688) · [openstreetmap.org](https://www.openstreetmap.org/way/278018971)
- **Other Lower Gudauri hotels and restaurants**: [openstreetmap.org](https://www.openstreetmap.org/way/170364810) · [openstreetmap.org](https://www.openstreetmap.org/way/170396171) · [openstreetmap.org](https://www.openstreetmap.org/way/170364845) · [openstreetmap.org](https://www.openstreetmap.org/node/10943846905) · [openstreetmap.org](https://www.openstreetmap.org/node/8620768496) · [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/)
- **Gudauri bus station**: [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/)
- **Shino chairlift lower station + Upper Gudauri ski schools**: [openstreetmap.org](https://www.openstreetmap.org/node/4665823056) · [openstreetmap.org](https://www.openstreetmap.org/way/170360612) · [openstreetmap.org](https://www.openstreetmap.org/way/170364893) · [openstreetmap.org](https://www.openstreetmap.org/way/668794698) · [openstreetmap.org](https://www.openstreetmap.org/way/472374253)
- **Upper Gudauri hotels**: [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/) · [openstreetmap.org](https://www.openstreetmap.org/way/170360609) · [openstreetmap.org](https://www.openstreetmap.org/way/170360662) · [openstreetmap.org](https://www.openstreetmap.org/node/11500232350) · [openstreetmap.org](https://www.openstreetmap.org/node/11438570100) · [foresyteapp.com](https://foresyteapp.com/monte-hotel-gudauri/)
- **Quadrum Ski & Yoga Resort**: [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/) · [ecowatch.com](https://www.ecowatch.com/shipping-container-hotel-quadrum-2307833903.html) · [mua.ge](https://mua.ge/en/work/architecture/gudauri-shipping-container-hotel) · [advantour.com](https://www.advantour.com/georgia/hotels/gudauri/quadrum.htm)
- **Best Western Gudauri**: [advantour.com](https://www.advantour.com/georgia/hotels/gudauri_comfort.htm)
- **Hotel Alpina**: [booking.com](https://booking.com/city/ge/zemo-mleta.en-gb.html) · [en.wikipedia.org](https://en.wikipedia.org/wiki/Gudauri)
- **Gogi Resort**: [wander-lush.org](https://wander-lush.org/where-to-stay-in-gudauri/)
- **Georgian Military Highway (S3 / E117) through Gudauri**: [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/) · [dangerousroads.org](https://www.dangerousroads.org/eastern-europe/georgia/2000-jvari-pass.html) · [ru.wikipedia.org](https://ru.wikipedia.org/wiki/Военно-Грузинская_дорога) · [de.wikivoyage.org](https://de.wikivoyage.org/wiki/Georgische_Heerstra%C3%9Fe)
- **Mleta ascent (hairpins below Gudauri)**: [ru.wikipedia.org](https://ru.wikipedia.org/wiki/Военно-Грузинская_дорога) · [openstreetmap.org](https://www.openstreetmap.org/node/448888524) · [openstreetmap.org](https://www.openstreetmap.org/node/448888525) · [de.wikivoyage.org](https://de.wikivoyage.org/wiki/Georgische_Heerstra%C3%9Fe)
- **Trucks on the highway**: [1tv.ge](https://1tv.ge/lang/en/news/gudauri-kobi-road-section-closed-to-all-vehicles/) · [1tv.ge](https://1tv.ge/lang/en/news/vehicle-movement-on-gudauri-post-kobi-section-is-prohibited-amid-high-avalanche-risk/) · [caliber.az](https://caliber.az/en/post/around-1-800-armenian-trucks-stuck-at-upper-lars-border-crossing) · [en.apa.az](https://en.apa.az/political/winter-exam-for-drivers-why-is-the-only-road-connecting-armenia-and-russia-closed-special-reportage-421241) · [riowang.com](https://riowang.com/2012/11/on-georgian-military-road.html) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/)
- **Russia-Georgia Friendship Monument (Gudauri Panorama / Peoples' Friend**: [en.wikipedia.org](https://en.wikipedia.org/wiki/Russia%E2%80%93Georgia_Friendship_Monument) · [travelguide.ge](https://travelguide.ge/en/what-to-do/gudauris-panoramuli-gadasakhedi/) · [georgiantravelguide.com](https://georgiantravelguide.com/en/gudauri-panorama) · [hypeandhyper.com](https://hypeandhyper.com/once-upon-a-time-there-was-a-brotherhood-russia-georgia-friendship-monument/) · [openstreetmap.org](https://www.openstreetmap.org/relation/8379643) · [openstreetmap.org](https://www.openstreetmap.org/way/597520267)
- **Paragliding launch by the monument**: [openstreetmap.org](https://www.openstreetmap.org/node/6836337685) · [georgia.travel](https://georgia.travel/paragliding-in-gudauri-kudebi-mountain) · [openstreetmap.org](https://www.openstreetmap.org/node/5258552421) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/) · [en.wikipedia.org](https://en.wikipedia.org/wiki/Gudauri)
- **Devil's Valley / White Aragvi gorge**: [travelguide.ge](https://travelguide.ge/en/what-to-do/gudauris-panoramuli-gadasakhedi/) · [openstreetmap.org](https://www.openstreetmap.org/way/963447486) · [openstreetmap.org](https://www.openstreetmap.org/way/846666660)
- **Jvari (Cross) Pass**: [ru.wikipedia.org](https://ru.wikipedia.org/wiki/Крестовый_перевал) · [georgiantravelguide.com](https://georgiantravelguide.com/en/cross-pass) · [openstreetmap.org](https://www.openstreetmap.org/node/308521444) · [dangerousroads.org](https://www.dangerousroads.org/eastern-europe/georgia/2000-jvari-pass.html)
- **The cross of Jvari Pass**: [riowang.com](https://riowang.com/2012/11/on-georgian-military-road.html) · [dangerousroads.org](https://www.dangerousroads.org/eastern-europe/georgia/2000-jvari-pass.html) · [georgia.to](https://georgia.to/places-to-go/mtskheta-mtianeti/jvari-pass/) · [georgianholidays.com](https://www.georgianholidays.com/attraction/natural-landmarks/jvari-pass) · [openstreetmap.org](https://www.openstreetmap.org/node/903947870)
- **St Nino church and monastery at Jvari Pass**: [openstreetmap.org](https://www.openstreetmap.org/node/11183575059) · [openstreetmap.org](https://www.openstreetmap.org/way/1206916402)
- **Cemetery of German prisoners of war**: [openstreetmap.org](https://www.openstreetmap.org/way/221088039) · [de.wikivoyage.org](https://de.wikivoyage.org/wiki/Georgische_Heerstra%C3%9Fe)
- **Avalanche tunnels / galleries between Jvari Pass and Kobi**: [openstreetmap.org](https://www.openstreetmap.org/way/171876093) · [openstreetmap.org](https://www.openstreetmap.org/way/171876113) · [openstreetmap.org](https://www.openstreetmap.org/way/171876097) · [openstreetmap.org](https://www.openstreetmap.org/way/171876090) · [de.wikivoyage.org](https://de.wikivoyage.org/wiki/Georgische_Heerstra%C3%9Fe) · [ru.wikipedia.org](https://ru.wikipedia.org/wiki/Военно-Грузинская_дорога)
- **Jvari Pass travertines (Bidara travertines) and mineral spring**: [en.wikipedia.org](https://en.wikipedia.org/wiki/Jvari_Pass_Travertine_Natural_Monument) · [georgiantravelguide.com](https://georgiantravelguide.com/ru/travertinovye-terrasy-krestovogo-perevala-bidara) · [dangerousroads.org](https://www.dangerousroads.org/eastern-europe/georgia/2000-jvari-pass.html) · [de.wikivoyage.org](https://de.wikivoyage.org/wiki/Georgische_Heerstra%C3%9Fe) · [openstreetmap.org](https://www.openstreetmap.org/way/172260128) · [openstreetmap.org](https://www.openstreetmap.org/node/3792223818)
- **Kobi Pass station (top of Gudaura/Firni and Kobi gondolas)**: [remontees-mecaniques.net](https://www.remontees-mecaniques.net/bdd/reportage-9222.html) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [openstreetmap.org](https://www.openstreetmap.org/node/6211635548)
- **Truso mid-station (Kobi 2 / Truso gondola change)**: [remontees-mecaniques.net](https://remontees-mecaniques.net/bdd/reportage-tcd10-truso-poma-9215.html) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [openstreetmap.org](https://www.openstreetmap.org/node/6225190103)
- **Kobi valley station (bottom of the Truso gondola)**: [remontees-mecaniques.net](https://remontees-mecaniques.net/bdd/reportage-tcd10-truso-poma-9215.html) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [poma.net](https://poma.net/en/work/gudauri-kobi-valley-lift-georgia) · [openstreetmap.org](https://www.openstreetmap.org/node/6225190106)
- **Kobi / Almasiani village**: [openstreetmap.org](https://www.openstreetmap.org/node/430591148) · [openstreetmap.org](https://www.openstreetmap.org/node/430591149) · [openstreetmap.org](https://www.openstreetmap.org/way/1316108834) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/)
- **Kvesheti-Kobi new road and 9 km tunnel (under construction)**: [openstreetmap.org](https://www.openstreetmap.org/way/896481049) · [openstreetmap.org](https://www.openstreetmap.org/way/896452422) · [1tv.ge](https://1tv.ge/lang/en/news/pm-today-marks-truly-historic-date-celebrating-completion-of-digging-of-georgias-longest-9-kilometer-kvesheti-kobi-tunnel) · [bm.ge](https://bm.ge/en/news/kvesheti-kobi-highway-completion-pushed-to-2027-as-bridge-construction-faces-weather-delays) · [ru.wikipedia.org](https://ru.wikipedia.org/wiki/Военно-Грузинская_дорога)
- **Lomisa (Lomisi) church of St George**: [en.wikipedia.org](https://en.wikipedia.org/wiki/Lomisa_church) · [openstreetmap.org](https://www.openstreetmap.org/way/170593742) · [georgiantravelguide.com](https://georgiantravelguide.com/ru/lomisa)
- **Kvemo Mleta Lomisa churches (old and new)**: [openstreetmap.org](https://www.openstreetmap.org/way/170403175) · [openstreetmap.org](https://www.openstreetmap.org/way/170593740) · [de.wikivoyage.org](https://de.wikivoyage.org/wiki/Georgische_Heerstra%C3%9Fe)
- **Old villages and tower ruins below Gudauri**: [openstreetmap.org](https://www.openstreetmap.org/node/448888530) · [openstreetmap.org](https://www.openstreetmap.org/node/448888529) · [openstreetmap.org](https://www.openstreetmap.org/node/10706450124) · [openstreetmap.org](https://www.openstreetmap.org/node/11184965978) · [openstreetmap.org](https://www.openstreetmap.org/way/846666935)
- **Pasanauri (confluence of White and Black Aragvi)**: [de.wikivoyage.org](https://de.wikivoyage.org/wiki/Georgische_Heerstra%C3%9Fe)
- **Ananuri fortress**: [en.wikipedia.org](https://en.wikipedia.org/wiki/Ananuri) · [de.wikivoyage.org](https://de.wikivoyage.org/wiki/Georgische_Heerstra%C3%9Fe)
- **Gergeti Trinity Church (Tsminda Sameba)**: [en.wikipedia.org](https://en.wikipedia.org/wiki/Gergeti_Trinity_Church) · [de.wikivoyage.org](https://de.wikivoyage.org/wiki/Georgische_Heerstra%C3%9Fe)
- **Mount Kazbek (Mkinvartsveri)**: [en.wikipedia.org](https://en.wikipedia.org/wiki/Mount_Kazbek) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [riowang.com](https://riowang.com/2012/11/on-georgian-military-road.html)
- **Stepantsminda / Kazbegi helicopter base**: [openstreetmap.org](https://www.openstreetmap.org/way/1288871573)
- **Vladikavkaz-Tbilisi-Yerevan gas pipeline**: [openstreetmap.org](https://www.openstreetmap.org/way/285887364)

### ההר: מקורות לפי פריט

- **Sadzele Main (Sadzele Mtavari)**: [openstreetmap.org](https://www.openstreetmap.org/node/2103398747) · [skiresort.com](https://www.skiresort.com/en/ski-resort/gudauri/) · [tonkosti.ru](https://tonkosti.ru/%D0%93%D1%83%D0%B4%D0%B0%D1%83%D1%80%D0%B8)
- **Sadzele West (lift-top summit, alt. name 'Princess Mountain')**: [openstreetmap.org](https://www.openstreetmap.org/node/2103398743) · [openstreetmap.org](https://www.openstreetmap.org/node/1708888530) · [openstreetmap.org](https://www.openstreetmap.org/node/2103398741) · [triplinkhub.com](https://www.triplinkhub.com/ru/georgia/gudauri/places/mount-sadzele) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [en.wikipedia.org](https://en.wikipedia.org/wiki/Gudauri)
- **Sadzele lower station**: [openstreetmap.org](https://www.openstreetmap.org/node/1708888500) · [triplinkhub.com](https://www.triplinkhub.com/ru/georgia/gudauri/places/mount-sadzele)
- **Kudebi**: [openstreetmap.org](https://www.openstreetmap.org/node/557822377) · [openstreetmap.org](https://www.openstreetmap.org/node/5415086147) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [skiresort.com](https://www.skiresort.com/en/ski-resort/gudauri/) · [georgia.travel](https://georgia.travel/paragliding-in-gudauri-kudebi-mountain)
- **Kobi Pass (saddle + top station of Firni and Kobi gondolas)**: [openstreetmap.org](https://www.openstreetmap.org/node/2103398740) · [openstreetmap.org](https://www.openstreetmap.org/node/6211635548) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [dangerousroads.org](https://www.dangerousroads.org/eastern-europe/georgia/12568-a-memorable-road-trip-to-kobi-pass-in-the-greater-caucasus.html) · [poma.net](https://poma.net/en/work/gudauri-kobi-valley-lift-georgia)
- **Didi (Big) Bidara**: [openstreetmap.org](https://www.openstreetmap.org/node/2103398744) · [georgia.travel](https://georgia.travel/ski-tour-in-gudauri-mount-bidara) · [freerideworldtour.com](https://www.freerideworldtour.com/qualifier/events/2026-gudauri-freeride-week-qualifier/)
- **Patara (Little) Bidara**: [openstreetmap.org](https://www.openstreetmap.org/node/2103398742) · [georgia.travel](https://georgia.travel/ski-tour-in-gudauri-mount-bidara) · [georgia.travel](https://georgia.travel/paragliding-in-gudauri-mt-bidara)
- **Chrdili**: [openstreetmap.org](https://www.openstreetmap.org/node/2155251191) · [openstreetmap.org](https://www.openstreetmap.org/node/11102804241) · [powderhounds.com](https://www.powderhounds.com/Europe/Georgia/Gudauri.aspx)
- **Hill with cross south of New Gudauri**: [openstreetmap.org](https://www.openstreetmap.org/node/11102804242) · [openstreetmap.org](https://www.openstreetmap.org/node/12878495526)
- **Narvani**: [openstreetmap.org](https://www.openstreetmap.org/node/413375482)
- **Mount Kazbek (seen from the mountain)**: [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [en.wikipedia.org](https://en.wikipedia.org/wiki/Gudauri)
- **Cafe Vitamin (Soliko top)**: [openstreetmap.org](https://www.openstreetmap.org/node/4685037390) · [wanderlog.com](https://wanderlog.com/place/details/2545212/cafe-vitamin-gudauri) · [samokatus.ru](https://samokatus.ru/places/georgia-ge/mtskheta-mtianeti-province/food/cafe-vitamin-gudauri) · [gudauri.com](https://gudauri.com/about/ski-lifts.html)
- **Cafe Vitamin (Kudebi top)**: [openstreetmap.org](https://www.openstreetmap.org/node/11184488656) · [openstreetmap.org](https://www.openstreetmap.org/node/5415086147) · [samokatus.ru](https://samokatus.ru/places/georgia-ge/mtskheta-mtianeti-province/food/cafe-vitamin-gudauri) · [skiresort.com](https://www.skiresort.com/en/ski-resort/gudauri/)
- **Khada Hut (Khizhina / 'Gudauri 2750')**: [openstreetmap.org](https://www.openstreetmap.org/way/170364891) · [wanderlog.com](https://wanderlog.com/place/details/2882172/khada-hut-khizhina) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/)
- **Recreation Zone (Gudaura top / Shino top hub) with Cafe Gondola and fa**: [openstreetmap.org](https://www.openstreetmap.org/node/1708888653) · [openstreetmap.org](https://www.openstreetmap.org/node/4685037394) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [gudauri.com](https://gudauri.com/about/ski-lifts.html)
- **Cafe '2300'**: [openstreetmap.org](https://www.openstreetmap.org/node/13938566461)
- **Cafe Soliko**: [openstreetmap.org](https://www.openstreetmap.org/node/13942256515) · [tonkosti.ru](https://tonkosti.ru/%D0%93%D1%83%D0%B4%D0%B0%D1%83%D1%80%D0%B8)
- **Time Out and Gradus (restaurants at the Pirveli top / Soliko base)**: [openstreetmap.org](https://www.openstreetmap.org/way/170360688) · [openstreetmap.org](https://www.openstreetmap.org/way/170360798) · [georgia.travel](https://georgia.travel/paragliding-in-gudauri-mt-bidara) · [gudauri.com](https://gudauri.com/about/ski-lifts.html)
- **Green and White (restaurant at the Kobi/Truso middle station)**: [openstreetmap.org](https://www.openstreetmap.org/node/12468535501) · [wander-lush.org](https://wander-lush.org/kobi-gudauri-cable-car/) · [gudauri.com](https://gudauri.com/about/ski-lifts.html)
- **Snow Park**: [openstreetmap.org](https://www.openstreetmap.org/way/158744071) · [openstreetmap.org](https://www.openstreetmap.org/way/158744055) · [gudauri.com](https://gudauri.com/about/ski-lifts.html) · [polis812.ru](https://polis812.ru/blog/chto-izmenilos-v-gudauri-k-sezonu-2026-2027/) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/) · [thegeorgianguide.pages.dev](https://thegeorgianguide.pages.dev/destinations/gudauri-ski-guide)
- **Snow-making reservoir (summer 'world's highest wake park')**: [openstreetmap.org](https://www.openstreetmap.org/way/897515327) · [wanderlog.com](https://wanderlog.com/place/details/5088538/white-rabbit-snow-park) · [cbw.ge](https://www.cbw.ge/economy/artificial-lake-to-cover-slopes-with-snow-on-ski-resorts-arranged) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/)
- **Sadzele summer lake**: [triplinkhub.com](https://www.triplinkhub.com/ru/georgia/gudauri/places/mount-sadzele)
- **Communication towers at the Soliko top**: [openstreetmap.org](https://www.openstreetmap.org/node/1815855246) · [openstreetmap.org](https://www.openstreetmap.org/node/1815855247) · [openstreetmap.org](https://www.openstreetmap.org/node/1815855248)
- **Piste Pirveli (1A) - night-skiing and race slope**: [openstreetmap.org](https://www.openstreetmap.org/way/158744076) · [openstreetmap.org](https://www.openstreetmap.org/way/473280442) · [gudauri.com](https://gudauri.com/about/ski-lifts.html)
- **Pistes Soliko 1 (2A), Sportuli 1 (2C), Sportuli 2**: [openstreetmap.org](https://www.openstreetmap.org/way/158744057) · [openstreetmap.org](https://www.openstreetmap.org/way/158820480) · [openstreetmap.org](https://www.openstreetmap.org/way/1259783834) · [polis812.ru](https://polis812.ru/blog/chto-izmenilos-v-gudauri-k-sezonu-2026-2027/) · [qeepl.com](https://qeepl.com/ru/blog/ski-resort-gudauri)
- **Pistes Tatra 1 (and new Tatra 3)**: [openstreetmap.org](https://www.openstreetmap.org/way/472374255) · [openstreetmap.org](https://www.openstreetmap.org/way/668794711) · [polis812.ru](https://polis812.ru/blog/chto-izmenilos-v-gudauri-k-sezonu-2026-2027/)
- **Pistes Goodaura 1, Goodaura 2, New Goodaura, Zuma-1/2**: [openstreetmap.org](https://www.openstreetmap.org/way/668794714) · [openstreetmap.org](https://www.openstreetmap.org/way/158820418) · [openstreetmap.org](https://www.openstreetmap.org/way/1217683224) · [openstreetmap.org](https://www.openstreetmap.org/way/473280438) · [polis812.ru](https://polis812.ru/blog/chto-izmenilos-v-gudauri-k-sezonu-2026-2027/)
- **Pistes Kikilo 1 and Kikilo 2**: [openstreetmap.org](https://www.openstreetmap.org/way/158744069) · [openstreetmap.org](https://www.openstreetmap.org/way/391906884) · [en.wikipedia.org](https://en.wikipedia.org/wiki/Gudauri) · [polis812.ru](https://polis812.ru/blog/chto-izmenilos-v-gudauri-k-sezonu-2026-2027/)
- **Piste Khada (3D)**: [openstreetmap.org](https://www.openstreetmap.org/way/158817289) · [polis812.ru](https://polis812.ru/blog/chto-izmenilos-v-gudauri-k-sezonu-2026-2027/)
- **Pistes Kudebi 1 (3E), Kudebi 2, Kudebi 3 (3C)**: [openstreetmap.org](https://www.openstreetmap.org/way/158744065) · [openstreetmap.org](https://www.openstreetmap.org/way/158744062) · [openstreetmap.org](https://www.openstreetmap.org/way/1483001620) · [101hotels.com](https://101hotels.com/recreation/georgia/region/mtsheta-mtianetiya/infrastructure/ski_trail) · [peakvisor.com](https://peakvisor.com/ski-resort/gudauri.html)
- **Pistes Sadzele 1, Sadzele 2, Sadzele 3**: [openstreetmap.org](https://www.openstreetmap.org/way/170360734) · [openstreetmap.org](https://www.openstreetmap.org/way/1478541348) · [openstreetmap.org](https://www.openstreetmap.org/way/1478541342) · [101hotels.com](https://101hotels.com/recreation/georgia/region/mtsheta-mtianetiya/infrastructure/ski_trail) · [triplinkhub.com](https://www.triplinkhub.com/ru/georgia/gudauri/places/mount-sadzele) · [peakvisor.com](https://peakvisor.com/ski-resort/gudauri.html)
- **Piste Firni ('Frini' in OSM)**: [openstreetmap.org](https://www.openstreetmap.org/way/668794719) · [peakvisor.com](https://peakvisor.com/ski-resort/gudauri.html) · [gudauri.com](https://gudauri.com/about/ski-lifts.html)
- **Piste Kobi (north side; Kobi 3 new in 2026/27)**: [openstreetmap.org](https://www.openstreetmap.org/way/668794718) · [openstreetmap.org](https://www.openstreetmap.org/way/1259783835) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/)
- **Kobi valley freeride**: [fatmap.com](https://fatmap.com/discover/route/georgia/mtskheta-mtianeti/ski-touring/sidecountry-in-kobi-valley/1118045) · [georgia.travel](https://georgia.travel/freeriding-and-cat-skiing-in-gudauri) · [powderhounds.com](https://www.powderhounds.com/Europe/Georgia/Gudauri.aspx)
- **Milioni valley ('Alaska')**: [fatmap.com](https://fatmap.com/discover/route/georgia/mtskheta-mtianeti/ski-touring/freeriding-in-the-milioni-valley/1083677)
- **Narvani valley / Narvani ridge**: [fatmap.com](https://fatmap.com/discover/route/georgia/mtskheta-mtianeti/ski-touring/ski-adventures-through-milioni-to-narvani-valley/1062843)
- **Bidara freeride (west circus and east side)**: [georgia.travel](https://georgia.travel/ski-tour-in-gudauri-mount-bidara) · [fatmap.com](https://fatmap.com/discover/route/georgia/mtskheta-mtianeti/ski-touring/bidara-mountain-general-description-and-western-circus-route/1920812)
- **Sadzele couloirs and backside of Sadzele West**: [explore-share.com](https://www.explore-share.com/trip/gudauri-freeride-skiing-snowboarding-georgia/) · [triplinkhub.com](https://www.triplinkhub.com/ru/georgia/gudauri/places/mount-sadzele) · [powderhounds.com](https://www.powderhounds.com/Europe/Georgia/Gudauri.aspx)
- **Lomisi (Lomisa) forest routes and monastery tour**: [openstreetmap.org](https://www.openstreetmap.org/node/560667814) · [fatmap.com](https://fatmap.com/routeid/1072830) · [powderhounds.com](https://www.powderhounds.com/Europe/Georgia/Gudauri.aspx)
- **Khada valley**: [openstreetmap.org](https://www.openstreetmap.org/node/10706450126) · [openstreetmap.org](https://www.openstreetmap.org/node/11951469341) · [powderhounds.com](https://www.powderhounds.com/Europe/Georgia/Gudauri.aspx)
- **Paragliding take-off Kudebi**: [georgia.travel](https://georgia.travel/paragliding-in-gudauri-kudebi-mountain) · [wander-lush.org](https://wander-lush.org/visit-gudauri-travel-tips/)
- **Paragliding take-off Bidara**: [georgia.travel](https://georgia.travel/paragliding-in-gudauri-mt-bidara)
- **Paragliding take-off 'Panorama' (roadside, near the Friendship Monumen**: [openstreetmap.org](https://www.openstreetmap.org/node/6836337685) · [georgia.travel](https://georgia.travel/paragliding-in-gudauri)
- **Helipad / heliski pick-up (Lower Gudauri)**: [openstreetmap.org](https://www.openstreetmap.org/way/205359384) · [inyourpocket.com](https://www.inyourpocket.com/Georgia/Gudauri/venues/Heliksir) · [en.wikipedia.org](https://en.wikipedia.org/wiki/Gudauri)
- **Avalanche protection tunnels, Gudauri-Kobi road**: [1tv.ge](https://1tv.ge/en/news/traffic-to-move-through-avalanche-protection-tunnels-at-gudauri-kobi-section/) · [adb.org](https://www.adb.org/sites/default/files/project-documents/51257/51257-001-51257-002-dpta-en.pdf) · [yadda.icm.edu.pl](https://yadda.icm.edu.pl/baztech/element/bwmeta1.element.baztech-b507e2dc-8d4a-42f3-9c56-8437dd6823ba/c/10.17512_bozpe.2022.11.01.pdf)
- **Jvari (Cross) Pass seen from the mountain**: [openstreetmap.org](https://www.openstreetmap.org/node/308521444) · [openstreetmap.org](https://www.openstreetmap.org/node/1815846007)

### האתרים שמהם נלקח הכי הרבה (גודאורי)

openstreetmap.org (193), wander-lush.org (46), remontees-mecaniques.net (44), gudauri.com (24), en.wikipedia.org (14), polis812.ru (12), skiresort.com (11), georgia.travel (11), de.wikivoyage.org (10), lift-world.info (7), samokatus.ru (5), dangerousroads.org (5), ru.wikipedia.org (5), triplinkhub.com (5), powderhounds.com (5)

### מה האימות הנגדי תיקן

- `lifts_verify.json`: 32 טענות נבדקו (confirmed 24, wrong 4, unverifiable 4).
- `village_verify.json`: 26 טענות נבדקו (confirmed 19, wrong 4, unverifiable 3).
- `mountain_verify.json`: 31 טענות נבדקו (confirmed 22, unverifiable 7, wrong 2).

## גודאורי: מראה הבניינים מתמונות (2026-12-15)

המחקר הקודם היה טקסט בלבד. המודלים `blockGudauri`, `hotelMarcoPolo` וצבע הקרונות של קו קובי נבנו מהסתכלות ישירה על תמונות ב-Wikimedia Commons:

- **בלוק ארוך, טיח לבן, מפרצי מרפסות בטרקוטה, שתי קומות עליונות חומות-כהות, מגדל פינתי**: [Gudauri (10).jpg](https://commons.wikimedia.org/wiki/File:Gudauri_(10).jpg) · [Gudauri (11).jpg](https://commons.wikimedia.org/wiki/File:Gudauri_(11).jpg) · [Gudauri (4).jpg](https://commons.wikimedia.org/wiki/File:Gudauri_(4).jpg)
- **מרקו פולו: מרפסות עץ כהות בין עמודי טיח, בסיס אבן, אולם אבן עגול נמוך לצידו**: [Gudauri (6).jpg](https://commons.wikimedia.org/wiki/File:Gudauri_(6).jpg)
- **קרונות קו קובי: אדום-לבן עם זכוכית כהה; תחנות בחיפוי עץ**: [Category:Aerial tramway Kobi-Gudauri](https://commons.wikimedia.org/wiki/Category:Aerial_tramway_Kobi-Gudauri)
- **`blockChalet` (ניו גודאורי)**: לא נמצאה תמונה חופשית של השכונה. המודל (בסיס אבן, מרפסות עץ, גג משופע) נשען על התיאור הטקסטואלי "chalet-style" בלבד, ולא אומת מול תמונה.

## עיירות סביב אישגל וגודאורי (15.12.2026)

מיקומי הכפרים, הבתים, הכבישים והנחלים: OpenStreetMap (`data-sources/osm/`). Google Earth (earth.google.com) שימש רק להסתכלות, כדי לראות אילו כפרים חסרים ואיך הם יושבים בעמק. שום נתון, קו או תמונה לא הועתקו ממנו.

## כל אוסטריה (15.12.2026)

### נתונים מדודים
- **גובה**: Copernicus DEM GLO-30. © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018, provided under COPERNICUS by the European Union and ESA; all rights reserved. נקרא מ-`copernicus-dem-30m.s3.amazonaws.com`.
- **כיסוי הקרקע**: ESA WorldCover 10 m 2021 v200, CC BY 4.0. © ESA WorldCover project / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium. נקרא מ-`esa-worldcover.s3.eu-central-1.amazonaws.com`.
- **בתים, רחובות, נחלים, צוקים, רכבלים**: © OpenStreetMap contributors, ODbL, דרך [Geofabrik Austria](https://download.geofabrik.de/europe/austria.html), קובץ מ-14.12.2026.
- **Google Earth**: להסתכלות והשוואה בלבד, לא הועתקו ממנו נתונים.

### צבעים שנקראו מתמונות ב-Wikimedia Commons (`tools/look.py`)
התמונות נצפו בלבד ואינן בריפו. החיפוש היה לפי תחילת שם הקובץ או לפי מיקום.

| אתר | מה נראה |
|---|---|
| ארלברג | Galzigbahn: קרוניות כחול כהה, תחנת זכוכית ופלדה. Flexenbahn: כחול כהה. Rüfikopfbahn: אפור-לבן. לך: בתי עץ חומים |
| זולדן | Gaislachkogl: קרוניות שחורות, תחנות בצורת קליפה לבנה. Giggijoch: כחול-שחור, תחנת פלדה וזכוכית |
| גורגל | Kirchenkarbahn: שחור |
| קיצביהל | Hahnenkammbahn: אדום. העיר העתיקה: כתום, ורוד, צהוב, קרם |
| מאיירהופן | Ahornbahn: צהוב ותכלת |
| שלאדמינג | Planai: צהוב-אפור |
| צל אם זה | cityXpress: כסוף, תחנה מזכוכית כחולה |
| באד גסטיין | Stubnerkogel ו-Schlossalm: כתום-שחור |
| סרפאוס-פיס | Schönjoch: אדום |
| שטובאי | Eisgratbahn: כתום-שחור, תחנה כהה |
| הינטרטוקס | Gletscherbus: כחול |
| קריפנשטיין | Dachstein-Seilbahn: צהוב |
| אינסברוק | Nordkette: אפור |
| זאלבאך | Kohlmais: אדום |
| קפרון | Kitzsteinhorn: אדום |

כל רכבל שאינו בטבלה מצויר בצבע ברירת המחדל של הדגם שלו, ותחנות בגוון אפור או לבן שנבחר לפי השם: זה ניחוש של מראה כללי ולא עובדה. גם צבעי הבתים מחוץ לאישגל הם לוח צבעים אזורי, לא צבע של בית מסוים.

**הוסק ולא נראה בתמונה:** Trittkopfbahn I ו-II (אותו צבע כמו Flexenbahn, שמתחברת אליה), Rote 8er בפלאכאו (אדום, לפי השם). לוחות הצבעים של מרכזי צל אם זה, שלאדמינג, באד גסטיין, באד הופגסטיין ואינסברוק נכתבו מהיכרות כללית עם המקום. רק של קיצביהל וואגריין נקראו מתמונות.

## ארלברג: חזיתות (16.12.2026)

הקובץ: `tools/reality/arlberg_houses.json`, 154 בתים ו-9 כנסיות וקפלות. נוצר מ-`tools/look/arlberg_seen.txt` ומ-`tools/look/arlberg_churches.py`.

**איך נראה:** בסנט אנטון, סנט כריסטוף ושטובן מתמונות רחוב של 360° מהשנים האחרונות (Mapillary, שהועלו ל-Wikimedia Commons), שסובבו אל כל בניין עם `tools/look/faces.py`. בלך, אוברלך, צורס ווארט אין תמונות כאלה, ושם נראו תמונות אוויר אלכסוניות ותמונות בודדות. צורת הגגות ומקום המגדלים נבדקו בעין ב-Google Earth. שום תמונה לא הועתקה ל-repo.

**נראה בתמונה:** צבע הקירות, החלק העליון מעץ, תריסים, סוג הגג, מגדלי הכנסיות וכיפותיהן.

**לא נמדד:** גובה המגדלים והחלק היחסי של הכיפה הוערכו מפרופורציות בתמונה. קומות שלא נספרו כתובות 0 ונלקחות מ-OSM או מהגודל. צבעי גג כמעט לא נראים, כי הגגות מכוסים שלג.

**לא זוהה בוודאות, ולכן נשאר בית רגיל:** Gemeindeamt, Dorfstraße 52, Dorfstraße 82, Pfarrhaus, Volksschule, Gasthof Arlberg בשטובן.

**תוקן:** קרוניות ה-Rendlbahn כחולות. קודם נכתב אדום, בטעות.

### התמונות
- [2-Zürs](https://commons.wikimedia.org/wiki/File:2-Zürs.jpg) (CC BY-SA 4.0)
- [20160727 xl P1050859 Sankt Anton am Arlberg Neue Mittelschule.WMC](https://commons.wikimedia.org/wiki/File:20160727_xl_P1050859_Sankt_Anton_am_Arlberg_Neue_Mittelschule.WMC.jpg) (CC BY-SA 4.0)
- [20160801 xl P1060415 Sankt Anton am Arlberg Kirche.WMC](https://commons.wikimedia.org/wiki/File:20160801_xl_P1060415_Sankt_Anton_am_Arlberg_Kirche.WMC.jpg) (CC BY-SA 4.0)
- [6580 St Anton am Arlberg, Austria - panoramio](https://commons.wikimedia.org/wiki/File:6580_St_Anton_am_Arlberg,_Austria_-_panoramio.jpg) (CC BY-SA 3.0)
- [6762 Stuben, Arlbergstraße 02 2023-07-11](https://commons.wikimedia.org/wiki/File:6762_Stuben,_Arlbergstraße_02_2023-07-11.jpg) (CC0)
- [Alte Pfarrkirche Lech am Arlberg 2017](https://commons.wikimedia.org/wiki/File:Alte_Pfarrkirche_Lech_am_Arlberg_2017.JPG) (CC BY-SA 3.0 at)
- [Alter Bahnhof, St. Anton am Arlberg, 23.02.2019, Photo 1](https://commons.wikimedia.org/wiki/File:Alter_Bahnhof,_St._Anton_am_Arlberg,_23.02.2019,_Photo_1.jpg) (CC BY-SA 3.0)
- [Aparthotel Anton, St. Anton am Arlberg 01](https://commons.wikimedia.org/wiki/File:Aparthotel_Anton,_St._Anton_am_Arlberg_01.jpg) (CC BY-SA 4.0)
- [Aparthotel Anton, St. Anton am Arlberg 02](https://commons.wikimedia.org/wiki/File:Aparthotel_Anton,_St._Anton_am_Arlberg_02.jpg) (CC BY-SA 4.0)
- [Arlberg-Hospiz Bruderschaftskapelle 8499](https://commons.wikimedia.org/wiki/File:Arlberg-Hospiz_Bruderschaftskapelle_8499.jpg) (CC BY-SA 3.0)
- [Arlbergstraße 73, St. Anton am Arlberg, 23.02.2019](https://commons.wikimedia.org/wiki/File:Arlbergstraße_73,_St._Anton_am_Arlberg,_23.02.2019.jpg) (CC BY-SA 3.0)
- [Blick von Hotel Burg auf Petersboden Talstation, Oberlech - panoramio](https://commons.wikimedia.org/wiki/File:Blick_von_Hotel_Burg_auf_Petersboden_Talstation,_Oberlech_-_panoramio.jpg) (CC BY 3.0)
- [Bruderschaftskapelle, Hospiz St Christoph am Arlberg 1 pt](https://commons.wikimedia.org/wiki/File:Bruderschaftskapelle,_Hospiz_St_Christoph_am_Arlberg_1_pt.JPG) (CC BY-SA 3.0 at)
- [Bruderschaftskapelle, Hospiz St Christoph am Arlberg 2 pt](https://commons.wikimedia.org/wiki/File:Bruderschaftskapelle,_Hospiz_St_Christoph_am_Arlberg_2_pt.JPG) (CC BY-SA 3.0 at)
- [Burg-Hotel Oberlech, Lech - panoramio](https://commons.wikimedia.org/wiki/File:Burg-Hotel_Oberlech,_Lech_-_panoramio.jpg) (CC BY 3.0)
- [Chapel, Sankt Jakob](https://commons.wikimedia.org/wiki/File:Chapel,_Sankt_Jakob.jpg) (CC BY-SA 4.0)
- [Christkönig Kirche Lech Zürs](https://commons.wikimedia.org/wiki/File:Christkönig_Kirche_Lech_Zürs.JPG) (CC BY-SA 3.0 at)
- [Dorfstraße 35, St. Anton am Arlberg](https://commons.wikimedia.org/wiki/File:Dorfstraße_35,_St._Anton_am_Arlberg.jpg) (CC BY-SA 3.0)
- [Dorfstraße 52, St. Anton am Arlberg](https://commons.wikimedia.org/wiki/File:Dorfstraße_52,_St._Anton_am_Arlberg.jpg) (CC BY-SA 3.0)
- [Dorfstraße 82, St. Anton am Arlberg](https://commons.wikimedia.org/wiki/File:Dorfstraße_82,_St._Anton_am_Arlberg.jpg) (CC BY-SA 3.0)
- [Dorfstraße, Sankt Anton am Arlberg, 2014](https://commons.wikimedia.org/wiki/File:Dorfstraße,_Sankt_Anton_am_Arlberg,_2014.JPG) (CC BY-SA 4.0)
- [Gasthof Arlberg in Stuben](https://commons.wikimedia.org/wiki/File:Gasthof_Arlberg_in_Stuben.JPG) (CC BY-SA 3.0 at)
- [Gasthof Post, Lech](https://commons.wikimedia.org/wiki/File:Gasthof_Post,_Lech.JPG) (CC BY-SA 2.5)
- [Gemeindeamt, St. Anton am Arlberg, 23.02.2019](https://commons.wikimedia.org/wiki/File:Gemeindeamt,_St._Anton_am_Arlberg,_23.02.2019.jpg) (CC BY-SA 3.0)
- [Hotel Flexen, Zürs - panoramio](https://commons.wikimedia.org/wiki/File:Hotel_Flexen,_Zürs_-_panoramio.jpg) (CC BY 3.0)
- [Hotel Pfefferkorn ^ Tannbergerhof ^ Sport Strolz in Lech - panoramio](https://commons.wikimedia.org/wiki/File:Hotel_Pfefferkorn_^_Tannbergerhof_^_Sport_Strolz_in_Lech_-_panoramio.jpg) (CC BY 3.0)
- [Hotel Post, Sankt Anton am Arlberg 01](https://commons.wikimedia.org/wiki/File:Hotel_Post,_Sankt_Anton_am_Arlberg_01.jpg) (CC BY-SA 4.0)
- [Hotel Post, Sankt Anton am Arlberg 02](https://commons.wikimedia.org/wiki/File:Hotel_Post,_Sankt_Anton_am_Arlberg_02.jpg) (CC BY-SA 4.0)
- [Hotel Schwarzer Adler, Sankt Anton am Arlberg 01](https://commons.wikimedia.org/wiki/File:Hotel_Schwarzer_Adler,_Sankt_Anton_am_Arlberg_01.jpg) (CC BY-SA 4.0)
- [Hotel Schwarzer Adler, Sankt Anton am Arlberg 02](https://commons.wikimedia.org/wiki/File:Hotel_Schwarzer_Adler,_Sankt_Anton_am_Arlberg_02.jpg) (CC BY-SA 4.0)
- [Hotel Sonnenburg in Oberlech - panoramio](https://commons.wikimedia.org/wiki/File:Hotel_Sonnenburg_in_Oberlech_-_panoramio.jpg) (CC BY 3.0)
- [Huber Haus, Heimatmuseum, Dorf 26 Lech 1](https://commons.wikimedia.org/wiki/File:Huber_Haus,_Heimatmuseum,_Dorf_26_Lech_1.JPG) (CC BY-SA 2.5)
- [Kirche St. Anton von Padua, St. Anton am Arlberg](https://commons.wikimedia.org/wiki/File:Kirche_St._Anton_von_Padua,_St._Anton_am_Arlberg.jpg) (CC BY-SA 3.0)
- [Klösterle Stuben, Unserer Lieben Frau Mariä Geburt 01](https://commons.wikimedia.org/wiki/File:Klösterle_Stuben,_Unserer_Lieben_Frau_Mariä_Geburt_01.JPG) (CC BY-SA 3.0 at)
- [Lech (Tannberg) vom Omesberg-01](https://commons.wikimedia.org/wiki/File:Lech_%28Tannberg%29_vom_Omesberg-01.jpg) (CC BY-SA 4.0)
- [Lech - Ort 01](https://commons.wikimedia.org/wiki/File:Lech_-_Ort_01.jpg) (CC BY-SA 4.0)
- [Lech - Ort 02](https://commons.wikimedia.org/wiki/File:Lech_-_Ort_02.jpg) (CC BY-SA 4.0)
- [Lech - Ort 03](https://commons.wikimedia.org/wiki/File:Lech_-_Ort_03.jpg) (CC BY-SA 4.0)
- [Lech - Ort 04](https://commons.wikimedia.org/wiki/File:Lech_-_Ort_04.jpg) (CC BY-SA 4.0)
- [Lech - panoramio (5)](https://commons.wikimedia.org/wiki/File:Lech_-_panoramio_%285%29.jpg) (CC BY 3.0)
- [Lech - panoramio (6)](https://commons.wikimedia.org/wiki/File:Lech_-_panoramio_%286%29.jpg) (CC BY 3.0)
- [Lech - panoramio (7)](https://commons.wikimedia.org/wiki/File:Lech_-_panoramio_%287%29.jpg) (CC BY 3.0)
- [Lech At Night](https://commons.wikimedia.org/wiki/File:Lech_At_Night.jpg) (CC BY-SA 4.0)
- [Lech Dorfzentrum Schrägluftbild](https://commons.wikimedia.org/wiki/File:Lech_Dorfzentrum_Schrägluftbild.jpg) (CC BY-SA 4.0)
- [Lech Oberlech Bergbahn Petersbodenbahn Übersicht](https://commons.wikimedia.org/wiki/File:Lech_Oberlech_Bergbahn_Petersbodenbahn_Übersicht.jpg) (CC BY-SA 4.0)
- [Lech Oberlech Bergbahnen Bergstation](https://commons.wikimedia.org/wiki/File:Lech_Oberlech_Bergbahnen_Bergstation.jpg) (CC BY-SA 4.0)
- [Lech Oberlech Schrägluftbild](https://commons.wikimedia.org/wiki/File:Lech_Oberlech_Schrägluftbild.jpg) (CC BY-SA 4.0)
- [Lech Zürs NNW Schrägluftbild](https://commons.wikimedia.org/wiki/File:Lech_Zürs_NNW_Schrägluftbild.jpg) (CC BY-SA 4.0)
- [Lech Zürs Pfarrkirche Schrägluftbild](https://commons.wikimedia.org/wiki/File:Lech_Zürs_Pfarrkirche_Schrägluftbild.jpg) (CC BY-SA 4.0)
- [Lech Zürs Süd Schrägluftbild](https://commons.wikimedia.org/wiki/File:Lech_Zürs_Süd_Schrägluftbild.jpg) (CC BY-SA 4.0)
- [Lech Zürs Übersicht](https://commons.wikimedia.org/wiki/File:Lech_Zürs_Übersicht.jpg) (CC BY-SA 4.0)
- [Lech Zürs](https://commons.wikimedia.org/wiki/File:Lech_Zürs.jpg) (CC BY-SA 4.0)
- [Lech am Arlberg](https://commons.wikimedia.org/wiki/File:Lech_am_Arlberg.jpeg) (CC0)
- [Lech mit Blick auf Hotel Alpin Vital und Rüfikopf - panoramio](https://commons.wikimedia.org/wiki/File:Lech_mit_Blick_auf_Hotel_Alpin_Vital_und_Rüfikopf_-_panoramio.jpg) (CC BY 3.0)
- [Lech Übersicht Schrägluftbild](https://commons.wikimedia.org/wiki/File:Lech_Übersicht_Schrägluftbild.jpg) (CC BY-SA 4.0)
- [Lech-Hotel Post-01ASD](https://commons.wikimedia.org/wiki/File:Lech-Hotel_Post-01ASD.jpg) (CC BY-SA 4.0)
- [Lech-Kapelle Omesberg-01](https://commons.wikimedia.org/wiki/File:Lech-Kapelle_Omesberg-01.jpg) (CC BY-SA 4.0)
- [Lech-Kirche-03ASD](https://commons.wikimedia.org/wiki/File:Lech-Kirche-03ASD.jpg) (CC BY-SA 4.0)
- [Lech-Kirche-06ASD](https://commons.wikimedia.org/wiki/File:Lech-Kirche-06ASD.jpg) (CC BY-SA 4.0)
- [Lech-Oberlech-Chalet N-01ASD](https://commons.wikimedia.org/wiki/File:Lech-Oberlech-Chalet_N-01ASD.jpg) (CC BY-SA 4.0)
- [Lech-Oberlech-Chalet N-21ASD](https://commons.wikimedia.org/wiki/File:Lech-Oberlech-Chalet_N-21ASD.jpg) (CC BY-SA 4.0)
- [Lech-Ruefikopfbahn-01ASD](https://commons.wikimedia.org/wiki/File:Lech-Ruefikopfbahn-01ASD.jpg) (CC BY-SA 4.0)
- [Lech-Warth-Zürs 2018(6)](https://commons.wikimedia.org/wiki/File:Lech-Warth-Zürs_2018%286%29.jpg) (CC BY-SA 4.0)
- [Lech-Zuers-Christ the King Church-01ASD](https://commons.wikimedia.org/wiki/File:Lech-Zuers-Christ_the_King_Church-01ASD.jpg) (CC BY-SA 4.0)
- [Oberlech Vorarlberg 2](https://commons.wikimedia.org/wiki/File:Oberlech_Vorarlberg_2.JPG) (CC BY-SA 2.5)
- [Oberlech Vorarlberg 5](https://commons.wikimedia.org/wiki/File:Oberlech_Vorarlberg_5.JPG) (CC BY-SA 2.5)
- [Oberlech Vorarlberg 6](https://commons.wikimedia.org/wiki/File:Oberlech_Vorarlberg_6.JPG) (CC BY-SA 2.5)
- [Pfarrhaus St. Anton am Arlberg 01](https://commons.wikimedia.org/wiki/File:Pfarrhaus_St._Anton_am_Arlberg_01.jpg) (CC BY-SA 4.0)
- [Pfarrkirche hl Nikolaus in Lech 1](https://commons.wikimedia.org/wiki/File:Pfarrkirche_hl_Nikolaus_in_Lech_1.JPG) (CC BY-SA 2.5)
- [Pfarrkirche hl Nikolaus in Lech 2](https://commons.wikimedia.org/wiki/File:Pfarrkirche_hl_Nikolaus_in_Lech_2.JPG) (CC BY-SA 2.5)
- [Restaurant Fuhrmann Stube, Sankt Anton am Arlberg, 2014 (01)](https://commons.wikimedia.org/wiki/File:Restaurant_Fuhrmann_Stube,_Sankt_Anton_am_Arlberg,_2014_%2801%29.JPG) (CC BY-SA 4.0)
- [Robinson Club Alpenrose, Zürs - panoramio](https://commons.wikimedia.org/wiki/File:Robinson_Club_Alpenrose,_Zürs_-_panoramio.jpg) (CC BY 3.0)
- [Rote Turm, Schwarze Turm in Stuben am Arlberg](https://commons.wikimedia.org/wiki/File:Rote_Turm,_Schwarze_Turm_in_Stuben_am_Arlberg.JPG) (CC BY-SA 3.0 at)
- [Saint Anton am Arlberg, Austria (Unsplash)](https://commons.wikimedia.org/wiki/File:Saint_Anton_am_Arlberg,_Austria_%28Unsplash%29.jpg) (CC0)
- [Sankt Anton-Chapel Sankt Christoph-01ASD](https://commons.wikimedia.org/wiki/File:Sankt_Anton-Chapel_Sankt_Christoph-01ASD.jpg) (CC BY-SA 4.0)
- [Sankt Christoph-Arlbergpass in fog-01ASD](https://commons.wikimedia.org/wiki/File:Sankt_Christoph-Arlbergpass_in_fog-01ASD.jpg) (CC BY-SA 4.0)
- [Sankt Christoph-Ski Austria Academy-in fog-01ASD](https://commons.wikimedia.org/wiki/File:Sankt_Christoph-Ski_Austria_Academy-in_fog-01ASD.jpg) (CC BY-SA 4.0)
- [Schulzentrum und Neue Pfarrkirche in Lech](https://commons.wikimedia.org/wiki/File:Schulzentrum_und_Neue_Pfarrkirche_in_Lech.jpg) (CC BY-SA 2.5)
- [Skilifte in Lech - panoramio](https://commons.wikimedia.org/wiki/File:Skilifte_in_Lech_-_panoramio.jpg) (CC BY 3.0)
- [St Anton From Above (152128913)](https://commons.wikimedia.org/wiki/File:St_Anton_From_Above_%28152128913%29.jpeg) (CC BY 3.0)
- [St-Anton-am-Arlberg (232889146)](https://commons.wikimedia.org/wiki/File:St-Anton-am-Arlberg_%28232889146%29.jpg) (CC BY 2.0)
- [St. Anton - Bahnhof 01](https://commons.wikimedia.org/wiki/File:St._Anton_-_Bahnhof_01.jpg) (CC BY-SA 4.0)
- [St. Anton - Rendlbahn 01](https://commons.wikimedia.org/wiki/File:St._Anton_-_Rendlbahn_01.jpg) (CC BY-SA 4.0)
- [St. Anton - panoramio (10)](https://commons.wikimedia.org/wiki/File:St._Anton_-_panoramio_%2810%29.jpg) (CC BY 3.0)
- [St. Anton - panoramio (11)](https://commons.wikimedia.org/wiki/File:St._Anton_-_panoramio_%2811%29.jpg) (CC BY 3.0)
- [Stuben 24, Pfarrkirche Unserer Lieben Frau Mariä Geburt 1](https://commons.wikimedia.org/wiki/File:Stuben_24,_Pfarrkirche_Unserer_Lieben_Frau_Mariä_Geburt_1.JPG) (CC BY-SA 3.0 at)
- [Stuben am Arlberg - panoramio (6)](https://commons.wikimedia.org/wiki/File:Stuben_am_Arlberg_-_panoramio_%286%29.jpg) (CC BY-SA 3.0)
- [Stuben am Arlberg - panoramio (9)](https://commons.wikimedia.org/wiki/File:Stuben_am_Arlberg_-_panoramio_%289%29.jpg) (CC BY-SA 3.0)
- [Stuben am Arlberg 1](https://commons.wikimedia.org/wiki/File:Stuben_am_Arlberg_1.JPG) (CC BY-SA 3.0 at)
- [Stuben am Arlberg Panorama](https://commons.wikimedia.org/wiki/File:Stuben_am_Arlberg_Panorama.jpg) (CC BY-SA 3.0 at)
- [Stuben-Albonabahn 1-Talstation-13E](https://commons.wikimedia.org/wiki/File:Stuben-Albonabahn_1-Talstation-13E.jpg) (CC BY-SA 4.0)
- [Stuben-Albonabahn 1-Talstation-48E](https://commons.wikimedia.org/wiki/File:Stuben-Albonabahn_1-Talstation-48E.jpg) (CC BY-SA 4.0)
- [Stuben-Geburtshaus Hannes Schneider-01ASD](https://commons.wikimedia.org/wiki/File:Stuben-Geburtshaus_Hannes_Schneider-01ASD.jpg) (CC BY-SA 4.0)
- [Talstation Galzigbahn in St. Anton - panoramio](https://commons.wikimedia.org/wiki/File:Talstation_Galzigbahn_in_St._Anton_-_panoramio.jpg) (CC BY 3.0)
- [Tannbergbrücke in Lech 1](https://commons.wikimedia.org/wiki/File:Tannbergbrücke_in_Lech_1.JPG) (CC BY-SA 2.5)
- [Thöni-Haus, St. Anton am Arlberg, 23.02.2019, Photo 1](https://commons.wikimedia.org/wiki/File:Thöni-Haus,_St._Anton_am_Arlberg,_23.02.2019,_Photo_1.jpg) (CC BY-SA 3.0)
- [Volksschule, St. Anton am Arlberg, 23.02.2019](https://commons.wikimedia.org/wiki/File:Volksschule,_St._Anton_am_Arlberg,_23.02.2019.jpg) (CC BY-SA 3.0)
- [Walter Schuler Weg 2, St. Anton am Arlberg 23.02.2019](https://commons.wikimedia.org/wiki/File:Walter_Schuler_Weg_2,_St._Anton_am_Arlberg_23.02.2019.jpg) (CC BY-SA 3.0)
- [Warth - panoramio](https://commons.wikimedia.org/wiki/File:Warth_-_panoramio.jpg) (CC BY 3.0)
- [Warth 1 Pfarrhof](https://commons.wikimedia.org/wiki/File:Warth_1_Pfarrhof.JPG) (CC BY-SA 2.5)
- [Warth Hl Sebastian](https://commons.wikimedia.org/wiki/File:Warth_Hl_Sebastian.JPG) (CC BY-SA 2.5)
- [Warth Pfarrkirche Friedhof Schrägluftbild SW](https://commons.wikimedia.org/wiki/File:Warth_Pfarrkirche_Friedhof_Schrägluftbild_SW.jpg) (CC BY-SA 4.0)
- [Warth Vorarlberg Panorama 1](https://commons.wikimedia.org/wiki/File:Warth_Vorarlberg_Panorama_1.jpg) (CC BY-SA 2.5)
- [Warth Vorarlberg Panorama 2016](https://commons.wikimedia.org/wiki/File:Warth_Vorarlberg_Panorama_2016.jpg) (CC BY-SA 3.0 at)
- [Warth Vorarlberg](https://commons.wikimedia.org/wiki/File:Warth_Vorarlberg.jpg) (CC BY-SA 2.5)
- [Warth, Gästehaus Hanni - panoramio](https://commons.wikimedia.org/wiki/File:Warth,_Gästehaus_Hanni_-_panoramio.jpg) (CC BY 3.0)
- [Warth-01E](https://commons.wikimedia.org/wiki/File:Warth-01E.jpg) (CC BY-SA 4.0)
- [Warth-Dorfbahn-Bergstation-20E](https://commons.wikimedia.org/wiki/File:Warth-Dorfbahn-Bergstation-20E.jpg) (CC BY-SA 4.0)
- [Warth-Dorfbahn-Talstation-03E](https://commons.wikimedia.org/wiki/File:Warth-Dorfbahn-Talstation-03E.jpg) (CC BY-SA 4.0)
- [Warth-Dorfbahn-Talstation-12ASD](https://commons.wikimedia.org/wiki/File:Warth-Dorfbahn-Talstation-12ASD.jpg) (CC BY-SA 4.0)
- [Zürs mit Robinson Club Alpenrose Zürs - panoramio](https://commons.wikimedia.org/wiki/File:Zürs_mit_Robinson_Club_Alpenrose_Zürs_-_panoramio.jpg) (CC BY 3.0)

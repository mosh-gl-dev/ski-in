# Ski-In 2

The rewrite of Ski-In, built from the product spec in [`../docs/product`](../docs/product). The first app stays
in the repo root and is not changed by anything here. How this project is put together and why:
[`../docs/product/architecture.md`](../docs/product/architecture.md).

| Folder | What |
|---|---|
| `core` | Plain Kotlin, no Android: the rules and constants (`Rules.kt`), the recording line format and its quality count, the reader of site map documents and of their height grid (`sitedoc`), the reader of a recorded day (`day`), route planning and guidance along a route (`nav`), the site catalogue and the automatic recording state machine (`sites`), holidays and statistics (`trips`), edit operations on a map document (`sitedoc/ops`). Tested on the PC. |
| `map3d` | The 3D mountain map: an Android library that draws a site document on its height grid with OpenGL ES 3.0. Its maths is tested on the PC. See [`map3d/README.md`](map3d/README.md). |
| `app` | The Android app (Compose): the recording service and the screens. One package per subject (`rec`, `sites`, `map`, `map/edit`, `nav`, `history`, `stats`, `data`, `onboard`, `home`, `settings`, `dev`); `ui` holds the theme, the shared parts and the wiring between them. |
| `tools` | PC scripts: the quick map edit loop, copying recordings off a phone, and building the site catalogue asset (`build_site_catalog.py`). |

## Build and install

```
.\gradlew.bat :core:test :map3d:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug
adb -s <serial> install -r app\build\outputs\apk\debug\app-debug.apk
```

`:app:testDebugUnitTest` also draws every screen to PNG files in `app\build\shots` (or the folder in the
environment variable `SKIIN_SHOTS`), for looking at beside the design. The tests that read the real Ischgl
recording run only when `SKIIN_REAL_CSV` holds its path; the recording is never copied into the repo.

The debug build is `app.skiin.next`, so it installs beside the first app and never touches its recordings.

## Quick map editing

A site's map is one JSON document (`sitedoc/1`, described in [`../tools/sitedoc/README.md`](../tools/sitedoc/README.md)).
The app ships it in `app/src/main/assets/maps`; a file of the same name in the phone's `maps` folder replaces it
and is read again whenever it changes.

```
.\tools\map.ps1 pull      # makes maps-edit\<site>.doc.json, the file to edit
.\tools\map.ps1 watch     # every save goes to the phone; the open map redraws in about a second
.\tools\map.ps1 reset     # back to the shipped map
```

A file that cannot be used (broken JSON, an unknown grade, a line with one point) is refused: the map on screen
stays the last good one and the reason is shown on it, with the id of the object it is in.

## The map, a route and a recorded day

More > "פיתוח" > "מפת ההר מהקובץ" opens the map in 3D; the buttons at the bottom switch to the view from above
and back, show the whole site, and open route planning ("ניווט"). The heights come from
`app/src/main/assets/maps/<site>.heights.json`; without that file the 3D map is drawn flat and says so.

Route planning (also the "ניווט בהר" tile of More): pick a destination from the list of lifts and places, and
a start if the recording has no position yet. The open card shows the whole way leg by leg; "הצג על המפה"
draws it on both map views. "התחל ניווט" opens guidance: the whole way on one screen, the current leg lit, a
new way worked out when the skier leaves it, and a short Hebrew voice prompt before every change of leg (in the
earphone if one is connected, else on the speaker; switch in Settings). It needs a running recording for the
position. More > "פיתוח" > "הדמיית ניווט" runs a simulated skier along a way at 20x, also with a wrong turn.
A map file saved through the quick edit
loop replaces the document in the 3D view, in the view from above and in the route network alike.

More > "פיתוח" > "יום מוקלט" lists the day files this app recorded and shows what the day reader finds in the
one that is opened: the day's numbers, then every lift ride and every counted descent in order.

## Holidays and statistics

The bottom tabs "חופשות" and "סטטיסטיקות" read the Room database, which is built only from the day files and is
rebuilt from them in the background. More > "פיתוח" > "ייבוא הקלטה מקובץ" takes a recording of the first app
(`.csv` or `.csv.gz`) and adds its days as day files, skipping days that already have one.

## Automatic recording

Recording starts and stops by itself by the distance to the nearest site in `app/src/main/assets/sites`
(3,452 sites). A light check runs on Android alarms every 15 minutes within 100 km of a site and every 6 hours
farther away; nothing outside the 100 km range is written to disk. The catalogue is rebuilt with
`python -I -X utf8 tools\build_site_catalog.py` from the first app's site files.

## Editing the map by voice

On the map, the microphone button takes a spoken request (a long press opens a keyboard). The request goes to
the server (`POST /v1/edit`, see below). The suggested changes appear on a card and are kept on the phone only
after "אישור".

## The group, friends on the map, the walkie-talkie

More > "הקבוצה שלי". Everything here talks to the server in `server/` (`server/README.md` has the API). A debug
build calls `http://127.0.0.1:8080`, so on a test phone run the server on the PC and forward the port:

    cd v2\server
    python -I -X utf8 server.py --host 127.0.0.1 --port 8080 --data <a folder outside git> --edit dry
    adb -s <serial> reverse tcp:8080 tcp:8080

Tap a friend whose position is shown for "הראה במפה" and "נווט אל". The walkie-talkie card is at the bottom of the
screen: hold to talk, slide down to cancel. The group line is open while a screen that shows the group is on
screen, and while the recording runs at a site with the walkie-talkie on (so a message plays with the phone in a
pocket). It closes 3 s after the last of them lets go.

## Recording test

Open the app, "התחל הקלטה", lock the screen, put the phone in a pocket and move outdoors for 30 minutes.
The screen then shows, per minute and summed, in how many 5-second windows a usable position arrived, split by
screen on, screen off and deep doze. The day's file is copied to the PC with `.\tools\rec-pull.ps1 -Serial <id>`.

## Recording that starts and stops by itself

The site catalogue (`app/src/main/assets/sites/sites.bin`: id, names, centre, countries and outline of every site)
is built on the PC from the first app's catalogue and is never edited by hand:

```
python -I -X utf8 v2\tools\build_site_catalog.py      # from the repo root; prints the size of the asset
```

`core/sites` answers "far, in range, at a site" from it and holds the state machine of the recording (spec 10,
rule 6); `app/rec/RecPlace` runs it on the phone: a light check by alarm every 15 minutes inside the 100 km range
and every 6 hours outside it, the service started and ended by the state, and the recording back after a restart
of the phone. No position of a check is saved, and what is saved between two moments holds site ids and times only.

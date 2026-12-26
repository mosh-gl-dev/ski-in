# Ski-In 2

The rewrite of Ski-In, built from the product spec in [`../docs/product`](../docs/product). The first app stays
in the repo root and is not changed by anything here. How this project is put together and why:
[`../docs/product/architecture.md`](../docs/product/architecture.md).

| Folder | What |
|---|---|
| `core` | Plain Kotlin, no Android: the rules and constants (`Rules.kt`), the recording line format and its quality count, the reader of site map documents and of their height grid (`sitedoc`), the reader of a recorded day (`day`), route planning (`nav`), edit operations on a map document (`sitedoc/ops`). Tested on the PC. |
| `map3d` | The 3D mountain map: an Android library that draws a site document on its height grid with OpenGL ES 3.0. Its maths is tested on the PC. See [`map3d/README.md`](map3d/README.md). |
| `app` | The Android app (Compose): the recording service and the screens. One package per subject (`rec`, `map`, `nav`, `onboard`, `home`, `settings`, `dev`); `ui` holds the theme, the shared parts and the wiring between them. |
| `tools` | PC scripts: the quick map edit loop and copying recordings off a phone. |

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
draws it on both map views. Guidance while skiing is not built yet. A map file saved through the quick edit
loop replaces the document in the 3D view, in the view from above and in the route network alike.

More > "פיתוח" > "יום מוקלט" lists the day files this app recorded and shows what the day reader finds in the
one that is opened: the day's numbers, then every lift ride and every counted descent in order.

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

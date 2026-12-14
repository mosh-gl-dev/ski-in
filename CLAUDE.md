# Ski-In: context for Claude Code

This file carries the project context that used to live only in one machine's
session memory. Read it before touching anything. Human-facing docs are in
Hebrew: `README.md` (the app, screen by screen), `docs/SETUP.md` (new machine),
`docs/PLANETS.md` (planets + globe pipeline), `CONTRACTS.md` (module contracts),
`docs/IDEAS.md`.

## The owner and how to work

- The owner writes Hebrew. **Reply in Hebrew.** App strings are Hebrew (RTL).
- Working style, stated explicitly: no PRD, no UI spec, no questions. Decide,
  build, show it on the phone; changes come afterwards.
- Priority: the 3D map must be beautiful and easy to use and edit. "This is the
  added value others don't have, it must be perfect."
- "Finish this one perfectly before the other groups. Why do half a job."
- Commit and push only when asked.

## Hard rules for the phones (real recordings live on them)

The phones are three Galaxy A16 (90 Hz, 11.1 ms frame budget).

| Serial | Role |
|---|---|
| `RF8Y91HJA4H` | free test phone, no lock screen |
| `RF8Y80NPLZW` | has a lock screen and **live GPS recordings** |
| `RF8Y60PP2XZ` | travelling with the owner: **do not update unless told** |

- Only `adb -s <serial> install -r <apk>`. **Never** uninstall, clear data, run
  `connectedAndroidTest` / `connectedDebugAndroidTest` (they uninstall), or stop
  tracking.
- Never `am start -S`: it force-stops the app and its tracking service. Use
  `--activity-clear-top`.
- The Room schema stays at **version 1 with no migrations**
  (`app/src/main/java/app/skiin/data/Entities.kt`). A build with a different
  schema cannot save points.

## What the app is

Native Kotlin, package `app.skiin`, hand-written GLES 3. Samples GPS in the
background all day, stores every point locally (Room), draws the mountain in 3D
from the points, lets users recommend map edits, optional sync to the Node
server in `server/`.

Packages under `app/src/main/java/app/skiin/`:

- `tracking`, `data`, `io`, `health`, `sync`, `logic`: recording and storage.
  Kept free of UI on purpose (they may become a Unity plugin one day).
- `viewer`: the detailed 3D mountain map and the map editor (`Viewer3DActivity`).
- `resorts`: OpenSkiMap data, site catalogue (`SiteCatalog`), resort browser.
- `globe`: region chooser, a real-ish Earth split into the 31 groups.
- `planet`: one small fictional planet per group ("universe").
- `universe`: the older single-Europe universe. Superseded by `planet`, still
  in the tree.
- `avatar`, `stats`, `ui` (`MainActivity`).

## Navigation (decided by the owner, 2026-12-14)

1. **"מפת ההר"** opens `Viewer3DActivity`. Shown only if the device was inside a
   ski site in the last 24 h (`LocationLogic.lastInResortMs`).
2. **"יקומי הסקי"** opens `globe.RegionGlobeActivity`: rotate only, no zoom,
   site search turns the globe and highlights the region; tapping a region
   opens its planet (`planet.PlanetActivity`, extras `planet` and `site`).
3. **"עריכת המפה"** opens `ResortBrowserActivity` with `EXTRA_PICK_FOR_EDIT`,
   pick any site, then the 3D editor. Editing details: "we'll talk later".

Planet screen: no planet switcher, back returns to the globe, it has its own
site search/list that flies to the site. Nothing is opened by tapping a site:
everything is in the universe and comes alive with zoom.

## Sites, destinations, groups

OpenSkiMap has about 12k areas, too many. Model: **site** = everything linked
by lifts and pistes (Trois Vallées is one site); **destination** = a big site
plus the small ones that belong to it; **group** = one universe (31 groups in
`tools/resort_groups.json`, hand corrections in
`tools/resort_groups_overrides.json`). The app reads the asset
`resort_sites.json.gz`.

Gotcha: the Android build gunzips `.gz` assets and drops the extension, so on
the device the file is `resort_sites.json`. `Resorts.sites` tries both names.

## Planets: decisions so far

- Deliberately distorted, "like the Little Prince's planet": gaps between sites
  are compressed, borders are imaginary, little sea (the camera must never show
  mostly ocean).
- The whole planet loads at once. Only animation and detail depend on zoom and
  visibility.
- Size follows the group's footprint (about 3x, clamped 4,000 to 25,000 km²).
  A fixed 10,000 km² minimum was too empty for small groups.
- Only `at_20k` (Austria) and `caucasus_5k` are baked. **The owner said: do not
  bake more planets for now.** Other regions show "not built yet".
- Wanted and done: good lakes, real roads with cars, random life (balloons,
  helicopters, gliders, birds), clouds as noise shell layers drifting slowly
  round the planet with shadows (3D puff models were rejected: "like
  balloons").
- Real DEM heights are approved but only as the last stage.

Pipeline, formats, shader notes and debug commands: `docs/PLANETS.md`.

## Build and run

See `docs/SETUP.md`. In short: JDK 17, `.\gradlew.bat assembleDebug`, then
`.\gradlew.bat --stop`. Python tools run as `python -I -X utf8 tools\<name>.py`.

## Performance facts (Galaxy A16)

- Pixel-sized triangles under MSAA x4 are what costs. Textures and big
  triangles are cheap.
- Planet with the per-pixel ground shader and clouds: about 50 fps far, 45 at
  mid zoom (distance 12 to 22), about 70 close. Mid zoom is the open problem.
- GLSL ES 3.00 shaders can be compile-checked without a phone in headless Edge
  (WebGL2).

## Open items (2026-12-15)

Not yet verified on a device: the edit flow (list, site, 3D editor), the
planet's own search list, twist and double-tap on the planet, real two-finger
pinching, air traffic in view, tapping a region with no planet.

Known gaps: frame rate at mid zoom; piste ribbons and flat snow at the closest
zoom; the other 29 planets (not now); what the first main-screen button should
open (today the detailed map; opening the planet at the detected site was
never discussed); `models_clouds.js` is still packed into `models.bin` but no
longer used.

## Tooling notes

- Multi-agent workflows have died mid-way on the organisation's spend limit
  several times with nothing saved. Work inline in small verified steps.
- Stop only processes you started.

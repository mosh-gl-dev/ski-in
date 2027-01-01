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
| `RF8Y30L038L` | a fourth A16, connected 2027-01-01: only the new app (`app.skiin.next`, v2) is on it, no recordings of the first app |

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
background (owner, 2026-12-16: a point a second only while moving inside a ski
site, otherwise one in ten minutes; README, "לוגיקת מיקום"), stores every point locally (Room), draws the mountain in 3D
from the points, lets users recommend map edits, optional sync to the Node
server in `server/`.

Packages under `app/src/main/java/app/skiin/`:

- `tracking`, `data`, `io`, `health`, `sync`, `logic`: recording and storage.
  Kept free of UI on purpose (they may become a Unity plugin one day).
- `viewer`: the detailed 3D mountain map and the map editor (`Viewer3DActivity`).
- `resorts`: OpenSkiMap data, site catalogue (`SiteCatalog`), resort browser.
- `globe`: region chooser, a real-ish Earth split into the 31 groups.
- `planet`: one small fictional planet per group ("universe").
- `nav`: finding the way inside one site on the planet screen, from a place or
  from this phone (`docs/PLANETS.md`, "ניווט בתוך אתר"). Built 2026-12-15;
  planning and the start of live guidance were seen on a phone, skiing along a
  route was not.
- `universe`: the older single-Europe universe. Superseded by `planet`, still
  in the tree.
- `history`: "היסטוריית גלישה". Ski days read from the altitude and the map of the
  resort (`DayReader`), grouped into holidays (`Trips`), told in words
  (`StoryWords`) and replayed in fast motion on the planet (`ReplayController`,
  `PlanetActivity` with `EXTRA_REPLAY`). README, "היסטוריית גלישה". Built
  2026-12-24/25; the engine was checked against the real Ischgl recordings, the
  screens and the replay were not seen on a phone yet.
- `avatar`, `stats`, `ui` (`MainActivity`).

## Navigation (decided by the owner, 2026-12-14)

1. **"מפת ההר"** opens the universe at the place where the phone is now
   (`PlanetActivity` with `EXTRA_ME`; owner's decision, 2026-12-15). Where no
   planet is built for the area it opens `Viewer3DActivity`. Shown only if the
   device was inside a ski site in the last 24 h (`LocationLogic.lastInResortMs`).
2. **"יקומי הסקי"** opens `globe.RegionGlobeActivity`: rotate + two-finger zoom (up to 8x, added 2026-12-15 so that a small
   country like Austria can be tapped),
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
- Four universes are baked: `at_20k` (Austria), `caucasus_5k`, `fr_22k` (France)
  and `it_22k` (Italy; asked for by the owner on 2026-12-16). Other regions show
  "not built yet"; bake more only when the owner asks. State of each:
  `docs/AUSTRIA.md`, `docs/FRANCE.md`, `docs/ITALY.md`, `docs/PLANETS.md`.
- Merge neighbouring sites as much as possible. France and Italy have no site
  under 5 km of piste. Every old site name stays findable (`parts`).
- Wanted and done: good lakes, real roads with cars, random life (balloons,
  helicopters, gliders, birds), clouds as noise shell layers drifting slowly
  round the planet with shadows (3D puff models were rejected: "like
  balloons").
- Real ground (DEM heights, satellite land cover) is in for all sites of all
  four universes, with every real house, street, stream and wood.
  Between the sites the land stays imaginary. Plan and state: `docs/AUSTRIA.md`.

Pipeline, formats, shader notes and debug commands: `docs/PLANETS.md`.

## Build and run

See `docs/SETUP.md`. In short: JDK 17, `.\gradlew.bat assembleDebug`, then
`.\gradlew.bat --stop`. Python tools run as `python -I -X utf8 tools\<name>.py`.

## Performance facts (Galaxy A16)

- Pixel-sized triangles under MSAA x4 are what costs. Textures and big
  triangles are cheap.
- Austria with all its real sites: 47 to 60 fps from far to mid zoom, 73 to 80
  close, 42 over Innsbruck (17,000 houses in view). The limit is the CPU, not
  the GPU: test a line or a group against the view before moving what is on it.
  `--ez bench true` shows the milliseconds, `--ei off <mask>` drops layers.
- GLSL ES 3.00 shaders can be compile-checked without a phone in headless Edge
  (WebGL2).

## Open items (2026-12-15)

Not yet verified on a device: the edit flow (list, site, 3D editor), the
planet's own search list, twist and double-tap on the planet, real two-finger
pinching, air traffic in view, tapping a region with no planet.

Known gaps: frame rate at mid zoom; piste ribbons and flat snow at the closest
zoom; the other 27 planets (not now); `models_clouds.js` is still packed into `models.bin` but no
longer used.

## Tooling notes

- Multi-agent workflows have died mid-way on the organisation's spend limit
  several times with nothing saved. Work inline in small verified steps.
- Stop only processes you started.

# map3d

The 3D mountain map of Ski-In 2: an Android library that draws a site document (`core` `SiteDoc`) on its height
grid with hand-written OpenGL ES 3.0. No engine, no dependency beyond what the app already uses.

```kotlin
Map3D(doc = doc, heights = Heights.parse(heightsJson), me = MePosition(doc.east(lon), doc.north(lat)), modifier = Modifier.fillMaxSize())
```

A new `doc` object rebuilds only the lines and labels (the quick edit loop); the GL surface, the terrain and the
camera stay. `Map3DController` gives a screen `fit()` and `centreOn(e, n, distanceM)` (also used to open the map
on a friend).

`Map3D(..., friends = listOf(Friend(id, name, e, n, colour, dim, note, marked)))` stands the friends of the group
on the map: a dot in the colour of their jacket in a white ring and a dark edge, their name on a plate above it,
the age of an old point under the name, faint when `dim`, an amber ring round the `marked` one. The view from
above draws them with the same `drawFriend`, so the two views agree. Like the skier, they are a 2D layer
projected on every frame; a handful of markers cost nothing next to the terrain.
Friends win over the names: `FriendPlates` keeps the room of every friend's marker (dot and plate, the same
rectangle `drawFriend` draws) before `LabelLayout` lays the names out, so a place name, lift name or run number
that would stand under a friend is left out, as one under a more important name. The view from above skips its
names the same way.

Gestures: one finger moves, two fingers zoom and turn, two fingers sliding up or down together tilt (between
straight down and 75 degrees; "whole site" forgets the tilt). The skier's marker pulses; `MePosition(approximate =
true)` draws it hollow and still, `MePosition(pulse = false)` solid and still (spec 10, decision 63).

| File | What |
|---|---|
| `Map3dRules.kt`, `MapColors.kt` | Every number and colour of the map, by name. |
| `Ground.kt` | The surface that is drawn: the 100 m grid smoothed to 25 m. Everything else asks this one surface. |
| `TerrainMesh.kt`, `TerrainLod.kt` | Terrain chunks with seven levels of detail and skirts; the per-pixel slope texture; which chunk is drawn how fine. |
| `Ribbons.kt`, `Polyline.kt` | Runs as ribbons draped on the ground, with the slope under them for the light. |
| `Lifts.kt`, `LiftKind.kt` | Cables that sag between pylons standing on the ground, crossarms, stations; the numbers of each kind of lift. |
| `Rides.kt`, `RideModels.kt` | What rides each lift (cabin, chair by seats, T-bar, belt rider, tram car), where it is now, and its box models. Nothing rides a closed lift. |
| `Noise.kt` | The repeating noise picture behind the fine detail of snow and rock. |
| `FrameState.kt` | One frame's camera, as plain numbers. |
| `Map3dDebug.kt` | The developer hook: a scripted camera view, the frame-rate line, layers switched off. |
| `MapCamera.kt` | Camera, picking, projection and the gestures that hold the ground under the fingers. |
| `TwoFingers.kt` | Tells a two-finger tilt from a pinch or a turn. |
| `Labels.kt` | Names and run numbers, and which of them get room. |
| `FriendPlates.kt` | The room a friend's marker takes on the screen, kept free of names. |
| `Shaders.kt`, `Uniforms.kt` | The GLSL ES 3.00 programs and the values they are given. |
| `MapRenderer.kt`, `Map3DView.kt`, `Map3D.kt` | The only Android code: GL calls, touch, the composable and its 2D label layer. |
| `Friends.kt` | The friends of the group over the picture: what the map is told about one, the order they are drawn in (tested on the PC), and their marker, drawn with Android text. |

Everything above the last two rows is plain Kotlin and is tested on the PC:

```
.\gradlew.bat :map3d:assembleDebug :map3d:testDebugUnitTest
```

A frame is drawn in this order: terrain, sky (only where nothing was drawn), run ribbons (polygon offset, on the
slope), stations, riders (instanced), and last cables and pylons, depth-tested, so a cable is in front of a run it
crosses and behind a ridge that hides it. The map redraws only when something changed, and continuously while
a lift that carries riders is in view near enough to show them.

The tests write the numbers they measured to `map3d/build/map3d-report.txt`. `WebGlExport` is reported as
skipped unless `-Pmap3dExport` is given.

## Checking the shaders and the picture without a phone

`webgl/check.html` compiles and links the real shaders in WebGL2 and draws frames of Ischgl from the real
buffers, matrices and draw lists (Git Bash, from `v2/`):

```
./gradlew.bat :map3d:testDebugUnitTest -Pmap3dExport=C:/some/scratch/folder
sh map3d/webgl/render.sh /c/some/scratch/folder
```

It writes `shaders.txt` (compile and link results) and `view0.png` ... into that folder. The page repeats the GL
calls of `MapRenderer.kt` in JavaScript and draws the labels roughly; it is a check of shaders, geometry and
look, not of the Android code. Keep the folder outside the repo.

## Scripted views and frame rate on a phone

In a debuggable build `MainActivity` opens the map from intent extras (see `Map3dDebug.kt`):

```
adb -s <serial> shell am start --activity-single-top -n app.skiin.next/app.skiin.ui.MainActivity \
  --ez map3d true --ef e -1900 --ef n 1600 --ef dist 1500 --ef tilt 66 --ef heading 200 --ez fps true --ei off 0
```

`e`, `n` are metres from the site's origin, `dist` 0 means the whole site, `tilt` NaN keeps the default. With
`fps` the map draws every frame, shows the rate and logs once a second under the tag `Map3D`
(`fps, frame ms, cpu ms, triangles, chunks, riders`). `off` is a mask of layers left out: 1 sky, 2 terrain,
4 runs, 8 stations and cables, 16 riders, 32 names; 64 adds a `glFinish` to each frame so that `frame ms`
includes the GPU (this itself lowers the rate, use it only to compare layers).

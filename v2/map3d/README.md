# map3d

The 3D mountain map of Ski-In 2: an Android library that draws a site document (`core` `SiteDoc`) on its height
grid with hand-written OpenGL ES 3.0. No engine, no dependency beyond what the app already uses.

```kotlin
Map3D(doc = doc, heights = Heights.parse(heightsJson), me = MePosition(doc.east(lon), doc.north(lat)), modifier = Modifier.fillMaxSize())
```

A new `doc` object rebuilds only the lines and labels (the quick edit loop); the GL surface, the terrain and the
camera stay. `Map3DController` gives a screen `fit()` and `centreOn(e, n)`.

Gestures: one finger moves, two fingers zoom and turn, two fingers sliding up or down together tilt (between
straight down and 75 degrees; "whole site" forgets the tilt). The skier's marker pulses; `MePosition(approximate =
true)` draws it hollow and still, `MePosition(pulse = false)` solid and still (spec 10, decision 63).

| File | What |
|---|---|
| `Map3dRules.kt`, `MapColors.kt` | Every number and colour of the map, by name. |
| `Ground.kt` | The surface that is drawn: the 100 m grid smoothed to 25 m. Everything else asks this one surface. |
| `TerrainMesh.kt`, `TerrainLod.kt` | Terrain chunks with seven levels of detail and skirts; the per-pixel slope texture; which chunk is drawn how fine. |
| `Ribbons.kt`, `Lifts.kt`, `Polyline.kt` | Runs as ribbons draped on the ground, cables, pylons and stations. |
| `MapCamera.kt` | Camera, picking, projection and the gestures that hold the ground under the fingers. |
| `TwoFingers.kt` | Tells a two-finger tilt from a pinch or a turn. |
| `Labels.kt` | Names and run numbers, and which of them get room. |
| `Shaders.kt`, `Uniforms.kt` | The GLSL ES 3.00 programs and the values they are given. |
| `MapRenderer.kt`, `Map3DView.kt`, `Map3D.kt` | The only Android code: GL calls, touch, the composable and its 2D label layer. |

Everything above the last row is plain Kotlin and is tested on the PC:

```
.\gradlew.bat :map3d:assembleDebug :map3d:testDebugUnitTest
```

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

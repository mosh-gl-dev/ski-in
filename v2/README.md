# Ski-In 2

The rewrite of Ski-In, built from the product spec in [`../docs/product`](../docs/product). The first app stays
in the repo root and is not changed by anything here. How this project is put together and why:
[`../docs/product/architecture.md`](../docs/product/architecture.md).

| Folder | What |
|---|---|
| `core` | Plain Kotlin, no Android: the rules and constants, the recording line format and its quality count, the reader of site map documents. Tested on the PC. |
| `app` | The Android app (Compose): the recording service and the screens. |
| `tools` | PC scripts: the quick map edit loop and copying recordings off a phone. |

## Build and install

```
.\gradlew.bat :core:test :app:assembleDebug
adb -s <serial> install -r app\build\outputs\apk\debug\app-debug.apk
```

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

## Recording test

Open the app, "התחל הקלטה", lock the screen, put the phone in a pocket and move outdoors for 30 minutes.
The screen then shows, per minute and summed, in how many 5-second windows a usable position arrived, split by
screen on, screen off and deep doze. The day's file is copied to the PC with `.\tools\rec-pull.ps1 -Serial <id>`.

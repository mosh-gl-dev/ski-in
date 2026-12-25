#!/bin/sh
# Compile-checks the shaders and draws the views of scene.js in headless Edge (WebGL2, software GL).
# Usage (Git Bash, from v2/):  sh map3d/webgl/render.sh <folder that holds scene.js>
# scene.js is written by:      ./gradlew.bat :map3d:testDebugUnitTest -Pmap3dExport=<folder>
set -e
OUT="$1"
EDGE="/c/Program Files (x86)/Microsoft/Edge/Application/msedge.exe"
cp "$(dirname "$0")/check.html" "$OUT/check.html"
URL="file:///$(cd "$OUT" && pwd -W)/check.html"
FLAGS="--headless=new --no-first-run --disable-extensions --use-angle=swiftshader --enable-unsafe-swiftshader --ignore-gpu-blocklist --hide-scrollbars --user-data-dir=$(cd "$OUT" && pwd -W)/edge-profile"
"$EDGE" $FLAGS --virtual-time-budget=20000 --dump-dom "$URL?log" 2>/dev/null | sed -n '/<pre id="log">/,/<\/pre>/p' | sed 's/<[^>]*>//g' > "$OUT/shaders.txt"
cat "$OUT/shaders.txt"
N=$(grep -c "name:" "$OUT/scene.js")
i=0
while [ $i -lt $N ]; do
  "$EDGE" $FLAGS --window-size=1080,2340 --virtual-time-budget=20000 --screenshot="$(cd "$OUT" && pwd -W)/view$i.png" "$URL?view=$i$2" >/dev/null 2>&1
  echo "view$i.png"
  i=$((i + 1))
done

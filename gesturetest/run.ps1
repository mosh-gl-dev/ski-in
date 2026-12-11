# Gesture tests of the 3D viewer: real multi-touch injected on a phone. See README.md.
#
#   .\gesturetest\run.ps1 -Serial <adb serial> [-Only "pinch"] [-NoShots]
#
# Installs with "install -r" only and starts the tests with "am instrument" on the harness APK
# itself, so the app is never uninstalled, cleared or force-stopped (tracking keeps running).
# NEVER use connectedAndroidTest-style Gradle tasks for this: they uninstall the app afterwards.
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [string]$Only = "",
    [switch]$NoShots,
    [string]$Out = "gesture-report"
)

$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    & .\gradlew.bat :app:assembleDebug :gesturetest:assembleDebug -q
    if ($LASTEXITCODE -ne 0) { throw "build failed" }

    adb -s $Serial install -r app\build\outputs\apk\debug\app-debug.apk
    adb -s $Serial install -r gesturetest\build\outputs\apk\debug\gesturetest-debug.apk

    $shots = "1"
    if ($NoShots) { $shots = "0" }
    $cmd = "am instrument -w -r -e shots $shots"
    if ($Only -ne "") { $cmd += " -e only '$Only'" }
    $cmd += " app.skiin.gesturetest/.GestureInstrumentation"

    New-Item -ItemType Directory -Force $Out | Out-Null
    $lines = adb -s $Serial shell $cmd |
        Where-Object { $_ -and ($_ -notmatch '^INSTRUMENTATION_STATUS_CODE') } |
        ForEach-Object { $_ -replace '^INSTRUMENTATION_STATUS: line=', '' }
    $lines | Out-File -Encoding utf8 (Join-Path $Out "report.txt")
    $lines | Where-Object { $_ -match '^\[FAIL\]|^\s+->|^SUMMARY|HARNESS' }

    if (-not $NoShots) {
        adb -s $Serial pull /sdcard/Download/skiin_gesture $Out | Out-Null
    }
    "Full report: $Out\report.txt"
} finally {
    Pop-Location
}

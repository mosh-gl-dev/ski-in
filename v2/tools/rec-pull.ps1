# Copies the recordings of the new app from the phone to rec-pull\<serial>\. Nothing is deleted on the phone.
#   .\tools\rec-pull.ps1 -Serial <id>
param([Parameter(Mandatory = $true)][string]$Serial)
$ErrorActionPreference = "Stop"
$out = Join-Path (Split-Path -Parent $PSScriptRoot) "rec-pull\$Serial"
New-Item -ItemType Directory -Force $out | Out-Null
& adb -s $Serial pull /sdcard/Android/data/app.skiin.next/files/rec/. $out
Write-Host "saved in $out"

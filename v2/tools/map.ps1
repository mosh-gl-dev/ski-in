# The quick map edit loop. Run from the v2 folder with a phone connected over USB.
#   .\tools\map.ps1 pull            copy the map the app ships into maps-edit\ (the file you edit)
#   .\tools\map.ps1 push            send the edited file to the phone; the open map redraws within a second
#   .\tools\map.ps1 watch           push again every time the file is saved
#   .\tools\map.ps1 reset           remove the edited file from the phone (back to the shipped map)
# Add -Serial <id> when more than one phone is connected.
param(
    [Parameter(Mandatory = $true)][ValidateSet("pull", "push", "watch", "reset")][string]$Do,
    [string]$Site = "3e67d6a45d39",
    [string]$Serial = ""
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$shipped = Join-Path $root "app\src\main\assets\maps\$Site.doc.json"
$editDir = Join-Path $root "maps-edit"
$edit = Join-Path $editDir "$Site.doc.json"
$remote = "/sdcard/Android/data/app.skiin.next/files/maps/$Site.doc.json"
$adb = @()
if ($Serial -ne "") { $adb = @("-s", $Serial) }

function Send-Map {
    try { Get-Content -Raw -Encoding UTF8 $edit | ConvertFrom-Json | Out-Null }
    catch { Write-Host "JSON is not valid, not sent: $($_.Exception.Message)" -ForegroundColor Red; return }
    & adb @adb push $edit $remote | Out-Null
    if ($LASTEXITCODE -eq 0) { Write-Host ("sent " + (Get-Date -Format "HH:mm:ss")) -ForegroundColor Green }
}

switch ($Do) {
    "pull" {
        New-Item -ItemType Directory -Force $editDir | Out-Null
        if (Test-Path $edit) { Write-Host "already there, left as is: $edit" } else { Copy-Item $shipped $edit; Write-Host "edit this file: $edit" }
    }
    "push" { Send-Map }
    "watch" {
        Write-Host "watching $edit (Ctrl+C to stop)"
        $last = $null
        while ($true) {
            $t = (Get-Item $edit).LastWriteTimeUtc
            if ($t -ne $last) { $last = $t; Send-Map }
            Start-Sleep -Milliseconds 400
        }
    }
    "reset" { & adb @adb shell rm -f $remote; Write-Host "removed from the phone" }
}

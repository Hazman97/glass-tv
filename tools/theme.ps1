# Windows version of theme.sh: push a theme folder (config.json and optionally wallpaper.jpg) to the
# launcher on the TV and restart Home. See themes/README.md for the keys.
#
# Usage: tools\theme.ps1 -TvHost 192.168.1.50 themes\aurora
#        tools\theme.ps1 -TvHost 192.168.1.50 -Reset
param(
    [Parameter(Position = 0)][string]$Theme,
    [switch]$Reset,
    [string]$TvHost = $env:TV_HOST
)
$ErrorActionPreference = 'Stop'
$OutputEncoding = New-Object System.Text.UTF8Encoding $false
if (-not $TvHost) { throw 'pass -TvHost <tv ip> or set $env:TV_HOST' }
$env:TV_HOST = $TvHost
# Resolve the theme folder against the caller's directory before moving into tools\.
if ($Theme) { $Theme = (Resolve-Path $Theme).Path }
Set-Location $PSScriptRoot
$py = 'venv\Scripts\python.exe'
if (-not (Test-Path $py)) { throw 'run: python -m venv tools\venv; tools\venv\Scripts\python.exe -m pip install -r tools\requirements.txt' }
$pkg = 'com.gathin.tvhome'
$dir = "/sdcard/Android/data/$pkg/files"
# Restart Home with the new settings. A force-stop also switches off the launcher's accessibility
# helpers (remote buttons), so when one is on, Home reloads itself instead.
$restart = 'case "$(settings get secure enabled_accessibility_services)" in *com.gathin.tvhome*) am broadcast -n com.gathin.tvhome/.ThemeReceiver --ez reload true > /dev/null ;; *) am force-stop com.gathin.tvhome; am start -n com.gathin.tvhome/.MainActivity ;; esac'

if ($Reset) {
    & $py -I tv.py "rm -f $dir/config.json $dir/wallpaper.jpg; am broadcast -n $pkg/.ThemeReceiver --ez reset true >/dev/null; $restart >/dev/null; echo reset"
    exit 0
}
if (-not $Theme) { throw 'usage: theme.ps1 <theme folder> | -Reset' }
$config = Join-Path $Theme 'config.json'
if (-not (Test-Path $config)) { throw "no config.json in $Theme" }
try { Get-Content $config -Raw | ConvertFrom-Json | Out-Null } catch { throw "$config is not valid JSON" }

& $py -I tv.py "mkdir -p $dir" 2>$null | Out-Null
$ErrorActionPreference = 'Continue'
& $py -I tv.py --push $config "$dir/config.json" 2>$null | Out-Null
$pushed = $LASTEXITCODE -eq 0
$ErrorActionPreference = 'Stop'
if (-not $pushed) {
    # Some Android 11 boxes close /sdcard/Android/data to adb: hand the file to the launcher instead.
    $b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($config))
    $out = "$(& $py -I tv.py "am broadcast -n $pkg/.ThemeReceiver --es config_b64 '$b64'")"
    if ($out -notmatch 'data="applied"') { throw "could not put config.json on the TV: $out (update the launcher first: launcher\build-and-install.ps1)" }
    Write-Host 'config.json handed to the launcher (adb cannot write its folder on this TV)'
}
$wall = Join-Path $Theme 'wallpaper.jpg'
if (Test-Path $wall) { & $py -I b64push.py $wall "$dir/wallpaper.jpg" } else { & $py -I tv.py "rm -f $dir/wallpaper.jpg" | Out-Null }
& $py -I tv.py "$restart >/dev/null; echo applied"
Write-Host "Theme $(Split-Path $Theme -Leaf) is on the TV. Undo with: tools\theme.ps1 -TvHost $TvHost -Reset"

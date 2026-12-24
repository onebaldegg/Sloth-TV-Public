# Checks the libraries Sloth TV uses against Google's public vulnerability list (osv.dev).
#   powershell -ExecutionPolicy Bypass -File tools\scan-dependencies.ps1
# One-time setup: install the scanner with   winget install Google.OSVScanner
# (or download osv-scanner.exe from https://github.com/google/osv-scanner/releases and put it in your PATH).
# Needs an internet connection. Run it every few months and before each release.
#
# Two lists are checked: the libraries that ship INSIDE the app (these matter), and the build tools Gradle uses on this
# PC (Android Gradle plugin internals, test tools). The second list is for information: none of it is in the app.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if (-not (Get-Command osv-scanner -ErrorAction SilentlyContinue)) {
    Write-Host 'osv-scanner is not installed. Run:  winget install Google.OSVScanner' -ForegroundColor Yellow
    exit 2
}

# The Gradle wrapper jar runs on every build and is not covered by the distribution checksum: compare it with the hash noted
# when it was last checked (tools\wrapper-jar.sha256). Update that file only after changing the Gradle version on purpose.
$wrapper = (Get-FileHash 'gradle\wrapper\gradle-wrapper.jar' -Algorithm SHA256).Hash.ToLower()
$noted = (Get-Content 'tools\wrapper-jar.sha256' -ErrorAction SilentlyContinue | Select-Object -First 1)
if ($noted -and $wrapper -ne $noted.Trim().ToLower()) { Write-Host 'WARNING: gradle\wrapper\gradle-wrapper.jar is not the file that was checked before. Find out why.' -ForegroundColor Red }
else { Write-Host 'Gradle wrapper jar: unchanged.' }

Write-Host 'Listing the exact library versions...'
& .\gradlew.bat --init-script tools\lock-all.init.gradle :app:dependencies --write-locks -q | Out-Null
$lock = Join-Path $root 'app\gradle.lockfile'
if (-not (Test-Path $lock)) { Write-Host 'Could not list the libraries.' -ForegroundColor Red; exit 1 }
$lines = Get-Content $lock | Where-Object { $_ -match '^[^#].*=' }
$shipped = $lines | Where-Object { $_ -match 'releaseRuntimeClasspath' }
$tools = $lines | Where-Object { $_ -notmatch 'releaseRuntimeClasspath' }

$work = Join-Path $root 'build\scan'
New-Item -ItemType Directory -Force "$work\app", "$work\tools" | Out-Null
Set-Content "$work\app\gradle.lockfile" $shipped
Set-Content "$work\tools\gradle.lockfile" $tools
Remove-Item $lock -ErrorAction SilentlyContinue      # not kept: it would only go out of date

Write-Host ''
Write-Host "=== Libraries inside the app ($($shipped.Count)) ===" -ForegroundColor Cyan
& osv-scanner scan -L "$work\app\gradle.lockfile"
$appCode = $LASTEXITCODE

Write-Host ''
Write-Host "=== Build tools on this PC, not in the app ($($tools.Count)) - for information ===" -ForegroundColor Cyan
& osv-scanner scan -L "$work\tools\gradle.lockfile"

Write-Host ''
if ($appCode -eq 0) { Write-Host 'The libraries inside the app have no known problems.' -ForegroundColor Green }
elseif ($appCode -eq 1) { Write-Host 'Problems are listed above for the libraries inside the app. Send me the output and I will go through them.' -ForegroundColor Yellow }
else { Write-Host "The scanner stopped with code $appCode." -ForegroundColor Red }
Write-Host 'Not covered: the Android Gradle plugin and Kotlin themselves. Check their release notes now and then.'
exit $appCode

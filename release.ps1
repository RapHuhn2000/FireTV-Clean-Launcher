# Prueft, dass EXE, Handy-App und Release-Tag zusammenpassen, schreibt SHA256SUMS.txt und legt das Release an.
# Hintergrund: Beide Programme vergleichen ihre Version mit dem Tag des neuesten Releases. Passt etwas nicht,
# bietet sich bei jedem Start ein Update an, das nie verschwindet.
param(
    [Parameter(Mandatory = $true)][string]$Tag,      # z. B. v2.4
    [string]$Repo = "RapHuhn2000/FireTV-Clean-Launcher",
    [string]$SdkDir = $env:ANDROID_HOME,
    [string]$Notes,                                  # Datei mit den Versionshinweisen
    [switch]$DryRun
)
$ErrorActionPreference = "Stop"
$root = $PSScriptRoot
if (-not $SdkDir) { $SdkDir = "$root\..\toolchain\sdk" }
$version = $Tag.TrimStart("v", "V")
$dist = "$root\dist"

$exe = "$dist\LumenStudio.exe"; $phone = "$dist\LumenStudio.apk"; $tv = "$dist\lumen.apk"
foreach ($f in $exe, $phone, $tv) { if (-not (Test-Path $f)) { throw "$f fehlt. Erst alles bauen." } }

# 1. Version im Quelltext der EXE
$source = Get-Content "$root\desktop\Studio.cs" -Raw -Encoding UTF8
if ($source -notmatch 'AppVersion = "([0-9.]+)"' -or $Matches[1] -ne $version) { throw "AppVersion in Studio.cs ist nicht $version." }
# 2. Version in der Handy-App
$aapt = (Get-ChildItem "$SdkDir\build-tools" -Directory | Sort-Object Name | Select-Object -Last 1).FullName + "\aapt2.exe"
$badging = & $aapt dump badging $phone | Out-String
if ($badging -notmatch "versionName='([0-9.]+)'" -or $Matches[1] -ne $version) { throw "versionName von LumenStudio.apk ist nicht $version." }
# 3. Die EXE muss neuer gebaut sein als ihr Quelltext (sonst steckt noch eine alte Version drin)
if ((Get-Item $exe).LastWriteTime -lt (Get-Item "$root\desktop\Studio.cs").LastWriteTime) { throw "LumenStudio.exe ist aelter als Studio.cs. Neu bauen." }
# 4. Die Handy-App muss die aktuelle Fernseher-App enthalten
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($phone)
try {
    $entry = $zip.GetEntry("assets/lumen.apk")
    if (-not $entry) { throw "Die Handy-App enthaelt keine lumen.apk." }
    $reader = $entry.Open(); $ms = New-Object IO.MemoryStream; $reader.CopyTo($ms); $reader.Dispose()
    $embedded = [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($ms.ToArray()))
} finally { $zip.Dispose() }
if ($embedded -ne [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash([IO.File]::ReadAllBytes($tv)))) { throw "In der Handy-App steckt eine andere lumen.apk als in dist." }

$lines = foreach ($f in $exe, $phone, $tv) { "{0} *{1}" -f (Get-FileHash $f -Algorithm SHA256).Hash.ToLower(), (Split-Path $f -Leaf) }
Set-Content "$dist\SHA256SUMS.txt" $lines -Encoding ascii
Write-Host "Alles passt zu ${Tag}:"; $lines | ForEach-Object { Write-Host "  $_" }
if ($DryRun) { Write-Host "Probelauf, nichts veroeffentlicht."; return }
$args = @("release", "create", $Tag, $exe, $phone, $tv, "$dist\SHA256SUMS.txt", "--repo", $Repo, "--title", "Lumen Studio $version")
if ($Notes) { $args += @("--notes-file", $Notes) } else { $args += @("--notes", "Lumen Studio $version") }
& gh @args

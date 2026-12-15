# Baut dist\LumenStudio.apk (die Handy-App) ohne Gradle. Benoetigt dist\lumen.apk (die Fernseher-App, wird eingebettet).
param(
    [string]$JdkDir = $env:JAVA_HOME,
    [string]$SdkDir = $env:ANDROID_HOME,
    [Parameter(Mandatory = $true)][string]$VersionName,   # muss zum Release-Tag passen, z. B. 2.4
    [int]$VersionCode = 0
)
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
if ($VersionCode -eq 0) { $parts = $VersionName.Split("."); $VersionCode = [int]$parts[0] * 100 + [int]$parts[1] }
if (-not $JdkDir) { $JdkDir = (Get-ChildItem "$root\..\toolchain\jdk*" -Directory | Select-Object -First 1).FullName }
if (-not $SdkDir) { $SdkDir = "$root\..\toolchain\sdk" }
if (-not $JdkDir -or -not (Test-Path "$JdkDir\bin\javac.exe")) { throw "JDK nicht gefunden. Parameter -JdkDir angeben." }
$buildTools = (Get-ChildItem "$SdkDir\build-tools" -Directory | Sort-Object Name | Select-Object -Last 1).FullName
$androidJar = (Get-ChildItem "$SdkDir\platforms\*\android.jar" | Sort-Object FullName | Select-Object -Last 1).FullName
if (-not (Test-Path "$root\dist\lumen.apk")) { throw "dist\lumen.apk fehlt. Zuerst build.ps1 ausfuehren." }
$env:JAVA_HOME = $JdkDir
$env:Path = "$JdkDir\bin;$env:Path"

function Invoke-Tool([string]$Exe, [string[]]$Arguments) {
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe fehlgeschlagen (Exit $LASTEXITCODE)" }
}

$phone = "$root\phone"
$build = "$phone\build"
$dist = "$root\dist"
if (Test-Path $build) { cmd /c rmdir /s /q "$build" }   # Remove-Item kommt mit "$" in Klassennamen nicht klar
New-Item -ItemType Directory -Force "$build\gen", "$build\classes", "$build\dex", "$build\assets", "$build\test", $dist | Out-Null
Copy-Item "$dist\lumen.apk" "$build\assets\lumen.apk"
$main = "$phone\app\src\main"

Write-Host "1/6 ADB-Kern pruefen (Schluesselformat)"
Invoke-Tool "$JdkDir\bin\javac.exe" @("-encoding", "UTF-8", "-d", "$build\test", "$main\java\de\lumen\studio\AdbClient.java", "$phone\tests\de\lumen\studio\AdbTest.java")
if (Test-Path "$env:USERPROFILE\.android\adbkey") { Invoke-Tool "$JdkDir\bin\java.exe" @("-cp", "$build\test", "de.lumen.studio.AdbTest") }

Write-Host "2/6 Ressourcen"
Invoke-Tool "$buildTools\aapt2.exe" @("compile", "--dir", "$main\res", "-o", "$build\res.zip")
Invoke-Tool "$buildTools\aapt2.exe" @("link", "-I", $androidJar, "--manifest", "$main\AndroidManifest.xml",
    "--java", "$build\gen", "--min-sdk-version", "26", "--target-sdk-version", "34",
    "--version-code", "$VersionCode", "--version-name", $VersionName, "-A", "$build\assets",
    "-o", "$build\base.apk", "$build\res.zip")

Write-Host "3/6 Java"
$sources = @(Get-ChildItem "$main\java", "$build\gen" -Recurse -Filter *.java | ForEach-Object FullName)
Invoke-Tool "$JdkDir\bin\javac.exe" (@("-encoding", "UTF-8", "-source", "8", "-target", "8", "-Xlint:-options",
    "-bootclasspath", $androidJar, "-d", "$build\classes") + $sources)

Write-Host "4/6 Dex"
Invoke-Tool "$JdkDir\bin\jar.exe" @("cf", "$build\classes.jar", "-C", "$build\classes", ".")
Invoke-Tool "$buildTools\d8.bat" @("--release", "--min-api", "26", "--lib", $androidJar, "--output", "$build\dex", "$build\classes.jar")
Invoke-Tool "$JdkDir\bin\jar.exe" @("uf", "$build\base.apk", "-C", "$build\dex", "classes.dex")

Write-Host "5/6 Ausrichten"
Invoke-Tool "$buildTools\zipalign.exe" @("-f", "4", "$build\base.apk", "$build\aligned.apk")

Write-Host "6/6 Signieren (gleicher Schluessel wie die Fernseher-App, bitte aufbewahren)"
$keystore = "$root\lumen.keystore"
if (-not (Test-Path $keystore)) { throw "lumen.keystore fehlt. Ohne denselben Schluessel lassen sich Updates nicht einspielen." }
Invoke-Tool "$buildTools\apksigner.bat" @("sign", "--ks", $keystore, "--ks-pass", "pass:android", "--ks-key-alias", "lumen",
    "--out", "$dist\LumenStudio.apk", "$build\aligned.apk")
Invoke-Tool "$buildTools\apksigner.bat" @("verify", "$dist\LumenStudio.apk")
Write-Host ("Fertig: {0} ({1:N0} KB), Version {2}" -f "$dist\LumenStudio.apk", ((Get-Item "$dist\LumenStudio.apk").Length / 1KB), $VersionName)

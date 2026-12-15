# Baut dist\lumen.apk ohne Gradle. Benoetigt JDK 17, Android build-tools und eine Plattform.
param(
    [string]$JdkDir = $env:JAVA_HOME,
    [string]$SdkDir = $env:ANDROID_HOME,
    [int]$VersionCode = 21,
    [string]$VersionName = "2.10"
)
$ErrorActionPreference = "Stop"

$root = $PSScriptRoot
if (-not $JdkDir) { $JdkDir = (Get-ChildItem "$root\..\toolchain\jdk*" -Directory | Select-Object -First 1).FullName }
if (-not $SdkDir) { $SdkDir = "$root\..\toolchain\sdk" }
if (-not $JdkDir -or -not (Test-Path "$JdkDir\bin\javac.exe")) { throw "JDK nicht gefunden. Parameter -JdkDir angeben." }
$buildTools = (Get-ChildItem "$SdkDir\build-tools" -Directory | Sort-Object Name | Select-Object -Last 1).FullName
$androidJar = (Get-ChildItem "$SdkDir\platforms\*\android.jar" | Sort-Object FullName | Select-Object -Last 1).FullName
if (-not $buildTools -or -not $androidJar) { throw "Android SDK unvollstaendig. Parameter -SdkDir angeben." }

$env:JAVA_HOME = $JdkDir
$env:Path = "$JdkDir\bin;$env:Path"

function Invoke-Tool([string]$Exe, [string[]]$Arguments) {
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe fehlgeschlagen (Exit $LASTEXITCODE)" }
}

$build = "$root\build"
$dist = "$root\dist"
if (Test-Path $build) { Remove-Item $build -Recurse -Force }
New-Item -ItemType Directory -Force "$build\gen", "$build\classes", "$build\dex", "$build\test", $dist | Out-Null
$main = "$root\app\src\main"

Write-Host "1/6 Tests"
Invoke-Tool "$JdkDir\bin\javac.exe" @("-d", "$build\test", "$main\java\de\lumen\launcher\TileOrder.java", "$root\tests\de\lumen\launcher\TileOrderTest.java")
Invoke-Tool "$JdkDir\bin\java.exe" @("-cp", "$build\test", "de.lumen.launcher.TileOrderTest")

Write-Host "2/6 Ressourcen"
Invoke-Tool "$buildTools\aapt2.exe" @("compile", "--dir", "$main\res", "-o", "$build\res.zip")
Invoke-Tool "$buildTools\aapt2.exe" @("link", "-I", $androidJar, "--manifest", "$main\AndroidManifest.xml",
    "--java", "$build\gen", "--min-sdk-version", "25", "--target-sdk-version", "30",
    "--version-code", "$VersionCode", "--version-name", $VersionName,
    "-o", "$build\base.apk", "$build\res.zip")

Write-Host "3/6 Java"
$sources = @(Get-ChildItem "$main\java", "$build\gen" -Recurse -Filter *.java | ForEach-Object FullName)
Invoke-Tool "$JdkDir\bin\javac.exe" (@("-encoding", "UTF-8", "-source", "8", "-target", "8", "-Xlint:-options",
    "-bootclasspath", $androidJar, "-d", "$build\classes") + $sources)

Write-Host "4/6 Dex"
# Als ein Paket uebergeben: viele Einzeldateien sprengen die Zeilenlaenge von d8.bat.
Invoke-Tool "$JdkDir\bin\jar.exe" @("cf", "$build\classes.jar", "-C", "$build\classes", ".")
Invoke-Tool "$buildTools\d8.bat" @("--release", "--min-api", "25", "--lib", $androidJar, "--output", "$build\dex", "$build\classes.jar")
Invoke-Tool "$JdkDir\bin\jar.exe" @("uf", "$build\base.apk", "-C", "$build\dex", "classes.dex")

Write-Host "5/6 Ausrichten"
Invoke-Tool "$buildTools\zipalign.exe" @("-f", "4", "$build\base.apk", "$build\aligned.apk")

Write-Host "6/6 Signieren"
# Diesen Schluessel aufbewahren: Updates muessen mit demselben signiert sein.
$keystore = "$root\lumen.keystore"
if (-not (Test-Path $keystore)) {
    Invoke-Tool "$JdkDir\bin\keytool.exe" @("-genkeypair", "-keystore", $keystore, "-storepass", "android", "-keypass", "android",
        "-alias", "lumen", "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000", "-dname", "CN=Lumen Launcher")
}
Invoke-Tool "$buildTools\apksigner.bat" @("sign", "--ks", $keystore, "--ks-pass", "pass:android", "--ks-key-alias", "lumen",
    "--out", "$dist\lumen.apk", "$build\aligned.apk")
Invoke-Tool "$buildTools\apksigner.bat" @("verify", "$dist\lumen.apk")

Write-Host ("Fertig: {0} ({1:N0} KB)" -f "$dist\lumen.apk", ((Get-Item "$dist\lumen.apk").Length / 1KB))

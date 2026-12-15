# Verbindet sich per WLAN mit dem Fire TV, installiert dist\lumen.apk und startet die App.
param(
    [string]$Ip = "192.168.178.50",
    [string]$Adb = "$PSScriptRoot\..\toolchain\sdk\platform-tools\adb.exe",
    # Schaltet den Home-Dienst ein, damit Home-Taste und Einschalten zu Lumen fuehren.
    [switch]$Startseite
)
$ErrorActionPreference = "Stop"
if (-not (Test-Path $Adb)) { $Adb = (Get-Command adb).Source }
$device = "${Ip}:5555"

& $Adb connect $device
$state = & $Adb -s $device get-state
if ($state -ne "device") {
    throw "Keine Verbindung. ADB-Debugging einschalten und die Abfrage am Fernseher bestaetigen, dann erneut starten."
}

$model = & $Adb -s $device shell getprop ro.product.model
$release = & $Adb -s $device shell getprop ro.build.version.release
Write-Host "Geraet: $model, Android $release"

& $Adb -s $device install -r "$PSScriptRoot\dist\lumen.apk"
if ($LASTEXITCODE -ne 0) { throw "Installation fehlgeschlagen." }

& $Adb -s $device shell pm list packages de.lumen.launcher

if ($Startseite) {
    $service = "de.lumen.launcher/de.lumen.launcher.HomeService"
    $current = "$(& $Adb -s $device shell settings get secure enabled_accessibility_services)".Trim()
    # Bereits aktive Bedienungshilfen bleiben erhalten.
    if ($current -eq "" -or $current -eq "null") { $value = $service }
    elseif ($current.Split(':') -contains $service) { $value = $current }
    else { $value = "${current}:$service" }
    & $Adb -s $device shell settings put secure enabled_accessibility_services $value
    & $Adb -s $device shell settings put secure accessibility_enabled 1
    Write-Host "Home-Dienst eingeschaltet."
}
& $Adb -s $device shell am start -W -n de.lumen.launcher/.MainActivity

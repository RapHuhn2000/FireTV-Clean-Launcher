# Baut dist\LumenStudio.exe mit dem in Windows enthaltenen C#-Compiler. Vorher ..\build.ps1 ausfuehren.
$ErrorActionPreference = "Stop"
$here = $PSScriptRoot
$root = Split-Path $here
$fx = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$platformTools = if ($env:PLATFORM_TOOLS) { $env:PLATFORM_TOOLS } else { "$root\..\toolchain\sdk\platform-tools" }

$embed = @{
    "lumen.apk"        = "$root\dist\lumen.apk"
    "adb.exe"          = "$platformTools\adb.exe"
    "AdbWinApi.dll"    = "$platformTools\AdbWinApi.dll"
    "AdbWinUsbApi.dll" = "$platformTools\AdbWinUsbApi.dll"
    "Studio.xaml"      = "$here\Studio.xaml"
}
$arguments = @("/nologo", "/target:winexe", "/optimize+", "/codepage:65001", "/out:$root\dist\LumenStudio.exe",
    "/r:$fx\WPF\PresentationFramework.dll", "/r:$fx\WPF\PresentationCore.dll", "/r:$fx\WPF\WindowsBase.dll",
    "/r:$fx\System.Xaml.dll", "/r:System.Web.Extensions.dll", "/r:System.IO.Compression.dll")
foreach ($name in $embed.Keys) {
    if (-not (Test-Path $embed[$name])) { throw "Fehlt: $($embed[$name])" }
    $arguments += "/resource:$($embed[$name]),$name"
}
if (Test-Path "$here\studio.ico") { $arguments += "/win32icon:$here\studio.ico" }
$arguments += "$here\Studio.cs"

& "$fx\csc.exe" @arguments
if ($LASTEXITCODE -ne 0) { throw "Kompilieren fehlgeschlagen (Exit $LASTEXITCODE)" }
Write-Host ("Fertig: {0} ({1:N1} MB)" -f "$root\dist\LumenStudio.exe", ((Get-Item "$root\dist\LumenStudio.exe").Length / 1MB))

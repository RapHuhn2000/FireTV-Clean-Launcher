<p align="center"><img src="docs/assets/tv.jpg" alt="FireTV Clean Launcher auf dem Fernseher" width="720"></p>

# FireTV Clean Launcher

**Eine aufgeräumte, werbefreie Startseite für Fire TV, gestaltet am PC.**
*A clean, ad-free home screen for Amazon Fire TV, designed on your PC.*

[**⬇ Lumen Studio für Windows**](https://github.com/RapHuhn2000/FireTV-Clean-Launcher/releases/latest/download/LumenStudio.exe) ·
[**⬇ Lumen Studio für Android**](https://github.com/RapHuhn2000/FireTV-Clean-Launcher/releases/latest/download/LumenStudio.apk) ·
[Homepage](https://raphuhn2000.github.io/FireTV-Clean-Launcher/) ·
[Alle Versionen](https://github.com/RapHuhn2000/FireTV-Clean-Launcher/releases)

Das Projekt besteht aus zwei Teilen:

- **Lumen** – eine kleine native Android-App (reines Java, keine Bibliotheken, keine Werbung, kein Tracking).
  Sie zeigt deine Apps als Kacheln, bedienbar mit der Fernbedienung.
- **Lumen Studio** – ein Windows-Programm (eine einzelne EXE, nichts zu installieren). Du gibst die IP-Adresse
  deines Fire TV ein, gestaltest alles am PC und schickst es mit einem Klick auf den Stick.

> **Hinweis:** Inoffizielles Hobbyprojekt, nicht mit Amazon verbunden. Alle Marken gehören ihren Inhabern.
> Nutzung auf eigene Verantwortung. Es wird nichts am System verändert, und über „Original wiederherstellen“
> geht alles ohne Werksreset zurück.

## Was kann es?

- **Kacheln gestalten:** per Maus verschieben, umbenennen, eigenes Bild oder Farbe, Apps hinzufügen, dritte Reihe ab der 9. App.
- **Hintergrund:** Original, eigenes Bild, Farbe, **GIF oder MP4** (animiert, bis 30 MB).
- **Home-Taste und Autostart:** Lumen ersetzt die Amazon-Startseite beim Start und bei Home.
- **Layouts als Vorlage:** Design (Kacheln, Hintergrund) speichern, weitergeben und wieder laden, am PC und am Handy.
- **Ruhiger Look:** PC- und Handy-App im warmen, dunklen Stil mit weichen Bewegungen.
- **Apps holen und löschen:** Appstore-Seiten öffnen, APK-Dateien vom PC installieren, selbst installierte Apps entfernen.
- **Nur Apps verwalten:** Fire TV bleibt original, du nutzt nur Installieren und Deinstallieren.
- **Original wiederherstellen:** entfernt Lumen und die Home-Verknüpfung, ohne Werksreset.
- **Diagnose speichern:** zeichnet auf, was beim Home-Drücken passiert, hilfreich für Fehlermeldungen.
- **Auch fürs Handy:** `LumenStudio.apk` bietet dieselben Funktionen unterwegs per WLAN (Kacheln und Hintergrund gestalten, Apps holen, auch per APK-Link, und löschen, Original wiederherstellen, Diagnose, Auto-Update). Handy und Stick müssen im selben WLAN sein.
- **Auto-Update:** Lumen Studio sucht beim Start nach einer neuen Version auf GitHub, prüft die SHA-256-Summe und ersetzt sich nach deiner Bestätigung selbst (abschaltbar, nur ein Abruf der Release-Seite, keine Daten werden gesendet).

Geprüft auf **Fire TV Stick 4K (Fire OS 8)**, **Fire TV Cube 2. Generation (Fire OS 7)** und **Fire TV Stick 4K 1. Generation (Fire OS 6)**.
Geräte mit Vega OS (zum Beispiel Fire TV Stick 4K Select) führen keine Android-Apps aus und gehen nicht.

## Schnellstart

1. Am Fire TV: **Einstellungen → Mein Fire TV → Info**, 7-mal OK auf den Gerätenamen, dann
   **Entwickleroptionen → ADB-Debugging** einschalten.
2. [`LumenStudio.exe`](https://github.com/RapHuhn2000/FireTV-Clean-Launcher/releases/latest/download/LumenStudio.exe) starten
   (zeigt Windows „Der Computer wurde geschützt“: *Weitere Informationen → Trotzdem ausführen*, die Datei ist nicht signiert).
3. IP-Adresse des Fire TV eingeben (Einstellungen → Mein Fire TV → Info → Netzwerk), **Verbinden**, beim ersten Mal am
   Fernseher „Immer zulassen“ bestätigen.
4. Gestalten und **Auf den Stick übertragen** klicken. Haken bei der Startseite setzen, wenn Home zu Lumen führen soll.

## Grenzen (ehrlich)

- Fire OS erlaubt keinen anderen Home-Bildschirm. Lumen legt sich deshalb über die Amazon-Startseite, sobald diese
  erscheint (über einen Bedienungshilfe-Dienst, der nur erfährt, welches Fenster aufgeht, und keine Inhalte liest).
  Dabei sieht man kurz Schwarz oder den Hintergrund. Ein Firmware-Update kann diesen Weg sperren.
- Auf Geräten mit Android 9 oder älter (zum Beispiel der Cube oder der Stick 4K der 1. Generation) hält das System nach Home
  jeden App-Start rund 5 Sekunden zurück. Lumen überbrückt das mit seinem Hintergrundbild. Auf Fire OS 6 bleibt die
  Bedienungshilfe nicht eingeschaltet; dort erkennt ein kleiner Hintergrunddienst über die Nutzungsdaten, dass die
  Amazon-Startseite aufgeht (er liest keine Inhalte).
- Still aus dem Appstore installieren geht per ADB nicht; Lumen Studio öffnet die Seite, du drückst „Herunterladen“.

## Selbst bauen

Voraussetzungen (nur Windows): JDK 17, Android SDK mit `build-tools` und `platforms;android-35`, die Android-
`platform-tools` (für `adb.exe`). Kein Gradle nötig.

```powershell
# 1. App bauen (erzeugt beim ersten Mal lumen.keystore, siehe unten)
.\build.ps1 -JdkDir "C:\pfad\zum\jdk-17" -SdkDir "C:\pfad\zum\android-sdk"

# 2. Windows-Programm bauen (bettet APK und adb.exe ein)
$env:PLATFORM_TOOLS = "C:\pfad\zum\android-sdk\platform-tools"
.\desktop\build.ps1
```

```powershell
# 3. Handy-App bauen (bettet lumen.apk ein, gleicher Schlüssel, Version = Release-Tag)
.\phone\build-phone.ps1 -JdkDir "C:\pfad\zum\jdk-17" -SdkDir "C:\pfad\zum\android-sdk" -VersionName 2.4
```

Ergebnis: `dist\lumen.apk`, `dist\LumenStudio.exe` und `dist\LumenStudio.apk`.

Vor jedem Release prüft `.\release.ps1 -Tag v2.4 -DryRun`, dass EXE, Handy-App und Tag dieselbe Version haben.

**Wichtig:** Der Signaturschlüssel `lumen.keystore` gehört **nicht** ins Repository (steht in `.gitignore`).
Bewahre ihn sicher auf. Ohne denselben Schlüssel lässt sich eine neue Version nicht über die alte installieren.

Ohne Studio: `.\install.ps1 -Ip <IP-Adresse> [-Startseite]` installiert die APK per ADB.

## Aufbau

| Datei | Aufgabe |
|---|---|
| `app/.../MainActivity.java` | Bildschirm, Menüs, Verschiebe-Modus |
| `app/.../HomeService.java` | Bedienungshilfe-Dienst: legt Lumen über die Amazon-Startseite |
| `app/.../ConfigProvider.java` | Schnittstelle für das PC-Programm (nur über ADB erreichbar) |
| `app/.../Motion.java` | animierter Hintergrund (GIF/MP4) |
| `app/.../TileView.java`, `Catalog.java`, `Apps.java`, `TileOrder.java` | Kacheln, Standard-Apps, App-Erkennung, Reihenfolge (getestet in `tests/`) |
| `desktop/Studio.cs`, `Studio.xaml` | Lumen Studio (WPF, mit dem in Windows enthaltenen C#-Compiler gebaut) |

## Lizenz

[MIT](LICENSE) © 2026 RapHuhn2000

# Projekt „Sprachnotizen“

Stand: 20.12.2026 · Firmware 0.7.4 · App 0.11.3 (Privathandy) / 0.7.8 (Arbeitshandy)

## 1. Worum es geht

Taste halten, sprechen, loslassen: Ein kleiner Rekorder nimmt Sprachnotizen auf. Das Handy holt sie per USB oder
Bluetooth ab, wandelt sie **offline** in Text um, ordnet sie nach dem ersten Wort ein („Einkauf …“, „Termin …“) und
schickt den Text zurück auf den Rekorder. Arbeit und Privat bleiben getrennt, jedes Profil hat sein eigenes Handy.
Auf dem Privathandy landen Einkäufe und Termine zusätzlich in einer Einkaufskiste und einem Kalender.

```
Rekorder ──Audio (USB / Bluetooth)──► Handy ──Whisper──► Text + Kategorie ──► Kalender, Kiste, Widget (nur Privat)
    ▲                                                          │
    └──────────── Text, Änderungen, Löschungen ────────────────┘
```

## 2. Verbindliche Regeln

- **Freigabe:** vor jedem Flashen, jeder App-Installation (je Handy), jeder Werkzeug-Installation und jeder neuen
  Gradle-Abhängigkeit beim Nutzer nachfragen.
- **Git:** Commit und Push nur auf ausdrückliches „Commit und Push“, Branch `main`.
- **Sprache:** Oberfläche und Doku auf Deutsch.
- **Offline:** keine Cloud-Dienste. Einziger Internetzugriff der App ist der einmalige, von Hand gestartete
  Download des Whisper-Modells.
- **Kalender:** Google-Termine werden nur gelesen (`READ_CALENDAR`), nie geschrieben.
- **Arbeitshandy:** bekommt Kalender, Kiste und Widget nicht und bleibt vorerst auf App 0.7.8.
- **Akku:** keine regelmäßigen Abfrage-Timer in der App.

## 3. Geräte

| Gerät | Rolle | Stand |
|---|---|---|
| Waveshare ESP32-S3-Touch-AMOLED-2.16 (Akku 1000 mAh, SD-Karte) | Rekorder | Firmware 0.7.4 |
| Pixel 8 Pro (Android 17) | Profil Privat | App 0.11.3 |
| Galaxy XCover 4s (Android 11) | Profil Arbeit | App 0.7.8 |

Tasten am Rekorder: links Taste 1 (BOOT), Mitte PWR, rechts Key3 (Aufnahme). Pinbelegung: [docs/hardware.md](docs/hardware.md).

## 4. Funktionen

### Rekorder

- Aufnahme, solange Key3 gehalten wird; Mikrofonverstärkung +0/+6/+12 dB.
- Liste als Baum Tag → Kategorie → Notizen. Wischen nach links zeigt die Kategorien des Profils als Merkhilfe.
- Profil Arbeit schwarz-weiß, Privat grün.
- Taste 1 einmal: Uhr. Taste 1 doppelt: Bluetooth-Abgleich, höchstens 2 Minuten erreichbar, danach ist der Funk aus.
- Diagnose auf der SD-Karte: Akkuverlauf, Schlafsperren, Hänger und Abstürze, Hardwarewerte.

### App, beide Profile

- Umwandlung mit whisper.cpp 1.9.6, Modell small oder base, dazu eine Liste eigener Wörter.
- Suche, Filter, Bearbeiten, „Neu umwandeln“, Löschen in beide Richtungen.
- Abgleich startet beim Anstecken oder sobald der Rekorder per Bluetooth wirbt.

| Profil | Kategorien | ohne Stichwort |
|---|---|---|
| Arbeit | Wichtig, Termin, Aufgabe, Idee | Aufgabe |
| Privat | zusätzlich Hani, Einkauf, Erinnerung, Notiz, Sonstiges | Sonstiges |

### App, nur Privat

- **Kalender:** Tag, Woche, Monat, Jahr mit Wischen. Geburtstag, Urlaub, Jahrestag und Termin in eigenen Farben, mit
  Erinnerungen. Termine aus Notizen kommen als Entwurf und erinnern erst nach dem Bestätigen.
- **Google-Termine:** einblendbar (Standard: aus), Kalender einzeln wählbar.
- **Kiste:** Einkäufe nach 13 Abteilungen in der Reihenfolge des Wegs durch den Markt. Die Abteilung ist beim
  Eingeben wählbar und wird gemerkt. Abgehaktes verschwindet nach 5 Minuten.
- **Geschäfte:** Reiter für Aldi, Kaufland, Rossmann, Rewe, Konsum, DM, Lidl, GoAsia und Penny. Ein Artikel kann zu
  mehreren gehören und ist einmal abgehakt überall erledigt. „Teilen“ sortiert nach Geschäft und Abteilung.
- **Widget „Termine und Kiste“:** die nächsten zwei Termine und offene Einkäufe unter Abteilungs-Überschriften,
  Abhaken direkt im Widget, Hintergrund 60 % deckend.

## 5. Aufbau

| Ordner | Inhalt |
|---|---|
| `firmware/` | ESP-IDF-Projekt; `main/core/` reine Logik, `main/ui/` Oberfläche, `test_host/` PC-Tests |
| `android/` | App, Paket `de.sprachnotizen.app` |
| `docs/` | Hardware, Protokoll, Laufzeit, Testnotizen je Phase |
| `release/` | fertiges Firmware-Abbild und Flash-Skript |
| `tools/` | Hilfsskripte (serielles Log, Schriften) |

Pakete der App:

| Paket | Aufgabe |
|---|---|
| `usb`, `ble`, `proto`, `sync` | Verbindung, Protokoll und Ablauf des Abgleichs |
| `whisper`, `transcribe` | Umwandlung, Kategorien, Erkennen von Einkäufen und Terminen |
| `data` | Notizen (`notes.db`, Version 5) und Einstellungen |
| `organizer` | Kalender, Kiste, Erinnerungen (`organizer.db`, Version 4) |
| `widget`, `ui` | Startbildschirm-Widget und Oberfläche |

**Technik:** ESP-IDF 5.5.2 und LVGL 9.6; Kotlin, Jetpack Compose, WorkManager, Glance 1.2.0, SQLite ohne Room; ab Android 8.

**Sicherheit:** Neue Handys werden nur per USB gekoppelt, höchstens zwei. Beide Seiten weisen sich gegenseitig per
HMAC aus. Der Rekorder zeigt einem Handy nur Notizen des eigenen Profils. Audio wird auf dem Rekorder erst gelöscht,
wenn der Text angekommen ist. Einzelheiten: [docs/protocol.md](docs/protocol.md).

`organizer/Sync.kt` enthält nur Schnittstellen für einen möglichen späteren eigenen Server, keinen Netzwerk-Code.

## 6. Stand der Phasen

| Phase | Thema | Stand |
|---|---|---|
| 1 | Hardware in Betrieb nehmen | ✓ |
| 2 | Aufnahme, Oberfläche, Profile | ✓ |
| 3 | USB-Abgleich, Kopplung, App | ✓, ein Test offen |
| 4 | Whisper offline | ✓, Test mit echten Notizen offen |
| 5 | Texte zurück, Änderungen, Löschen | ✓ |
| 6 | Bluetooth, Diagnose, Kategorien | ✓ |
| 7 | Stromsparen | 3,7 Tage je Ladung, ca. 10,5 mA; Anforderung 2 Arbeitstage erfüllt, Fernziel unter 4 mA offen |
| – | Kalender, Kiste, Google-Termine, Widget | ✓ auf dem Pixel |

App 0.11.3: 91 Unit-Tests bestanden. Messungen: [docs/laufzeit.md](docs/laufzeit.md).

## 7. Bauen und Installieren

**App** (PowerShell, im Ordner `android`):

```powershell
$env:JAVA_HOME = 'C:\Program Files\Microsoft\jdk-21.0.13.103-hotspot'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat testDebugUnitTest assembleDebug
```

Installieren mit `adb -s <Seriennummer> install -r app/build/outputs/apk/debug/app-debug.apk`.

> **Nie `connectedAndroidTest` starten:** Das deinstalliert danach die App samt Notizen. Datenbanktests nur per
> `adb install -r` und `am instrument`.

**Firmware** (PowerShell, im Projektordner):

```powershell
$env:PATH = "$env:LOCALAPPDATA\Python\pythoncore-3.13-64;" + $env:PATH
$env:IDF_TOOLS_PATH = 'C:\Espressif'
. C:\Espressif\frameworks\esp-idf-v5.5.2\export.ps1
idf.py -C firmware build
```

Flashen mit `python release/flash.py release/sprachnotizen_0.7.4_merged.bin`. Das Skript lässt Profil, Einstellungen
und Kopplungen stehen. Serielles Log: `python release/serial_log.py -p COM6 --send status -t 5`.
Notfall: BOOT halten, USB einstecken, loslassen.

## 8. Offene Punkte

**Tests**
- Abbruch während der Übertragung einer 1-Minuten-Aufnahme (Phase 3, Test 9).
- Je 10 echte Notizen pro Handy (Phase 4).
- PC-Tests der Firmware nach den neuen Kategorien erneut ausführen; auf dem PC fehlen dafür derzeit `make` und `gcc` im Pfad.
- Akkuverbrauch des Pixel mit Widget nach einigen Tagen ansehen.

**Bekannte Grenzen**
- Die PMU-Leitung (GPIO16) hängt dauerhaft auf low, die PWR-Taste wird deshalb alle 250 ms abgefragt. Das zu
  beheben ist der nächste Hebel beim Strom.
- Direkt nach dem Flashen kann der Bildschirm grün oder weiß bleiben; ein Neustart über PWR hilft.
- Bluetooth überträgt etwa 1 Sekunde Audio pro Sekunde, Scrollen läuft mit 12–15 Bildern/s.
- Uhrzeiten wie „halb drei“ und „Viertel nach“ werden nicht erkannt; „Salz und Pfeffer“ ergibt zwei Einträge.

**Verworfen**
- Abgleich mit der Alexa-Einkaufsliste: Amazon gibt anderen Apps seit 1.7.2024 keinen Zugang, ein Home Assistant
  ist nicht vorhanden.

## 9. Weitere Dokumente

- [docs/uebergabe.md](docs/uebergabe.md): Werkzeuge und Eigenheiten im Detail. Stand 13.12.; die dortigen Aufgaben 1
  und 2 (Leichtschlaf, Mehrverbrauch) sind mit Firmware 0.7.4 überholt.
- [docs/phase6-test.md](docs/phase6-test.md): Testnotizen ab Firmware 0.7.0 und für alle neueren App-Versionen.
- [release/FLASHEN.md](release/FLASHEN.md): Flashen ohne ESP-IDF, Werksfirmware sichern und zurückspielen.

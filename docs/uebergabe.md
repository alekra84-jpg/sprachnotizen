# Übergabe: Stand 06.12.2026

Für die Claude-Code-Sitzung auf dem PC (Windows, Rekorder an USB, Handy per USB-Debugging).
Verbindlich bleibt die Projektbeschreibung (Abschnitte 1–10, liegt beim Nutzer) – alles auf Deutsch,
offline, vor jeder Werkzeug-Installation und vor dem Flashen fragen.

## Stand

| Phase | Stand | Doku |
|---|---|---|
| 1 Inbetriebnahme | ✓ am Gerät getestet | `docs/phase1-test.md`, `docs/hardware.md` |
| 2 Aufnahme + Oberfläche, Profile, Standby-Uhr | ✓ am Gerät getestet | `docs/phase2-test.md` |
| 3 USB-Protokoll, Kopplung, Android-App (nur Audio holen) | ✓ mit Privathandy getestet (06.12.), Abbruch bei langer Aufnahme offen | `docs/phase3-test.md`, `docs/protocol.md` |
| 7 (vorgezogen) Stromsparen | Aufwachen ✓; Alltag 08.12. (0.5.3, Bewegung aus): **ca. 15 mA, hochgerechnet 2,5–2,8 Tage ✓** (07.12. mit Bewegung: 46 mA, 20 h) | `docs/laufzeit.md` |
| 4 Whisper | fast fertig (App 0.4.4): Schritte 1–6 und Liste ✓, offen: Test mit Arbeitshandy und je 10 echten Notizen | `docs/phase4-test.md` |
| 5 Texte zurück, Änderungen, Löschen in beide Richtungen (Firmware 0.5.0, App 0.5.0) | ✓ im Alltag getestet (08.12., Privathandy) | `docs/phase5-test.md`, `docs/protocol.md` |
| Zwischenschritt: Tagesbaum am Rekorder, Kategorien Notiz/Erinnerung (Firmware 0.6.0, App 0.6.0) | ✓ am Gerät getestet (09.12.) | `docs/phase5-test.md` |
| Phase 6: Abgleich per Bluetooth auf Anforderung (Taste 1 doppelt), Bewegungserkennung entfernt, Diagnose Schlafsperren/Abstürze (Firmware 0.7.0, App 0.7.0) | gebaut, noch nicht am Gerät getestet | `docs/phase6-test.md` |
| 6 BLE | offen | |

Firmware 0.3.0 hielt im Ruhezustand nur ca. 14 h (~70 mA). 0.3.1 soll das beheben (Leichtschlaf,
Panel-Schlaf, Touch im Reset, Codecs nur bei Bedarf, Weck-Interrupts). Akku-Protokoll: `/sdcard/power.csv`,
seriell `power`.

## Als Nächstes

1. ~~Firmware 0.3.1 flashen und Aufwachen prüfen~~ erledigt 06.12.: PWR, Key3, Anheben wecken mit und
   ohne Kabel. 0.3.2/0.3.3 beheben unvollständiges Bild und grünes Aufblitzen (Panel-Tiefschlaf). Offen
   aus dem Test (`docs/laufzeit.md`): viele IMU-Weckungen (Auswertung nach der Akkumessung).
   Erledigt mit 0.3.6/0.3.7 (siehe `docs/phase3-test.md`): Profil nach Flashen weg (lag an `flash.py`),
   Knacken beim Loslassen von Key3, Key3-Weckzähler 0 (PMU-Leitung hängt), USB-Anmeldung nach Umstecken.
   **Noch offen:** warum die PMU-IRQ-Leitung (GPIO16) dauerhaft low bleibt, obwohl INTSTS1–3 = 0 sind.
   Die Firmware umgeht es (Abfrage alle 250 ms) und schreibt die Register beim Hängen ins Log.
2. Akkulaufzeit messen (`docs/laufzeit.md`, Messung 2 eintragen).
3. ~~Phase-3-Testliste mit dem Privathandy~~ erledigt 06.12. (`docs/phase3-test.md`). Offen: Test 9 mit 1-min-Aufnahme,
   Arbeitshandy. Einschaltknacken + Piep in der Aufnahme mit 0.3.4 behoben.
4. Danach Phase 4 (Whisper offline in der App).

## Werkzeuge und Eigenheiten

- ESP-IDF **5.5.2**, Build: `cd firmware && idf.py build`. LVGL fest auf 9.6.
  Auf dem PC installiert unter `C:\Espressif` (Python-Umgebung mit **Python 3.13**, 3.15 geht nicht:
  `windows-curses` fehlt). Vor `export.ps1` daher Python 3.13 vorn in den PATH:
  `$env:PATH="$env:LOCALAPPDATA\Python\pythoncore-3.13-64;"+$env:PATH; $env:IDF_TOOLS_PATH='C:\Espressif'; . C:\Espressif\frameworks\esp-idf-v5.5.2\export.ps1`.
  Nicht aus Git Bash (MSys wird abgelehnt).
- Logs **nicht** mit `idf.py monitor`: `python tools/serial_log.py [-p COMx] [--settime] [--send <befehl>] -t <s>`.
  Serielle Befehle: `status`, `notes`, `power`, `pmu`, `settime <unix>`, `gain <dB>`, `vol <%>`.
- **USB ab Firmware 0.3.0 = TinyUSB** (VID 0x303A, PID 0x4021: CDC „Sprachnotizen Log“ + Vendor-Bulk).
  Flashen mit `python tools/flash.py <image>` (1200-Baud-Trick → Download-Modus als USB-Serial-JTAG,
  PID 0x1001, andere COM-Nummer). Release-Abbild: `cd firmware/build && python -m esptool --chip esp32s3 merge-bin -o <name>_merged.bin @flash_args`.
  Log-Port war am PC COM6, Download-Modus COM5. **`flash.py` lässt NVS + phy_init (0x9000–0xFFFF) stehen**
  (Profil, Einstellungen, Kopplungen bleiben); `--alles` überschreibt auch diese. Ein laufendes
  `serial_log.py` belegt den Port – vorher beenden, sonst erscheint der Download-Modus nicht.
  Notfall: BOOT halten, einstecken, loslassen.
- Werksfirmware-Sicherung liegt beim Nutzer: `C:\Users\TestM\werksfirmware_backup.bin` (16 MB).
- Pins (am Gerät bestätigt): Key3 GPIO18, PWR nur über AXP2101 (IRQ GPIO16), IMU INT1/2 GPIO17/21,
  RTC INT GPIO13, SD per SDMMC 1-Bit. Tasten im Gehäuse: links BOOT, Mitte PWR, rechts Key3.
- Waveshare-BSP als eigene Komponente `firmware/components/bsp_amoled216` (Änderungen in `SPRACHNOTIZEN.md`).
- PC-Tests: `make -C firmware/test_host test` (251 Prüfungen), Oberflächen-Simulator
  `make -C firmware/test_host sim` → `firmware/test_host/sim/out/*.png`.
- Android: `cd android && ./gradlew testDebugUnitTest assembleDebug` (AGP 9.5.3, Gradle 9.9.3,
  compileSdk 37.2, minSdk 26). Maven Central drosselte in der Cloud mit HTTP 429 → Google-Spiegel in
  `settings.gradle.kts`.
- Schriften mit Umlauten: `python tools/mkfont.py` (Inter/FreeSerif/DejaVu, braucht Pillow).
- Git-Markierungen `phase1`, `phase2`, `phase3-usb` existieren nur lokal im Bundle, nicht auf GitHub:
  phase1 = Commit „Phase 1 abgeschlossen“, phase2 = „Phase 2 abgeschlossen“, phase3-usb = 310c8bc.

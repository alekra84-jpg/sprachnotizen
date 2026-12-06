# Übergabe: Stand 06.12.2026

Für die Claude-Code-Sitzung auf dem PC (Windows, Rekorder an USB, Handy per USB-Debugging).
Verbindlich bleibt die Projektbeschreibung (Abschnitte 1–10, liegt beim Nutzer) – alles auf Deutsch,
offline, vor jeder Werkzeug-Installation und vor dem Flashen fragen.

## Stand

| Phase | Stand | Doku |
|---|---|---|
| 1 Inbetriebnahme | ✓ am Gerät getestet | `docs/phase1-test.md`, `docs/hardware.md` |
| 2 Aufnahme + Oberfläche, Profile, Standby-Uhr | ✓ am Gerät getestet | `docs/phase2-test.md` |
| 3 USB-Protokoll, Kopplung, Android-App (nur Audio holen) | gebaut, **am Gerät/Handy noch nicht getestet** | `docs/phase3-test.md`, `docs/protocol.md` |
| 7 (vorgezogen) Stromsparen, Firmware 0.3.1 | gebaut, **noch nicht getestet** | `docs/laufzeit.md` |
| 4 Whisper, 5 Texte zurück, 6 BLE | offen | |

Firmware 0.3.0 hielt im Ruhezustand nur ca. 14 h (~70 mA). 0.3.1 soll das beheben (Leichtschlaf,
Panel-Schlaf, Touch im Reset, Codecs nur bei Bedarf, Weck-Interrupts). Akku-Protokoll: `/sdcard/power.csv`,
seriell `power`.

## Als Nächstes

1. Firmware 0.3.1 flashen und prüfen: nach „Display aus“ wecken per PWR, Key3 (Aufnahme vollständig?),
   Anheben (Uhr). Touch nach dem Aufwachen? Display schwarz? → `firmware/main/power.c`,
   `firmware/components/bsp_amoled216` (`bsp_display_panel_sleep`, `bsp_touch_power`).
2. Akkulaufzeit messen (`docs/laufzeit.md`, Messung 2 eintragen).
3. Phase-3-Testliste mit dem Privathandy (Android 17) abarbeiten; Arbeitshandy-Version noch unbekannt.
4. Danach Phase 4 (Whisper offline in der App).

## Werkzeuge und Eigenheiten

- ESP-IDF **5.5.2**, Build: `cd firmware && idf.py build`. LVGL fest auf 9.6.
- Logs **nicht** mit `idf.py monitor`: `python tools/serial_log.py [-p COMx] [--settime] [--send <befehl>] -t <s>`.
  Serielle Befehle: `status`, `notes`, `power`, `pmu`, `settime <unix>`, `gain <dB>`, `vol <%>`.
- **USB ab Firmware 0.3.0 = TinyUSB** (VID 0x303A, PID 0x4021: CDC „Sprachnotizen Log“ + Vendor-Bulk).
  Flashen mit `python tools/flash.py <image>` (1200-Baud-Trick → Download-Modus als USB-Serial-JTAG,
  PID 0x1001, andere COM-Nummer). Release-Abbild: `esptool merge_bin` aus `firmware/build/flash_args`.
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

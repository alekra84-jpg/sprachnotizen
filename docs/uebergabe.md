# Übergabe: Projekt „Sprachnotizen“ (Stand 13.12.2026 – Firmware 0.7.3, App 0.7.8)

Für die Claude-Code-Sitzung auf dem PC (**Windows**, Rekorder per USB, Handys per USB-Debugging).

## Verbindliche Regeln
- **Projektbeschreibung:** Abschnitte 1–10 (liegt beim Nutzer) bleiben verbindlich.
- **Sprache & Betrieb:** alles auf **Deutsch**, komplett **offline** (kein Cloud-Fallback).
- **Freigabe-Pflicht:** vor jeder Werkzeug-Installation, **vor jedem Flashen** und vor jeder
  App-Installation beim Nutzer nachfragen. Commit/Push nur auf „Commit und Push“.

---

## Was das System kann

- **Rekorder** (ESP32-S3, 2,16″-AMOLED, ES7210-Mikrofone, SD-Karte, AXP2101):
  - Aufnahme per Taste rechts (Key3 halten); Pegel je Aufnahme im Log, Menü „Mikrofon lauter“ +0/+6/+12 dB
    (digital, weiche Begrenzung; derzeit +12 dB → Sprache ca. −24 dBFS).
  - Liste als Baum **Tag → Kategorie → Notizen** (beide Ebenen klappbar); **Wischen nach links** zeigt die
    Kategorien des aktiven Profils in ihren Farben (Merkhilfe), nach rechts zurück.
  - Kategorien: Wichtig (rot), Hani (grün), Termin, Aufgabe, Erinnerung, Einkauf, Idee, Notiz, Sonstiges.
  - Profil **Arbeit weiß auf schwarz**, Privat grün. Helligkeit 20/50/75/100 %, Piep, Uhrzeit-Dauer.
  - Abgleich per USB oder **Bluetooth auf Anforderung** (Taste 1 = BOOT doppelt → wirbt 120 s, aus 5 s nach BYE).
  - Diagnose auf SD: `power.csv` (Akku alle 15 min), `pmlocks.txt` (Schlafsperren), `haenger.txt`,
    BLE-Log, Coredump-Partition, **`hw.csv`** (Temperaturen PMU/Chip, VSYS, Schienen, Display, Codec,
    Verstärker, SD – alle 15 min).
- **App** (Android, Kotlin/Compose):
  - Whisper offline (de, small/base), Begriffsliste englischer Fachwörter + eigene Wörter, „Neu umwandeln“.
  - ggml-CPU-Varianten zur Laufzeit (v8.0 / v8.2 / v8.2+fp16) – läuft auch auf Cortex-A53.
  - Kategorie per erstem Wort; **Arbeit:** nur Wichtig, Termin, Aufgabe, Idee, ohne Stichwort → Aufgabe;
    **Privat:** alle, ohne Stichwort → Sonstiges. Whisper-Varianten: „Ide“, „Hanni/Hanny/Honey …“.
  - Suche, Filter, Bearbeiten, Löschen in beide Richtungen.
  - Bluetooth: ab Android 12 weckt der Companion-Anwesenheitsdienst die App; **Android 8–11:**
    `RecorderWatchService` (stiller Dauerhinweis, autoConnect, kein Standort nötig).
- **Handys:** Privat = Pixel 8 Pro (Android 17, Seriennr. 42200DLJG001BW),
  Arbeit = Galaxy XCover 4s (Android 11, R58R51WQKRW). Beide gekoppelt, USB und Bluetooth getestet.

## Stand der Phasen

| Phase | Thema | Stand | Doku |
| :--- | :--- | :--- | :--- |
| 1 | Inbetriebnahme, Hardware | ✓ | `docs/phase1-test.md`, `docs/hardware.md` |
| 2 | Aufnahme, Oberfläche, Profile, Standby-Uhr | ✓ | `docs/phase2-test.md` |
| 3 | USB-Protokoll, Kopplung, App | ✓ beide Handys; **offen:** Test 9 (Abbruch bei 1-min-Aufnahme) | `docs/phase3-test.md`, `docs/protocol.md` |
| 4 | Whisper offline | ✓ beide Handys (Pixel small 0,88× Echtzeit, XCover ca. 30 s je Notiz); **offen:** je 10 echte Notizen | `docs/phase4-test.md` |
| 5 | Texte zurück, Änderungen, Löschen, Tagesbaum | ✓ im Alltag | `docs/phase5-test.md` |
| 6 | Bluetooth-Abgleich, Diagnose, Mikrofon, Kategorien, Oberfläche | ✓ im Alltag (0.7.0–0.7.3 / App 0.7.8) | `docs/phase6-test.md` |
| 7 | Stromsparen | Normalfall ca. 15 mA (≈ 2,5 Tage); **offen:** unerklärter Mehrverbrauch, Ziel < 4 mA | `docs/laufzeit.md` |

---

## Aufgaben (nach Priorität)

### 1. Leichtschlaf findet praktisch nicht statt (Hauptursache für 15 mA?)
- **Befund (Logs 10.–12.12.):** `light_sleep_counts` bleibt bei 2 seit Start, dabei ca. **490 abgelehnte
  Schlafversuche pro Sekunde**. Der Chip läuft nur im 40-MHz-Leerlauf („SLEEP“ 72 %, 240 MHz 27 %).
  Keine Schlafsperre ist aktiv (`nicht_schlafen` 0 %).
- **Auftrag:** Grund der Ablehnung finden (Weckquelle, die beim Einschlafen schon aktiv ist – z. B.
  GPIO16 low als Pegel-Weckquelle, UART/USB, zu kurzer nächster Timer). Danach `pmlocks` erneut auswerten
  und Messung in `docs/laufzeit.md` eintragen.

### 2. Unerklärter Mehrverbrauch 60–70 mA (09.12., 11.12.)
- Ohne Nutzung springt der Verbrauch von ca. 15 auf 60–70 mA bis der Akku leer ist; Firmware-Verhalten
  dabei unverändert (gleiche Schlafanteile, keine Sperren, kein Hänger) → Verdacht Hardware.
- `hw.csv` läuft seit 12.12.; beim nächsten Auftreten vorher/nachher vergleichen (Temperaturen steigen mit
  dem Strom). Panel-Status 0x0A lässt sich über QSPI nicht lesen (liefert 0xFF).

### 3. AXP2101-IRQ (GPIO16 dauerhaft low)
- Schon umgesetzt: Status wird aus 0x48–0x4A gelesen, beim Start nur PWR-Tasten-IRQs in 0x41 aktiv,
  alle Flags mit 0xFF gelöscht. Trotzdem bleibt die Leitung low → Workaround: Abfrage alle 250 ms per I²C.
- **Offen:** Leitung im Leichtschlaf hochhalten (`rtc_gpio_pullup_en(GPIO_NUM_16)`), gelesene Bits im
  Handler sofort zurückschreiben, danach Abfrage entfernen. Hängt vermutlich mit Aufgabe 1 zusammen.

### 4. Restliche Tests
- Phase 3 Test 9 (Abbruch bei 1-min-Aufnahme), Phase 4 je 10 echte Notizen pro Handy.
- PC-Tests `make -C firmware/test_host test` seit den neuen Kategorien (Hani, Wichtig) nicht erneut
  ausgeführt – vor dem nächsten größeren Commit laufen lassen.

### 5. Kleinere Punkte
- `env.ps1` im Projektstamm anlegen (Python 3.13 + ESP-IDF laden).
- Grüner/weißer Bildschirm direkt nach dem Flashen (PWR-Neustart hilft) – vom Nutzer zurückgestellt.
- Scrollen ca. 12–15 Bilder/s (Streifenhöhe per `dispbuf N`, Messung per `fps`) – zurückgestellt.
- Bluetooth-Übertragung ca. 1 s je 1 s Audio (Ziel 0,5 s).

---

## Werkzeuge, Hardware & Eigenheiten

- **ESP-IDF 5.5.2, LVGL 9.6 (fest).** Unter `C:\Espressif`; Python **3.13** voranstellen (3.15 scheitert an
  `windows-curses`), nicht aus Git Bash:
  ```powershell
  $env:PATH="$env:LOCALAPPDATA\Python\pythoncore-3.13-64;"+$env:PATH
  $env:IDF_TOOLS_PATH='C:\Espressif'
  . C:\Espressif\frameworks\esp-idf-v5.5.2\export.ps1
  ```
  Build: `cd firmware && idf.py build` (Optimierung `-O2`, Display-Streifen 32 Zeilen).
- **Serielles Log** (nicht `idf.py monitor`): `python release/serial_log.py -p COM6 [--send <befehl>] -t <s> [-o datei]`
  (gleichwertig `tools/serial_log.py`). Befehle: `status`, `notes`, `power`, `powercsv`, `pmlocks`,
  `haenger`, `blelog`, `bletest [dunkel]`, `hw`, `hwcsv`, `fps`, `dispbuf N`, `pmu`, `settime <unix>`,
  `gain <dB>`, `vol <%>`.
- **USB / Flashen:** TinyUSB, VID 0x303A, PID 0x4021 (Log COM6). `python release/flash.py <image>`
  (1200-Baud-Trick → Download-Modus PID 0x1001 auf COM5). Hängt er dort: 
  `python -m esptool --chip esp32s3 -p COM5 --after hard_reset chip-id`. `flash.py` lässt NVS + phy_init
  stehen (Profil, Einstellungen, Kopplungen bleiben); `--alles` überschreibt auch diese. Laufendes
  `serial_log.py` vorher beenden. Notfall: BOOT halten, einstecken, loslassen.
- **Release-Abbild:** `cd firmware/build && python -m esptool --chip esp32s3 merge-bin -o sprachnotizen_<v>_merged.bin @flash_args`,
  nach `release/` kopieren, SHA-256 in `release/FLASHEN.md` eintragen. Aktuell `release/sprachnotizen_0.7.3_merged.bin`.
- **Speicher:** mit Bluetooth an nur ca. 31 KB größtes internes Stück frei → Display-Puffer fest intern
  (2 × 32 Zeilen), BLE-Puffer im PSRAM. „LE Set Data Length“ direkt beim Verbinden führt zu HCI-Timeout.
- **Android:** `cd android && ./gradlew testDebugUnitTest assembleDebug` mit
  `JAVA_HOME="C:\Program Files\Microsoft\jdk-21.0.13.103-hotspot"` und
  `ANDROID_HOME="%LOCALAPPDATA%\Android\Sdk"` (die JBR von Android Studio ist Java 25 → Toolchain-Fehler).
  adb: `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`. Whisper-Modelle liegen auch am PC unter
  `C:\Users\TestM\sprachnotizen-models\` (per `adb push` nach `Android/data/de.sprachnotizen.app/files/models/`).
  Nach Änderungen an `cpp/CMakeLists.txt` den Ordner `app/.cxx` löschen (CMake-Cache).
- **Pins:** Key3 GPIO18, PWR nur über AXP2101 (IRQ GPIO16), RTC INT GPIO13, Verstärker GPIO46,
  SD per SDMMC 1-Bit. Tasten im Gehäuse: links BOOT (Taste 1), Mitte PWR, rechts Key3.
- Waveshare-BSP als eigene Komponente `firmware/components/bsp_amoled216` (Änderungen in `SPRACHNOTIZEN.md`).
- Werksfirmware-Sicherung beim Nutzer: `C:\Users\TestM\werksfirmware_backup.bin` (16 MB).
- PC-Tests Firmware: `make -C firmware/test_host test`, Simulator `make -C firmware/test_host sim`.
- Schriften: `python tools/mkfont.py` (Pillow). Die UI-Schrift hat z. B. kein ○ und keine Pfeildreiecke.
- Git: Commits als „Claude <noreply@anthropic.com>“ (`git -c user.name=… -c user.email=…`), Push auf `main`.

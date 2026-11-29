# Phase 1 – Inbetriebnahme-Test

Ziel: Jede Baugruppe einmal nachweislich in Betrieb nehmen und die unklaren Pins (siehe `hardware.md`)
am Gerät klären.

## Ablauf

1. Werksfirmware sichern (siehe `hardware.md`). **Erst danach flashen.**
2. Bauen und flashen:
   ```bash
   cd firmware
   idf.py set-target esp32s3
   idf.py -p <Port> flash
   ```
3. Log mitschneiden und dabei die Uhr stellen:
   ```bash
   python tools/serial_log.py --settime -t 300 -o docs/phase1-log.txt
   ```

## Testliste

| # | Was | Erwartung | Ergebnis |
|---|---|---|---|
| 1 | Start | Piepton, Testbildschirm, keine roten Fehler unten | |
| 2 | Linke Gehäusetaste | Zeile „> …“ zeigt, welche Taste es ist, Zähler +1 | |
| 3 | Mittlere Gehäusetaste | dito | |
| 4 | Rechte Gehäusetaste | dito | |
| 5 | Touch: über den Bildschirm wischen | grüner Punkt folgt dem Finger, auch in den Ecken | |
| 6 | Key3 kurz antippen (< 0,4 s) | keine Datei angelegt | |
| 7 | Key3 halten, 5 s sprechen | Piepton hoch, AUFNAHME-Zeile mit Pegel für MIC1 und MIC2, Latenz < 500 ms, Piepton tief am Ende | |
| 8 | „Abspielen“ | Aufnahme ist verständlich | |
| 9 | Datei auf SD | `/rec/JJJJMMTT_HHMMSS.wav`, 16 kHz mono, langer Dateiname funktioniert | |
| 10 | „Ton“ | Piepton | |
| 11 | Uhrzeit | stimmt nach `--settime`, bleibt nach Neustart erhalten | |
| 12 | Akku | % und mV plausibel; „USB laedt“ beim Laden | |
| 13 | IMU „Lage“ | ca. 1000 mg auf der Achse, die nach oben zeigt | |
| 14 | IMU „INT1“, Gerät bewegen | Zähler „Bewegung erkannt“ steigt; **welcher GPIO-Flankenzähler steigt mit?** | |
| 15 | IMU „INT2“, Gerät bewegen | dito | |
| 16 | 1 Minute warten | RTC-INT +2; **welcher GPIO steigt mit?** | |
| 17 | PWR mehrmals drücken | **welcher GPIO steigt mit?** (= PMU-IRQ-Leitung) | |

Zum Schluss `python tools/serial_log.py --send status -t 3` aufrufen. Das gibt alle Zähler aus.

## Was die Ergebnisse entscheiden

- Pins für IMU-INT, RTC-INT, PMU-IRQ → werden in `board_pins.h` fest eingetragen und sind die Weckquellen
  für den Stromsparmodus (Phase 2/7).
- Hat die PMU keine IRQ-Leitung an einem GPIO, kann PWR den Chip nicht aus dem Schlaf wecken.
  Dann wird PWR im Schlaf nur indirekt bemerkt (z. B. über die Bewegungserkennung), oder wir pollen mit
  niedriger Rate. Das ist dann eine Abwägung zwischen Strom und Reaktionszeit.
- Mic-Pegel beider Kanäle → ob sich der Einsatz beider Mics lohnt (ESP-SR AFE in Phase 2).

## Ergebnisse (29.11.2026, Firmware 1c)

| # | Was | Ergebnis |
|---|---|---|
| 1 | Start, alle Chips am I2C-Bus | ✓ 0x18, 0x34, 0x40, 0x51, 0x5a, 0x6b |
| 2–4 | Tasten | ✓ links = BOOT, Mitte = PWR, rechts = Key3 |
| 5 | Touch | ✓ (ab 1c; vorher BSP-Fehler bei der LVGL-Sperre) |
| 6 | Key3 < 0,4 s | ✓ verworfen |
| 7 | Aufnahme 6,3 s | ✓ 6,4 s Datei, Start nach 2 ms |
| 8 | Abspielen | ✓ Stimme klar verständlich (ab 1d) |
| 10 | Piepton | ✓ hörbar |
| 12 | Akku | ✓ 100 % am USB (Betrieb ohne USB noch nicht geprüft) |
| 13 | IMU Lage | ✓ x=−33, y=82, z≈885 mg → Betrag ≈ 890 mg (ca. 11 % zu niedrig, später kalibrieren) |
| 9 | Dateiname auf SD | ✓ `/rec/20261129_112548.wav` |
| 11 | Uhrzeit | ✓ |
| 14 | IMU INT1 | ✓ GPIO17 |
| 15 | IMU INT2 | ✓ GPIO21 |
| 16 | RTC INT | ✓ GPIO13, alle 30 s |
| 17 | PMU-IRQ | ✓ GPIO16 |

### Erkenntnisse für Phase 2

- **Mic-Pegel:** Spitzen nur ca. 5 % bei normaler Sprache in ca. 30 cm Abstand (30 dB Verstärkung), die Aufnahme ist aber klar
  verständlich. Für Whisper: Verstärkung auf ca. 36 dB erhöhen und/oder Pegel normalisieren (Firmware oder App).
- **Start-Piepton wird mit aufgenommen** (Spitze 100 %): Aufnahme erst nach dem Piepton schreiben oder die ersten ~120 ms verwerfen.
- **PMU:** Alle LDOs an (0xff), ALDO1 = 3,3 V. Die Firmware setzt die Spannung jetzt wie der Waveshare-Board-Code.
- **Bewegungserkennung** löst bei 150 mg sehr oft aus → Schwelle und Auswertung (Anheben/Drehen statt Gehen) in Phase 2.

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

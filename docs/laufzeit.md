# Akkulaufzeit

Ziel laut Projektbeschreibung: mindestens 2 Arbeitstage mit 1000 mAh
(ca. 20 Aufnahmen/Tag, gelegentliches Lesen, Standby-Uhr) → im Mittel höchstens ca. 20 mA.

## Messung 1 – Firmware 0.3.0 (ohne Stromsparen)

| Datum | Ablauf | Ergebnis |
|---|---|---|
| 01.12.2026 | 10 Uhr voll geladen, liegen gelassen, 2× Uhr per Anheben | ca. 24 Uhr bei 4 %, Abschaltung → **ca. 14 h** |

Das entspricht etwa **70 mA im Mittel**. Ursachen (Firmware bis 0.3.0):
- Prozessor dauerhaft 240 MHz, mehrere Aufgaben fragen alle 2–20 ms ab (Tasten, PMU, USB-Kanal, Konsole)
- „Display aus“ war nur Helligkeit 0: AMOLED-Panel aktiv, LVGL zeichnet weiter
- Audio-Codecs ES8311/ES7210 und Lautsprecherverstärker dauerhaft an
- Touch-Controller tastet dauerhaft ab

## Firmware 0.3.1 – Stromsparen (aus Phase 7 vorgezogen)

| Maßnahme | Umsetzung |
|---|---|
| Prozessor | `esp_pm`: 40–240 MHz + automatischer Leichtschlaf (tickless idle). Volle Leistung nur bei Display an, Aufnahme, USB verbunden (`power_keep_awake`) |
| Display aus | AMOLED `DISPOFF` + `SLPIN`, LVGL-Task angehalten (`esp_lv_adapter_pause`), Touch-Controller im Reset |
| Audio | Codecs + Verstärker nur während Aufnahme/Ton/Wiedergabe, 3 s danach aus |
| Wecken | Pegel-Interrupts statt Abfrage: Key3 (GPIO18), PMU/PWR (GPIO16), Bewegung (GPIO17) |
| Ablaufsteuerung | bei Display aus nur 1× pro Minute aktiv (Akku prüfen) |
| USB | ohne Kabel schlafen USB-Task und Konsole; mit Kabel bleibt der Rekorder wach (lädt) |

Erwartung im Ruhezustand: wenige mA (Leichtschlaf mit PSRAM, SD-Karte im Leerlauf,
IMU-Bewegungserkennung). Das muss gemessen werden.

## Messverfahren

Die Firmware schreibt alle 15 Minuten eine Zeile nach `/sdcard/power.csv`:

```
unix;prozent;mV;laedt;usb;laufzeit_min;display_an_s;display_ein;weck_taste;weck_pmu;weck_imu;anlass
```

- Akku voll laden, Kabel ab, normal benutzen oder liegen lassen.
- Am Ende SD-Karte auslesen oder `python serial_log.py --send power -t 3` (zeigt den aktuellen Stand).
- Aus Spannungs-/Prozentverlauf und `laufzeit_min` ergibt sich der mittlere Verbrauch;
  `display_an_s` und die Weck-Zähler zeigen, wodurch er entsteht (z. B. Fehlauslösungen der Bewegung).

Genauer geht es mit einem USB-Strommessgerät zwischen Akku und Gerät (später, Phase 7).

## Messung 2 – Firmware 0.3.1

(folgt)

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

### Test Aufwachen – 06.12.2026 (Firmware 0.3.1, Abbild aus `release/`)

| Prüfung | mit Kabel | ohne Kabel (Leichtschlaf) |
|---|---|---|
| PWR weckt | ✓ | ✓ |
| Key3 aus „Display aus“ → Aufnahme gespeichert | ✓ 4,4 s | ✓ 4,9 s (Vollständigkeit am Gerät nicht prüfbar: keine Wiedergabe) |
| Anheben → Uhr | ✓ | ✓ |
| Absturz/Neustart | nein | nein |
| Kabel ab/an | USB meldet sich selbst wieder an | |

Befunde:
- **Bild nach dem Aufwachen unvollständig:** unterer Rand nur grün ohne Text, Elemente oben links/rechts
  fehlen, bis eine Taste gedrückt wird. Ursache: `disp_sleep(true)` schickt beim CO5300 mit Reset-Pin
  zusätzlich DSTBON (Tiefschlaf) → Bildspeicher weg; beim Wecken Reset + komplette Init-Sequenz (daher
  die `co5300_spi`-Warnungen zu 3Ah/36h/29h und ca. 0,75 s Verzögerung). `esp_lv_adapter_refresh_now`
  zeichnet nur geänderte Bereiche.
  - 0.3.2: `power_display()` invalidiert vor dem Neuzeichnen den ganzen Bildschirm → Bild vollständig ✓,
    aber kurzes grünes Aufblitzen (Init-Sequenz setzt Helligkeit 0xFF + DISPON, bevor neu gezeichnet ist).
  - 0.3.3: `bsp_display_panel_sleep()` sendet DISPOFF+SLPIN / SLPOUT+DISPON selbst, ohne DSTBON →
    keine Neu-Init, kein Aufblitzen, keine `co5300_spi`-Warnungen ✓ (PWR und Anheben, mit/ohne Kabel).
    Mehrverbrauch Schlaf statt Tiefschlaf: in Messung 2 beachten.
- Weck-Zähler Key3 blieb 0, obwohl aus „Display aus“ aufgenommen wurde – prüfen, ob die Tastenaufgabe
  wirklich schläft (PMU-IRQ-Leitung frei?), sonst Abfrage alle 10 ms.
- Bewegung: 29 Weckungen in 6 min Hantieren, 2 Fehlauslösungen – bei Messung 2 beobachten.
- Profil stand nach dem Flashen auf 1 statt vorher 2 – wird das Profil beim Neustart nicht übernommen?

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

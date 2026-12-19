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
- Am Ende auslesen: ab Firmware 0.5.1 `python serial_log.py --send powercsv -t 15 -o power.log`
  (ganze Datei zwischen `POWERCSV BEGIN`/`END`), aktueller Stand: `--send power -t 3`.
- Aus Spannungs-/Prozentverlauf und `laufzeit_min` ergibt sich der mittlere Verbrauch;
  `display_an_s` und die Weck-Zähler zeigen, wodurch er entsteht (z. B. Fehlauslösungen der Bewegung).

Genauer geht es mit einem USB-Strommessgerät zwischen Akku und Gerät (später, Phase 7).

## Messung 2 – Firmware 0.3.1

(folgt)

## Messung 3 – Alltag 07.12.2026, Firmware 0.5.0

Rohdaten: `docs/messungen/power_2026-12-07.csv` (Zeiten unten in MEZ). Nennkapazität 1000 mAh angenommen;
die Prozentanzeige des AXP2101 springt zeitweise (z. B. 15:13–15:43: −15 % in 30 min), Einzelwerte daher
nur grob, Summen über mehrere Stunden sind belastbarer.

| Abschnitt | Dauer | Akku | Display an | Weckungen IMU | mittlerer Strom |
|---|---|---|---|---|---|
| 07.12. 00:29–09:59, liegt (Nacht) | 9,5 h | 97 → 69 % | 22 s | 3 | **ca. 30 mA** |
| 10:00–13:14, wenig benutzt | 3,2 h | 69 → 61 % | 2,5 min | 52 | ca. 25 mA |
| 13:14–20:38, getragen/benutzt | 7,4 h | 61 → 4 % | ca. 14 min | ca. 5000 | ca. 75 mA |
| gesamt 00:29–20:38 | 20,2 h | 97 → 4 % | | | **ca. 46 mA** |
| Abend 22:02–00:17 (nach Laden) | 2,3 h | 92 → 85 % | 2 min | ca. 1600 | ca. 30 mA |

Ergebnis: **ca. 20 h statt der geforderten 2 Arbeitstage.** Zwei getrennte Ursachen:

1. **Grundverbrauch ohne jede Aktivität ca. 25–30 mA** (Nacht: Display 22 s, 3 Weckungen). Leichtschlaf
   sollte wenige mA brauchen – der Rekorder schläft also kaum oder etwas zieht dauerhaft Strom.
   Kandidaten: Abfrage alle 250 ms wegen der hängenden PMU-Leitung, ein gehaltener `esp_pm`-Lock,
   Panel im Schlaf statt Tiefschlaf (seit 0.3.3), SD-Karte, nicht abgeschaltete Versorgungen (ALDO/BLDO
   des AXP2101 für Codec, Touch, IMU).
2. **Bewegungsweckungen beim Tragen: 500–700 pro Stunde** (eine alle 5–7 s), aber nur ca. 1 von 100
   schaltet das Display ein. Jede Weckung kostet Rechenzeit – die Erkennung muss beim Tragen viel
   seltener wecken (Schwelle/Dauer im IMU, Pause nach Fehlauslösung).

Weitere Befunde:
- **Unerwarteter Neustart 07.12. 14:58** bei 47 % (Zähler auf 0, Anlass „start“). Grund unbekannt –
  `power.csv` speichert den Reset-Grund noch nicht.
- 20:38 zwei Neustarts bei 4 % (3,46 V): vermutlich Unterspannung, erwartbar.

Nächste Schritte: Reset-Grund und Leichtschlaf-Anteil (`CONFIG_PM_PROFILING`) mitschreiben, dann
Grundverbrauch gezielt senken; Bewegungserkennung entprellen.


## Firmware 0.5.2 – Bewegungserkennung abschaltbar, Uhr per Taste 1

- Menü „Uhr bei Bewegung: aus“ schaltet jetzt wirklich ab: IMU in den Power-down, Weck-Pin aus, keine
  Weckungen mehr (vorher unterdrückte „aus“ nur die Uhr, gemessen und geweckt wurde weiter).
  Neue Geräte starten mit „aus“; vorhandene Einstellungen bleiben, also einmal im Menü umschalten.
- **Taste 1 (BOOT, GPIO0)** zeigt die Uhr wie beim Anheben (Dauer wie eingestellt), nochmal drücken = aus.
  Zählt in `power.csv` unter `weck_taste` mit.
- Nächste Messung: gleicher Alltag mit Bewegung aus → zeigt, wie viel vom Tagesverbrauch die
  Bewegungsweckungen waren und wie hoch der Grundverbrauch allein ist.

## Hänger (07.12. ca. 14:58 und 08.12. ca. 00:18)

Zweimal reagierte der Rekorder auf keine Eingabe mehr und wurde von Hand neu gestartet. Am 08.12. hat die
Akku-Aufgabe um 00:17 noch ihre Zeile geschrieben, das System lief also, nur Bedienung/Anzeige standen –
vermutlich eine Verklemmung (z. B. LVGL-Sperre, Display-Umschaltung oder Notizen-Sperre), kein Absturz.

Firmware 0.5.3: **Hänger-Wächter.** app- und input-Aufgabe melden jeden Schritt; steht eine zu lange
(app 150 s, input 60 s), schreibt der Rekorder Aufgabe, Schritt und Ereignis nach `/sdcard/haenger.txt`
und startet selbst neu. Auslesen: `python release/serial_log.py --send haenger -t 5`.
`power.csv` vermerkt außerdem den Startgrund (`start:ein`, `start:software`, `start:absturz`,
`start:watchdog`, `start:unterspannung` …).
Schritte app: 1 warten, 2 LVGL-Sperre holen, 3 Ereignis (arg = Ereignistyp), 4 tick, 5 Display schalten.
Schritte input: 1 schläft, 2 geweckt, 3 Tasten abfragen.

## Messung 4 – Alltag 08.12.2026, Firmware 0.5.3, Bewegungserkennung aus

Rohdaten: `docs/messungen/power_2026-12-08.csv`. Kein Hänger, kein Neustart (Laufzeit am Ende 23,4 h am Stück,
`haenger.txt` leer). Einmal kurz geladen beim Abgleich (13:12, +3 %).

| Abschnitt | Dauer | Akku | Display an | Key3/BOOT | mittlerer Strom |
|---|---|---|---|---|---|
| 08.12. 01:27–09:12, liegt (Nacht) | 7,8 h | 95 → 88 % | 0 s | 0 | **ca. 9 mA** (07.12.: ca. 30 mA) |
| 09:12–13:12, benutzt | 4 h | 88 → 83 % | ca. 6 min | 17 | ca. 13 mA |
| 13:27–23:57, benutzt | 10,5 h | 86 → 66 % | ca. 2 min | 23 | ca. 19 mA |
| gesamt 00:43–23:57 (ohne Ladung) | 23,2 h | −36 % | ca. 10 min, 41× | 55 | **ca. 15 mA** |

Ergebnis: **Verbrauch etwa auf ein Drittel gesunken (46 → 15 mA); hochgerechnet ca. 2,5–2,8 Tage** –
das Ziel von 2 Arbeitstagen ist erreicht (Prozentanzeige unter ca. 20 % fällt erfahrungsgemäß schneller).

Auffällig: Auch nachts sank der Verbrauch von ca. 30 auf ca. 9 mA, obwohl es am 07.12. nachts nur
3 gezählte Bewegungsweckungen gab. Der Bewegungssensor im Wake-on-Motion-Betrieb hat also auch ohne
echte Bewegung viel gekostet – vermutlich durch Pegelwechsel am INT-Pin ohne WoM-Flag, die geweckt,
aber nicht gezählt wurden (`Pegel ohne Flag` im Log). Bleibt die Bewegungserkennung aus, spielt das keine Rolle.

Offen: Tagsüber (ca. 19 mA) liegt der Verbrauch über der Nacht, obwohl das Display nur kurz an war –
teils Prozentanzeige (nicht linear), teils Aufnahmen/Abgleiche. Weitere Einsparung später (Phase 7).


## Messung 5 – 09.12.2026, Firmware 0.6.0, liegt ungenutzt

Rohdaten: `docs/messungen/power_2026-12-10.csv`. Laut Nutzer: 08.12. ca. 12 Uhr 95 %, 09.12. ca. 10 Uhr 7 %, ohne Nutzung.

| Abschnitt | Dauer | Akku | Display an | Weckungen | mittlerer Strom |
|---|---|---|---|---|---|
| 09.12. 00:22 (Start nach USB) – 12:37, liegt | 12,3 h | 92 → 8 % (4028 → 3497 mV) | 0 s | Taste 0, PMU 0 | **ca. 60–65 mA** |
| 13:41 (Neustart nach **Absturz**) – 19:26 | 5,7 h | 28 → 5 % | ca. 40 s | wenige | ca. 35 mA |
| 20:10 – 23:55, liegt | 3,8 h | 67 → 67 % (3913 → 3864 mV) | 0 s | 0 | **ca. 8–10 mA** (normal) |

Befund: Nach dem Start um 00:22 hat der Rekorder 12 Stunden lang **gar nicht mehr geschlafen**
(Verbrauch wie dauerhaft wach, keine Weckungen, Display aus). Danach – gleiche Firmware, gleiche
Lage – wieder normal. Es hängt also eine Schlafsperre fest, nicht ein Sensor. Die bisherige
Protokollierung zeigt nicht, welche. Dazu ein Absturz um ca. 13:41 (kein Hänger: `haenger.txt` leer).

Maßnahmen in 0.7.0:
- `power.csv`: im Anlass steht jetzt, wer wach hält (`15min w=XX`, Bits: 1 Display, 2 Aufnahme, 4 USB, 8 Bluetooth).
- `/sdcard/pmlocks.txt` (Befehl `pmlocks`): alle 15 min die Statistik aller Schlafsperren (`CONFIG_PM_PROFILING`).
- Absturz: Core-Dump in eigener Flash-Partition, Kurzfassung (Aufgabe, Adresse, Aufrufkette) in `haenger.txt`.
- Bewegungssensor ganz aus (wird beim Start abgeschaltet), Einstellungen dazu aus dem Menü entfernt.
- USB-Abbruch mitten im Abgleich (10.12. ca. 00:00, ging nur nach Neustart wieder): Kommt das Handy trotz
  Kabel 30 s nicht zurück, startet der Rekorder selbst neu (nicht während einer Aufnahme) und vermerkt es in `haenger.txt`.

## Messung 4: Firmware 0.7.4 im Alltag (15.12. 18:00 – 19.12. 09:40)

| Zeitraum | Dauer | Akku | Nutzung | Ø Strom (1000 mAh) |
|---|---|---|---|---|
| 15.12. 18:00 – 19.12. 09:40, ohne Neustart | 87,7 h (3,7 Tage) | 99 → 7 % | 4 Aufnahmen, Abgleiche | **ca. 10,5 mA** |
| zum Vergleich 0.7.3: 12.12. 18:00 – 14.12. 03:30 | 33,5 h | 96 → 13 % | Alltag | ca. 25 mA |

- Leichtschlaf: gleichmäßig ca. 5 400–5 700 Schlafphasen je 15 min (≈ 6/s), **0 Ablehnungen**
  (0.7.3: ca. 490 Ablehnungen/s, 7–32 Schlafphasen in Tagen). Chip im Ruhezustand 15–19 °C statt 23 °C.
- PMU-IRQ-Leitung die ganze Zeit low (`pmu_haengt=1`) – stört den Schlaf nicht mehr, PWR wird alle 250 ms abgefragt
  (Großteil der ≈ 6 Weckungen/s).
- Scheinbare „Einbrüche“ (z. B. 18.12. 13:40–17:40: 52 → 31 %) liegen bei denselben Spannungen wie früher
  (≈ 4,0 V und ≈ 3,75 V) und treten trotz Schlaf und normaler Temperatur auf → Knick der Prozentanzeige
  der PMU (Kennlinie), kein Mehrverbrauch. Die Einbrüche vom 09.–15.12. waren daher teils Anzeige, teils
  fehlender Schlaf.
- Nächster Hebel: hängende PMU-Leitung lösen → 250-ms-Abfrage entfällt (weniger Weckungen).

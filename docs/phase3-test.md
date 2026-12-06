# Phase 3 – USB-Abgleich, Kopplung, Android-App

Firmware 0.3.0, App 0.3.0. In Phase 3 holt die App nur das Audio; Transkription folgt in Phase 4,
Texte zurück an den Rekorder in Phase 5.

## Wichtig: USB ändert sich

Ab dieser Firmware meldet sich der Rekorder als **TinyUSB-Kombigerät** (Log-Port + Abgleich-Kanal).
- Der Log-Port bekommt unter Windows wahrscheinlich eine **neue COM-Nummer** (Geräte-Manager:
  „Sprachnotizen Log“ bzw. „USB Serial Device“).
- **Flashen** ab jetzt mit `flash.py`: Es startet den Rekorder selbst im Download-Modus neu.
- Notfall: BOOT halten, USB-C einstecken, loslassen → Download-Modus (alte COM-Nummer), dann `flash.py`.

## Installation

1. Firmware einmalig noch auf dem alten Weg (der Rekorder läuft noch mit Phase 2):

```bash
python -m esptool --chip esp32s3 -p COM5 write-flash 0 sprachnotizen_phase3_merged.bin
```

2. Neuen COM-Port im Geräte-Manager ablesen, Log starten:

```bash
python serial_log.py --settime -t 600 -o log3.txt
```

3. App: `sprachnotizen-0.3.0.apk` aufs Privathandy kopieren und öffnen (Installation aus
   unbekannter Quelle erlauben). Beim ersten Start „Privat“ wählen, Benachrichtigungen erlauben.

## Testliste

| # | Test | Erwartung |
|---|---|---|
| 1 | Rekorder startet mit 0.3.0 | Liste wie bisher; Log zeigt `T3: BEREIT 0.3.0 … usb=ESP_OK` |
| 2 | 2 Notizen im Profil **Privat**, 1 Notiz im Profil **Arbeit** aufnehmen | 3× „⏳ wartet auf Abgleich“ |
| 3 | Rekorder per USB-C ans Privathandy | Android fragt „Sprachnotizen öffnen?“ → OK (gern „immer“) |
| 4 | Kopplung | App zeigt 6-stelligen Code; Rekorder zeigt „Neues Handy: Privat“ mit **demselben** Code → „Koppeln“ |
| 5 | Abgleich | Rekorder: „Abgleich … 1/2“, dann „✓ 2 Aufnahmen übertragen“. App: 2 Aufnahmen, antippen spielt ab |
| 6 | Profiltrennung | Die Arbeit-Notiz ist **nicht** auf dem Privathandy; auf dem Rekorder steht sie weiter auf „wartet“ |
| 7 | Privat-Notizen auf dem Rekorder | „✓ übertragen, Text folgt“ |
| 8 | Abstecken und wieder anstecken | App startet, meldet „nichts Neues“, keine erneute Kopplung |
| 9 | Abbruch: lange Aufnahme (1 min), beim Abgleich nach 1–2 s abstecken, wieder anstecken | Abgleich läuft weiter, Aufnahme vollständig |
| 10 | Menü → Gekoppelte Handys | Privathandy steht drin; „Entkoppeln“ → beim nächsten Anstecken neue Kopplung |
| 11 | Kopplung ablehnen | App: „Kopplung am Rekorder abgelehnt“, keine Übertragung |
| 12 | Flashen mit `flash.py` | Rekorder startet in den Download-Modus, flasht, startet neu |

Arbeitshandy: wenn verfügbar, gleich mit „Arbeit“ koppeln → nur die Arbeit-Notiz kommt dort an.

## Automatische Tests

- Firmware (PC): `make -C firmware/test_host test` – 251 Prüfungen, u. a. Protokoll-Parser,
  Kopplung, abgelehntes/fremdes Handy, Anmeldung, Profiltrennung, Audio in Blöcken.
- App (PC): `./gradlew testDebugUnitTest` – Testvektoren gegen die Firmware, Parser, Tagesgruppierung,
  Abgleich gegen nachgebildeten Rekorder (Kopplung, Ablehnung, falsches Profil, falsches Geheimnis,
  Fortsetzen nach Abbruch).

## Ergebnis – 06.12.2026 (Firmware 0.3.3, App 0.3.0 neu gebaut, Pixel 8 Pro / Android 17)

Laut Nutzer alle Tests in Ordnung. Aus Handy-Log und App-Daten nachvollzogen:

| # | Ergebnis |
|---|---|
| 3–5 | 20:35 angesteckt → App startet von selbst, Kopplung, 2 Privat-Notizen übertragen (5,1 s / 5,0 s) |
| 6 | ✓ in der App nur `private`-Notizen, keine der 3 Arbeit-Notizen |
| 8 | 20:36 erneut angesteckt → keine neue Kopplung |
| 9 | 1-min-Aufnahme (57,7 s) vollständig übertragen, lückenlos bis zum Ende. Abbruch mitten in der Übertragung am Gerät nicht zu treffen (1,8 MB in < 12 s) – abgedeckt durch App-Unit-Test „Fortsetzen nach Abbruch“ |
| 10/11 | 20:37 nach Entkoppeln erneut angesteckt → App: „Kopplung am Rekorder abgelehnt“ ✓ |
| 12 | ✓ `flash.py` mehrfach (0.3.1–0.3.3) |

- App-Korrektur: Oberfläche lag unter der Statusleiste (Android 15+ immer randlos) → `safeDrawingPadding()`.
- WAV-Dateien in der App vollständig (Dateigröße = Kopf), 16 kHz mono. **Jede Aufnahme beginnt mit einem
  Knack:** erste 50 ms voll ausgesteuert (32767), klingt in ca. 150 ms ab. Vermutlich Einschaltknacken
  der Codecs, die seit 0.3.1 erst bei Tastendruck eingeschaltet werden.
- Vorher installierte App (29.11.) war anders signiert → deinstalliert, ab jetzt Debug-Schlüssel dieses PCs.
- **Behoben in Firmware 0.3.4** (`firmware/main/audio.c`), geprüft an 2 Aufnahmen über die App:
  - Einschaltknacken: Hochpass 80 Hz + nach frischem Einschalten der Codecs 70 ms stumm, 20 ms einblenden
    → Anfang jetzt max. 60 (vorher 32767).
  - Bestätigungspiep (1200 Hz, 90 ms) übersteuerte jede Aufnahme bei ca. 0,4 s → wird ausgeblendet,
    Log „Piep ausgeblendet: 368–493 ms“. Dort jetzt 0.
  - Noch sichtbar: kurzer Klick (ca. 2 ms, Vollausschlag) ganz am Ende einer 0,9-s-Aufnahme –
    vermutlich das mechanische Loslassen von Key3. Bei der 3,7-s-Aufnahme nicht.

## Ergänzungen – 06.12.2026 abends (Firmware 0.3.5, App 0.3.2)

- **Löschen** (vorerst nur lokal, Mitlöschen über den Abgleich folgt mit Phase 5):
  - Rekorder: Notiz-Ansicht → „Aufnahme löschen“, zweites Tippen binnen 4 s bestätigt. Gesperrt, solange
    das Handy verbunden ist. Erst `notes.jsonl` schreiben, dann WAV löschen.
  - App: lange auf eine Aufnahme tippen → Rückfrage → „Löschen“ (nur auf dem Handy). ✓ am Handy geprüft.
- **Wiedergabe in der App:** ▶/⏸-Knopf je Aufnahme, Fortschrittsbalken zum Spulen, Zeit „0:12 / 0:58“,
  pausiert im Hintergrund. ✓ am Handy geprüft.
- Löschen am Rekorder (0.3.5) ✓ am Gerät bestätigt.

## Firmware 0.3.6 / 0.3.7 – 06.12.2026 spät

- **Profil/Kopplung nach dem Flashen weg:** lag nicht an der Firmware, sondern daran, dass das Abbild die
  NVS-Partition mit 0xFF überschrieb. `tools/flash.py` spart 0x9000–0xFFFF jetzt aus. ✓ (Profil 2 und
  Kopplung blieben bei 0.3.6 und 0.3.7 erhalten)
- **Knacken beim Loslassen von Key3:** die letzten 50 ms jeder Aufnahme werden abgeschnitten (`audio.c`,
  `TRIM_END_MS`). ✓ angehört, Knacken weg.
- **Eingabe schlief nie (Key3-Weckzähler 0):** die PMU-IRQ-Leitung GPIO16 bleibt low, obwohl INTSTS1–3 = 00
  lesen; die Eingabe fragte deshalb alle 10 ms ab. 0.3.7: hängt die Leitung, weckt nur Key3, PWR wird alle
  250 ms per I2C abgefragt. ✓ PWR schaltet das Display weiter zuverlässig. Ursache der hängenden Leitung offen.
- **USB nach Umstecken nicht erkannt (Rechner und Handy, half nur Neustart):** Abziehen sieht für den
  Rekorder wie USB-Suspend aus, er schläft danach; der ESP32-S3 kann aus dem Leichtschlaf nicht über USB
  geweckt werden und verpasst die Anmeldung. 0.3.7 fragt VBUS bei der PMU ab, bleibt bei eingestecktem
  Kabel wach, meldet sich neu an (Wiederholung alle 8 s, mit Netzteil nach 30 s wieder Schlaf).
  ✓ Handy verbindet ohne Neustart – sobald das Handy entsperrt ist (Android gibt USB erst dann frei).


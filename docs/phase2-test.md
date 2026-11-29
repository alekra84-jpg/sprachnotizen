# Phase 2 – Aufnahme, Oberfläche, Profile, Standby-Uhr

Firmware 0.2.0. Bildschirmvorschau ohne Gerät: `make -C firmware/test_host sim` (Bilder in
`firmware/test_host/sim/out/`). Logik-Tests: `make -C firmware/test_host test`.

## Bedienung

| Was | Wie |
|---|---|
| Aufnehmen | rechte Taste (Key3) halten. Nach 0,4 s Piepton + Aufnahmebildschirm. Loslassen = speichern. Kürzer als 0,4 s = verworfen. Funktioniert auch bei dunklem Display. |
| Display an/aus | PWR (Mitte) kurz. Nach 20 s ohne Berührung geht es von selbst aus. |
| Abgleich | PWR doppelt oder „⟳ Abgleichen“. Noch ohne Funktion (USB in Phase 3, Bluetooth in Phase 6). |
| Profil wechseln | Profilfeld oben links antippen → Arbeit / Privat wählen. Nur dort. |
| Notiz lesen | Karte antippen → Vollansicht, wird als gelesen markiert. ← zurück. |
| Profil einer Notiz ändern | In der Vollansicht „Nach … verschieben“, nur solange sie noch auf den Abgleich wartet. |
| Standby-Uhr | Display aus, Gerät anheben und zum Ablesen drehen → Uhr für 8 s. Antippen oder PWR → Liste. |
| Menü | Liste zeigt (aktives Profil / beide), Piepton, Uhr bei Bewegung, Anzeigedauer 5–15 s, Empfindlichkeit, Auto-Abgleich |

## Testliste

Mitschnitt starten (Uhr wird dabei gestellt):

```bash
python serial_log.py -p COM5 --settime -t 600 -o log2.txt
```

| # | Test | Erwartung |
|---|---|---|
| 1 | Start | Liste „Arbeit“ in Blau, „Noch keine Notizen“ |
| 2 | Key3 kurz antippen | nichts passiert, keine Notiz |
| 3 | Key3 halten, 5 s sprechen, loslassen | Piepton, blau getönter Aufnahmebildschirm mit Zeit, Piepton, Liste „Heute · …“ mit „⏳ wartet auf Abgleich (0:05)“, Hinweis „Gespeichert“ |
| 4 | PWR kurz → Display aus, dann Key3 halten | Display geht direkt mit Aufnahmebildschirm an |
| 5 | Profilfeld antippen → Privat | alles grün, kurzer Ton, Liste nur mit Privat-Notizen, Statusleiste „⏳“ zählt nur Privat |
| 6 | Neustart (Kabel ab/an) | Privat ist weiter aktiv, Notizen sind noch da |
| 7 | Wartende Notiz öffnen → „Nach „Arbeit“ verschieben“ | Notiz verschwindet aus Privat, taucht unter Arbeit auf |
| 8 | Menü → Liste zeigt → Beide | Karten mit farbigem Profilpunkt |
| 9 | 20 s nichts tun | Display geht aus |
| 10 | PWR doppelt | Display an, Hinweis „Abgleich folgt …“ |
| 11 | Display aus, Gerät liegt. Anheben und zu dir drehen | Uhr (gedimmt) mit Datum, nach 8 s aus |
| 12 | Gerät 1 Minute in der Hosentasche, normal gehen | Uhr soll **nicht** angehen (im Log: Zeilen `BEWEGUNG … -> UHR` zählen) |
| 13 | Empfindlichkeit niedrig/hoch probieren | hoch reagiert auf kleinere Drehungen |

Zum Schluss: `python serial_log.py -p COM5 --send status --send notes -t 3 -o log2.txt`

## Bekannte Grenzen in Phase 2

- Kein Stromsparmodus: Das Display wird nur dunkel geschaltet, der Chip läuft weiter (Phase 7).
- Abgleich, Kopplung und Texte vom Handy folgen ab Phase 3.
- Die Liste zeigt höchstens die 80 neuesten Notizen eines Profils.

## Ergebnisse (29.11.2026)

| # | Test | Ergebnis |
|---|---|---|
| 3 | Aufnahme | ✓ Start nach 6 ms, Notiz „wartet auf Abgleich“ |
| 5 | Profilwechsel | ✓ |
| 6 | Neustart | ✓ aktives Profil und Notizen bleiben erhalten |
| 7 | Verschieben ins andere Profil | ✓ |
| 8 | Liste zeigt „Beide“ | ✓ |
| 9 | Display aus nach 20 s | ✓ |
| 10 | PWR doppelt / Abgleichen | ✓ Hinweis (Platzhalter bis Phase 3/6) |
| 11 | Uhr beim Anheben/Drehen | ✓ 8 von 8 (81–109°), Drehungen bis 18° ignoriert |
| – | Ruhezustand | ✓ ab 2b: keine Meldungen mehr in 100 s Ruhe (in 2.0 alle 0,57 s Selbstauslösung) |
| 12 | Taschentest beim Gehen | ✓ ca. 2 min in der Hosentasche: keine Uhr, auch keine Sensor-Meldung (in Phase 7 bei der Strommessung prüfen) |

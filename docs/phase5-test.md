# Phase 5 – Texte zurück, Änderungen, Löschen (Firmware 0.5.0, App 0.5.0)

Voraussetzung: Rekorder mit 0.5.0 geflasht, App 0.5.0 installiert, Handy gekoppelt, Whisper-Modell vorhanden.

## Am Schreibtisch (ca. 10 min)

| # | Schritt | Erwartung | Ergebnis |
|---|---|---|---|
| 1 | 2 Notizen aufnehmen („Idee …“, „Einkauf …“), Rekorder anstecken | App holt Audio, wandelt um; beim nächsten Abgleich (automatisch nach der Umwandlung) „2 Texte zurückgeschickt“ | |
| 2 | Am Rekorder die Liste öffnen | Beide Notizen mit Kategorie (Farbe/Wort) und Text statt „wird umgewandelt“ | |
| 3 | In der App einen der Texte ändern, Rekorder neu anstecken | „1 Änderung übertragen“, am Rekorder steht der neue Text | |
| 4 | In der App eine Notiz löschen, Rekorder anstecken | „1 Löschung abgeglichen“, Notiz am Rekorder weg | |
| 5 | Am Rekorder (ohne Kabel) eine übertragene Notiz löschen, dann anstecken | „1 Löschung abgeglichen“, Notiz in der App weg | |
| 6 | Am Rekorder eine noch nicht übertragene Notiz löschen | Nur am Rekorder weg, App merkt nichts (gab es dort nie) | |
| 7 | Rekorder während „Sende Text …“ abziehen, wieder anstecken | Nichts doppelt, nichts verloren; Rest geht beim zweiten Mal | |

Seriell (optional, `python serial_log.py`): „T5: Text für … übernommen“, „T2: Notiz … gelöscht“.

## Alltag + Akkumessung (ein Tag)

1. Rekorder voll laden (Anzeige 100 %), morgens Kabel ab – Uhrzeit notieren.
2. Normal benutzen: Notizen aufnehmen, ab und zu am Handy abgleichen (Kabel kurz an – zählt als Laden,
   die Auswertung rechnet die Ladephasen heraus, `laedt`/`usb` in `power.csv`).
3. Abends: Uhrzeit und Akkustand notieren, Rekorder an den PC, `power.csv` holen
   (`python serial_log.py --send power -t 3` zeigt den aktuellen Stand; die Datei liegt auf der SD-Karte).
4. Auffälligkeiten notieren: falsche Kategorie, Text am Rekorder abgeschnitten/falsche Umlaute,
   Notizen doppelt oder verschwunden, Rekorder wacht nicht auf, Handy erkennt Rekorder nicht.

Auswertung: `docs/laufzeit.md` (Messung im Alltag).

## Ergebnisse

08.12.2026, Firmware 0.5.3, App 0.5.0, Privathandy: Test vom Nutzer im Alltag durchgeführt, keine
Auffälligkeiten gemeldet. Stand am Rekorder danach: 12 Notizen, alle „fertig“ mit Text und Kategorie
(2× Einkauf, 1× Idee, 9× Sonstiges), keine wartende Aufnahme, Audio jeweils nach dem Text gelöscht.
Kein Hänger über 23 h.

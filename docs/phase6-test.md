# Phase 6 – Abgleich per Bluetooth (Firmware 0.7.0, App 0.7.0)

Voraussetzung: Rekorder mit 0.7.0, App 0.7.0, Handy bereits **per USB gekoppelt** (Profil), Whisper-Modell vorhanden,
Bluetooth am Handy an. Android 12 oder neuer.

## Einrichten (einmalig, ca. 2 min)

| # | Schritt | Erwartung | Ergebnis |
|---|---|---|---|
| 1 | Rekorder ohne Kabel: Taste 1 (BOOT) doppelt drücken | Toast „Bluetooth 2 min an …“, Banner „Bluetooth an – warte auf Handy …“ | |
| 2 | App → ⚙ → „Rekorder per Bluetooth einrichten …“ | Berechtigung „Geräte in der Nähe“ erlauben; System-Dialog zeigt „Sprachnotizen“ | |
| 3 | Rekorder auswählen | Android fragt einmal nach Bluetooth-Kopplung → bestätigen; Toast „Bluetooth eingerichtet …“ | |
| 4 | 2 min warten, nichts tun | Banner am Rekorder verschwindet (Bluetooth ganz aus) | |

## Abgleich ohne Kabel

| # | Schritt | Erwartung | Ergebnis |
|---|---|---|---|
| 5 | Notiz (ca. 20 s) aufnehmen, App geschlossen, Handy gesperrt; am Rekorder Taste 1 doppelt | Nach wenigen Sekunden „Abgleich …“ am Rekorder; Audio in ca. 10 s übertragen | ✓ 10.12. (am Kabel per `bletest`): 3 Notizen, 11 s Audio in ca. 12 s |
| 6 | Weiter warten | App wandelt um, Text kommt in derselben Verbindung zurück; Rekorder zeigt „✓ …“, Bluetooth geht aus | ✓ 10.12.: 3 Texte nach ca. 26 s zurück, Bluetooth 5 s nach Trennen aus |
| 7 | In der App einen Text ändern, am Rekorder Taste 1 doppelt | „1 Änderung übertragen“, ohne die App zu öffnen | |
| 8 | Während des Abgleichs Kabel anstecken | USB hat Vorrang, nichts doppelt/verloren | |
| 9 | Zweites, nur per Bluetooth bekanntes Handy versucht zu koppeln | Abgewiesen: „Neues Handy bitte einmal per USB-Kabel koppeln“ | (optional) |

Seriell (`python release/serial_log.py`): „Bluetooth an“, „verbunden“, „verschlüsselt“, „Bluetooth aus“.

## Akku / Diagnose (Alltag)

- `python release/serial_log.py --send powercsv -t 15` – Anlass zeigt jetzt `15min w=XX` (wer wach hält:
  1 Display, 2 Aufnahme, 4 USB, 8 Bluetooth). Liegt der Rekorder und steht dort nicht `w=00`, ist das der Fehler.
- `--send pmlocks -t 10` – Statistik der Schlafsperren alle 15 min.
- `--send haenger -t 5` – Hänger, Abstürze (mit Aufrufkette), USB-Selbstneustart.

## Außerdem in 0.7.0

| # | Schritt | Erwartung | Ergebnis |
|---|---|---|---|
| 10 | Menü → „Helligkeit“ mehrfach antippen | 20 → 50 → 75 → 100 %, Display ändert sich sofort; bleibt nach Neustart erhalten | |
| 11 | Taste 1 (BOOT) bei dunklem Display | Uhr, etwas dunkler als die Liste | |
| 12 | Menü | Keine Einträge zur Bewegung mehr („Uhr bei Bewegung“, „Bewegungs-Empfindlichkeit“) | |

## Befunde beim ersten Test (10.12.)

- Weißes/teilweise gezeichnetes Bild bei Bluetooth an: Display-Übertragung brauchte 48 KB internen Speicher am
  Stück (ESP_ERR_NO_MEM). Behoben: Display-Puffer 2 × 15 KB fest beim Start, Log-/Empfangspuffer im PSRAM.
- Verbindung brach beim Verschlüsseln ab („HCI wait for ack returned 19“, ogf 0x08 ocf 0x22): eigenes
  „LE Set Data Length“ direkt nach dem Verbinden. Entfernt – Android handelt Paketlänge/PHY selbst aus.
- Helligkeit wird nur noch bei Änderung ans Panel geschickt (vorher 5× pro Sekunde über die Bildleitung).
- Übertragung ca. 1 s je Sekunde Audio (Ziel war ca. 0,5 s) – ggf. später verbessern.
- Diagnose: `bletest` (Bluetooth auch am Kabel), `blelog` (Mitschnitt `/sdcard/ble.txt`).

## 0.7.1 (10.12.): Mikrofon und Erkennung

- Bluetooth-Abgleich ohne Kabel mit Taste 1 doppelt: ✓ (Nutzer, 10.12.) – Aufnahme übertragen, Text zurück.
- Pegelmessung je Aufnahme im Log (`T1: Pegel: Spitze …, Sprache …`):
  - 36 dB analog, +0 dB digital: Sprache −35 dBFS, Spitze −15,5 dBFS (zu leise)
  - 36 dB analog, +12 dB digital: Sprache −24 dBFS, Spitze −5,9 dBFS, nichts begrenzt ✓
  - Menü „Mikrofon lauter“ +0/+6/+12 dB, gespeichert; weiche Begrenzung ab ca. −2 dBFS.
- App: Whisper-Prompt mit englischen Fachwörtern (Bluetooth, USB, App, …) und eigenen Wörtern
  (Einstellungen); „Neu umwandeln“ im Notiz-Dialog, solange das Audio auf dem Handy liegt.
- Erkennung englischer Wörter mit Begriffsliste: ✓ (Nutzer, 10.12.)
- Scrollen (Befehl `fps`): 16 Zeilen/-Og 6–8 Bilder/s → 32 Zeilen 11–13 → 32 Zeilen/-O2 12–15 Bilder/s.
  Mit Bluetooth an bleiben 61 KB intern frei, Abgleich ✓. Streifenhöhe per `dispbuf N` (Neustart) änderbar.
  Weitere Beschleunigung (was kostet das Zeichnen je Bild) vorerst zurückgestellt.
- Aufnahme + Bluetooth-Abgleich mit optimierter Firmware: ✓ (10.12., „Bluetooth“ korrekt erkannt)
- Offen: grüner/weißer Bildschirm nach dem Neustart direkt nach dem Flashen (PWR-Neustart hilft).

## 0.7.2 (12.12.): Kategorie „Hani“, Baum Tag → Kategorie → Notizen, Hardware-Diagnose

- Kategorie „Hani“ (erstes Wort; auch Hanni/Hanny/Hany/Honey/Hannie), Farbe grün: ✓ (Nutzer, 12.12.)
- Listenbaum Tag → Kategorie → Notizen, beide Ebenen auf-/zuklappbar: ✓ (Nutzer, 12.12.)
- Akkuverbrauch 10.–11.12.: bis ca. 15 Uhr am 11.12. ca. 15 mA, danach ohne Nutzung ca. 60–70 mA bis leer
  (wie 09.12.). Firmware-Verhalten unverändert (Leerlauf, keine Wachhalter, kein Hänger) → Verdacht Hardware.
- Diagnose: alle 15 min `/sdcard/hw.csv` (PMU-/Chiptemperatur, VSYS, Schienen, Display, Touch-Reset,
  Codec, Verstärker, SD); Befehle `hw`, `hwcsv`. Panel-Status (0x0A) lässt sich nicht lesen (0xFF).

## Firmware 0.7.3 / App 0.7.6 (12.12.): Kategorien je Profil, Seite „Kategorien“, Arbeit schwarz-weiß

- App: Arbeit nur Wichtig, Termin, Aufgabe, Idee; ohne Schlüsselwort → Aufgabe (Text bleibt).
  Privat zusätzlich „Wichtig“. Filter und Bearbeiten zeigen nur die Kategorien des Profils.
- Rekorder: Kategorie „Wichtig“ (rot, oben im Tag); Wischen nach links zeigt die Kategorien des
  aktiven Profils in ihren Farben als Merkhilfe, nach rechts zurück; Profil Arbeit weiß auf schwarz.
- Arbeitshandy (Android 11), App 0.7.8: Bluetooth-Abgleich über `RecorderWatchService` – hält eine
  Hintergrundverbindung (autoConnect) zum Rekorder bereit (stiller Dauerhinweis, kein Standort nötig),
  trennt beim Verbinden und startet den Abgleich; danach wieder bereit. ✓ (Nutzer, 12.12.: Rekorder in
  Reichweite → Abgleich → Uhr gestellt → Bluetooth aus; Bereitschaft 60 s später wieder aktiv).

## Firmware 0.7.4 (15.12.): Leichtschlaf

- Befund aus den Logs 12.–15.12.: Akku zweimal leer (13./14.12., 15.12.), Mehrverbrauch ohne Nutzung,
  Hardware-Zustand unverändert, nur Chip/PMU-Temperatur steigen → Prozessor, nicht Bauteil.
- Ursache 1: `bsp_audio_init()` schaltete beide I2S-Kanäle ein → APB-Sperre bis zur ersten Aufnahme
  (nach jedem Neustart stunden- bis tagelang kein Leichtschlaf). Behoben: Kanäle erst bei Bedarf. ✓ (Sperre nach Start 0).
- Ursache 2 (Verdacht): Leichtschlaf ca. 490×/s abgelehnt (z. B. 32 Schlafphasen in 69 h). Hängende PMU-Leitung
  blieb als Weckquelle aktiv → jetzt `power_wake_disarm()`. PMU-Leitung hängt direkt nach dem Start (`haengt=1`),
  deshalb evtl. weitere Ursache. `hw2.csv` protokolliert Pegel, Hänger, Schlaf- und Ablehnungszähler.
- Aufnahme nach dem Flashen ✓ (Nutzer). Akkubetrieb 15.–19.12. ✓: 3,7 Tage, ca. 10,5 mA, 0 Ablehnungen (`docs/laufzeit.md`, Messung 4).

## App 0.7.9 (19.12.): Einkaufsliste und Kalender

- `NoteActionParser` (transcribe/): Einkauf → Liste zum Abhaken (Häkchen in Tabelle `checks`, nur am Handy,
  DB-Version 5) und „Als Liste teilen“; Termin/Erinnerung → „In Kalender: Di 15.12. 14:30“ öffnet die
  Kalender-App vorausgefüllt (ohne Uhrzeit ganztägig, UTC-Mitternacht), ohne Kalender-App Hinweis statt Absturz.
- Erkennung relativ zur Aufnahmezeit: „am 15.12.“, „20. Dezember“, „morgen“/„übermorgen“, „heute Morgen“ = heute,
  Wochentage, „in zwei Wochen/Stunden“, „14.30 Uhr“, „14 Uhr 30“, „um drei Uhr nachmittags“. 13 Unit-Tests.
- Grenzen: „Salz und Pfeffer“ → zwei Einträge; „halb drei“, „Viertel nach“ nicht erkannt.
- Pixel ✓ (Nutzer, 19.12.). XCover noch 0.7.8 (nicht angesteckt).

## App 0.8.0: Kalender und Kiste (nur Profil Privat)

- Paket `organizer/`, eigene Datenbank `organizer.db` (SQLite, keine neue Abhängigkeit); `notes.db` unverändert.
  Kein Netzwerk-Code; `RemoteSyncClient` ist nur eine leere Schnittstelle, Zusammenführen: neuere Änderung gewinnt.
- Neue Notizen aus Einkauf/Termin/Erinnerung werden nach der Umwandlung einmalig übernommen (Termine als Entwurf).
- Kiste: 8 Abteilungen, Korrektur wird gemerkt, Abgehaktes nach 5 min weg (nur geprüft, solange der Tab sichtbar ist).
- Kalender: Wochenstreifen, Farben, Geburtstag/Jahrestag jährlich, Erinnerungen über einen einzigen Alarm
  (`Reminders.replan`), nachgeholt nach Neustart.
- Datenbanktests `OrganizerDbTest` nur per `adb install -r` + `am instrument` starten:
  `connectedAndroidTest` deinstalliert danach die App samt Notizen.
- Pixel 19.12.: installiert, `OrganizerDbTest` 4/4 ✓, App startet, Kalender-Tab wird angezeigt ✓. Rest siehe 0.8.1.

## App 0.8.1: Abteilung beim Eingeben, Kalender-Ansichten

- Kiste: Abteilung direkt unter dem Eingabefeld wählbar, wird gemerkt; gelernte Wörter wirken auch in längeren Einträgen.
- Kalender: Tag/Woche/Monat/Jahr, seitlich wischen blättert, letzte Ansicht wird gemerkt.
- 81 Unit-Tests ✓. Pixel 19.12.: `OrganizerDbTest` 5/5 ✓, vier Ansichten und einzelnes Wischen ✓.
- Fehler in 0.8.1: 3× schnell auf „›“ sprang nur 2 Wochen weiter. In 0.8.2 behoben, Pixel: Pfeile 3× schnell, 3× schnell wischen und einzeln wischen ✓.
- Vom Nutzer bestätigt: Abteilungsauswahl beim Eingeben, Übernahme vom Rekorder, Erinnerung ✓.

## App 0.8.3: Google-Termine einblenden (nur lesen)

- Liest den Kalender-Speicher des Handys (`SystemCalendar`, Berechtigung `READ_CALENDAR`, erst beim Einschalten erfragt);
  den Abgleich mit Google macht Android. Kein Schreibzugriff, keine Kopie in `organizer.db`, keine eigenen Erinnerungen dafür.
- Einstellungen › Kalender und Kiste: Schalter (Standard aus) und Auswahl der Kalender.
- Gleicher Titel und gleicher Beginn wie ein eigener Eintrag: Google-Termin wird ausgeblendet.
- 84 Unit-Tests ✓. Pixel 20.12.: installiert, startet ohne Berechtigung fehlerfrei ✓. Anzeige der Google-Termine vom Nutzer bestätigt ✓.

## App 0.9.0: Widget „Termine und Kiste“ (Glance 1.2.0)

- Neue Abhängigkeit `androidx.glance:glance-appwidget:1.2.0` (vom Nutzer freigegeben).
- Zeigt die nächsten 2 Termine (eigene bestätigte und eingeblendete Google-Termine) und offene Einkäufe; Zeilenzahl nach Größe, sonst „+ X weitere“.
- Abhaken direkt im Widget; Sprung in Kalender bzw. Kiste; im Profil Arbeit keine Daten.
- Kein regelmäßiger Timer: Aktualisierung bei Änderungen in App und Kalender-Speicher, dazu ein Alarm (ohne Aufwecken)
  für Terminende, Mitternacht oder Ablauf der 5 Minuten.
- 88 Unit-Tests ✓. Pixel 20.12.: installiert, beide Sprungziele ✓, Widget platziert, Alarm (0:00 Uhr) und Kalender-Auslöser angemeldet, keine Fehler im Protokoll ✓. Vom Nutzer bestätigt ✓, Abhaken im Widget mit echtem Eintrag ebenfalls ✓ (0.10.1).

## App 0.10.1: Alexa-Abgleich wieder entfernt

- 0.10.0 enthielt einen Abgleich Kiste ↔ Alexa-Liste über Home Assistant. Entfernt, weil kein Home Assistant vorhanden ist
  und Amazon anderen Apps seit 1.7.2024 keinen direkten Zugang zur Einkaufsliste gibt. Die App ist wieder offline.
- organizer.db Version 3 löscht nur die leere Tabelle `alexa_links` aus 0.10.0.
- 88 Unit-Tests ✓. Pixel 20.12.: installiert, `OrganizerDbTest` 7/7 ✓, Einträge und Termine erhalten, Widget noch eingerichtet ✓.

## App 0.10.3: Abteilungen im Widget

- Überschriften je Abteilung wie in der App (0.10.2 zeigte sie rechts neben dem Eintrag, Nutzer wollte Überschriften).
- 88 Unit-Tests ✓. Pixel 20.12.: installiert ✓. Aussehen vom Nutzer bestätigt ✓.

## App 0.10.5: Widget durchsichtig

- Hintergrund 60 % deckend (80 % in 0.10.4 war dem Nutzer zu wenig durchsichtig), Trennlinie und graue Schrift heller.
- 88 Unit-Tests ✓. Pixel 20.12.: installiert ✓. Aussehen vom Nutzer bestätigt ✓.

## App 0.11.0: Geschäfte und neue Abteilungen in der Kiste

- Neue Abteilungen: Gewürze, Öle, Kaffee/Tee, Drogerie, Tierbedarf, mit automatischer Erkennung. Gemerkte Korrekturen haben weiter Vorrang.
- Reiter: Alle, Ohne Geschäft, Aldi, Kaufland, Rossmann, Rewe, Konsum, DM, Lidl, GoAsia, Penny. „Verschieben“: Einträge markieren, Geschäft antippen;
  einzeln auch über ⋮. Eingaben in einem Geschäfts-Reiter landen gleich dort.
- „Teilen“ sortiert nach Geschäft und Abteilung; in einem Geschäfts-Reiter nur dieses Geschäft.
- `organizer.db` Version 4 (Spalte `store`). Das Widget gruppiert weiter nur nach Abteilung.
- 89 Unit-Tests ✓. Pixel 20.12.: installiert, `OrganizerDbTest` 9/9 ✓, Datenbank auf Version 4, alle Einträge und Termine erhalten ✓, Reiter und Verschieben-Ansicht sichtbar ✓. Offen (Nutzer): Verschieben und Teilen mit echten Einträgen.

## App 0.11.1: „Alle“ nur nach Abteilung

- Nutzer: In 0.11.0 war dieselbe Abteilung in „Alle“ über die Geschäfte verteilt. Jetzt eine Gruppe je Abteilung, das Geschäft
  steht klein hinter dem Eintrag. Geschäfts-Reiter und „Teilen“ (nach Geschäft und Abteilung) unverändert.
- 89 Unit-Tests ✓. Pixel 20.12.: installiert ✓, Zuordnungen erhalten ✓, Geschäft hinter dem Eintrag sichtbar ✓. Offen (Nutzer): Eindruck, Teilen.

## App 0.11.2: Uhrzeit direkt nach dem Datum

- „23.12.16 Uhr“ (Whisper lässt das Komma weg) wurde als Jahr 2016 gelesen, jetzt als 23.12. um 16 Uhr. Echte Jahreszahlen bleiben.
- 90 Unit-Tests ✓. Pixel: nur zusammen mit 0.11.3 installiert. Offen (Nutzer): mit echter Notiz.

## App 0.11.3: Ein Artikel in mehreren Geschäften (enthält 0.11.2)

- „Zuordnen“ (vorher „Verschieben“): Einträge markieren, ein oder mehrere Geschäfte wählen, „Übernehmen“; einzeln auch über ⋮.
- Der Eintrag bleibt einer: Er erscheint in jedem seiner Reiter, einmal abgehakt ist er überall erledigt. „Teilen“ nennt ihn bei jedem Geschäft mit „(auch …)“.
- Datenbank weiter Version 4, Spalte `store` enthält die Geschäfte durch Komma getrennt.
- 91 Unit-Tests ✓. Pixel 20.12.: installiert, `OrganizerDbTest` 9/9 ✓, Einträge, Termine und Zuordnungen erhalten ✓. Vom Nutzer bestätigt ✓.

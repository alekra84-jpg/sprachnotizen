# Phase 4 – Whisper in der App

Vorgabe: Projektbeschreibung „Whisper-Transkription auf zwei Handys“ (liegt beim Nutzer), Abschnitt 7.

## Schritt 1: whisper.cpp per NDK – Messung 06.12.2026

- whisper.cpp **v1.9.6** als Submodul `android/app/src/main/cpp/whisper.cpp`, eigene CMake-Datei
  (`android/app/src/main/cpp/CMakeLists.txt`): immer `-O3`, nur arm64-v8a, `armv8.2-a+dotprod+fp16`, ohne OpenMP.
- JNI: `whisper_jni.cpp` + `WhisperLib.kt` (`initContext`, `transcribe`, `freeContext`, `systemInfo`).
- Werkzeuge am PC: NDK r30 (30.0.16248370), CMake 4.1.2 im Android-SDK.
- Modelle aus Hugging Face `ggerganov/whisper.cpp`, SHA-256:
  - `ggml-base-q5_1.bin` (59,7 MB) `422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898`
  - `ggml-small-q5_1.bin` (190,1 MB) `ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb`
- Test: `src/androidTest/assets/test_de.wav` (9,3 s, Windows-Stimme „Hedda“, 16 kHz mono).
  Ausführen **ohne** `connectedAndroidTest` (deinstalliert die App samt Kopplung und Notizen):

  ```
  adb install -r app/build/outputs/apk/debug/app-debug.apk
  adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
  adb push ggml-*.bin /sdcard/Android/data/de.sprachnotizen.app/files/models/   # Ordner vorher von der App anlegen lassen
  adb shell am instrument -w -r -e threads 2,4,5,6 -e class de.sprachnotizen.app.whisper.WhisperSpeedTest de.sprachnotizen.app.test/androidx.test.runner.AndroidJUnitRunner
  ```

### Privathandy Pixel 8 Pro (Tensor G3), reine Rechenzeit, 9,3 s Audio

CPU-Merkmale laut ggml: NEON, ARM_FMA, FP16_VA, DOTPROD, REPACK.

| Modell | 2 Threads | 4 Threads | 5 Threads | 6 Threads | Laden |
|---|---|---|---|---|---|
| base-q5_1 | 4,2 s (0,45×) | **3,2 s (0,34×)** | 4,5 s (0,49×) | 3,8 s (0,41×) | 0,1 s |
| small-q5_1 | 14,2 s (1,52×) | **9,0 s (0,96×)** | 10,5 s (1,12×) | 10,7 s (1,14×) | 0,2 s |

Erkannt (small; base gleich, nur mit Komma vor „und“):
„Idee. Morgen früh die Lieferung für Hamburg prüfen. Danach rufe ich Frau Müller an und um 10 Uhr kommt der Techniker.“

- Satzzeichen und Großschreibung korrekt, Zahlen als Ziffern. „Idee:“ wird zu „Idee.“ – die
  Kategorisierung (Schritt 5) muss Satzzeichen nach dem Schlüsselwort ohnehin ignorieren.
- Abnahme „20-s-Notiz in unter 30 s“: small mit 4 Threads ≈ 19 s → erfüllt; small ist nach 4.3 Standard (< 1,5× Echtzeit).
- 4 Threads sind am schnellsten. Die Regel „Anzahl großer Kerne“ ergibt auf dem Pixel 5 (1× X3 + 4× A715)
  und ist dort langsamer. Einzelmessung, Handy warm; der Geschwindigkeitstest in den Einstellungen (Schritt 6)
  soll deshalb die Thread-Zahl mitmessen.
- Arbeitshandy: noch nicht gemessen.

## Schritt 3: Profile – 06.12.2026 (Firmware 0.3.8, App 0.4.0)

Schon vorhanden: Profilwahl beim ersten Start, Profilfarbe/-name in der Kopfzeile, Rekorder listet nur
Notizen des angemeldeten Profils, nicht gekoppeltes bzw. als anderes Profil gekoppeltes Handy wird abgewiesen.

Neu:
- Firmware 0.3.8: `LIST_PENDING` liefert je Notiz `profile`.
- App: Notizen eines fremden Profils werden weder geholt noch bestätigt (doppelte Absicherung,
  Unit-Test `foreignProfileOfferedByRecorderIsRejected`).
- Einstellungsseite (⚙): Profil umstellen mit Rückfrage (alte Notizen bleiben, werden ausgeblendet;
  danach am Rekorder neu koppeln), Liste der installierten Modelle.

Am Gerät ✓ (Privathandy): Abgleich holt nur die Privat-Aufnahme, Einstellungen zeigen Profil und beide
Modelle, Rückfrage beim Profilwechsel erscheint.

## Schritt 4 + 5: Inbox, Hintergrund-Umwandlung, Kategorien – 06.12.2026 (App 0.4.1/0.4.2)

- Datenbank v2: Status WARTET → IN_ARBEIT → FERTIG → ZURUECKGESENDET (+ FEHLER), Spalten `error`,
  `compute_ms`. Migration: `audio`/`transcribing` → WARTET, `done` → FERTIG.
- Neue Aufnahmen in `files/inbox/<profil>/`. WAV-Format wird beim Empfang geprüft; falsches Format
  wird nicht bestätigt (bleibt auf dem Rekorder). Ohne Modell holt der Abgleich nichts (Hinweis).
- `TranscribeWorker` (WorkManager, Vordergrund `dataSync`, „Wandle x von y um …“), eine Notiz nach der
  anderen; Neustart/Absturz → IN_ARBEIT wird wieder WARTET und beim App-Start fortgesetzt.
- Warteschlange: beim Abgleich zuerst `PUT_TEXT {id, text, category}`; bei Bestätigung Status
  ZURUECKGESENDET und WAV-Kopie löschen. Firmware antwortet bis Phase 5 `not_implemented` → Texte bleiben liegen.
  Nach der Umwandlung startet die App selbst einen Abgleich, falls der Rekorder noch steckt.
- Kategorien (Schritt 5): erstes Wort Idee / Aufgabe (Todo, To do, erledigen) / Einkauf (einkaufen,
  Einkaufsliste) / Termin, sonst Sonstiges; Schlüsselwort entfernt, Rest groß. 0.4.2: bis zu zwei Füll-/
  Artikelwörter davor („Die Idee …“, „Eine neue Aufgabe …“); „(nichts erkannt)“ ohne Kategorie;
  vorhandene „Sonstiges“-Notizen werden einmalig neu eingeordnet.
- Keine Internetberechtigung im Manifest.

Am Gerät ✓ (Privathandy): Umwandlung korrekt, 9,2 s Audio in 6,2 s (small, 5 Threads); Stille →
„(nichts erkannt)“; „Die Idee …“ wurde mit 0.4.1 als Sonstiges eingeordnet, mit 0.4.2 als Idee ✓.
Rekorder zeigt noch keinen Text (Phase 5).

Offen in Phase 4: Schritt 6 (Einstellungen: Modellwahl, Geschwindigkeitstest, Threads, Download/Kopieren),
Bearbeiten/Filter/Suche in der Liste, Test mit beiden Handys und je 10 echten Notizen.

## Schritt 6: Einstellungen – 06.12.2026 (App 0.4.3)

- Modellwahl (small/base), Download von Hugging Face mit Fortschritt, Fortsetzung (Range) und
  SHA-256-Prüfung, Löschen mit Rückfrage, Hinweis auf USB-Kopie (Weg B).
- Internetberechtigung nur dafür (einziger Netzzugriff der App, nur auf Knopfdruck).
- Geschwindigkeitstest mit `assets/speedtest_de.wav` (9,3 s): jedes Modell mit 2/4/5/6 Threads,
  schnellste Zahl wird je Modell gespeichert und bei „Automatisch“ verwendet; small ≥ 1,5× → Vorschlag base.
- Threads: Automatisch / 2–6.

Am Gerät ✓ (Privathandy): small 0,81× Echtzeit (4 Threads), base 0,25× (5 Threads); base gelöscht und
neu geladen, Prüfsumme ok.

## Liste: Suche, Filter, Bearbeiten – 06.12.2026 (App 0.4.4)

- Suche über der Liste (Groß/klein egal, alle Wörter müssen vorkommen), Filter-Chips je Kategorie.
- Antippen einer Notiz mit Text: Text und Kategorie bearbeiten, löschen. Wiedergabe nur noch über ▶.
- Datenbank v3: Spalte `edited` – bereits zurückgesendete Notizen werden für `PUT_UPDATE` (Phase 5) vorgemerkt;
  noch nicht gesendete gehen mit `PUT_TEXT` in neuer Fassung.

Am Gerät ✓ (Privathandy): Suche, Filter, Bearbeiten, Wiedergabe.

Offen in Phase 4: Test mit dem Arbeitshandy und je 10 echten Notizen auf beiden Handys, Ergebnisse in LIESMICH.md.

## Arbeitshandy – 12.12.2026 (App 0.7.4)

Samsung Galaxy XCover 4s (SM-G398FN), Android 11, Exynos 7885 (Cortex-A73/A53, ARMv8.0), 2,8 GB RAM.

- Kopplung als „Arbeit“ ✓, nur die Arbeit-Notiz kommt dort an; Pixel hat nur private Notizen ✓.
- Kein Bluetooth-Abgleich (braucht Android 12+), nur Kabel.
- Whisper stürzte ab (SIGILL): Bibliothek war fest für ARMv8.2+dotprod+fp16 gebaut. Seit 0.7.3 baut ggml
  mehrere CPU-Varianten (`GGML_CPU_ALL_VARIANTS`) und lädt zur Laufzeit die beste. 0.7.4 liefert nur
  v8.0, v8.2 und v8.2+fp16 mit – die v8.6/v9-Varianten waren auf dem Pixel doppelt so langsam.
- XCover, small: 29 s für eine 3,5-s-Notiz („Test 1, 2, 3, 4 …“ korrekt).
- Pixel 8 Pro, Geschwindigkeitstest (10-s-WAV, beste Thread-Zahl):

| App | Variante | small | base |
|---|---|---|---|
| 0.7.2 | fest v8.2+dotprod+fp16 | 0,81× | 0,25× |
| 0.7.3 | armv9.0 (SVE2, gewählt) | 1,70× | 0,55× |
| 0.7.4 | armv8.2_2 (gewählt) | 0,88× | 0,25× |

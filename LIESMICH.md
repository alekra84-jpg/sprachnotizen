# Sprachnotizen

Taste halten, sprechen, loslassen: Der Rekorder (Waveshare ESP32-S3-Touch-AMOLED-2.16) nimmt auf.
Das Handy des jeweiligen Profils (Arbeit / Privat) holt die Aufnahmen per USB oder Bluetooth ab,
schreibt sie offline mit Whisper ab und schickt den Text zurück auf den Rekorder.

| Ordner | Inhalt |
|---|---|
| `firmware/` | ESP-IDF-Projekt für den Rekorder |
| `android/` | Android-App (ab Phase 3) |
| `docs/` | Hardware, Protokoll, Testprotokolle, Laufzeit |
| `tools/` | Hilfsskripte (serielle Logs, Uhr stellen) |

## Stand

**Phase 3 – USB-Abgleich und Android-App** (Kopplung, Audio holen, Profiltrennung). Testliste: [docs/phase3-test.md](docs/phase3-test.md), Protokoll: [docs/protocol.md](docs/protocol.md). Frühere Phasen: [Phase 2](docs/phase2-test.md), [Phase 1](docs/phase1-test.md).
Pinbelegung und offene Punkte: [docs/hardware.md](docs/hardware.md).

## Voraussetzungen

- ESP-IDF 5.5.x (wie die Werksfirmware)
- Python 3 mit `pyserial` für `tools/serial_log.py`

## Firmware bauen und flashen

```bash
cd firmware
idf.py set-target esp32s3
idf.py build
idf.py -p <Port> flash
```

Port: Windows `COMx`, macOS `/dev/cu.usbmodem*`, Linux `/dev/ttyACM*`.
Beim ersten Build lädt der Komponentenmanager den Waveshare-BSP und LVGL aus der Espressif-Registry.

Logs: `python tools/serial_log.py -t 60` (nicht `idf.py monitor`).

Klappt das Flashen nicht: BOOT gedrückt halten, USB-C einstecken, BOOT loslassen (Download-Modus).

Folgt in späteren Phasen: App installieren, Kopplung, erster Abgleich, Whisper-Modell.

## Flashen ab Phase 3

Die Firmware nutzt USB selbst (Log-Kanal + Abgleich). Flashen daher mit:

```bash
python tools/flash.py release/sprachnotizen_phase3_merged.bin
```

Das Skript startet den Rekorder im Download-Modus neu und flasht dann. Notfall: BOOT halten, einstecken, loslassen.

## App bauen und installieren

```bash
cd android
./gradlew testDebugUnitTest assembleDebug
```

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Beim ersten Start wählt man „Arbeit“ oder „Privat“. Kopplung: Rekorder per USB-C anstecken, Code in App und
auf dem Rekorder vergleichen, am Rekorder „Koppeln“ tippen.

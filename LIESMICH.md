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

**Phase 2 – Aufnahme und Oberfläche** (Profile, Notizenliste, Standby-Uhr). Testliste: [docs/phase2-test.md](docs/phase2-test.md). Phase 1: [docs/phase1-test.md](docs/phase1-test.md).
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

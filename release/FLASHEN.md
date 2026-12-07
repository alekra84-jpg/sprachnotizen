# Phase 1 flashen (Windows, ohne ESP-IDF)

Du brauchst nur Python 3 und zwei Pakete. Die installierst du selbst:

```bash
python -m pip install esptool pyserial
```

1. Rekorder per USB-C anstecken. Im Geräte-Manager unter „Anschlüsse (COM & LPT)“ den Port ablesen
   (z. B. `COM5`, „USB Serial Device“ / „USB JTAG/serial debug unit“).
   Wird nichts angezeigt: BOOT halten, einstecken, loslassen (Download-Modus).

2. **Werksfirmware sichern** (16 MB, einige Minuten). Die Datei gut aufheben:

```bash
python -m esptool --chip esp32s3 -p COM5 read_flash 0 0x1000000 werksfirmware_backup.bin
```

3. Testfirmware flashen:

```bash
python -m esptool --chip esp32s3 -p COM5 write_flash 0 sprachnotizen_0.5.3_merged.bin
```

   Achtung: so wird auch die NVS-Partition überschrieben (Profil, Einstellungen, gekoppelte Handys sind danach weg).
   Für Updates besser `python flash.py sprachnotizen_0.5.3_merged.bin` – das lässt 0x9000–0xFFFF stehen.

4. Gerät startet neu (sonst einmal ab- und anstecken). Log mitschneiden und dabei die Uhr stellen:

```bash
python serial_log.py -p COM5 --settime -t 300 -o phase1-log.txt
```

5. Testliste in `docs/phase1-test.md` durchgehen. Mir danach `phase1-log.txt` schicken und sagen,
   welche Gehäusetaste (links / Mitte / rechts) welche Anzeige ausgelöst hat.

Zurück zur Werksfirmware:

```bash
python -m esptool --chip esp32s3 -p COM5 write_flash 0 werksfirmware_backup.bin
```

Hinweis: Mit esptool ab Version 5 heißen die Befehle auch `read-flash` / `write-flash`; beide Schreibweisen gehen.

Prüfsumme (SHA-256) von `sprachnotizen_0.5.3_merged.bin`:
`7712bc4d940e18ab659beb32fea08f24a748478a5956f0af04304962dea67f19`

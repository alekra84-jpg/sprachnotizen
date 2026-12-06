#!/usr/bin/env python3
"""
Rekorder flashen – auch wenn die laufende Firmware TinyUSB nutzt (ab Phase 3).

Ablauf:
  1. Rekorder-Port suchen (Espressif-VID 0x303A).
     - PID 0x4021 = laufende Sprachnotizen-Firmware (TinyUSB: Log + Abgleich)
     - PID 0x1001 = USB-Serial-JTAG (Download-Modus, oder Firmware bis Phase 2)
  2. Läuft die Firmware: Port mit 1200 Baud öffnen -> Rekorder startet im Download-Modus neu.
  3. Auf den Download-Port warten und mit esptool flashen.

Beispiele:
  python flash.py sprachnotizen_phase3_merged.bin
  python flash.py sprachnotizen_phase3_merged.bin -p COM7      (Port der laufenden Firmware)
  python flash.py sprachnotizen_phase3_merged.bin --alles       (auch Einstellungen/Kopplungen löschen)

Notfall: BOOT-Taste halten, USB-C einstecken, loslassen -> Download-Modus, dann dieses Skript.
Benötigt: pip install esptool pyserial
"""
import argparse
import os
import subprocess
import sys
import tempfile
import time

try:
    import serial
    import serial.tools.list_ports
except ImportError:
    sys.exit("pyserial fehlt: python -m pip install pyserial")

VID = 0x303A
PID_APP = 0x4021
PID_JTAG = 0x1001

# Einstellungen und Kopplungen liegen in der NVS-Partition (siehe firmware/partitions.csv).
# Das zusammengeführte Abbild füllt diesen Bereich mit 0xFF – würde er mitgeschrieben,
# wären nach jedem Flashen Profil, Einstellungen und gekoppelte Handys weg.
KEEP_FROM = 0x9000    # nvs
KEEP_TO   = 0x10000   # Ende phy_init, ab hier die App


def ports(pid=None):
    return [p for p in serial.tools.list_ports.comports()
            if p.vid == VID and (pid is None or p.pid == pid)]


def wait_for(pid, timeout):
    end = time.time() + timeout
    while True:                      # mindestens einmal suchen, auch bei timeout=0
        found = ports(pid)
        if found:
            return found[0].device
        if time.time() >= end:
            return None
        time.sleep(0.3)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("image", help="zusammengeführtes Abbild (*_merged.bin), wird ab Adresse 0 geschrieben")
    ap.add_argument("-p", "--port", help="Port der laufenden Firmware oder des Download-Modus")
    ap.add_argument("--baud", default="460800")
    ap.add_argument("--alles", action="store_true",
                    help="auch Einstellungen und Kopplungen überschreiben (Werkszustand)")
    a = ap.parse_args()

    jtag = None
    if a.port:
        info = next((p for p in serial.tools.list_ports.comports() if p.device == a.port), None)
        if info and info.pid == PID_JTAG:
            jtag = a.port
    else:
        jtag = wait_for(PID_JTAG, 0)

    if not jtag:
        app = a.port or wait_for(PID_APP, 0)
        if not app:
            names = ", ".join(f"{p.device} ({p.vid:04X}:{p.pid:04X})" for p in serial.tools.list_ports.comports() if p.vid) or "keine"
            sys.exit(f"Rekorder nicht gefunden. USB-Ports: {names}\n"
                     "Notfall: BOOT halten, einstecken, loslassen, dann erneut starten.")
        print(f"Rekorder läuft an {app} – starte im Download-Modus neu …")
        try:
            s = serial.Serial(app, 1200)
            time.sleep(0.2)
            s.close()
        except serial.SerialException:
            pass   # Port verschwindet beim Neustart, das ist erwartet
        jtag = wait_for(PID_JTAG, 15)
        if not jtag:
            sys.exit("Download-Modus nicht erschienen. Notfall: BOOT halten, einstecken, loslassen.")
    print(f"Download-Modus an {jtag}, flashe {a.image} …")
    cmd = [sys.executable, "-m", "esptool", "--chip", "esp32s3", "-p", jtag, "-b", a.baud, "write-flash"]
    data = open(a.image, "rb").read()
    with tempfile.TemporaryDirectory() as tmp:
        if a.alles or len(data) <= KEEP_TO:
            cmd += ["0", a.image]
        else:
            # Bootloader + Partitionstabelle (0 … 0x9000) und App (ab 0x10000) getrennt schreiben,
            # NVS/phy_init dazwischen bleiben erhalten.
            head, app = os.path.join(tmp, "kopf.bin"), os.path.join(tmp, "app.bin")
            open(head, "wb").write(data[:KEEP_FROM])
            open(app, "wb").write(data[KEEP_TO:])
            cmd += ["0", head, hex(KEEP_TO), app]
            print("Einstellungen und Kopplungen bleiben erhalten (--alles überschreibt auch sie).")
        r = subprocess.call(cmd)
    if r == 0:
        print("Fertig. Der Rekorder startet neu; der Log-Port hat jetzt evtl. eine andere COM-Nummer.")
    sys.exit(r)


if __name__ == "__main__":
    main()

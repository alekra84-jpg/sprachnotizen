#!/usr/bin/env python3
"""
Serielle Logs des Rekorders mit Zeitlimit mitschneiden (statt idf.py monitor).

Beispiele:
  python tools/serial_log.py                    # Port automatisch, 60 s
  python tools/serial_log.py -p COM5 -t 120     # Windows
  python tools/serial_log.py --filter T1:       # nur Testereignisse
  python tools/serial_log.py --settime          # RTC auf aktuelle Zeit stellen
  python tools/serial_log.py --send status      # Befehl senden, Antwort mitlesen

Benötigt: pip install pyserial
"""
import argparse
import sys
import time

try:
    import serial
    import serial.tools.list_ports
except ImportError:
    sys.exit("pyserial fehlt: pip install pyserial")

ESPRESSIF_VID = 0x303A


def find_port():
    ports = list(serial.tools.list_ports.comports())
    # Ab Phase 3: TinyUSB-Firmware (PID 0x4021) bevorzugen, sonst USB-Serial-JTAG
    for pid in (0x4021, None):
        for p in ports:
            if p.vid == ESPRESSIF_VID and (pid is None or p.pid == pid):
                return p.device
    for p in ports:
        d = p.device.lower()
        if "usbmodem" in d or "ttyacm" in d:
            return p.device
    names = ", ".join(p.device for p in ports) or "keine"
    sys.exit(f"Kein Rekorder gefunden (Ports: {names}). Mit -p angeben.")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("-p", "--port")
    ap.add_argument("-t", "--timeout", type=float, default=60, help="Sekunden (Standard 60)")
    ap.add_argument("-o", "--out", help="zusätzlich in Datei schreiben")
    ap.add_argument("--filter", help="nur Zeilen mit diesem Text")
    ap.add_argument("--settime", action="store_true", help="RTC auf jetzige Zeit (UTC) stellen")
    ap.add_argument("--send", action="append", default=[], help="Befehlszeile senden")
    a = ap.parse_args()

    port = a.port or find_port()
    print(f"[serial_log] {port}, {a.timeout:.0f} s", file=sys.stderr)
    out = open(a.out, "a", encoding="utf-8") if a.out else None

    info = next((p for p in serial.tools.list_ports.comports() if p.device == port), None)
    tinyusb = bool(info and info.vid == ESPRESSIF_VID and info.pid == 0x4021)
    s = serial.Serial()
    s.port, s.baudrate, s.timeout = port, 115200, 0.2
    # USB-Serial-JTAG (bis Phase 2): DTR/RTS aus lassen, sonst Reset.
    # TinyUSB (ab Phase 3): DTR an, sonst puffert der Rekorder die Ausgabe nur. RTS bleibt aus.
    s.dtr = tinyusb
    s.rts = False
    s.open()
    with s:
        time.sleep(0.3)
        cmds = list(a.send)
        if a.settime:
            cmds.insert(0, f"settime {int(time.time())}")
        for c in cmds:
            s.write((c + "\n").encode())
            print(f"[serial_log] gesendet: {c}", file=sys.stderr)
        end = time.time() + a.timeout
        buf = b""
        while time.time() < end:
            buf += s.read(4096)
            while b"\n" in buf:
                line, buf = buf.split(b"\n", 1)
                text = line.decode("utf-8", "replace").rstrip("\r")
                if a.filter and a.filter not in text:
                    continue
                print(text, flush=True)
                if out:
                    out.write(text + "\n")
    if out:
        out.close()


if __name__ == "__main__":
    main()

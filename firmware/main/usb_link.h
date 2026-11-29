/*
 * USB-Kombigerät (TinyUSB):
 *   CDC  „Sprachnotizen Log“  – Logs und serielle Befehle (wie bisher)
 *   Vendor-Bulk              – Abgleich mit der App (Protokoll in docs/protocol.md)
 * VID 0x303A (Espressif), PID 0x4021 (TinyUSB-Standard-PID für CDC + Vendor).
 *
 * Flashen: Wird der CDC-Port mit 1200 Baud geöffnet (tools/usb_bootloader.py) oder kommt die
 * esptool-Reset-Folge (DTR/RTS), startet der Rekorder im Download-Modus neu.
 */
#pragma once
#include <stdbool.h>
#include "esp_err.h"

esp_err_t usb_link_start(void);
bool      usb_link_connected(void);   /* App ist über USB verbunden und angemeldet */

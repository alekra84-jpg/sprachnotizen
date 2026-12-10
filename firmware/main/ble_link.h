/* Abgleich über Bluetooth LE (Phase 6) – nur auf Anforderung aktiv, siehe ble_link.c */
#pragma once
#include <stdbool.h>
#include "esp_err.h"

esp_err_t ble_link_init(void);      /* Aufgabe anlegen; Bluetooth bleibt aus */
void      ble_link_request(void);   /* Bluetooth für ca. 2 min einschalten bzw. verlängern */
void ble_link_test(bool dark);
bool ble_link_dark(void);       /* Test: Display beim Einschalten nicht wecken */
void ble_link_print_log(void);   /* Befehl „blelog“: /sdcard/ble.txt */   /* Diagnose: Bluetooth auch mit USB-Kabel */
bool      ble_link_active(void);    /* Stack läuft (wirbt oder verbunden) */
bool      ble_link_busy(void);      /* Handy per Bluetooth angemeldet */

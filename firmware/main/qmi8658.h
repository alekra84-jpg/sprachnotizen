/* QMI8658 IMU: Beschleunigung lesen und Wake-on-Motion (WoM). */
#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "esp_err.h"

esp_err_t qmi8658_init(void);
/* Normalbetrieb ±4 g, 125 Hz – für Lagemessung. Werte in mg. */
esp_err_t qmi8658_start_accel(void);
esp_err_t qmi8658_read_accel_mg(int16_t *x, int16_t *y, int16_t *z);
/*
 * Wake-on-Motion. threshold_mg: 1..255 (1 mg Auflösung), int_pin: 1 oder 2.
 * Der Sensor läuft dann im Low-Power-Modus und liefert keine Messwerte.
 */
esp_err_t qmi8658_config_wom(uint8_t threshold_mg, int int_pin);
/* Liest STATUS1 (löscht das WoM-Flag). true = Bewegung erkannt. */
bool      qmi8658_wom_triggered(void);
/** Sensor aus (Beschleunigung/Gyro/WoM ab), nur wenige µA */
esp_err_t qmi8658_power_down(void);
uint8_t   qmi8658_address(void);

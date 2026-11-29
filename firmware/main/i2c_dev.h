/* Kleine Hilfsfunktionen für Register-Zugriffe auf dem gemeinsamen BSP-I2C-Bus. */
#pragma once
#include <stdint.h>
#include <stddef.h>
#include "esp_err.h"
#include "driver/i2c_master.h"

/* Gerät am BSP-Bus anmelden (bsp_i2c_init wird bei Bedarf aufgerufen). */
esp_err_t i2c_dev_add(uint8_t addr7, i2c_master_dev_handle_t *out);
/* Prüft, ob unter der Adresse ein Gerät antwortet. */
bool      i2c_dev_probe(uint8_t addr7);

esp_err_t i2c_dev_read(i2c_master_dev_handle_t dev, uint8_t reg, uint8_t *buf, size_t len);
esp_err_t i2c_dev_write(i2c_master_dev_handle_t dev, uint8_t reg, const uint8_t *buf, size_t len);
esp_err_t i2c_dev_read_u8(i2c_master_dev_handle_t dev, uint8_t reg, uint8_t *val);
esp_err_t i2c_dev_write_u8(i2c_master_dev_handle_t dev, uint8_t reg, uint8_t val);
/* Liest das Register, ersetzt die Bits in mask durch value und schreibt zurück. */
esp_err_t i2c_dev_update_bits(i2c_master_dev_handle_t dev, uint8_t reg, uint8_t mask, uint8_t value);

/*
 * Pinbelegung Waveshare ESP32-S3-Touch-AMOLED-2.16
 *
 * Quellen (siehe docs/hardware.md):
 *  [BSP]  waveshare/esp32_s3_touch_amoled_2_16 v2.0.1 (Waveshare-ESP32-components)
 *  [YAML] waveshareteam/waveshare_boards  boards/esp32_s3_touch_amoled_2_16
 *  [COM]  Community-Projekte (agenttouch, focus-timer, TamaNest) – nur Gegenprobe
 *
 * Alles mit "UNSICHER" wird in Phase 1 am Gerät per Pin-Sonde bestätigt.
 */
#pragma once
#include "driver/gpio.h"

/* Gemeinsamer I2C-Bus (Touch, PMU, IMU, RTC, ES8311, ES7210) [BSP] */
#define PIN_I2C_SDA        GPIO_NUM_15
#define PIN_I2C_SCL        GPIO_NUM_14

/* 7-Bit-I2C-Adressen */
#define I2C_ADDR_AXP2101   0x34   /* [YAML] */
#define I2C_ADDR_PCF85063  0x51   /* [COM] Standardadresse PCF85063 */
#define I2C_ADDR_QMI8658_A 0x6B   /* [COM] SA0=1 (QMI8658_L_SLAVE_ADDRESS) */
#define I2C_ADDR_QMI8658_B 0x6A
#define I2C_ADDR_ES8311    0x18   /* [YAML] 0x30 >> 1 */
#define I2C_ADDR_ES7210    0x40   /* [YAML] 0x80 >> 1 */
#define I2C_ADDR_CST9217   0x5A   /* [YAML] 0xB4 >> 1 */

/* Tasten */
#define PIN_KEY_REC        GPIO_NUM_18  /* Key3, low aktiv, 10k Pull-up [COM] = Aufnahmetaste */
#define PIN_KEY_BOOT       GPIO_NUM_0   /* BOOT, Strapping-Pin – nur lesen, nie belegen */
/* PWR-Taste: kein GPIO, nur über AXP2101-PWRON-IRQs lesbar [COM]. 6 s halten = harte Abschaltung. */

/* Lautsprecherverstärker [BSP] */
#define PIN_PA_EN          GPIO_NUM_46

/* microSD [BSP]: SDMMC 1-Bit. Dieselben Leitungen sind im SPI-Modus MOSI/CLK/MISO + CS=41. */
#define PIN_SD_CMD_MOSI    GPIO_NUM_1
#define PIN_SD_CLK         GPIO_NUM_2
#define PIN_SD_D0_MISO     GPIO_NUM_3
#define PIN_SD_CS          GPIO_NUM_41  /* nur SPI-Modus */

/* Interrupt-Leitungen – am Gerät bestätigt (Phase 1b, 29.11.2026) */
#define PIN_RTC_INT        GPIO_NUM_13  /* PCF85063 INT, Open-Drain, low aktiv */
#define PIN_IMU_INT1       GPIO_NUM_17  /* QMI8658 INT1 */
#define PIN_IMU_INT2       GPIO_NUM_21  /* QMI8658 INT2 */
#define PIN_PMU_IRQ        GPIO_NUM_16  /* AXP2101 IRQ, low aktiv; 1 Flanke pro PWR-Druck (~170 ms nach Druck) */

/* Pin-Sonde für die Phase-1-Testfirmware */
#define PROBE_PINS         { GPIO_NUM_13, GPIO_NUM_16, GPIO_NUM_17, GPIO_NUM_21, GPIO_NUM_47, GPIO_NUM_48 }
#define PROBE_PIN_COUNT    6

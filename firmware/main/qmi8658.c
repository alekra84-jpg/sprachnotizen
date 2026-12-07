/* Register und Ablauf laut SensorLib (SensorQMI8658.hpp, QMI8658Constants.h). */
#include "qmi8658.h"
#include "board_pins.h"
#include "i2c_dev.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

static const char *TAG = "qmi8658";

#define REG_WHOAMI     0x00  /* = 0x05 */
#define REG_CTRL1      0x02  /* bit6 Auto-Inkrement, bit3 INT1 an, bit4 INT2 an */
#define REG_CTRL2      0x03  /* Beschleunigung: bit6:4 Bereich, bit3:0 ODR */
#define REG_CTRL7      0x08  /* bit0 Beschleunigung an, bit1 Gyro an */
#define REG_CTRL9      0x0A  /* Befehle */
#define REG_CAL1_L     0x0B
#define REG_CAL1_H     0x0C
#define REG_STATUS_INT 0x2D  /* bit7 CTRL9-Befehl fertig */
#define REG_STATUS1    0x2F  /* bit2 WoM */
#define REG_AX_L       0x35
#define REG_RESET      0x60
#define REG_RST_RESULT 0x4D

#define CMD_ACK        0x00
#define CMD_WRITE_WOM  0x08

#define RANGE_4G       1
#define RANGE_8G       2
#define ODR_125HZ      6      /* Normalmodus 125 Hz (ACC_ODR_125Hz) */
#define ODR_LP_21HZ    13     /* Low-Power 21 Hz */

static i2c_master_dev_handle_t s_dev;
static uint8_t s_addr;

static esp_err_t reset_chip(void)
{
    i2c_dev_write_u8(s_dev, REG_RESET, 0xB0);
    for (int i = 0; i < 50; i++) {
        vTaskDelay(pdMS_TO_TICKS(10));
        uint8_t v = 0;
        if (i2c_dev_read_u8(s_dev, REG_RST_RESULT, &v) == ESP_OK && v == 0x80) {
            return i2c_dev_update_bits(s_dev, REG_CTRL1, 1u << 6, 1u << 6);
        }
    }
    return ESP_ERR_TIMEOUT;
}

static esp_err_t ctrl9_cmd(uint8_t cmd)
{
    esp_err_t err = i2c_dev_write_u8(s_dev, REG_CTRL9, cmd);
    if (err != ESP_OK) return err;
    for (int i = 0; i < 1000; i++) {
        uint8_t st = 0;
        i2c_dev_read_u8(s_dev, REG_STATUS_INT, &st);
        if (st & 0x80) {
            i2c_dev_write_u8(s_dev, REG_CTRL9, CMD_ACK);
            return ESP_OK;
        }
        vTaskDelay(1);
    }
    return ESP_ERR_TIMEOUT;
}

esp_err_t qmi8658_init(void)
{
    const uint8_t candidates[] = { I2C_ADDR_QMI8658_A, I2C_ADDR_QMI8658_B };
    for (int i = 0; i < 2; i++) {
        if (i2c_dev_probe(candidates[i])) { s_addr = candidates[i]; break; }
    }
    if (!s_addr) {
        ESP_LOGE(TAG, "QMI8658 nicht gefunden");
        return ESP_ERR_NOT_FOUND;
    }
    esp_err_t err = i2c_dev_add(s_addr, &s_dev);
    if (err != ESP_OK) return err;
    uint8_t id = 0;
    i2c_dev_read_u8(s_dev, REG_WHOAMI, &id);
    ESP_LOGI(TAG, "QMI8658 an 0x%02x, WHOAMI=0x%02x", s_addr, id);
    if (id != 0x05) return ESP_ERR_INVALID_RESPONSE;
    return reset_chip();
}

esp_err_t qmi8658_start_accel(void)
{
    esp_err_t err = reset_chip();
    if (err != ESP_OK) return err;
    i2c_dev_update_bits(s_dev, REG_CTRL7, 0x03, 0x00);
    i2c_dev_write_u8(s_dev, REG_CTRL2, (RANGE_4G << 4) | ODR_125HZ);
    return i2c_dev_update_bits(s_dev, REG_CTRL7, 0x01, 0x01);
}

esp_err_t qmi8658_read_accel_mg(int16_t *x, int16_t *y, int16_t *z)
{
    uint8_t r[6];
    esp_err_t err = i2c_dev_read(s_dev, REG_AX_L, r, sizeof(r));
    if (err != ESP_OK) return err;
    /* ±4 g -> 8192 LSB/g */
    *x = (int16_t)(((int16_t)(r[1] << 8 | r[0])) * 1000L / 8192);
    *y = (int16_t)(((int16_t)(r[3] << 8 | r[2])) * 1000L / 8192);
    *z = (int16_t)(((int16_t)(r[5] << 8 | r[4])) * 1000L / 8192);
    return ESP_OK;
}

esp_err_t qmi8658_config_wom(uint8_t threshold_mg, int int_pin)
{
    esp_err_t err = reset_chip();
    if (err != ESP_OK) return err;
    i2c_dev_update_bits(s_dev, REG_CTRL7, 0x03, 0x00);
    i2c_dev_write_u8(s_dev, REG_CTRL2, (RANGE_8G << 4) | ODR_LP_21HZ);
    i2c_dev_write_u8(s_dev, REG_CAL1_L, threshold_mg);
    /* bit7:6 Pin-Auswahl + Ruhepegel: 10 = INT1 Ruhepegel high, 11 = INT2 Ruhepegel high.
     * bit5:0 Blanking = ignorierte Samples nach dem Einschalten. */
    uint8_t sel = (int_pin == 1) ? 0x02 : 0x03;
    i2c_dev_write_u8(s_dev, REG_CAL1_H, (uint8_t)(sel << 6) | 0x10);
    err = ctrl9_cmd(CMD_WRITE_WOM);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "WoM-Befehl ohne Antwort");
        return err;
    }
    i2c_dev_update_bits(s_dev, REG_CTRL7, 0x01, 0x01);
    uint8_t en = (int_pin == 1) ? (1u << 3) : (1u << 4);
    return i2c_dev_update_bits(s_dev, REG_CTRL1, (1u << 3) | (1u << 4), en);
}

bool qmi8658_wom_triggered(void)
{
    uint8_t st = 0;
    if (i2c_dev_read_u8(s_dev, REG_STATUS1, &st) != ESP_OK) return false;
    return st & (1u << 2);
}

uint8_t qmi8658_address(void) { return s_addr; }

esp_err_t qmi8658_power_down(void)
{
    esp_err_t err = reset_chip();                       /* löscht auch die WoM-Einstellung */
    if (err != ESP_OK) return err;
    return i2c_dev_update_bits(s_dev, REG_CTRL7, 0x03, 0x00);
}

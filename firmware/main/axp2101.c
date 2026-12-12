/*
 * Register laut XPowersLib (AXP2101Constants.h) und Waveshare power_manager.c.
 */
#include "axp2101.h"
#include "board_pins.h"
#include "i2c_dev.h"
#include "esp_log.h"

static const char *TAG = "axp2101";

#define REG_STATUS1        0x00  /* bit3 Akku vorhanden, bit5 VBUS gut */
#define REG_STATUS2        0x01  /* bit6:5 = 01 lädt */
#define REG_COMMON_CFG     0x10  /* bit0 Software-Abschaltung */
#define REG_GAUGE_WDT_CTRL 0x18  /* bit3 Fuel-Gauge an */
#define REG_IRQ_LEVEL      0x27  /* Zeiten für IRQ-Langdruck / Ein-/Ausschalten */
#define REG_ADC_CTRL       0x30  /* bit0 VBAT, bit2 VBUS, bit3 VSYS */
#define REG_VBAT_H         0x34
#define REG_VBAT_L         0x35
#define REG_INTEN1         0x40
#define REG_INTEN2         0x41  /* bit0 PKEY steigend, bit1 fallend, bit2 lang, bit3 kurz */
#define REG_INTEN3         0x42
#define REG_INTSTS1        0x48
#define REG_INTSTS2        0x49
#define REG_INTSTS3        0x4A
#define REG_BAT_DET_CTRL   0x68  /* bit0 Akkuerkennung */
#define REG_LDO_ONOFF0     0x90  /* bit0 ALDO1 = Mikrofon-/Codec-Versorgung */
#define REG_ALDO1_VOLT     0x92  /* (mV - 500) / 100 */
#define REG_DCDC_ONOFF     0x80
#define REG_BAT_PERCENT    0xA4

/* XPowersLib: PKEY_POSITIVE = Bit 8 -> INTSTS2 Bit0, NEGATIVE Bit1, LONG Bit2, SHORT Bit3.
 * "positive edge" = Taste losgelassen, "negative edge" = Taste gedrückt. */
#define PKEY_POS  (1u << 0)
#define PKEY_NEG  (1u << 1)
#define PKEY_LONG (1u << 2)
#define PKEY_SHRT (1u << 3)

static i2c_master_dev_handle_t s_dev;

esp_err_t axp2101_init(void)
{
    esp_err_t err = i2c_dev_add(I2C_ADDR_AXP2101, &s_dev);
    if (err != ESP_OK) return err;

    uint8_t st1;
    err = i2c_dev_read_u8(s_dev, REG_STATUS1, &st1);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "AXP2101 antwortet nicht (%s)", esp_err_to_name(err));
        return err;
    }

    /* Mikrofon-Schiene ALDO1: wie im Waveshare-Board-Code erst auf 3,3 V stellen, dann einschalten.
     * Nur dieses Bit ändern, die anderen LDOs bleiben unverändert. */
    uint8_t ldo_on = 0, aldo1_v = 0, dcdc_on = 0;
    i2c_dev_read_u8(s_dev, REG_LDO_ONOFF0, &ldo_on);
    i2c_dev_read_u8(s_dev, REG_ALDO1_VOLT, &aldo1_v);
    i2c_dev_read_u8(s_dev, REG_DCDC_ONOFF, &dcdc_on);
    ESP_LOGI(TAG, "T1: PMU vorher: DCDC=0x%02x LDO=0x%02x ALDO1=%d mV", dcdc_on, ldo_on, 500 + (aldo1_v & 0x1F) * 100);
    i2c_dev_write_u8(s_dev, REG_ALDO1_VOLT, (3300 - 500) / 100);
    i2c_dev_update_bits(s_dev, REG_LDO_ONOFF0, 0x01, 0x01);
    i2c_dev_read_u8(s_dev, REG_LDO_ONOFF0, &ldo_on);
    i2c_dev_read_u8(s_dev, REG_ALDO1_VOLT, &aldo1_v);
    ESP_LOGI(TAG, "T1: PMU nachher: LDO=0x%02x ALDO1=%d mV", ldo_on, 500 + (aldo1_v & 0x1F) * 100);
    /* Messungen: Akku-Erkennung, ADC für VBAT/VBUS/VSYS, Fuel-Gauge */
    i2c_dev_update_bits(s_dev, REG_BAT_DET_CTRL, 0x01, 0x01);
    i2c_dev_update_bits(s_dev, REG_ADC_CTRL, 0x0D, 0x0D);
    i2c_dev_update_bits(s_dev, REG_GAUGE_WDT_CTRL, 0x08, 0x08);

    /* Nur PWR-Tasten-IRQs aktivieren, alles andere aus -> IRQ-Leitung eindeutig zuordenbar. */
    i2c_dev_write_u8(s_dev, REG_INTEN1, 0x00);
    i2c_dev_write_u8(s_dev, REG_INTEN2, PKEY_POS | PKEY_NEG | PKEY_LONG | PKEY_SHRT);
    i2c_dev_write_u8(s_dev, REG_INTEN3, 0x00);
    i2c_dev_write_u8(s_dev, REG_INTSTS1, 0xFF);
    i2c_dev_write_u8(s_dev, REG_INTSTS2, 0xFF);
    i2c_dev_write_u8(s_dev, REG_INTSTS3, 0xFF);

    uint8_t lvl = 0;
    i2c_dev_read_u8(s_dev, REG_IRQ_LEVEL, &lvl);
    ESP_LOGI(TAG, "AXP2101 ok, STATUS1=0x%02x, IRQ_LEVEL=0x%02x", st1, lvl);
    return ESP_OK;
}

esp_err_t axp2101_get_status(axp2101_status_t *st)
{
    uint8_t s1, s2, vh, vl, pct;
    if (!s_dev) return ESP_ERR_INVALID_STATE;   /* USB-Task fragt evtl. schon vor axp2101_init() */
    esp_err_t err = i2c_dev_read_u8(s_dev, REG_STATUS1, &s1);
    if (err != ESP_OK) return err;
    i2c_dev_read_u8(s_dev, REG_STATUS2, &s2);
    st->battery_present = s1 & (1u << 3);
    st->vbus_present    = s1 & (1u << 5);
    st->charging        = ((s2 >> 5) & 0x03) == 0x01;
    st->voltage_mv = 0;
    st->percent = -1;
    if (st->battery_present) {
        if (i2c_dev_read_u8(s_dev, REG_VBAT_H, &vh) == ESP_OK &&
            i2c_dev_read_u8(s_dev, REG_VBAT_L, &vl) == ESP_OK) {
            st->voltage_mv = ((uint16_t)(vh & 0x1F) << 8) | vl;
        }
        if (i2c_dev_read_u8(s_dev, REG_BAT_PERCENT, &pct) == ESP_OK && pct <= 100) {
            st->percent = pct;
        }
    }
    return ESP_OK;
}

uint32_t axp2101_poll_key(void)
{
    uint8_t s2 = 0;
    if (i2c_dev_read_u8(s_dev, REG_INTSTS2, &s2) != ESP_OK) return 0;
    uint8_t hit = s2 & (PKEY_POS | PKEY_NEG | PKEY_LONG | PKEY_SHRT);
    if (!hit) return 0;
    i2c_dev_write_u8(s_dev, REG_INTSTS2, hit); /* Schreiben von 1 löscht */
    uint32_t ev = 0;
    if (hit & PKEY_NEG)  ev |= AXP_KEY_PRESS;
    if (hit & PKEY_POS)  ev |= AXP_KEY_RELEASE;
    if (hit & PKEY_LONG) ev |= AXP_KEY_LONG;
    if (hit & PKEY_SHRT) ev |= AXP_KEY_SHORT;
    return ev;
}

esp_err_t axp2101_read_irq_raw(uint8_t out[3])
{
    return i2c_dev_read(s_dev, REG_INTSTS1, out, 3);
}

void axp2101_power_off(void)
{
    ESP_LOGW(TAG, "Ausschalten über PMU");
    i2c_dev_update_bits(s_dev, REG_COMMON_CFG, 0x01, 0x01);
}

void axp2101_dump(void)
{
    uint8_t dcdc = 0, ldo = 0, v = 0;
    i2c_dev_read_u8(s_dev, REG_DCDC_ONOFF, &dcdc);
    i2c_dev_read_u8(s_dev, REG_LDO_ONOFF0, &ldo);
    i2c_dev_read_u8(s_dev, REG_ALDO1_VOLT, &v);
    ESP_LOGI(TAG, "T1: PMU DCDC=0x%02x LDO=0x%02x ALDO1=%d mV", dcdc, ldo, 500 + (v & 0x1F) * 100);
}

void axp2101_clear_all_irq(void)
{
    i2c_dev_write_u8(s_dev, REG_INTSTS1, 0xFF);
    i2c_dev_write_u8(s_dev, REG_INTSTS2, 0xFF);
    i2c_dev_write_u8(s_dev, REG_INTSTS3, 0xFF);
}

esp_err_t axp2101_read_regs(uint8_t reg, uint8_t *out, size_t len)
{
    if (!s_dev) return ESP_ERR_INVALID_STATE;
    return i2c_dev_read(s_dev, reg, out, len);
}

esp_err_t axp2101_write_reg(uint8_t reg, uint8_t val)
{
    return s_dev ? i2c_dev_write_u8(s_dev, reg, val) : ESP_ERR_INVALID_STATE;
}

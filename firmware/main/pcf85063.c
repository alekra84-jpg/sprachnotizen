#include "pcf85063.h"
#include <sys/time.h>
#include "board_pins.h"
#include "i2c_dev.h"
#include "esp_log.h"

static const char *TAG = "pcf85063";

#define REG_CTRL1   0x00
#define REG_CTRL2   0x01  /* bit7 AIE, bit6 AF, bit5 MI, bit4 HMI, bit3 TF (Minuten-/Timer-Flag), bit2:0 COF */
#define CTRL2_HMI   (1u << 4)
#define CTRL2_TF    (1u << 3)
#define REG_SECONDS 0x04  /* bit7 OS = Oszillator war gestoppt */

static i2c_master_dev_handle_t s_dev;

static uint8_t bcd2bin(uint8_t v) { return (v >> 4) * 10 + (v & 0x0F); }
static uint8_t bin2bcd(uint8_t v) { return ((v / 10) << 4) | (v % 10); }

esp_err_t pcf85063_init(void)
{
    esp_err_t err = i2c_dev_add(I2C_ADDR_PCF85063, &s_dev);
    if (err != ESP_OK) return err;
    uint8_t c1;
    err = i2c_dev_read_u8(s_dev, REG_CTRL1, &c1);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "RTC antwortet nicht (%s)", esp_err_to_name(err));
        return err;
    }
    /* 24-h-Modus (bit1 = 0), Uhr läuft (bit5 STOP = 0) */
    if (c1 & ((1u << 5) | (1u << 1))) {
        i2c_dev_write_u8(s_dev, REG_CTRL1, c1 & ~((1u << 5) | (1u << 1)));
    }
    return ESP_OK;
}

esp_err_t pcf85063_get_utc(time_t *t, bool *valid)
{
    uint8_t r[7];
    esp_err_t err = i2c_dev_read(s_dev, REG_SECONDS, r, sizeof(r));
    if (err != ESP_OK) return err;
    if (valid) *valid = !(r[0] & 0x80);
    struct tm tm = {
        .tm_sec  = bcd2bin(r[0] & 0x7F),
        .tm_min  = bcd2bin(r[1] & 0x7F),
        .tm_hour = bcd2bin(r[2] & 0x3F),
        .tm_mday = bcd2bin(r[3] & 0x3F),
        .tm_mon  = bcd2bin(r[5] & 0x1F) - 1,
        .tm_year = bcd2bin(r[6]) + 100, /* 2000..2099 */
    };
    /* RTC speichert UTC -> timegm-Äquivalent: mktime mit TZ=UTC vermeiden, selbst rechnen */
    int y = tm.tm_year + 1900, m = tm.tm_mon + 1;
    /* Tage seit 1970 (Algorithmus von H. Hinnant, days_from_civil) */
    y -= m <= 2;
    int era = y / 400;
    unsigned yoe = (unsigned)(y - era * 400);
    unsigned doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + tm.tm_mday - 1;
    unsigned doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    long days = (long)era * 146097 + (long)doe - 719468;
    *t = (time_t)days * 86400 + tm.tm_hour * 3600 + tm.tm_min * 60 + tm.tm_sec;
    return ESP_OK;
}

esp_err_t pcf85063_set_utc(time_t t)
{
    struct tm tm;
    gmtime_r(&t, &tm);
    uint8_t r[7] = {
        bin2bcd(tm.tm_sec) & 0x7F,      /* OS-Flag löschen */
        bin2bcd(tm.tm_min),
        bin2bcd(tm.tm_hour),
        bin2bcd(tm.tm_mday),
        (uint8_t)tm.tm_wday,
        bin2bcd(tm.tm_mon + 1),
        bin2bcd(tm.tm_year % 100),
    };
    return i2c_dev_write(s_dev, REG_SECONDS, r, sizeof(r));
}

esp_err_t pcf85063_enable_half_minute_irq(bool enable)
{
    return i2c_dev_update_bits(s_dev, REG_CTRL2, CTRL2_HMI | CTRL2_TF, enable ? CTRL2_HMI : 0);
}

bool pcf85063_clear_irq(void)
{
    uint8_t c2;
    if (i2c_dev_read_u8(s_dev, REG_CTRL2, &c2) != ESP_OK) return false;
    if (!(c2 & CTRL2_TF)) return false;
    i2c_dev_write_u8(s_dev, REG_CTRL2, c2 & ~CTRL2_TF); /* TF löschen -> INT geht wieder high */
    return true;
}

esp_err_t pcf85063_sync_system_time(void)
{
    time_t t;
    bool valid;
    esp_err_t err = pcf85063_get_utc(&t, &valid);
    if (err != ESP_OK) return err;
    struct timeval tv = { .tv_sec = t };
    settimeofday(&tv, NULL);
    if (!valid) ESP_LOGW(TAG, "RTC-Zeit ungültig (Oszillator war gestoppt) – wird beim Abgleich gestellt");
    return ESP_OK;
}

void pcf85063_dump(void)
{
    uint8_t r[2] = {0};
    i2c_dev_read(s_dev, REG_CTRL1, r, 2);
    ESP_LOGI(TAG, "T1: RTC CTRL1=0x%02x CTRL2=0x%02x (HMI=%d TF=%d)", r[0], r[1], !!(r[1] & CTRL2_HMI), !!(r[1] & CTRL2_TF));
}

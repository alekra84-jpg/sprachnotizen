/* Hardware-Diagnose (0.7.2): Alle 15 min Zustand der Stromverbraucher nach /sdcard/hw.csv.
 * Ziel: unerklärte 60–65 mA ohne Nutzung (09.12., 11.12.) einem Bauteil zuordnen.
 * Mehrverbrauch erwärmt PMU und Chip -> Temperaturen zeigen den Beginn, die Zustände den Verursacher. */
#include "hwdiag.h"
#include <stdio.h>
#include <time.h>
#include "esp_log.h"
#include "soc/gpio_reg.h"
#include "driver/temperature_sensor.h"
#include "sdmmc_cmd.h"
#include "bsp/esp-bsp.h"
#include "axp2101.h"
#include "audio.h"
#include "power.h"
#include "input.h"
#include "board_pins.h"
#include "driver/gpio.h"
#include "esp_pm.h"
#include <string.h>

static const char *TAG = "hwdiag";
#define HW_FILE "/sdcard/hw2.csv"   /* 0.7.4: neue Spalten, neue Datei (hw.csv bleibt) */

static temperature_sensor_handle_t s_tsens;

static int out_level(int pin)          /* Ausgangszustand eines GPIO (auch reine Ausgänge) */
{
    uint32_t r = pin < 32 ? REG_READ(GPIO_OUT_REG) : REG_READ(GPIO_OUT1_REG);
    return (r >> (pin & 31)) & 1;
}

static uint16_t pmu_h6l8(uint8_t reg)
{
    uint8_t b[2] = {0};
    if (axp2101_read_regs(reg, b, 2) != ESP_OK) return 0;
    return ((uint16_t)(b[0] & 0x3F) << 8) | b[1];
}

static void collect(hwdiag_t *h)
{
    /* PMU: Chiptemperatur (TDIE, XPowersLib: 22 + (7274 - roh) / 20), VSYS, Schienen */
    uint16_t raw = pmu_h6l8(0x3C);
    h->pmu_temp_c10 = raw ? (int)(220 + (7274 - (int)raw) / 2) : -999;
    h->vsys_mv = pmu_h6l8(0x3A);
    axp2101_read_regs(0x80, &h->dcdc, 1);
    axp2101_read_regs(0x90, &h->ldo0, 1);
    axp2101_read_regs(0x91, &h->ldo1, 1);

    /* ESP32-S3: interne Temperatur */
    float c = -99.0f;
    if (s_tsens && temperature_sensor_enable(s_tsens) == ESP_OK) {
        temperature_sensor_get_celsius(s_tsens, &c);
        temperature_sensor_disable(s_tsens);
    }
    h->chip_temp_c10 = (int)(c * 10.0f);

    /* Display: was die Firmware meint und was das Panel meldet (0x0A: Bit4 wach, Bit2 Bild an) */
    h->disp_fw = power_display_is_on();
    h->panel_pm = -1;
    if (!h->disp_fw) {
        uint8_t pm = 0;
        if (bsp_display_read_reg(0x0A, &pm) == ESP_OK) h->panel_pm = pm;
    }
    h->touch_rst = out_level(BSP_LCD_TOUCH_RST);

    /* Audio: Codecs geöffnet, Verstärker an */
    h->codec_open = audio_codecs_open();
    h->pa_en = out_level(46);

    /* SD-Karte: antwortet sie im Bereitschaftszustand? */
    h->sd = bsp_sdcard ? (sdmmc_get_status(bsp_sdcard) == ESP_OK ? 1 : 0) : -1;

    /* 0.7.4: PMU-Leitung und Leichtschlaf (Zähler seit Start aus esp_pm_dump_locks) */
    h->pmu_irq = gpio_get_level(PIN_PMU_IRQ);
    h->pmu_stuck = input_pmu_stuck();
    h->sleeps = h->rejects = -1;
#if CONFIG_PM_PROFILING
    static char buf[2048];
    memset(buf, 0, sizeof(buf));
    FILE *m = fmemopen(buf, sizeof(buf) - 1, "w");
    if (m) {
        esp_pm_dump_locks(m);
        fclose(m);
        const char *p = strstr(buf, "light_sleep_counts:");
        if (p) sscanf(p, "light_sleep_counts:%ld light_sleep_reject_counts:%ld", &h->sleeps, &h->rejects);
    }
#endif
}

void hwdiag_init(void)
{
    temperature_sensor_config_t cfg = TEMPERATURE_SENSOR_CONFIG_DEFAULT(-10, 80);
    if (temperature_sensor_install(&cfg, &s_tsens) != ESP_OK) s_tsens = NULL;
    /* TDIE-Messung der PMU einschalten (ADC_CTRL Bit4) */
    uint8_t adc = 0;
    if (axp2101_read_regs(0x30, &adc, 1) == ESP_OK) axp2101_write_reg(0x30, adc | 0x10);
}

void hwdiag_log(const char *why)
{
    hwdiag_t h = {0};
    collect(&h);
    ESP_LOGI(TAG, "T7: HW PMU %.1f C, Chip %.1f C, VSYS %u mV, DCDC 0x%02x LDO 0x%02x/0x%02x | Display fw=%d Panel=0x%02x Touch-RST=%d | Codec=%d Verst=%d | SD=%d | PMU-IRQ=%d haengt=%d | Schlaf %ld, abgelehnt %ld",
             h.pmu_temp_c10 / 10.0, h.chip_temp_c10 / 10.0, h.vsys_mv, h.dcdc, h.ldo0, h.ldo1,
             h.disp_fw, h.panel_pm & 0xFF, h.touch_rst, h.codec_open, h.pa_en, h.sd,
             h.pmu_irq, h.pmu_stuck, h.sleeps, h.rejects);
    FILE *f = fopen(HW_FILE, "a");
    if (!f) return;
    if (ftell(f) == 0)
        fprintf(f, "unix;pmu_c;chip_c;vsys_mv;dcdc;ldo0;ldo1;display_fw;panel_pm;touch_rst;codec;verstaerker;sd;pmu_irq;pmu_haengt;schlaf;abgelehnt;anlass\n");
    fprintf(f, "%lld;%.1f;%.1f;%u;0x%02x;0x%02x;0x%02x;%d;%d;%d;%d;%d;%d;%d;%d;%ld;%ld;%s\n",
            (long long)time(NULL), h.pmu_temp_c10 / 10.0, h.chip_temp_c10 / 10.0, h.vsys_mv,
            h.dcdc, h.ldo0, h.ldo1, h.disp_fw, h.panel_pm, h.touch_rst, h.codec_open, h.pa_en, h.sd,
            h.pmu_irq, h.pmu_stuck, h.sleeps, h.rejects, why);
    fclose(f);
}

void hwdiag_print(void)
{
    FILE *f = fopen(HW_FILE, "r");
    if (!f) { printf("HWCSV FEHLT\n"); return; }
    printf("HWCSV BEGIN\n");
    char line[200];
    int n = 0;
    while (fgets(line, sizeof(line), f)) { fputs(line, stdout); n++; }
    fclose(f);
    printf("HWCSV END %d\n", n);
}

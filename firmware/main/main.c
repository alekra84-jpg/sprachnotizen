/*
 * Sprachnotizen – Phase 1: Inbetriebnahme-Testfirmware
 *
 * Prüft: Display, Touch, alle 3 Tasten (BOOT / PWR / Key3), Mic-Aufnahme auf SD,
 * Piepton, RTC, Akkustand, IMU – und ordnet per Pin-Sonde die Interrupt-Leitungen
 * von IMU, RTC und PMU den GPIOs zu.
 *
 * Alle Ereignisse werden zusätzlich über die USB-Konsole geloggt (Präfix "T1:"),
 * damit tools/serial_log.py sie mitschneiden kann.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <sys/stat.h>
#include <sys/time.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/queue.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "esp_system.h"
#include "driver/gpio.h"
#include "driver/usb_serial_jtag.h"
#include "driver/usb_serial_jtag_vfs.h"
#include "lvgl.h"
#include "bsp/esp-bsp.h"
#include "esp_lv_adapter.h"

#include "board_pins.h"
#include "axp2101.h"
#include "pcf85063.h"
#include "qmi8658.h"
#include "audio.h"
#include "i2c_dev.h"

static const char *TAG = "phase1";

#define MIN_REC_MS   400
#define TZ_BERLIN    "CET-1CEST,M3.5.0,M10.5.0/3"
#define REC_DIR      BSP_SD_MOUNT_POINT "/rec"

/* ---------- Zustand ---------- */

typedef enum { IMU_MODE_ACCEL, IMU_MODE_WOM_INT1, IMU_MODE_WOM_INT2, IMU_MODE_COUNT } imu_mode_t;
static const char *IMU_MODE_NAMES[] = { "Lage (125 Hz)", "WoM -> INT1", "WoM -> INT2" };

static struct {
    bool ok_pmu, ok_rtc, ok_imu, ok_sd, ok_audio;
    uint32_t cnt_boot, cnt_pwr, cnt_key3;
    char last_key[48];
    int64_t last_key_us;
    int touch_x, touch_y; uint32_t touch_cnt;
    imu_mode_t imu_mode;
    uint32_t wom_cnt;
    uint32_t rtc_irq_cnt;
    char last_rec[96];
} S = { .touch_x = -1, .touch_y = -1 };

static const gpio_num_t s_probe_pins[PROBE_PIN_COUNT] = PROBE_PINS;
static volatile uint32_t s_probe_edges[PROBE_PIN_COUNT];
typedef struct { uint8_t idx; int64_t t_us; } edge_evt_t;
static QueueHandle_t s_edge_q;

/* ---------- LVGL-Sperre ----------
 * ACHTUNG: bsp_display_lock() im Waveshare-BSP 2.0.1 gibt esp_err_t als bool zurück
 * (Erfolg -> false, Fehler -> true). Deshalb direkt den Adapter verwenden.
 * timeout_ms < 0 = unbegrenzt warten, 0 = nicht warten. */
static inline bool ui_lock(int32_t timeout_ms) { return esp_lv_adapter_lock(timeout_ms) == ESP_OK; }
static inline void ui_unlock(void) { esp_lv_adapter_unlock(); }

/* ---------- Pin-Sonde ---------- */

static void IRAM_ATTR probe_isr(void *arg)
{
    int idx = (int)arg;
    s_probe_edges[idx]++;
    edge_evt_t ev = { .idx = (uint8_t)idx, .t_us = esp_timer_get_time() };
    BaseType_t hp = pdFALSE;
    xQueueSendFromISR(s_edge_q, &ev, &hp);
    if (hp) portYIELD_FROM_ISR();
}

static void edge_log_task(void *arg)
{
    edge_evt_t ev;
    for (;;) {
        if (xQueueReceive(s_edge_q, &ev, portMAX_DELAY)) {
            ESP_LOGI(TAG, "T1: FLANKE GPIO%d (t=%lld ms, jetzt Pegel %d)", s_probe_pins[ev.idx],
                     ev.t_us / 1000, gpio_get_level(s_probe_pins[ev.idx]));
        }
    }
}

static void probe_init(void)
{
    s_edge_q = xQueueCreate(64, sizeof(edge_evt_t));
    xTaskCreate(edge_log_task, "edgelog", 3072, NULL, 4, NULL);
    esp_err_t err = gpio_install_isr_service(0);
    if (err != ESP_OK && err != ESP_ERR_INVALID_STATE) ESP_LOGE(TAG, "ISR-Service: %s", esp_err_to_name(err));
    for (int i = 0; i < PROBE_PIN_COUNT; i++) {
        gpio_config_t c = {
            .pin_bit_mask = 1ULL << s_probe_pins[i],
            .mode = GPIO_MODE_INPUT,
            .pull_up_en = GPIO_PULLUP_ENABLE,   /* RTC-INT ist Open-Drain */
            .intr_type = GPIO_INTR_NEGEDGE,
        };
        gpio_config(&c);
        gpio_isr_handler_add(s_probe_pins[i], probe_isr, (void *)i);
    }
}

/* ---------- I2C-Scan ---------- */

static void i2c_scan(void)
{
    char buf[128]; int n = 0;
    for (int a = 0x08; a < 0x78; a++) {
        if (i2c_dev_probe(a)) n += snprintf(buf + n, sizeof(buf) - n, "0x%02x ", a);
    }
    buf[n] = 0;
    ESP_LOGI(TAG, "T1: I2C-SCAN %s(erwartet: 0x18 ES8311, 0x34 AXP2101, 0x40 ES7210, 0x51 RTC, 0x5a Touch, 0x6b IMU)", buf);
}

/* ---------- UI ---------- */

static lv_obj_t *lbl_keys, *lbl_touch, *lbl_audio, *lbl_sys, *lbl_imu, *lbl_probe, *lbl_status, *dot_touch;
static lv_obj_t *btn_imu_lbl;

static lv_obj_t *make_label(lv_obj_t *parent, const lv_font_t *font, lv_color_t color)
{
    lv_obj_t *l = lv_label_create(parent);
    lv_obj_set_width(l, lv_pct(100));
    lv_obj_set_style_text_font(l, font, 0);
    lv_obj_set_style_text_color(l, color, 0);
    lv_label_set_long_mode(l, LV_LABEL_LONG_WRAP);
    return l;
}

static void set_imu_mode(imu_mode_t m)
{
    if (!S.ok_imu) return;
    S.imu_mode = m;
    esp_err_t err = ESP_OK;
    switch (m) {
    case IMU_MODE_ACCEL:    err = qmi8658_start_accel(); break;
    case IMU_MODE_WOM_INT1: err = qmi8658_config_wom(150, 1); break;
    case IMU_MODE_WOM_INT2: err = qmi8658_config_wom(150, 2); break;
    default: break;
    }
    for (int i = 0; i < PROBE_PIN_COUNT; i++) s_probe_edges[i] = 0;
    S.wom_cnt = 0;
    ESP_LOGI(TAG, "T1: IMU-Modus %s (%s) – Flankenzähler zurückgesetzt", IMU_MODE_NAMES[m], esp_err_to_name(err));
    if (btn_imu_lbl) lv_label_set_text_fmt(btn_imu_lbl, "IMU: %s", m == IMU_MODE_ACCEL ? "Lage" : (m == IMU_MODE_WOM_INT1 ? "INT1" : "INT2"));
}

static void on_btn_beep(lv_event_t *e)  { audio_beep(1000, 150); ESP_LOGI(TAG, "T1: Piepton"); }
static void on_btn_play(lv_event_t *e)  { if (S.last_rec[0]) audio_play_wav(S.last_rec); }
static void on_btn_imu(lv_event_t *e)   { set_imu_mode((S.imu_mode + 1) % IMU_MODE_COUNT); }
static void on_btn_reset(lv_event_t *e)
{
    S.cnt_boot = S.cnt_pwr = S.cnt_key3 = S.touch_cnt = S.wom_cnt = S.rtc_irq_cnt = 0;
    for (int i = 0; i < PROBE_PIN_COUNT; i++) s_probe_edges[i] = 0;
}

static void on_touch(lv_event_t *e)
{
    lv_point_t p;
    lv_indev_get_point(lv_indev_active(), &p);
    S.touch_x = p.x; S.touch_y = p.y;
    if (lv_event_get_code(e) == LV_EVENT_PRESSED) {
        S.touch_cnt++;
        ESP_LOGI(TAG, "T1: Touch x=%d y=%d", (int)p.x, (int)p.y);
    }
    lv_obj_set_pos(dot_touch, p.x - 10, p.y - 10);
    lv_obj_set_hidden(dot_touch, false);
}

static void on_indev_event(lv_event_t *e)
{
    lv_indev_t *in = lv_event_get_indev(e) ? lv_event_get_indev(e) : bsp_display_get_input_dev();
    lv_point_t p = {0};
    if (in) lv_indev_get_point(in, &p);
    ESP_LOGI(TAG, "T1: TOUCH-ROH %s x=%d y=%d",
             lv_event_get_code(e) == LV_EVENT_PRESSED ? "gedrueckt" : "losgelassen", (int)p.x, (int)p.y);
}

static lv_obj_t *make_btn(lv_obj_t *parent, const char *txt, lv_event_cb_t cb, lv_obj_t **lbl_out)
{
    lv_obj_t *b = lv_button_create(parent);
    lv_obj_set_size(b, 108, 56);
    lv_obj_set_style_bg_color(b, lv_color_hex(0x2F7DF6), 0);
    lv_obj_add_event_cb(b, cb, LV_EVENT_CLICKED, NULL);
    lv_obj_t *l = lv_label_create(b);
    lv_label_set_text(l, txt);
    lv_obj_set_style_text_font(l, &lv_font_montserrat_16, 0);
    lv_obj_center(l);
    if (lbl_out) *lbl_out = l;
    return b;
}

static void ui_create(void)
{
    lv_obj_t *scr = lv_screen_active();
    lv_obj_set_style_bg_color(scr, lv_color_black(), 0);
    lv_obj_set_style_pad_all(scr, 0, 0);
    lv_obj_add_event_cb(scr, on_touch, LV_EVENT_PRESSED, NULL);
    lv_obj_add_event_cb(scr, on_touch, LV_EVENT_PRESSING, NULL);

    lv_obj_t *col = lv_obj_create(scr);
    lv_obj_set_size(col, 480, 400);
    lv_obj_set_pos(col, 0, 0);
    lv_obj_set_style_bg_opa(col, LV_OPA_TRANSP, 0);
    lv_obj_set_style_border_width(col, 0, 0);
    lv_obj_set_style_pad_all(col, 12, 0);
    lv_obj_set_style_pad_row(col, 6, 0);
    lv_obj_set_flex_flow(col, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_clickable(col, false);   /* Touch geht an den Bildschirm */
    lv_obj_set_event_bubble(col, true);

    lv_obj_t *title = make_label(col, &lv_font_montserrat_20, lv_color_hex(0x2F7DF6));
    lv_label_set_text(title, "Sprachnotizen - Phase 1 Test");

    const lv_color_t fg = lv_color_hex(0xE0E0E0);
    lbl_keys  = make_label(col, &lv_font_montserrat_20, lv_color_hex(0xFFD54F));
    lbl_touch = make_label(col, &lv_font_montserrat_16, fg);
    lbl_audio = make_label(col, &lv_font_montserrat_16, fg);
    lbl_sys   = make_label(col, &lv_font_montserrat_16, fg);
    lbl_imu   = make_label(col, &lv_font_montserrat_16, fg);
    lbl_probe = make_label(col, &lv_font_montserrat_16, lv_color_hex(0x80CBC4));
    lbl_status = make_label(col, &lv_font_montserrat_16, lv_color_hex(0xEF9A9A));

    lv_obj_t *row = lv_obj_create(scr);
    lv_obj_set_size(row, 480, 80);
    lv_obj_set_pos(row, 0, 400);
    lv_obj_set_style_bg_opa(row, LV_OPA_TRANSP, 0);
    lv_obj_set_style_border_width(row, 0, 0);
    lv_obj_set_flex_flow(row, LV_FLEX_FLOW_ROW);
    lv_obj_set_flex_align(row, LV_FLEX_ALIGN_SPACE_EVENLY, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    lv_obj_set_scrollable(row, false);
    make_btn(row, "Ton", on_btn_beep, NULL);
    make_btn(row, "Abspielen", on_btn_play, NULL);
    make_btn(row, "IMU: Lage", on_btn_imu, &btn_imu_lbl);
    make_btn(row, "Reset", on_btn_reset, NULL);

    dot_touch = lv_obj_create(scr);
    lv_obj_set_size(dot_touch, 20, 20);
    lv_obj_set_style_radius(dot_touch, LV_RADIUS_CIRCLE, 0);
    lv_obj_set_style_bg_color(dot_touch, lv_color_hex(0x1FB57A), 0);
    lv_obj_set_style_border_width(dot_touch, 0, 0);
    lv_obj_set_clickable(dot_touch, false);
    lv_obj_set_hidden(dot_touch, true);
}

static void ui_update(void)
{
    audio_rec_info_t ri;
    audio_rec_get_info(&ri);
    bool recent = S.last_key_us && (esp_timer_get_time() - S.last_key_us) < 3000000;

    lv_label_set_text_fmt(lbl_keys,
        "Tasten:  BOOT %lu  |  PWR %lu  |  Key3 %lu\n> %s",
        (unsigned long)S.cnt_boot, (unsigned long)S.cnt_pwr, (unsigned long)S.cnt_key3,
        recent ? S.last_key : "Taste druecken ...");

    lv_label_set_text_fmt(lbl_touch, "Touch: x=%d y=%d  (%lu Beruehrungen)",
        S.touch_x, S.touch_y, (unsigned long)S.touch_cnt);

    if (ri.recording) {
        lv_label_set_text_fmt(lbl_audio, "AUFNAHME %lu.%lu s  Pegel MIC1 %d%% MIC2 %d%%  Latenz %lu ms",
            (unsigned long)(ri.samples / 16000), (unsigned long)(ri.samples % 16000) / 1600,
            ri.peak_l * 100 / 32768, ri.peak_r * 100 / 32768, (unsigned long)ri.start_latency_ms);
    } else {
        lv_label_set_text_fmt(lbl_audio, "Audio: %s  SD: %s\nLetzte: %s",
            S.ok_audio ? "OK" : "FEHLER", S.ok_sd ? "OK" : "FEHLT",
            S.last_rec[0] ? S.last_rec + strlen(BSP_SD_MOUNT_POINT) : "-");
    }

    char tbuf[40] = "RTC FEHLER";
    if (S.ok_rtc) {
        time_t now = time(NULL);
        struct tm lt;
        localtime_r(&now, &lt);
        strftime(tbuf, sizeof(tbuf), "%d.%m.%Y %H:%M:%S", &lt);
    }
    axp2101_status_t ps = {0};
    if (S.ok_pmu) axp2101_get_status(&ps);
    lv_label_set_text_fmt(lbl_sys, "Zeit: %s (RTC-INT %lu)\nAkku: %s %d%% %u mV %s%s",
        tbuf, (unsigned long)S.rtc_irq_cnt,
        !S.ok_pmu ? "PMU FEHLER" : (ps.battery_present ? "" : "kein Akku,"),
        ps.percent, ps.voltage_mv, ps.vbus_present ? "USB " : "", ps.charging ? "laedt" : "");

    if (!S.ok_imu) {
        lv_label_set_text(lbl_imu, "IMU: FEHLER");
    } else if (S.imu_mode == IMU_MODE_ACCEL) {
        int16_t x = 0, y = 0, z = 0;
        qmi8658_read_accel_mg(&x, &y, &z);
        lv_label_set_text_fmt(lbl_imu, "IMU 0x%02x: x=%d y=%d z=%d mg", qmi8658_address(), x, y, z);
    } else {
        lv_label_set_text_fmt(lbl_imu, "IMU %s: Bewegung erkannt %lu x (bewegen!)",
            IMU_MODE_NAMES[S.imu_mode], (unsigned long)S.wom_cnt);
    }

    char pb[160]; int n = 0;
    n += snprintf(pb + n, sizeof(pb) - n, "Flanken: ");
    for (int i = 0; i < PROBE_PIN_COUNT; i++) {
        n += snprintf(pb + n, sizeof(pb) - n, "G%d=%lu ", s_probe_pins[i], (unsigned long)s_probe_edges[i]);
    }
    lv_label_set_text(lbl_probe, pb);

    lv_label_set_text_fmt(lbl_status, "%s%s%s%s%s",
        S.ok_pmu ? "" : "PMU! ", S.ok_rtc ? "" : "RTC! ", S.ok_imu ? "" : "IMU! ",
        S.ok_sd ? "" : "SD! ", S.ok_audio ? "" : "Audio! ");
}

/* ---------- Tasten & Aufnahme ---------- */

static void note_key(const char *name, uint32_t *cnt)
{
    (*cnt)++;
    strlcpy(S.last_key, name, sizeof(S.last_key));
    S.last_key_us = esp_timer_get_time();
    ESP_LOGI(TAG, "T1: TASTE %s (Zaehler %lu)", name, (unsigned long)*cnt);
}

static void make_rec_path(char *out, size_t len)
{
    time_t now = time(NULL);
    struct tm lt;
    localtime_r(&now, &lt);
    char ts[20];
    strftime(ts, sizeof(ts), "%Y%m%d_%H%M%S", &lt);
    snprintf(out, len, REC_DIR "/%s.wav", ts);
}

static void key_task(void *arg)
{
    gpio_config_t c = {
        .pin_bit_mask = (1ULL << PIN_KEY_REC) | (1ULL << PIN_KEY_BOOT),
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = GPIO_PULLUP_ENABLE,
    };
    gpio_config(&c);

    bool key3_prev = false, boot_prev = false;
    int64_t key3_down_us = 0;
    int pmu_div = 0;
    char path[64];

    for (;;) {
        bool key3 = gpio_get_level(PIN_KEY_REC) == 0;
        bool boot = gpio_get_level(PIN_KEY_BOOT) == 0;

        if (key3 && !key3_prev) {
            key3_down_us = esp_timer_get_time();
            note_key("Key3 (GPIO18) gedrueckt", &S.cnt_key3);
            if (S.ok_sd && S.ok_audio) {
                make_rec_path(path, sizeof(path));
                if (audio_rec_start(path, key3_down_us) == ESP_OK) audio_beep(1200, 80);
            }
        } else if (!key3 && key3_prev) {
            uint32_t held = (uint32_t)((esp_timer_get_time() - key3_down_us) / 1000);
            ESP_LOGI(TAG, "T1: TASTE Key3 losgelassen nach %lu ms", (unsigned long)held);
            if (held < MIN_REC_MS) {
                audio_rec_discard();
            } else {
                uint32_t ms = audio_rec_stop();
                if (ms) {
                    strlcpy(S.last_rec, path, sizeof(S.last_rec));
                    audio_beep(800, 80);
                }
            }
        }
        if (boot && !boot_prev) note_key("BOOT (GPIO0) gedrueckt", &S.cnt_boot);
        key3_prev = key3;
        boot_prev = boot;

        if (S.ok_pmu && ++pmu_div >= 2) { /* alle 20 ms */
            pmu_div = 0;
            uint32_t ev = axp2101_poll_key();
            if (ev & AXP_KEY_PRESS)   note_key("PWR (AXP2101) gedrueckt", &S.cnt_pwr);
            if (ev & AXP_KEY_SHORT)   ESP_LOGI(TAG, "T1: TASTE PWR kurz (PMU-Ereignis)");
            if (ev & AXP_KEY_LONG)    ESP_LOGI(TAG, "T1: TASTE PWR lang (PMU-Ereignis)");
            if (ev & AXP_KEY_RELEASE) ESP_LOGI(TAG, "T1: TASTE PWR losgelassen");
        }
        vTaskDelay(pdMS_TO_TICKS(10));
    }
}

/* ---------- Serielle Befehle (Uhr stellen ohne App) ---------- */

static void console_task(void *arg)
{
    /* Blockierendes Lesen von stdin über USB-Serial-JTAG */
    usb_serial_jtag_driver_config_t cfg = USB_SERIAL_JTAG_DRIVER_CONFIG_DEFAULT();
    if (usb_serial_jtag_driver_install(&cfg) == ESP_OK) usb_serial_jtag_vfs_use_driver();
    setvbuf(stdin, NULL, _IONBF, 0);
    char line[64];
    for (;;) {
        if (fgets(line, sizeof(line), stdin)) {
            long long t;
            if (sscanf(line, "settime %lld", &t) == 1 && t > 1700000000LL) {
                pcf85063_set_utc((time_t)t);
                pcf85063_sync_system_time();
                ESP_LOGI(TAG, "T1: Zeit gesetzt auf %lld", t);
            } else if (strncmp(line, "imu", 3) == 0 && line[3] >= '0' && line[3] <= '2') {
                imu_mode_t m = (imu_mode_t)(line[3] - '0');
                if (ui_lock(500)) { set_imu_mode(m); ui_unlock(); }
            } else if (strncmp(line, "pmu", 3) == 0) {
                axp2101_dump();
            } else if (strncmp(line, "vol ", 4) == 0) {
                audio_set_volume(atoi(line + 4));
            } else if (strncmp(line, "gain ", 5) == 0) {
                audio_set_mic_gain((float)atof(line + 5));
            } else if (strncmp(line, "beep", 4) == 0) {
                audio_beep(1000, 150);
            } else if (strncmp(line, "play", 4) == 0) {
                if (S.last_rec[0]) audio_play_wav(S.last_rec);
                ESP_LOGI(TAG, "T1: Abspielen %s", S.last_rec[0] ? S.last_rec : "(keine Aufnahme)");
            } else if (strncmp(line, "scan", 4) == 0) {
                i2c_scan();
            } else if (strncmp(line, "rtc", 3) == 0) {
                pcf85063_dump();
            } else if (strncmp(line, "status", 6) == 0) {
                ESP_LOGI(TAG, "T1: STATUS boot=%lu pwr=%lu key3=%lu touch=%lu wom=%lu rtcint=%lu",
                    (unsigned long)S.cnt_boot, (unsigned long)S.cnt_pwr, (unsigned long)S.cnt_key3,
                    (unsigned long)S.touch_cnt, (unsigned long)S.wom_cnt, (unsigned long)S.rtc_irq_cnt);
                for (int i = 0; i < PROBE_PIN_COUNT; i++)
                    ESP_LOGI(TAG, "T1: FLANKEN GPIO%d=%lu", s_probe_pins[i], (unsigned long)s_probe_edges[i]);
            }
        }
        vTaskDelay(pdMS_TO_TICKS(50));
    }
}

/* ---------- Start ---------- */

void app_main(void)
{
    setenv("TZ", TZ_BERLIN, 1);
    tzset();

    ESP_ERROR_CHECK(bsp_i2c_init());

    i2c_scan();
    S.ok_pmu = axp2101_init() == ESP_OK;        /* schaltet u. a. die Mikrofon-Schiene ein */
    S.ok_rtc = pcf85063_init() == ESP_OK && pcf85063_sync_system_time() == ESP_OK;
    if (S.ok_rtc) pcf85063_enable_half_minute_irq(true);
    S.ok_imu = qmi8658_init() == ESP_OK;
    if (S.ok_imu) set_imu_mode(IMU_MODE_ACCEL);

    S.ok_sd = bsp_sdcard_mount() == ESP_OK;
    if (S.ok_sd) mkdir(REC_DIR, 0775);
    S.ok_audio = audio_init() == ESP_OK;

    lv_display_t *disp = bsp_display_start();
    if (!disp) ESP_LOGE(TAG, "Display-Start fehlgeschlagen");
    bsp_display_backlight_on();
    bsp_display_brightness_set(70);

    probe_init();

    lv_indev_t *indev = bsp_display_get_input_dev();
    ESP_LOGI(TAG, "T1: Touch-Eingabegeraet %s", indev ? "angemeldet" : "FEHLT");

    ui_lock(-1);
    ui_create();
    if (indev) {
        lv_indev_add_event_cb(indev, on_indev_event, LV_EVENT_PRESSED, NULL);
        lv_indev_add_event_cb(indev, on_indev_event, LV_EVENT_RELEASED, NULL);
    }
    ui_unlock();
    i2c_scan(); /* nach Display-Start: jetzt muss auch der Touch-Chip antworten */

    xTaskCreatePinnedToCore(key_task, "keys", 4096, NULL, 12, NULL, 0);
    xTaskCreate(console_task, "console", 3072, NULL, 3, NULL);

    ESP_LOGI(TAG, "T1: BEREIT pmu=%d rtc=%d imu=%d sd=%d audio=%d",
             S.ok_pmu, S.ok_rtc, S.ok_imu, S.ok_sd, S.ok_audio);
    if (S.ok_audio) audio_beep(1000, 120);

    int tick = 0;
    for (;;) {
        if (S.ok_imu && S.imu_mode != IMU_MODE_ACCEL && qmi8658_wom_triggered()) {
            S.wom_cnt++;
            ESP_LOGI(TAG, "T1: IMU Bewegung (%s)", IMU_MODE_NAMES[S.imu_mode]);
        }
        if (S.ok_rtc && ++tick % 5 == 0 && pcf85063_clear_irq()) {
            S.rtc_irq_cnt++;
            ESP_LOGI(TAG, "T1: RTC Halbminuten-Interrupt");
        }
        if (ui_lock(100)) {
            ui_update();
            ui_unlock();
        }
        vTaskDelay(pdMS_TO_TICKS(200));
    }
}

#include "power.h"
#include <stdio.h>
#include <time.h>
#include <unistd.h>
#include "esp_system.h"
#include "esp_core_dump.h"
#include <stdlib.h>
#include "app.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "esp_log.h"
#include "esp_pm.h"
#include "esp_sleep.h"
#include "esp_timer.h"
#include "esp_lv_adapter.h"
#include "bsp/esp-bsp.h"
#include "axp2101.h"
#include "hwdiag.h"

static const char *TAG = "power";

#define LOG_FILE        "/sdcard/power.csv"
#define PMLOCK_FILE     "/sdcard/pmlocks.txt"
#define HANG_FILE       "/sdcard/haenger.txt"
#define LOG_INTERVAL_MS (15 * 60 * 1000)

static esp_pm_lock_handle_t s_cpu_lock, s_nosleep_lock;
static uint8_t s_reasons;
static portMUX_TYPE s_mux = portMUX_INITIALIZER_UNLOCKED;
static bool s_disp_on = true;
static bool s_pm_ok;

static struct {
    uint32_t wake_key, wake_pmu, wake_imu;
    uint32_t display_on_count;
    int64_t  display_on_us, display_on_since;
    int64_t  boot_us;
} s_stat;

/* ---------- Wachhalten ---------- */

void power_keep_awake(wake_reason_t why, bool on)
{
    if (!s_pm_ok) return;
    bool acquire = false, release = false;
    portENTER_CRITICAL(&s_mux);
    uint8_t before = s_reasons;
    if (on) s_reasons |= (1u << why);
    else s_reasons &= ~(1u << why);
    acquire = !before && s_reasons;
    release = before && !s_reasons;
    portEXIT_CRITICAL(&s_mux);
    if (acquire) {
        esp_pm_lock_acquire(s_cpu_lock);
        esp_pm_lock_acquire(s_nosleep_lock);
    } else if (release) {
        esp_pm_lock_release(s_nosleep_lock);
        esp_pm_lock_release(s_cpu_lock);
    }
}

/* ---------- Display ---------- */

bool power_display_is_on(void) { return s_disp_on; }

static int s_brightness = -1;   /* zuletzt ans Panel geschickt */

void power_display(bool on, int brightness)
{
    if (on && !s_disp_on) {
        power_keep_awake(WAKE_DISPLAY, true);
        /* Panel wecken (Helligkeit ist noch 0), dann neuen Inhalt zeichnen, dann hell schalten */
        bsp_display_panel_sleep(false);
        bsp_touch_power(true);
        esp_lv_adapter_resume();
        /* Das Panel verliert im Tiefschlaf (SLPIN + DSTBON) seinen Bildspeicher und wird beim
         * Aufwachen neu initialisiert. refresh_now zeichnet nur geänderte Bereiche – darum vorher
         * den ganzen Bildschirm ungültig machen, sonst bleiben alte/leere Flächen stehen. */
        lv_display_t *disp = lv_display_get_default();
        if (bsp_display_lock(500)) {
            lv_obj_invalidate(lv_display_get_screen_active(disp));
            bsp_display_unlock();
        }
        esp_lv_adapter_refresh_now(disp);
        s_disp_on = true;
        s_stat.display_on_count++;
        s_stat.display_on_since = esp_timer_get_time();
    } else if (!on && s_disp_on) {
        bsp_display_brightness_set(0);
        s_brightness = 0;
        bsp_display_panel_sleep(true);
        bsp_touch_power(false);
        if (esp_lv_adapter_pause(1000) != ESP_OK) ESP_LOGW(TAG, "LVGL ließ sich nicht anhalten");
        s_disp_on = false;
        s_stat.display_on_us += esp_timer_get_time() - s_stat.display_on_since;
        power_keep_awake(WAKE_DISPLAY, false);
        return;
    }
    /* Nur bei Änderung zum Panel schicken: Der Befehl läuft über dieselbe QSPI-Leitung wie das Bild
     * (bisher 5x pro Sekunde, auch während LVGL zeichnete). */
    if (on && brightness != s_brightness) {
        bsp_display_brightness_set(brightness);
        s_brightness = brightness;
    }
}

/* ---------- Weck-Pins ---------- */

typedef struct { gpio_num_t pin; TaskHandle_t task; } wake_ctx_t;
static wake_ctx_t s_ctx[GPIO_NUM_MAX];

static void wake_isr(void *arg)
{
    wake_ctx_t *c = arg;
    gpio_intr_disable(c->pin);          /* Pegel-Interrupt: nur einmal auslösen */
    BaseType_t hp = pdFALSE;
    if (c->task) vTaskNotifyGiveFromISR(c->task, &hp);
    if (hp) portYIELD_FROM_ISR();
}

esp_err_t power_wake_pin(gpio_num_t pin, bool pullup)
{
    gpio_config_t c = {
        .pin_bit_mask = 1ULL << pin,
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = pullup ? GPIO_PULLUP_ENABLE : GPIO_PULLUP_DISABLE,
        .intr_type = GPIO_INTR_DISABLE,
    };
    esp_err_t err = gpio_config(&c);
    if (err != ESP_OK) return err;
    err = gpio_install_isr_service(0);
    if (err != ESP_OK && err != ESP_ERR_INVALID_STATE) return err;
    s_ctx[pin].pin = pin;
    gpio_isr_handler_remove(pin);
    return gpio_isr_handler_add(pin, wake_isr, &s_ctx[pin]);
}

void power_wake_rearm(gpio_num_t pin, int level, void *task)
{
    s_ctx[pin].task = task;
    gpio_int_type_t t = level ? GPIO_INTR_HIGH_LEVEL : GPIO_INTR_LOW_LEVEL;
    gpio_set_intr_type(pin, t);
    gpio_wakeup_enable(pin, t);          /* weckt auch aus dem Leichtschlaf */
    gpio_intr_enable(pin);
}

void power_wake_disarm(gpio_num_t pin)
{
    gpio_intr_disable(pin);
    gpio_wakeup_disable(pin);            /* sonst weckt ein dauerhaft aktiver Pegel weiter (Schlaf abgelehnt) */
}

void power_count_wake(gpio_num_t pin)
{
    if (pin == GPIO_NUM_18 || pin == GPIO_NUM_0) s_stat.wake_key++;   /* Key3 und Taste 1 (BOOT) */
    else if (pin == GPIO_NUM_16) s_stat.wake_pmu++;
    else if (pin == GPIO_NUM_17) s_stat.wake_imu++;
}

/* ---------- Akku-Protokoll ---------- */

void power_log_now(const char *why)
{
    axp2101_status_t ps = {0};
    axp2101_get_status(&ps);
    int64_t disp_us = s_stat.display_on_us + (s_disp_on ? esp_timer_get_time() - s_stat.display_on_since : 0);
    FILE *f = fopen(LOG_FILE, "a");
    if (!f) return;
    if (ftell(f) == 0) fprintf(f, "unix;prozent;mV;laedt;usb;laufzeit_min;display_an_s;display_ein;weck_taste;weck_pmu;weck_imu;anlass\n");
    fprintf(f, "%lld;%d;%u;%d;%d;%lld;%lld;%lu;%lu;%lu;%lu;%s\n",
            (long long)time(NULL), ps.percent, ps.voltage_mv, ps.charging, ps.vbus_present,
            (long long)((esp_timer_get_time() - s_stat.boot_us) / 60000000), (long long)(disp_us / 1000000),
            (unsigned long)s_stat.display_on_count, (unsigned long)s_stat.wake_key,
            (unsigned long)s_stat.wake_pmu, (unsigned long)s_stat.wake_imu, why);
    fclose(f);
}

/* Wie lange welche Sperre den Leichtschlaf verhindert hat (CONFIG_PM_PROFILING) */
static void log_pm_locks(void)
{
#if CONFIG_PM_PROFILING
    FILE *f = fopen(PMLOCK_FILE, "a");
    if (!f) return;
    fprintf(f, "--- %lld wach-Gruende 0x%02x\n", (long long)time(NULL), s_reasons);
    esp_pm_dump_locks(f);
    fclose(f);
#endif
}

void power_note_problem(const char *what)
{
    FILE *f = fopen(HANG_FILE, "a");
    if (!f) return;
    fprintf(f, "%lld;%s;fw=%s\n", (long long)time(NULL), what, APP_VERSION);
    fflush(f); fsync(fileno(f));
    fclose(f);
}

void power_dump(void)
{
    axp2101_status_t ps = {0};
    axp2101_get_status(&ps);
    int64_t disp_us = s_stat.display_on_us + (s_disp_on ? esp_timer_get_time() - s_stat.display_on_since : 0);
    ESP_LOGI(TAG, "T7: AKKU %d%% %u mV laedt=%d usb=%d | seit Start %lld min, Display an %lld s (%lu x) | Wecken: Taste %lu, PMU %lu, IMU %lu | wach-Gruende 0x%02x",
             ps.percent, ps.voltage_mv, ps.charging, ps.vbus_present,
             (long long)((esp_timer_get_time() - s_stat.boot_us) / 60000000), (long long)(disp_us / 1000000),
             (unsigned long)s_stat.display_on_count, (unsigned long)s_stat.wake_key, (unsigned long)s_stat.wake_pmu,
             (unsigned long)s_stat.wake_imu, s_reasons);
#if CONFIG_PM_PROFILING
    esp_pm_dump_locks(stdout);
#endif
}

static void print_file(const char *path);
void power_print_log(void) { print_file(LOG_FILE); }
void power_print_hangs(void) { print_file(HANG_FILE); }
void power_print_pmlocks(void) { print_file(PMLOCK_FILE); }

static void print_file(const char *path)
{
    FILE *f = fopen(path, "r");
    if (!f) { printf("POWERCSV FEHLT\n"); return; }
    char line[160];
    unsigned n = 0;
    printf("POWERCSV BEGIN\n");
    while (fgets(line, sizeof(line), f)) {
        fputs(line, stdout);
        if (++n % 20 == 0) { fflush(stdout); vTaskDelay(pdMS_TO_TICKS(20)); }   /* USB-Puffer nicht überlaufen lassen */
    }
    fclose(f);
    printf("POWERCSV END %u\n", n);
    fflush(stdout);
}

/* ---------- Hänger-Wächter ---------- */

static volatile int64_t s_alive_us[ALIVE_COUNT];
static volatile int s_alive_step[ALIVE_COUNT], s_alive_arg[ALIVE_COUNT];
static const int64_t HANG_LIMIT_US[ALIVE_COUNT] = { 150 * 1000000LL, 60 * 1000000LL };
static const char *const ALIVE_NAME[ALIVE_COUNT] = { "app", "input" };

void power_alive(int who, int step, int arg)
{
    if (who < 0 || who >= ALIVE_COUNT) return;
    s_alive_step[who] = step;
    s_alive_arg[who] = arg;
    s_alive_us[who] = esp_timer_get_time();
}

static void check_hang(void)
{
    int64_t now = esp_timer_get_time();
    for (int i = 0; i < ALIVE_COUNT; i++) {
        if (!s_alive_us[i] || now - s_alive_us[i] < HANG_LIMIT_US[i]) continue;
        int secs = (int)((now - s_alive_us[i]) / 1000000);
        ESP_LOGE(TAG, "T7: HAENGER %s steht seit %d s in Schritt %d (arg %d) - Neustart",
                 ALIVE_NAME[i], secs, s_alive_step[i], s_alive_arg[i]);
        FILE *f = fopen(HANG_FILE, "a");
        if (f) {
            fprintf(f, "%lld;%s;schritt=%d;arg=%d;seit_s=%d;fw=%s\n", (long long)time(NULL), ALIVE_NAME[i],
                    s_alive_step[i], s_alive_arg[i], secs, APP_VERSION);
            for (int j = 0; j < ALIVE_COUNT; j++)
                fprintf(f, "  %s: schritt=%d arg=%d vor %lld s\n", ALIVE_NAME[j], s_alive_step[j], s_alive_arg[j],
                        s_alive_us[j] ? (long long)((now - s_alive_us[j]) / 1000000) : -1LL);
            fflush(f); fsync(fileno(f));
            fclose(f);
        }
        power_log_now("haenger");
        vTaskDelay(pdMS_TO_TICKS(200));
        esp_restart();
    }
}

/* Nach Absturz/Watchdog: Kurzfassung aus dem Core-Dump (Partition „coredump“) festhalten.
 * Den vollständigen Dump liest man am PC: esptool read-flash 0xF10000 0x10000 + idf.py coredump-info. */
static void log_crash_summary(void)
{
    esp_reset_reason_t r = esp_reset_reason();
    if (r != ESP_RST_PANIC && r != ESP_RST_INT_WDT && r != ESP_RST_TASK_WDT && r != ESP_RST_WDT) return;
    esp_core_dump_summary_t *sum = malloc(sizeof(*sum));
    if (!sum) return;
    FILE *f = fopen(HANG_FILE, "a");
    if (f) {
        if (esp_core_dump_get_summary(sum) == ESP_OK) {
            fprintf(f, "%lld;absturz;aufgabe=%s;pc=0x%08lx;fw=%s\n  bt:", (long long)time(NULL), sum->exc_task,
                    (unsigned long)sum->exc_pc, APP_VERSION);
            for (int i = 0; i < (int)sum->exc_bt_info.depth && i < 16; i++) fprintf(f, " 0x%08lx", (unsigned long)sum->exc_bt_info.bt[i]);
            fprintf(f, "\n");
        } else {
            fprintf(f, "%lld;absturz;kein Core-Dump;grund=%d;fw=%s\n", (long long)time(NULL), (int)r, APP_VERSION);
        }
        fflush(f); fsync(fileno(f));
        fclose(f);
    }
    free(sum);
}

static const char *reset_name(void)
{
    switch (esp_reset_reason()) {
    case ESP_RST_POWERON:   return "start:ein";
    case ESP_RST_SW:        return "start:software";
    case ESP_RST_PANIC:     return "start:absturz";
    case ESP_RST_INT_WDT:
    case ESP_RST_TASK_WDT:
    case ESP_RST_WDT:       return "start:watchdog";
    case ESP_RST_BROWNOUT:  return "start:unterspannung";
    case ESP_RST_USB:       return "start:usb";
    case ESP_RST_EXT:       return "start:reset";
    default:                return "start";
    }
}

static void log_task(void *arg)
{
    vTaskDelay(pdMS_TO_TICKS(5000));
    hwdiag_init();
    power_log_now(reset_name());
    hwdiag_log(reset_name());
    log_crash_summary();
    int64_t next_log = esp_timer_get_time() + LOG_INTERVAL_MS * 1000LL;
    for (;;) {
        vTaskDelay(pdMS_TO_TICKS(15000));
        check_hang();
        if (esp_timer_get_time() >= next_log) {
            next_log += LOG_INTERVAL_MS * 1000LL;
            char why[24];
            snprintf(why, sizeof(why), "15min w=%02x", s_reasons);   /* wer hält gerade wach */
            power_log_now(why);
            log_pm_locks();
            hwdiag_log(why);
        }
    }
}

/* ---------- Start ---------- */

esp_err_t power_init(void)
{
    s_stat.boot_us = esp_timer_get_time();
    s_stat.display_on_since = s_stat.boot_us;
    esp_pm_lock_create(ESP_PM_CPU_FREQ_MAX, 0, "wach", &s_cpu_lock);
    esp_pm_lock_create(ESP_PM_NO_LIGHT_SLEEP, 0, "nicht_schlafen", &s_nosleep_lock);
    s_pm_ok = s_cpu_lock && s_nosleep_lock;
    /* Bis die Anzeige läuft: wach bleiben (Display gilt beim Start als an) */
    power_keep_awake(WAKE_DISPLAY, true);

    esp_pm_config_t cfg = {
        .max_freq_mhz = 240,
        .min_freq_mhz = 40,
        .light_sleep_enable = true,
    };
    esp_err_t err = esp_pm_configure(&cfg);
    if (err != ESP_OK) ESP_LOGE(TAG, "Energieverwaltung nicht aktiv: %s", esp_err_to_name(err));
    esp_sleep_enable_gpio_wakeup();
    xTaskCreate(log_task, "powerlog", 3072, NULL, 2, NULL);
    ESP_LOGI(TAG, "Energieverwaltung: 40-240 MHz, Leichtschlaf %s", err == ESP_OK ? "an" : "AUS");
    return err;
}

#include "input.h"
#include <stdbool.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "driver/gpio.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "board_pins.h"
#include "axp2101.h"
#include "recorder.h"
#include "power.h"
#include "app.h"

static const char *TAG = "input";

static void finish_recording(bool confirmed)
{
    if (!recorder_active()) return;
    if (!confirmed) {
        recorder_end(false, NULL);
        app_post(EV_REC_DISCARDED, 0);
    } else {
        char id[NOTE_ID_LEN] = "";
        if (recorder_end(true, id) == ESP_OK) app_post_id(EV_REC_SAVED, id);
        else app_post(EV_REC_ERROR, REC_ERR_WRITE);
    }
    power_keep_awake(WAKE_RECORD, false);
}

/* PWR-Ereignisse der PMU lesen. Liefert true, wenn die IRQ-Leitung wieder frei ist. */
static bool service_pmu(void)
{
    uint32_t ev = axp2101_poll_key();
    if (ev & AXP_KEY_SHORT) app_post(EV_PWR_SHORT, 0);
    if (gpio_get_level(PIN_PMU_IRQ) == 0) {
        /* Andere (nicht genutzte) PMU-Ereignisse halten die Leitung: alle löschen */
        axp2101_clear_all_irq();
    }
    return gpio_get_level(PIN_PMU_IRQ) == 1;
}

static volatile bool s_pmu_stuck;
bool input_pmu_stuck(void) { return s_pmu_stuck; }

static void input_task(void *arg)
{
    TaskHandle_t self = xTaskGetCurrentTaskHandle();
    power_wake_pin(PIN_KEY_REC, true);
    power_wake_pin(PIN_PMU_IRQ, true);
    power_wake_pin(PIN_KEY_BOOT, true);    /* Strapping-Pin: nur Eingang mit Pull-up, nie treiben */

    bool key_prev = false, confirmed = false, boot_prev = false;
    int64_t down_us = 0;

    bool pmu_stuck = false;            /* PMU hält die IRQ-Leitung low, ohne dass ein IRQ ansteht */

    for (;;) {
        /* ---- schlafen, bis Taste oder PMU die Leitung auf low zieht ---- */
        if (!key_prev && !boot_prev && gpio_get_level(PIN_KEY_REC) == 1 && gpio_get_level(PIN_KEY_BOOT) == 1) {
            bool pmu_free = service_pmu();
            if (pmu_free != !pmu_stuck) {
                pmu_stuck = !pmu_free;
                if (pmu_stuck) {
                    uint8_t sts[3] = {0}, en[3] = {0}, st[2] = {0};
                    esp_err_t e1 = axp2101_read_irq_raw(sts);
                    esp_err_t e2 = axp2101_read_regs(0x40, en, 3);
                    esp_err_t e3 = axp2101_read_regs(0x00, st, 2);
                    ESP_LOGW(TAG, "T7: PMU-Leitung bleibt low – IRQ %02x %02x %02x (%s), EN %02x %02x %02x (%s), "
                             "STATUS %02x %02x (%s). Weiter mit Abfrage alle 250 ms.",
                             sts[0], sts[1], sts[2], esp_err_to_name(e1), en[0], en[1], en[2], esp_err_to_name(e2),
                             st[0], st[1], esp_err_to_name(e3));
                } else {
                    ESP_LOGI(TAG, "T7: PMU-Leitung wieder frei");
                }
            }
            power_wake_rearm(PIN_KEY_REC, 0, self);
            power_wake_rearm(PIN_KEY_BOOT, 0, self);
            if (!pmu_stuck) power_wake_rearm(PIN_PMU_IRQ, 0, self);
            else power_wake_disarm(PIN_PMU_IRQ);   /* 0.7.4: hängende Leitung darf den Schlaf nicht blockieren */
            s_pmu_stuck = pmu_stuck;
            /* Hängt die PMU-Leitung, weckt nur Key3; PWR wird dann alle 250 ms per I2C abgefragt
             * (dazwischen darf der Chip schlafen) statt wie bisher alle 10 ms. */
            /* höchstens 10 s am Stück, damit der Hänger-Wächter ein Lebenszeichen sieht */
            power_alive(ALIVE_INPUT, 1, pmu_stuck);
            uint32_t woke = ulTaskNotifyTake(pdTRUE, pmu_stuck ? pdMS_TO_TICKS(250) : pdMS_TO_TICKS(10000));
            power_alive(ALIVE_INPUT, 2, (int)woke);
            power_wake_disarm(PIN_KEY_REC);
            power_wake_disarm(PIN_PMU_IRQ);
            power_wake_disarm(PIN_KEY_BOOT);
            if (!woke) continue;           /* nur Zeitablauf: PMU erneut abfragen */
            int k = gpio_get_level(PIN_KEY_REC), p = gpio_get_level(PIN_PMU_IRQ);
            if (k == 0) power_count_wake(PIN_KEY_REC);
            if (p == 0 && !pmu_stuck) power_count_wake(PIN_PMU_IRQ);
            ESP_LOGD(TAG, "Eingabe geweckt: Taste=%s PMU=%s", k ? "oben" : "GEDRUECKT", p ? "frei" : "LOW");
        }

        /* ---- aktiv: alle 10 ms abfragen, solange etwas passiert ---- */
        power_alive(ALIVE_INPUT, 3, key_prev);
        bool key = gpio_get_level(PIN_KEY_REC) == 0;
        int64_t now = esp_timer_get_time();

        if (key && !key_prev) {
            /* Sofort aufnehmen, auch bei dunklem Display. Sichtbar/hörbar erst nach 0,4 s. */
            down_us = now;
            confirmed = false;
            power_keep_awake(WAKE_RECORD, true);
            esp_err_t err = recorder_begin(down_us);
            if (err != ESP_OK) ESP_LOGW(TAG, "Aufnahme nicht möglich: %s", esp_err_to_name(err));
        }
        if (key && !confirmed && (now - down_us) >= REC_MIN_MS * 1000LL) {
            confirmed = true;
            if (recorder_active()) app_post(EV_REC_CONFIRMED, 0);
            else app_post(EV_REC_ERROR, REC_ERR_NO_SD);
        }
        if (key && confirmed && recorder_active() && (now - down_us) >= REC_MAX_MS * 1000LL) {
            ESP_LOGW(TAG, "Maximale Aufnahmedauer erreicht");
            finish_recording(true);
        }
        if (!key && key_prev) {
            finish_recording(confirmed);
            power_keep_awake(WAKE_RECORD, false);
        }
        key_prev = key;

        /* Taste 1 (BOOT): beim Drücken einmal melden */
        bool boot = gpio_get_level(PIN_KEY_BOOT) == 0;
        if (boot && !boot_prev) { power_count_wake(PIN_KEY_BOOT); app_post(EV_KEY_BOOT, 0); }
        boot_prev = boot;

        if (gpio_get_level(PIN_PMU_IRQ) == 0) service_pmu();
        vTaskDelay(pdMS_TO_TICKS(10));
    }
}

esp_err_t input_start(void)
{
    return xTaskCreatePinnedToCore(input_task, "input", 4096, NULL, 12, NULL, 0) == pdPASS ? ESP_OK : ESP_FAIL;
}

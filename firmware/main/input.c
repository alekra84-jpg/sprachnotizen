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

static void input_task(void *arg)
{
    TaskHandle_t self = xTaskGetCurrentTaskHandle();
    power_wake_pin(PIN_KEY_REC, true);
    power_wake_pin(PIN_PMU_IRQ, true);

    bool key_prev = false, confirmed = false;
    int64_t down_us = 0;

    for (;;) {
        /* ---- schlafen, bis Taste oder PMU die Leitung auf low zieht ---- */
        if (!key_prev && gpio_get_level(PIN_KEY_REC) == 1 && service_pmu()) {
            power_wake_rearm(PIN_KEY_REC, 0, self);
            power_wake_rearm(PIN_PMU_IRQ, 0, self);
            ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
            gpio_intr_disable(PIN_KEY_REC);
            gpio_intr_disable(PIN_PMU_IRQ);
            if (gpio_get_level(PIN_KEY_REC) == 0) power_count_wake(PIN_KEY_REC);
            if (gpio_get_level(PIN_PMU_IRQ) == 0) power_count_wake(PIN_PMU_IRQ);
        }

        /* ---- aktiv: alle 10 ms abfragen, solange etwas passiert ---- */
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

        if (gpio_get_level(PIN_PMU_IRQ) == 0) service_pmu();
        vTaskDelay(pdMS_TO_TICKS(10));
    }
}

esp_err_t input_start(void)
{
    return xTaskCreatePinnedToCore(input_task, "input", 4096, NULL, 12, NULL, 0) == pdPASS ? ESP_OK : ESP_FAIL;
}

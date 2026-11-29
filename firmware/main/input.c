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
#include "app.h"

static const char *TAG = "input";

static void finish_recording(bool confirmed)
{
    if (!recorder_active()) return;
    if (!confirmed) {
        recorder_end(false, NULL);
        app_post(EV_REC_DISCARDED, 0);
        return;
    }
    char id[NOTE_ID_LEN] = "";
    if (recorder_end(true, id) == ESP_OK) app_post_id(EV_REC_SAVED, id);
    else app_post(EV_REC_ERROR, REC_ERR_WRITE);
}

static void input_task(void *arg)
{
    gpio_config_t c = {
        .pin_bit_mask = 1ULL << PIN_KEY_REC,
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = GPIO_PULLUP_ENABLE,
    };
    gpio_config(&c);

    bool key_prev = false, confirmed = false;
    int64_t down_us = 0;
    int pmu_div = 0;

    for (;;) {
        bool key = gpio_get_level(PIN_KEY_REC) == 0;
        int64_t now = esp_timer_get_time();

        if (key && !key_prev) {
            /* Sofort aufnehmen, auch bei dunklem Display. Sichtbar/hörbar erst nach 0,4 s. */
            down_us = now;
            confirmed = false;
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
        }
        key_prev = key;

        if (++pmu_div >= 2) { /* PMU alle 20 ms abfragen */
            pmu_div = 0;
            uint32_t ev = axp2101_poll_key();
            if (ev & AXP_KEY_SHORT) app_post(EV_PWR_SHORT, 0);
        }
        vTaskDelay(pdMS_TO_TICKS(10));
    }
}

esp_err_t input_start(void)
{
    return xTaskCreatePinnedToCore(input_task, "input", 4096, NULL, 12, NULL, 0) == pdPASS ? ESP_OK : ESP_FAIL;
}

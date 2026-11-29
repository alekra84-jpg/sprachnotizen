#include "motion.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "driver/gpio.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "board_pins.h"
#include "qmi8658.h"
#include "app.h"

static const char *TAG = "motion";

#define WINDOW_SAMPLES   25      /* 25 x 8 ms = 200 ms */
#define SAMPLE_MS        8
#define SETTLE_MAX_MS    1500
#define COOLDOWN_MS      300
#define ARM_SETTLE_MS    1200    /* nach dem Scharfschalten: Ausblendzeit des Sensors abwarten */
#define FALSE_ANGLE_DEG  3.0f    /* ruhig und kaum gedreht = Fehlauslösung */
#define FALSE_BACKOFF_MS 5000    /* nach 3 Fehlauslösungen in Folge länger warten */

static TaskHandle_t s_task;
static volatile motion_sens_t s_sens = MOTION_SENS_MID;
static volatile bool s_enabled = true;
static volatile bool s_reconfig;
static vec3_t s_ref;
static uint32_t s_false_streak, s_false_total, s_spurious;
static bool s_has_ref;

static void IRAM_ATTR wom_isr(void *arg)
{
    BaseType_t hp = pdFALSE;
    vTaskNotifyGiveFromISR(s_task, &hp);
    if (hp) portYIELD_FROM_ISR();
}

static void arm_wom(void)
{
    esp_err_t err = qmi8658_config_wom(motion_wom_threshold_mg(s_sens), 1);
    if (err != ESP_OK) ESP_LOGE(TAG, "WoM-Konfiguration fehlgeschlagen: %s", esp_err_to_name(err));
    /* Beim Scharfschalten wechselt der INT-Pegel und die ersten Messwerte lösen aus:
     * abwarten, dann Flag und angefallene Ereignisse verwerfen. */
    vTaskDelay(pdMS_TO_TICKS(ARM_SETTLE_MS));
    qmi8658_wom_triggered();
    ulTaskNotifyTake(pdTRUE, 0);
}

/* Misst Fenster, bis das Gerät ruhig ist. true = ruhig, Ergebnis in *out */
static bool measure_until_still(accel_window_t *out)
{
    int16_t buf[WINDOW_SAMPLES][3];
    int64_t t0 = esp_timer_get_time();
    if (qmi8658_start_accel() != ESP_OK) return false;
    vTaskDelay(pdMS_TO_TICKS(30));
    while ((esp_timer_get_time() - t0) / 1000 < SETTLE_MAX_MS) {
        for (int i = 0; i < WINDOW_SAMPLES; i++) {
            qmi8658_read_accel_mg(&buf[i][0], &buf[i][1], &buf[i][2]);
            vTaskDelay(pdMS_TO_TICKS(SAMPLE_MS));
        }
        motion_window_stats((const int16_t (*)[3])buf, WINDOW_SAMPLES, out);
        if (motion_is_still(out)) return true;
    }
    return false;
}

static void motion_task(void *arg)
{
    /* Startlage als Referenz */
    accel_window_t w;
    if (measure_until_still(&w)) { s_ref = w.mean; s_has_ref = true; }
    arm_wom();

    for (;;) {
        if (ulTaskNotifyTake(pdTRUE, portMAX_DELAY) == 0) continue;
        if (s_reconfig) {
            s_reconfig = false;
            arm_wom();
            continue;
        }
        if (!qmi8658_wom_triggered()) {
            /* Pegelwechsel ohne gesetztes WoM-Flag: kein echtes Ereignis */
            s_spurious++;
            continue;
        }

        bool still = measure_until_still(&w);
        float angle = 0;
        bool lift = still && motion_is_lift(s_ref, s_has_ref, &w, s_sens, &angle);
        ESP_LOGI(TAG, "T2: BEWEGUNG ruhig=%d winkel=%.0f std=%.3f -> %s (Fehlausl. bisher %lu, Pegel ohne Flag %lu)",
                 still, angle, w.stddev, lift ? "UHR" : "nichts",
                 (unsigned long)s_false_total, (unsigned long)s_spurious);
        if (still) { s_ref = w.mean; s_has_ref = true; }
        /* Bei eingeschaltetem Display nur die Ruhelage mitführen, keine Uhr */
        if (lift && s_enabled) app_post(EV_LIFT, 0);

        /* Fehlauslösungen zählen (Stromverbrauch, Phase 7) und bei Häufung länger pausieren */
        bool false_alarm = still && angle < FALSE_ANGLE_DEG;
        s_false_streak = false_alarm ? s_false_streak + 1 : 0;
        if (false_alarm) s_false_total++;
        vTaskDelay(pdMS_TO_TICKS(s_false_streak >= 3 ? FALSE_BACKOFF_MS : COOLDOWN_MS));
        arm_wom();
    }
}

esp_err_t motion_start(void)
{
    gpio_config_t c = {
        .pin_bit_mask = 1ULL << PIN_IMU_INT1,
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = GPIO_PULLUP_ENABLE,
        .intr_type = GPIO_INTR_ANYEDGE,   /* WoM wechselt den Pegel bei jedem Ereignis */
    };
    gpio_config(&c);
    esp_err_t err = gpio_install_isr_service(0);
    if (err != ESP_OK && err != ESP_ERR_INVALID_STATE) return err;
    if (xTaskCreate(motion_task, "motion", 4096, NULL, 5, &s_task) != pdPASS) return ESP_FAIL;
    return gpio_isr_handler_add(PIN_IMU_INT1, wom_isr, NULL);
}

void motion_set_sensitivity(motion_sens_t sens)
{
    if (sens == s_sens) return;
    s_sens = sens;
    s_reconfig = true;
    if (s_task) xTaskNotifyGive(s_task);
}

void motion_set_enabled(bool en) { s_enabled = en; }

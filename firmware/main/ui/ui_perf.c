/* Messung der Bildaufbau-Zeiten (Befehl „fps“): je Sekunde Anzahl Bilder und mittlere/größte Dauer */
#include "ui_perf.h"
#include "esp_log.h"
#include "esp_timer.h"

static const char *TAG = "perf";
static volatile bool s_on;
static int64_t s_t0, s_win, s_sum, s_max;
static int s_n;

static void on_ev(lv_event_t *e)
{
    if (!s_on) return;
    int64_t now = esp_timer_get_time();
    if (lv_event_get_code(e) == LV_EVENT_REFR_START) { s_t0 = now; return; }
    if (!s_t0) return;
    int64_t d = now - s_t0;
    s_t0 = 0;
    s_sum += d; s_n++;
    if (d > s_max) s_max = d;
    if (now - s_win >= 1000000) {
        ESP_LOGI(TAG, "T2: %d Bilder/s, Bildaufbau im Mittel %lld ms, l\xC3\xA4ngster %lld ms",
                 s_n, s_sum / s_n / 1000, s_max / 1000);
        s_win = now; s_sum = s_max = 0; s_n = 0;
    }
}

void ui_perf_init(lv_display_t *d)
{
    if (!d) return;
    lv_display_add_event_cb(d, on_ev, LV_EVENT_REFR_START, NULL);
    lv_display_add_event_cb(d, on_ev, LV_EVENT_REFR_READY, NULL);
}

void ui_perf_toggle(void)
{
    s_on = !s_on;
    s_win = esp_timer_get_time(); s_sum = s_max = 0; s_n = 0; s_t0 = 0;
    ESP_LOGI(TAG, "Messung %s", s_on ? "an" : "aus");
}

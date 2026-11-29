#include "pairs.h"
#include <string.h>
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "nvs.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "app.h"

static const char *TAG = "pairs";
#define NVS_NS  "sprachnotiz"
#define NVS_KEY "pairs"
#define REQUEST_TIMEOUT_US (120LL * 1000 * 1000)

typedef struct {
    uint32_t    version;
    uint32_t    count;
    sync_pair_t p[SYNC_MAX_PAIRS];
} stored_t;

static stored_t s_st;
static SemaphoreHandle_t s_mx;

static struct {
    bool         active;
    sync_pair_t  cand;
    uint32_t     code;
    pair_state_t state;
    int64_t      since;
} s_req;

static esp_err_t save(void)
{
    nvs_handle_t h;
    esp_err_t err = nvs_open(NVS_NS, NVS_READWRITE, &h);
    if (err != ESP_OK) return err;
    err = nvs_set_blob(h, NVS_KEY, &s_st, sizeof(s_st));
    if (err == ESP_OK) err = nvs_commit(h);
    nvs_close(h);
    return err;
}

esp_err_t pairs_init(void)
{
    s_mx = xSemaphoreCreateMutex();
    memset(&s_st, 0, sizeof(s_st));
    s_st.version = 1;
    nvs_handle_t h;
    if (nvs_open(NVS_NS, NVS_READONLY, &h) == ESP_OK) {
        stored_t st;
        size_t len = sizeof(st);
        if (nvs_get_blob(h, NVS_KEY, &st, &len) == ESP_OK && len == sizeof(st) && st.version == 1 &&
            st.count <= SYNC_MAX_PAIRS) {
            s_st = st;
        }
        nvs_close(h);
    }
    ESP_LOGI(TAG, "%u Handy(s) gekoppelt", (unsigned)s_st.count);
    return ESP_OK;
}

int pairs_count(void) { return (int)s_st.count; }

bool pairs_get(const char *device_id, sync_pair_t *out)
{
    bool found = false;
    xSemaphoreTake(s_mx, portMAX_DELAY);
    for (uint32_t i = 0; i < s_st.count; i++) {
        if (strcmp(s_st.p[i].device_id, device_id) == 0) { if (out) *out = s_st.p[i]; found = true; break; }
    }
    xSemaphoreGive(s_mx);
    return found;
}

bool pairs_at(int i, sync_pair_t *out)
{
    if (i < 0 || (uint32_t)i >= s_st.count) return false;
    *out = s_st.p[i];
    return true;
}

esp_err_t pairs_remove(int i)
{
    xSemaphoreTake(s_mx, portMAX_DELAY);
    if (i < 0 || (uint32_t)i >= s_st.count) { xSemaphoreGive(s_mx); return ESP_ERR_INVALID_ARG; }
    ESP_LOGI(TAG, "Entkoppelt: %s", s_st.p[i].name);
    memmove(&s_st.p[i], &s_st.p[i + 1], (s_st.count - i - 1) * sizeof(sync_pair_t));
    s_st.count--;
    memset(&s_st.p[s_st.count], 0, sizeof(sync_pair_t));
    esp_err_t err = save();
    xSemaphoreGive(s_mx);
    return err;
}

int pairs_request(const sync_pair_t *cand, uint32_t code)
{
    xSemaphoreTake(s_mx, portMAX_DELAY);
    bool busy = s_req.active && s_req.state == PAIR_PENDING &&
                strcmp(s_req.cand.device_id, cand->device_id) != 0 &&
                esp_timer_get_time() - s_req.since < REQUEST_TIMEOUT_US;
    if (!busy) {
        s_req.active = true;
        s_req.cand = *cand;
        s_req.code = code;
        s_req.state = PAIR_PENDING;
        s_req.since = esp_timer_get_time();
    }
    xSemaphoreGive(s_mx);
    if (busy) return -1;
    ESP_LOGI(TAG, "Kopplungsanfrage von „%s“ (%s), Code %06u", cand->name, sync_type_str(cand->type), (unsigned)code);
    app_post(EV_PAIR_REQUEST, 0);
    return 0;
}

pair_state_t pairs_request_state(const char *device_id)
{
    pair_state_t st = PAIR_NONE;
    xSemaphoreTake(s_mx, portMAX_DELAY);
    if (s_req.active && strcmp(s_req.cand.device_id, device_id) == 0) {
        st = s_req.state;
        if (st == PAIR_PENDING && esp_timer_get_time() - s_req.since > REQUEST_TIMEOUT_US) {
            s_req.state = st = PAIR_REJECTED;
            app_post(EV_PAIR_REQUEST, 0);   /* Anzeige schließen */
        }
    }
    xSemaphoreGive(s_mx);
    if (st == PAIR_NONE && pairs_get(device_id, NULL)) st = PAIR_ACCEPTED;
    return st;
}

bool pairs_pending(sync_pair_t *cand, uint32_t *code)
{
    bool p;
    xSemaphoreTake(s_mx, portMAX_DELAY);
    p = s_req.active && s_req.state == PAIR_PENDING;
    if (p) { *cand = s_req.cand; *code = s_req.code; }
    xSemaphoreGive(s_mx);
    return p;
}

esp_err_t pairs_decide(bool accept)
{
    esp_err_t err = ESP_OK;
    xSemaphoreTake(s_mx, portMAX_DELAY);
    if (!s_req.active || s_req.state != PAIR_PENDING) { xSemaphoreGive(s_mx); return ESP_ERR_INVALID_STATE; }
    if (accept) {
        /* Bekanntes Handy neu gekoppelt: Eintrag ersetzen */
        int slot = -1;
        for (uint32_t i = 0; i < s_st.count; i++)
            if (strcmp(s_st.p[i].device_id, s_req.cand.device_id) == 0) slot = (int)i;
        if (slot < 0 && s_st.count < SYNC_MAX_PAIRS) slot = (int)s_st.count++;
        if (slot < 0) {
            err = ESP_ERR_NO_MEM;
            s_req.state = PAIR_REJECTED;
        } else {
            s_st.p[slot] = s_req.cand;
            err = save();
            s_req.state = err == ESP_OK ? PAIR_ACCEPTED : PAIR_REJECTED;
        }
    } else {
        s_req.state = PAIR_REJECTED;
    }
    ESP_LOGI(TAG, "Kopplung %s", s_req.state == PAIR_ACCEPTED ? "bestätigt" : "abgelehnt");
    xSemaphoreGive(s_mx);
    return err;
}

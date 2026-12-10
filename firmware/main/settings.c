#include "settings.h"
#include <string.h>
#include "nvs_flash.h"
#include "nvs.h"
#include "esp_log.h"

static const char *TAG = "settings";
#define NVS_NS        "sprachnotiz"
#define NVS_KEY       "settings"
#define SETTINGS_VER  1

typedef struct {
    uint32_t   version;
    settings_t s;
} stored_t;

static settings_t s_set;

static void defaults(settings_t *s)
{
    memset(s, 0, sizeof(*s));
    s->profile_count = (uint8_t)profiles_defaults(s->profiles, PROFILE_MAX);
    s->active_profile = s->profiles[0].id;
    s->show_both = false;
    s->beep = true;
    s->brightness = 75;
    s->clock_secs = 8;
    s->mic_boost = 0;
    s->auto_sync = true;
}

esp_err_t settings_init(void)
{
    esp_err_t err = nvs_flash_init();
    if (err == ESP_ERR_NVS_NO_FREE_PAGES || err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        /* NVS stammt z. B. von der Werksfirmware -> neu anlegen (Einstellungen gehen dabei verloren) */
        ESP_LOGW(TAG, "NVS wird neu angelegt (%s)", esp_err_to_name(err));
        nvs_flash_erase();
        err = nvs_flash_init();
    }
    defaults(&s_set);
    if (err != ESP_OK) return err;

    nvs_handle_t h;
    if (nvs_open(NVS_NS, NVS_READONLY, &h) == ESP_OK) {
        stored_t st;
        size_t len = sizeof(st);
        if (nvs_get_blob(h, NVS_KEY, &st, &len) == ESP_OK && len == sizeof(st) && st.version == SETTINGS_VER &&
            st.s.profile_count >= 1 && st.s.profile_count <= PROFILE_MAX) {
            s_set = st.s;
            if (!settings_profile(s_set.active_profile)) s_set.active_profile = s_set.profiles[0].id;
            if (s_set.clock_secs < 5 || s_set.clock_secs > 15) s_set.clock_secs = 8;
            if ((int)s_set.mic_boost < 0 || (int)s_set.mic_boost > 2) s_set.mic_boost = 0;
            if (s_set.brightness != 20 && s_set.brightness != 50 && s_set.brightness != 75 && s_set.brightness != 100)
                s_set.brightness = 75;   /* Stand vor 0.7.0 (dort lag hier „Uhr bei Bewegung“) */
            ESP_LOGI(TAG, "Einstellungen geladen, aktives Profil %u", s_set.active_profile);
        } else {
            ESP_LOGI(TAG, "Keine gültigen Einstellungen, Standardwerte");
        }
        nvs_close(h);
    }
    return ESP_OK;
}

settings_t *settings_get(void) { return &s_set; }

esp_err_t settings_save(void)
{
    nvs_handle_t h;
    esp_err_t err = nvs_open(NVS_NS, NVS_READWRITE, &h);
    if (err != ESP_OK) return err;
    stored_t st = { .version = SETTINGS_VER, .s = s_set };
    err = nvs_set_blob(h, NVS_KEY, &st, sizeof(st));
    if (err == ESP_OK) err = nvs_commit(h);
    nvs_close(h);
    if (err != ESP_OK) ESP_LOGE(TAG, "Speichern fehlgeschlagen: %s", esp_err_to_name(err));
    return err;
}

const profile_t *settings_profile(uint8_t id)
{
    return profile_find(s_set.profiles, s_set.profile_count, id);
}

const profile_t *settings_active_profile(void)
{
    const profile_t *p = settings_profile(s_set.active_profile);
    return p ? p : &s_set.profiles[0];
}

/* ---------- Streifenhöhe des Displays (Diagnose/Abstimmung, Befehl „dispbuf N“) ---------- */

#define DISP_LINES_DEFAULT 32   /* 16: 6–8 Bilder/s; 32: 11–13 Bilder/s, mit Bluetooth noch >= 42 KB frei (10.12.) */

int settings_display_lines(void)
{
    nvs_handle_t h;
    int32_t v = DISP_LINES_DEFAULT;
    if (nvs_open(NVS_NS, NVS_READONLY, &h) == ESP_OK) {
        nvs_get_i32(h, "dispbuf", &v);
        nvs_close(h);
    }
    if (v == 0 || v > 480 || v < -480) v = DISP_LINES_DEFAULT;
    return (int)v;
}

void settings_set_display_lines(int lines)
{
    nvs_handle_t h;
    if (nvs_open(NVS_NS, NVS_READWRITE, &h) != ESP_OK) return;
    if (lines == 0) nvs_erase_key(h, "dispbuf"); else nvs_set_i32(h, "dispbuf", lines);
    nvs_commit(h);
    nvs_close(h);
}

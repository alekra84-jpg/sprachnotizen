#include "recorder.h"
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <sys/stat.h>
#include "esp_log.h"
#include "esp_random.h"
#include "esp_timer.h"
#include "audio.h"
#include "settings.h"
#include "notes_store.h"

static const char *TAG = "recorder";

static bool s_sd_ok;
static bool s_active;
static time_t s_started;
static int64_t s_start_us;
static char s_rel_path[NOTE_FILE_LEN];   /* relativ zur SD: /rec/... */

esp_err_t recorder_init(bool sd_ok)
{
    s_sd_ok = sd_ok;
    return ESP_OK;
}

bool recorder_sd_ok(void) { return s_sd_ok; }
bool recorder_active(void) { return s_active; }

uint32_t recorder_elapsed_ms(void)
{
    return s_active ? (uint32_t)((esp_timer_get_time() - s_start_us) / 1000) : 0;
}

esp_err_t recorder_begin(int64_t t_press_us)
{
    if (!s_sd_ok) return ESP_ERR_INVALID_STATE;
    if (s_active) return ESP_OK;
    s_started = time(NULL);
    struct tm lt;
    localtime_r(&s_started, &lt);
    char base[24];
    strftime(base, sizeof(base), "%Y%m%d_%H%M%S", &lt);

    /* Zwei Aufnahmen in derselben Sekunde: Zusatz _2, _3 ... */
    char full[64];
    struct stat st;
    snprintf(s_rel_path, sizeof(s_rel_path), "/rec/%s.wav", base);
    for (int i = 2; i < 10; i++) {
        snprintf(full, sizeof(full), "/sdcard%s", s_rel_path);
        if (stat(full, &st) != 0) break;
        snprintf(s_rel_path, sizeof(s_rel_path), "/rec/%s_%d.wav", base, i);
    }
    snprintf(full, sizeof(full), "/sdcard%s", s_rel_path);
    esp_err_t err = audio_rec_start(full, t_press_us);
    if (err == ESP_OK) {
        s_active = true;
        s_start_us = t_press_us;
    }
    return err;
}

esp_err_t recorder_end(bool keep, char id_out[NOTE_ID_LEN])
{
    if (!s_active) return ESP_ERR_INVALID_STATE;
    s_active = false;
    if (!keep) {
        audio_rec_discard();
        return ESP_OK;
    }
    uint32_t ms = audio_rec_stop();
    if (ms == 0) return ESP_FAIL;

    note_t n = {
        .created = s_started,
        .duration_ms = ms,
        .profile = settings_get()->active_profile,
        .status = NOTE_PENDING,
        .category = CAT_NONE,
        .read = false,
        .text = NULL,
    };
    note_make_id(s_started, (uint16_t)(esp_random() & 0xFFFF), n.id);
    strlcpy(n.file, s_rel_path, sizeof(n.file));
    esp_err_t err = notes_add(&n);
    if (err == ESP_OK && id_out) strlcpy(id_out, n.id, NOTE_ID_LEN);
    ESP_LOGI(TAG, "T2: Notiz %s gespeichert (%lu ms, Profil %u, %s)", n.id, (unsigned long)ms, n.profile, n.file);
    return err;
}

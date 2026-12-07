#include "sync_device.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include "esp_log.h"
#include "esp_random.h"
#include "esp_mac.h"
#include "notes_store.h"
#include "settings.h"
#include "pairs.h"
#include "pcf85063.h"
#include "app.h"

static const char *TAG = "sync";

static FILE *s_audio;
static char  s_audio_path[48];

static uint8_t note_type(const note_t *n)
{
    const profile_t *p = settings_profile(n->profile);
    return (p && p->type == PROFILE_PRIVATE) ? SYNC_TYPE_PRIVATE : SYNC_TYPE_WORK;
}

static uint32_t file_size(const char *rel)
{
    char full[64];
    struct stat st;
    snprintf(full, sizeof(full), "/sdcard%s", rel);
    return stat(full, &st) == 0 ? (uint32_t)st.st_size : 0;
}

static void fill_info(const note_t *n, sync_note_info_t *o)
{
    memset(o, 0, sizeof(*o));
    strlcpy(o->id, n->id, sizeof(o->id));
    o->created = n->created;
    o->duration_ms = n->duration_ms;
    o->type = note_type(n);
    strlcpy(o->file, n->file, sizeof(o->file));
    o->size = n->file[0] ? file_size(n->file) : 0;
}

/* ---------- ops ---------- */

static bool d_pair_get(void *c, const char *id, sync_pair_t *o) { return pairs_get(id, o); }
static int  d_pair_count(void *c) { return pairs_count(); }
static int  d_pair_begin(void *c, const sync_pair_t *cand, uint32_t code) { return pairs_request(cand, code); }
static pair_state_t d_pair_state(void *c, const char *id) { return pairs_request_state(id); }

static void d_set_time(void *c, int64_t t)
{
    pcf85063_set_utc((time_t)t);
    pcf85063_sync_system_time();
    ESP_LOGI(TAG, "T3: Uhr vom Handy gestellt");
}

static size_t d_list(void *c, uint8_t type, sync_note_info_t *out, size_t max)
{
    size_t n = 0;
    notes_lock();
    /* älteste zuerst übertragen */
    for (size_t i = notes_count(); i-- > 0 && n < max; ) {
        note_t *nt = notes_at(i);
        if (nt->status == NOTE_PENDING && note_type(nt) == type && nt->file[0]) fill_info(nt, &out[n++]);
    }
    notes_unlock();
    return n;
}

static bool d_info(void *c, const char *id, sync_note_info_t *o)
{
    notes_lock();
    note_t *n = notes_find(id);
    if (n) fill_info(n, o);
    notes_unlock();
    return n != NULL;
}

static int d_read(void *c, const char *file, uint32_t off, uint8_t *buf, uint32_t max)
{
    if (!s_audio || strcmp(s_audio_path, file) != 0) {
        sync_device_close();
        char full[64];
        snprintf(full, sizeof(full), "/sdcard%s", file);
        s_audio = fopen(full, "rb");
        if (!s_audio) return -1;
        strlcpy(s_audio_path, file, sizeof(s_audio_path));
    }
    if (fseek(s_audio, (long)off, SEEK_SET) != 0) return -1;
    return (int)fread(buf, 1, max, s_audio);
}

static int d_mark(void *c, const char *id)
{
    int r = -1;
    notes_lock();
    note_t *n = notes_find(id);
    if (n) {
        if (n->status == NOTE_PENDING) {
            n->status = NOTE_TRANSFERRED;
            r = notes_save_all() == ESP_OK ? 1 : -1;
            if (r < 0) n->status = NOTE_PENDING;
        } else {
            r = 0;
        }
    }
    notes_unlock();
    if (r > 0) app_post(EV_NOTES_CHANGED, 0);
    return r;
}

static int d_put_text(void *c, const char *id, const char *text, const char *cat)
{
    sync_device_close();                   /* WAV ggf. noch geöffnet: wird gleich gelöscht */
    esp_err_t e = notes_set_text(id, text, note_category_parse(cat));
    if (e == ESP_OK) app_post(EV_NOTES_CHANGED, 0);
    return e == ESP_OK ? 0 : e == ESP_ERR_NOT_FOUND ? -2 : -1;
}

static int d_delete(void *c, const char *id)
{
    /* Vom Handy gelöscht: kein Grabstein nötig */
    sync_device_close();
    esp_err_t e = notes_delete(id, false);
    if (e == ESP_OK) app_post(EV_NOTES_CHANGED, 0);
    return e == ESP_OK ? 0 : e == ESP_ERR_NOT_FOUND ? -2 : -1;
}

static size_t d_list_deleted(void *c, uint8_t type, char (*ids)[32], size_t max)
{
    note_tomb_t *t = malloc(sizeof(note_tomb_t) * NOTES_TOMB_MAX);
    if (!t) return 0;
    size_t n = notes_tombs(t, NOTES_TOMB_MAX), k = 0;
    for (size_t i = 0; i < n && k < max; i++) {
        const profile_t *p = settings_profile(t[i].profile);
        uint8_t ty = (p && p->type == PROFILE_PRIVATE) ? SYNC_TYPE_PRIVATE : SYNC_TYPE_WORK;
        if (ty == type) strlcpy(ids[k++], t[i].id, 32);
    }
    free(t);
    return k;
}

static void d_ack_deleted(void *c, const char *id) { notes_tomb_remove(id); }

static void d_random(void *c, uint8_t *b, size_t n) { esp_fill_random(b, n); }

static void d_event(void *c, sync_event_t ev, int a, int b)
{
    switch (ev) {
    case SYNC_EV_CONNECTED:   app_post(EV_SYNC_STATE, SYNC_UI_CONNECTED); break;
    case SYNC_EV_LISTED:      app_post2(EV_SYNC_PROGRESS, 0, a); break;
    case SYNC_EV_PROGRESS:    app_post2(EV_SYNC_PROGRESS, a, b); break;
    case SYNC_EV_DONE:        app_post2(EV_SYNC_DONE, a, 0); break;
    case SYNC_EV_AUTH_FAILED: app_post(EV_SYNC_STATE, SYNC_UI_AUTH_FAILED); break;
    }
}

static char s_serial[20];

void sync_device_ops(sync_ops_t *ops)
{
    uint8_t mac[6];
    esp_efuse_mac_get_default(mac);
    snprintf(s_serial, sizeof(s_serial), "%02X%02X%02X%02X%02X%02X", mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
    memset(ops, 0, sizeof(*ops));
    ops->pair_get = d_pair_get;
    ops->pair_count = d_pair_count;
    ops->pair_begin = d_pair_begin;
    ops->pair_state = d_pair_state;
    ops->set_time = d_set_time;
    ops->list_pending = d_list;
    ops->note_info = d_info;
    ops->read_audio = d_read;
    ops->mark_transferred = d_mark;
    ops->put_text = d_put_text;
    ops->delete_note = d_delete;
    ops->list_deleted = d_list_deleted;
    ops->ack_deleted = d_ack_deleted;
    ops->random = d_random;
    ops->event = d_event;
    ops->fw_version = APP_VERSION;
    ops->serial = s_serial;
}

void sync_device_close(void)
{
    if (s_audio) fclose(s_audio);
    s_audio = NULL;
    s_audio_path[0] = 0;
}

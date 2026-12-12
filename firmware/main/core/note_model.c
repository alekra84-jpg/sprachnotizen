#include "note_model.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include "cJSON.h"

void note_make_id(time_t created, uint16_t rnd, char out[NOTE_ID_LEN])
{
    struct tm lt;
    localtime_r(&created, &lt);
    char ts[20];
    strftime(ts, sizeof(ts), "%Y%m%d-%H%M%S", &lt);
    snprintf(out, NOTE_ID_LEN, "%.15s-%04x", ts, (unsigned)rnd);
}

static const char *STATUS_STR[] = { "pending", "transferred", "done" };
/* Reihenfolge = note_category_t; neue Kategorien hinten anhängen (gespeichert wird der Schlüssel) */
static const char *CAT_KEY[]    = { "", "idee", "aufgabe", "einkauf", "termin", "sonstiges", "notiz", "erinnerung", "hani", "wichtig" };
static const char *CAT_LABEL[]  = { "", "Idee", "Aufgabe", "Einkauf", "Termin", "Sonstiges", "Notiz", "Erinnerung", "Hani", "Wichtig" };
static const uint32_t CAT_COLOR[] = { CAT_COLOR_SONSTIGES, CAT_COLOR_IDEE, CAT_COLOR_AUFGABE,
                                      CAT_COLOR_EINKAUF, CAT_COLOR_TERMIN, CAT_COLOR_SONSTIGES,
                                      CAT_COLOR_NOTIZ, CAT_COLOR_ERINNERUNG, CAT_COLOR_HANI, CAT_COLOR_WICHTIG };

const char *note_status_str(note_status_t s) { return (unsigned)s < 3 ? STATUS_STR[s] : "pending"; }

note_status_t note_status_parse(const char *s)
{
    for (int i = 0; s && i < 3; i++) if (strcmp(s, STATUS_STR[i]) == 0) return (note_status_t)i;
    return NOTE_PENDING;
}

const char *note_category_key(note_category_t c)   { return (unsigned)c < CAT_COUNT ? CAT_KEY[c] : ""; }
const char *note_category_label(note_category_t c) { return (unsigned)c < CAT_COUNT ? CAT_LABEL[c] : ""; }
uint32_t    note_category_color(note_category_t c) { return (unsigned)c < CAT_COUNT ? CAT_COLOR[c] : CAT_COLOR_SONSTIGES; }

note_category_t note_category_parse(const char *key)
{
    if (!key || !*key) return CAT_NONE;
    for (int i = 1; i < CAT_COUNT; i++) if (strcasecmp(key, CAT_KEY[i]) == 0) return (note_category_t)i;
    return CAT_SONSTIGES;
}

char *note_to_json(const note_t *n)
{
    cJSON *o = cJSON_CreateObject();
    if (!o) return NULL;
    cJSON_AddStringToObject(o, "id", n->id);
    cJSON_AddNumberToObject(o, "created", (double)n->created);
    cJSON_AddNumberToObject(o, "duration", n->duration_ms);
    cJSON_AddNumberToObject(o, "profile", n->profile);
    cJSON_AddStringToObject(o, "status", note_status_str(n->status));
    cJSON_AddStringToObject(o, "category", note_category_key(n->category));
    cJSON_AddStringToObject(o, "text", n->text ? n->text : "");
    cJSON_AddBoolToObject(o, "read", n->read);
    cJSON_AddStringToObject(o, "file", n->file);
    char *s = cJSON_PrintUnformatted(o);
    cJSON_Delete(o);
    return s;
}

static void copy_str(char *dst, size_t len, const cJSON *item)
{
    dst[0] = 0;
    if (cJSON_IsString(item) && item->valuestring) {
        strncpy(dst, item->valuestring, len - 1);
        dst[len - 1] = 0;
    }
}

bool note_from_json(const char *line, note_t *out)
{
    memset(out, 0, sizeof(*out));
    cJSON *o = cJSON_Parse(line);
    if (!o) return false;
    const cJSON *id = cJSON_GetObjectItemCaseSensitive(o, "id");
    const cJSON *created = cJSON_GetObjectItemCaseSensitive(o, "created");
    if (!cJSON_IsString(id) || !id->valuestring[0] || !cJSON_IsNumber(created)) {
        cJSON_Delete(o);
        return false;
    }
    copy_str(out->id, sizeof(out->id), id);
    out->created = (int64_t)created->valuedouble;
    const cJSON *it;
    if (cJSON_IsNumber(it = cJSON_GetObjectItemCaseSensitive(o, "duration"))) out->duration_ms = (uint32_t)it->valuedouble;
    if (cJSON_IsNumber(it = cJSON_GetObjectItemCaseSensitive(o, "profile")))  out->profile = (uint8_t)it->valueint;
    if (cJSON_IsString(it = cJSON_GetObjectItemCaseSensitive(o, "status")))   out->status = note_status_parse(it->valuestring);
    if (cJSON_IsString(it = cJSON_GetObjectItemCaseSensitive(o, "category"))) out->category = note_category_parse(it->valuestring);
    out->read = cJSON_IsTrue(cJSON_GetObjectItemCaseSensitive(o, "read"));
    copy_str(out->file, sizeof(out->file), cJSON_GetObjectItemCaseSensitive(o, "file"));
    it = cJSON_GetObjectItemCaseSensitive(o, "text");
    if (cJSON_IsString(it) && it->valuestring[0]) {
        size_t l = strlen(it->valuestring);
        out->text = malloc(l + 1);
        if (out->text) memcpy(out->text, it->valuestring, l + 1);
    }
    cJSON_Delete(o);
    return true;
}

void note_free(note_t *n)
{
    free(n->text);
    n->text = NULL;
}

bool note_visible(const note_t *n, int filter_profile)
{
    return filter_profile < 0 || n->profile == (uint8_t)filter_profile;
}

bool note_can_move(const note_t *n)
{
    return n->status == NOTE_PENDING;
}

static int cmp_newest(const void *a, const void *b)
{
    const note_t *x = *(note_t *const *)a, *y = *(note_t *const *)b;
    if (x->created != y->created) return x->created < y->created ? 1 : -1;
    return -strcmp(x->id, y->id);
}

void notes_sort_newest_first(note_t **arr, size_t n)
{
    qsort(arr, n, sizeof(*arr), cmp_newest);
}

size_t profiles_defaults(profile_t *out, size_t max)
{
    if (max < 2) return 0;
    out[0] = (profile_t){ .id = 1, .name = "Arbeit", .type = PROFILE_WORK,    .color = theme_rgb_to_hsv(THEME_WORK_RGB) };
    out[1] = (profile_t){ .id = 2, .name = "Privat", .type = PROFILE_PRIVATE, .color = theme_rgb_to_hsv(THEME_PRIVATE_RGB) };
    return 2;
}

const profile_t *profile_find(const profile_t *list, size_t n, uint8_t id)
{
    for (size_t i = 0; i < n; i++) if (list[i].id == id) return &list[i];
    return NULL;
}

const profile_t *profile_other(const profile_t *list, size_t n, uint8_t id)
{
    const profile_t *me = profile_find(list, n, id);
    for (size_t i = 0; i < n; i++) {
        if (list[i].id != id && (!me || list[i].type != me->type)) return &list[i];
    }
    return NULL;
}

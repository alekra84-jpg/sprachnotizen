#include "notes_store.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/stat.h>
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "esp_heap_caps.h"
#include "esp_log.h"

static const char *TAG = "notes";
#define NOTES_TMP  "/sdcard/notes.tmp"
#define NOTES_BAK  "/sdcard/notes.bak"
#define LINE_MAX_LEN 8192

static note_t **s_notes;
static size_t s_count, s_cap;
static SemaphoreHandle_t s_mutex;

void notes_lock(void)   { xSemaphoreTakeRecursive(s_mutex, portMAX_DELAY); }
void notes_unlock(void) { xSemaphoreGiveRecursive(s_mutex); }

static bool grow(void)
{
    if (s_count < s_cap) return true;
    size_t nc = s_cap ? s_cap * 2 : 64;
    note_t **n = heap_caps_realloc(s_notes, nc * sizeof(*n), MALLOC_CAP_SPIRAM);
    if (!n) return false;
    s_notes = n;
    s_cap = nc;
    return true;
}

static note_t *push_copy(const note_t *src)
{
    if (!grow()) return NULL;
    note_t *n = heap_caps_malloc(sizeof(note_t), MALLOC_CAP_SPIRAM);
    if (!n) return NULL;
    *n = *src;
    s_notes[s_count++] = n;
    return n;
}

static esp_err_t load_file(const char *path, size_t *loaded, size_t *bad)
{
    FILE *f = fopen(path, "r");
    if (!f) return ESP_ERR_NOT_FOUND;
    char *line = heap_caps_malloc(LINE_MAX_LEN, MALLOC_CAP_SPIRAM);
    if (!line) { fclose(f); return ESP_ERR_NO_MEM; }
    while (fgets(line, LINE_MAX_LEN, f)) {
        size_t l = strlen(line);
        while (l && (line[l - 1] == '\n' || line[l - 1] == '\r')) line[--l] = 0;
        if (!l) continue;
        note_t n;
        if (note_from_json(line, &n)) {
            if (notes_find(n.id)) { note_free(&n); continue; }  /* doppelte id: erste gewinnt */
            if (push_copy(&n)) (*loaded)++;
            else note_free(&n);
        } else {
            (*bad)++;
        }
    }
    free(line);
    fclose(f);
    return ESP_OK;
}

esp_err_t notes_init(void)
{
    s_mutex = xSemaphoreCreateRecursiveMutex();
    mkdir(NOTES_REC_DIR, 0775);
    size_t loaded = 0, bad = 0;
    esp_err_t err = load_file(NOTES_FILE, &loaded, &bad);
    if (err == ESP_ERR_NOT_FOUND) {
        /* Abbruch während des Neuschreibens? Dann Sicherung verwenden */
        struct stat st;
        if (stat(NOTES_BAK, &st) == 0) {
            ESP_LOGW(TAG, "notes.jsonl fehlt, lade Sicherung");
            err = load_file(NOTES_BAK, &loaded, &bad);
            if (err == ESP_OK) notes_save_all();
        } else {
            err = ESP_OK; /* erster Start */
        }
    }
    notes_sort_newest_first(s_notes, s_count);
    ESP_LOGI(TAG, "%u Notizen geladen%s", (unsigned)loaded, bad ? " (fehlerhafte Zeilen übersprungen)" : "");
    if (bad) ESP_LOGW(TAG, "%u ungültige Zeilen in notes.jsonl", (unsigned)bad);
    return err;
}

size_t notes_count(void) { return s_count; }
note_t *notes_at(size_t i) { return i < s_count ? s_notes[i] : NULL; }

note_t *notes_find(const char *id)
{
    for (size_t i = 0; i < s_count; i++) if (strcmp(s_notes[i]->id, id) == 0) return s_notes[i];
    return NULL;
}

static bool write_line(FILE *f, const note_t *n)
{
    char *json = note_to_json(n);
    if (!json) return false;
    bool ok = fputs(json, f) >= 0 && fputc('\n', f) != EOF;
    free(json);
    return ok;
}

esp_err_t notes_add(const note_t *n)
{
    notes_lock();
    note_t *c = push_copy(n);
    esp_err_t err = ESP_ERR_NO_MEM;
    if (c) {
        notes_sort_newest_first(s_notes, s_count);
        FILE *f = fopen(NOTES_FILE, "a");
        if (f) {
            err = write_line(f, c) ? ESP_OK : ESP_FAIL;
            fflush(f);
            fsync(fileno(f));
            fclose(f);
        } else {
            err = ESP_FAIL;
        }
    }
    notes_unlock();
    if (err != ESP_OK) ESP_LOGE(TAG, "Notiz konnte nicht gespeichert werden");
    return err;
}

esp_err_t notes_save_all(void)
{
    notes_lock();
    esp_err_t err = ESP_FAIL;
    FILE *f = fopen(NOTES_TMP, "w");
    if (f) {
        bool ok = true;
        /* älteste zuerst, damit die Datei chronologisch bleibt */
        for (size_t i = s_count; i-- > 0 && ok; ) ok = write_line(f, s_notes[i]);
        fflush(f);
        fsync(fileno(f));
        fclose(f);
        if (ok) {
            /* FAT kann nicht über eine bestehende Datei umbenennen: alt -> .bak, tmp -> neu, .bak löschen */
            unlink(NOTES_BAK);
            rename(NOTES_FILE, NOTES_BAK);
            if (rename(NOTES_TMP, NOTES_FILE) == 0) {
                unlink(NOTES_BAK);
                err = ESP_OK;
            }
        }
    }
    notes_unlock();
    if (err != ESP_OK) ESP_LOGE(TAG, "notes.jsonl konnte nicht geschrieben werden");
    return err;
}

esp_err_t notes_delete(const char *id)
{
    notes_lock();
    size_t i = 0;
    while (i < s_count && strcmp(s_notes[i]->id, id) != 0) i++;
    if (i == s_count) { notes_unlock(); return ESP_ERR_NOT_FOUND; }
    note_t *n = s_notes[i];
    memmove(&s_notes[i], &s_notes[i + 1], (s_count - i - 1) * sizeof(*s_notes));
    s_count--;
    /* Erst die Liste dauerhaft schreiben, dann die Datei löschen: Bei Stromausfall dazwischen
     * bleibt höchstens eine verwaiste WAV-Datei übrig, nie ein Eintrag ohne Aufnahme. */
    esp_err_t err = notes_save_all();
    if (err == ESP_OK && n->file[0]) {
        char full[96];
        snprintf(full, sizeof(full), "/sdcard%s", n->file);
        if (unlink(full) != 0) ESP_LOGW(TAG, "%s ließ sich nicht löschen", full);
    }
    if (err == ESP_OK) {
        ESP_LOGI(TAG, "T2: Notiz %s gelöscht", id);
        note_free(n);
        free(n);
    } else {
        /* Zurücklegen, damit Speicher und Datei übereinstimmen */
        if (grow()) {
            memmove(&s_notes[i + 1], &s_notes[i], (s_count - i) * sizeof(*s_notes));
            s_notes[i] = n;
            s_count++;
        }
    }
    notes_unlock();
    return err;
}

size_t notes_pending_count(int profile)
{
    size_t c = 0;
    notes_lock();
    for (size_t i = 0; i < s_count; i++)
        if (s_notes[i]->status == NOTE_PENDING && note_visible(s_notes[i], profile)) c++;
    notes_unlock();
    return c;
}

size_t notes_unread_count(int profile)
{
    size_t c = 0;
    notes_lock();
    for (size_t i = 0; i < s_count; i++)
        if (s_notes[i]->status == NOTE_DONE && !s_notes[i]->read && note_visible(s_notes[i], profile)) c++;
    notes_unlock();
    return c;
}

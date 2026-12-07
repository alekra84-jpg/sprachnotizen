/*
 * Notizspeicher: /sdcard/notes.jsonl, im Speicher als Liste (PSRAM), neueste zuerst.
 * Alle Zugriffe über notes_lock()/notes_unlock() (Aufnahme-Task, Steuerung, Oberfläche).
 */
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include "esp_err.h"
#include "core/note_model.h"

#define NOTES_FILE  "/sdcard/notes.jsonl"
#define NOTES_REC_DIR "/sdcard/rec"

esp_err_t notes_init(void);
void      notes_lock(void);
void      notes_unlock(void);

size_t    notes_count(void);
note_t   *notes_at(size_t i);                 /* 0 = neueste */
note_t   *notes_find(const char *id);

/* Neue Notiz übernehmen (Kopie, text wird übernommen) und dauerhaft anhängen */
esp_err_t notes_add(const note_t *n);
/* Nach Änderung einer Notiz: Datei neu schreiben */
esp_err_t notes_save_all(void);
/* Notiz samt Aufnahme-Datei löschen. remember = true (am Gerät gelöscht): War sie schon beim Handy,
 * wird ihre id vorgemerkt, damit das Handy sie beim nächsten Abgleich ebenfalls löscht (Phase 5). */
esp_err_t notes_delete(const char *id, bool remember);

/* Text vom Handy übernehmen (PUT_TEXT/PUT_UPDATE): Text, Kategorie, Status „fertig“, ungelesen.
 * Danach wird die Aufnahme-Datei gelöscht – das Handy hat sie. ESP_ERR_NOT_FOUND, wenn unbekannt. */
esp_err_t notes_set_text(const char *id, const char *text, note_category_t cat);

/* Am Gerät gelöschte, schon übertragene Notizen (Grabsteine), für das Handy */
#define NOTES_TOMB_MAX 64
typedef struct { char id[NOTE_ID_LEN]; uint8_t profile; } note_tomb_t;
size_t    notes_tombs(note_tomb_t *out, size_t max);
void      notes_tomb_remove(const char *id);

size_t    notes_pending_count(int profile);    /* profile < 0: alle */
size_t    notes_unread_count(int profile);

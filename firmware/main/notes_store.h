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
/* Notiz samt Aufnahme-Datei löschen (nur auf dem Rekorder; das Handy behält seine Kopie) */
esp_err_t notes_delete(const char *id);

size_t    notes_pending_count(int profile);    /* profile < 0: alle */
size_t    notes_unread_count(int profile);

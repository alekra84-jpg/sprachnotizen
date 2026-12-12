/*
 * Datenmodell für Notizen und Profile (reine Logik, auf dem PC testbar).
 *
 * Eine Zeile in /sdcard/notes.jsonl, z. B.:
 *   {"id":"20261129-114958-3fa2","created":1795949398,"duration":5540,"profile":1,
 *    "status":"pending","category":"","text":"","read":false,"file":"/rec/20261129_114958.wav"}
 *
 * duration in ms, created als Unix-Zeit (UTC), profile = Profil-id.
 * Unbekannte Felder werden beim Lesen ignoriert (spätere Erweiterungen).
 */
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <time.h>
#include "theme_color.h"

#define NOTE_ID_LEN    32
#define NOTE_FILE_LEN  40
#define PROFILE_NAME_LEN 16
#define PROFILE_MAX    8

typedef enum { NOTE_PENDING = 0, NOTE_TRANSFERRED, NOTE_DONE } note_status_t;
typedef enum { CAT_NONE = 0, CAT_IDEE, CAT_AUFGABE, CAT_EINKAUF, CAT_TERMIN, CAT_SONSTIGES, CAT_NOTIZ, CAT_ERINNERUNG, CAT_HANI, CAT_WICHTIG, CAT_COUNT } note_category_t;

typedef struct {
    char            id[NOTE_ID_LEN];
    int64_t         created;      /* Unix-Zeit */
    uint32_t        duration_ms;
    uint8_t         profile;      /* Profil-id */
    note_status_t   status;
    note_category_t category;
    bool            read;
    char           *text;         /* UTF-8, kann NULL sein */
    char            file[NOTE_FILE_LEN];
} note_t;

typedef enum { PROFILE_WORK = 0, PROFILE_PRIVATE = 1 } profile_type_t;

typedef struct {
    uint8_t        id;
    char           name[PROFILE_NAME_LEN];
    profile_type_t type;          /* bestimmt, an welches Handy synchronisiert wird */
    hsv_color_t    color;
} profile_t;

/* ---------- Notizen ---------- */

/* Eindeutige id aus Zeit (lokal) und Zufallszahl: "JJJJMMTT-HHMMSS-xxxx" */
void        note_make_id(time_t created, uint16_t rnd, char out[NOTE_ID_LEN]);
/* Serialisiert eine Notiz als JSON-Zeile ohne Zeilenumbruch. Ergebnis mit free() freigeben. */
char       *note_to_json(const note_t *n);
/* Liest eine JSON-Zeile. text wird mit malloc() angelegt. false bei ungültiger Zeile. */
bool        note_from_json(const char *line, note_t *out);
void        note_free(note_t *n);

const char *note_status_str(note_status_t s);
note_status_t note_status_parse(const char *s);
const char *note_category_key(note_category_t c);    /* "idee", ... für JSON */
const char *note_category_label(note_category_t c);  /* "Idee", ... für die Anzeige */
uint32_t    note_category_color(note_category_t c);
note_category_t note_category_parse(const char *key);

/* Sichtbar in der Liste? filter_profile < 0 = alle Profile */
bool        note_visible(const note_t *n, int filter_profile);
/* Darf am Gerät ins andere Profil verschoben werden? (nur vor dem Abgleich) */
bool        note_can_move(const note_t *n);
/* Sortiert absteigend nach created (neueste zuerst), stabil über id */
void        notes_sort_newest_first(note_t **arr, size_t n);

/* ---------- Profile ---------- */

/* Standard: Arbeit (id 1, blau) und Privat (id 2, grün) */
size_t      profiles_defaults(profile_t *out, size_t max);
const profile_t *profile_find(const profile_t *list, size_t n, uint8_t id);
/* Erstes Profil eines anderen Typs (für „ins andere Profil verschieben“) */
const profile_t *profile_other(const profile_t *list, size_t n, uint8_t id);

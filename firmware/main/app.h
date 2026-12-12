/*
 * Zentrale Ablaufsteuerung. Alle Eingaben (Tasten, Bewegung, Touch-Aktionen) kommen als Ereignis
 * in eine Warteschlange und werden in einem einzigen Task abgearbeitet. Dadurch gibt es genau
 * eine Stelle, die Anzeigezustand, Bildschirmwechsel und Einstellungen ändert.
 */
#pragma once
#include <stdint.h>
#include "core/note_model.h"

typedef enum {
    /* Aufnahme (aus input.c) */
    EV_REC_CONFIRMED,       /* Key3 länger als 0,4 s gehalten -> Aufnahme läuft sichtbar */
    EV_REC_SAVED,           /* losgelassen, Notiz gespeichert (id) */
    EV_REC_DISCARDED,       /* zu kurz, verworfen */
    EV_REC_ERROR,           /* arg: Fehlerart */
    /* Tasten */
    EV_PWR_SHORT,
    EV_KEY_BOOT,            /* Taste 1 (BOOT): Uhr zeigen */
    /* Oberfläche (aus den LVGL-Callbacks) */
    EV_UI_OPEN_PICKER,
    EV_UI_SELECT_PROFILE,   /* arg: Profil-id, -1 = abbrechen */
    EV_UI_OPEN_NOTE,        /* id */
    EV_UI_BACK,
    EV_UI_OPEN_MENU,
    EV_UI_MENU_ITEM,        /* arg: Menüpunkt */
    EV_UI_SYNC,
    EV_UI_MOVE_NOTE,        /* id */
    EV_UI_DELETE_NOTE,      /* id, bereits am Gerät bestätigt */
    EV_UI_TAP_CLOCK,
    EV_UI_TOGGLE_DAY,       /* arg: Tagesnummer (daygroup_day_number) */
    EV_UI_SWIPE,            /* arg: 1 = nach links gewischt, -1 = nach rechts */
    /* Abgleich und Kopplung (Phase 3) */
    EV_PAIR_REQUEST,        /* Kopplungsanfrage hat sich geändert (neu, abgelaufen) */
    EV_UI_PAIR_DECIDE,      /* arg: 1 = koppeln, 0 = ablehnen */
    EV_UI_UNPAIR,           /* arg: Index des gekoppelten Handys */
    EV_SYNC_STATE,          /* arg: sync_ui_state_t */
    EV_SYNC_PROGRESS,       /* arg: erledigt, arg2: gesamt */
    EV_SYNC_DONE,           /* arg: Anzahl übertragen */
    EV_NOTES_CHANGED,       /* Notizen wurden außerhalb der Oberfläche geändert */
} app_ev_type_t;

typedef enum {
    SYNC_UI_USB_ATTACHED = 1, SYNC_UI_CONNECTED, SYNC_UI_DISCONNECTED, SYNC_UI_AUTH_FAILED,
    SYNC_UI_BLE_ON, SYNC_UI_BLE_OFF, SYNC_UI_BLE_BUSY
} sync_ui_state_t;

typedef enum { REC_ERR_NO_SD = 1, REC_ERR_WRITE = 2 } rec_err_t;

typedef enum {
    MENU_FILTER = 0, MENU_BEEP, MENU_MIC, MENU_BRIGHT, MENU_CLOCK_SECS, MENU_AUTOSYNC, MENU_PAIRS, MENU_COUNT
} menu_item_t;

typedef struct {
    app_ev_type_t type;
    int32_t       arg;
    int32_t       arg2;
    char          id[NOTE_ID_LEN];
} app_event_t;

void app_start(void);
void app_post(app_ev_type_t type, int32_t arg);
void app_post2(app_ev_type_t type, int32_t arg, int32_t arg2);
void app_post_id(app_ev_type_t type, const char *id);

/* Firmware-Version für Menü und HELLO (Phase 3) */
#define APP_VERSION "0.7.3"

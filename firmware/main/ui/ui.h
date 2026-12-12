/*
 * Oberfläche (LVGL). Alle Funktionen nur mit gehaltener LVGL-Sperre aufrufen (ui_lock()).
 * Touch-Aktionen werden nicht hier ausgeführt, sondern als Ereignis an app.c gemeldet.
 */
#pragma once
#include <stdbool.h>
#include <stdint.h>

typedef enum { UI_LIST, UI_DETAIL, UI_MENU, UI_PICKER, UI_REC, UI_CLOCK, UI_PAIR, UI_PAIRS, UI_CATS } ui_screen_t;

bool ui_lock(int32_t timeout_ms);       /* < 0 = unbegrenzt */
void ui_unlock(void);

void ui_init(void);
void ui_apply_theme(void);               /* nach Profilwechsel */
ui_screen_t ui_current(void);

void ui_list_toggle_day(int32_t day);      /* Tag in der Liste auf-/zuklappen, Scrollposition bleibt */
void ui_show_list(void);                 /* baut die Liste neu auf und zeigt sie */
void ui_show_cats(void);                 /* Seite „Kategorien“ (Wischen aus der Liste) */
void ui_show_detail(const char *note_id);
void ui_show_menu(void);
void ui_show_picker(void);
void ui_show_rec(void);
void ui_rec_update(uint32_t elapsed_ms);
void ui_show_clock(void);
void ui_clock_update(void);

void ui_show_pair_request(const char *phone_name, bool is_private, uint32_t code);
void ui_show_pairs(void);                /* Menü: gekoppelte Handys */
void ui_sync_banner(const char *text);   /* NULL = ausblenden */

void ui_statusbar_update(void);
void ui_toast(const char *text, uint32_t ms);

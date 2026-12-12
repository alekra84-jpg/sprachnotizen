/* Interne Hilfen der Oberfläche */
#pragma once
#include "lvgl.h"
#include "ui.h"
#include "fonts/fonts.h"
#include "core/theme_color.h"
#include "core/note_model.h"

#define UI_W          480
#define UI_H          480
#define STATUSBAR_H   72
#define BOTTOMBAR_H   76
#define PAD           16

#define COL_BG        0x000000
#define COL_CARD      0x151515
#define COL_CARD_PRESSED 0x262626
#define COL_TEXT      0xF2F2F2
#define COL_TEXT_DIM  0xA8A8A8
#define COL_TEXT_FAINT 0x6E6E6E

/* Gemeinsame Stile, deren Akzentfarbe sich mit dem Profil ändert */
extern lv_style_t g_st_accent_bg;      /* Hintergrund in Akzentfarbe, Text passend */
extern lv_style_t g_st_accent_text;    /* Textfarbe = Akzent */
extern lv_style_t g_st_accent_border;  /* Rahmen = Akzent */
extern lv_style_t g_st_screen;         /* schwarzer Bildschirm */
extern lv_style_t g_st_card;
extern lv_style_t g_st_btn;            /* dunkle Schaltfläche */
extern theme_palette_t g_pal;
/* Farbschema eines Profils; „Arbeit“ schlicht schwarz-weiß (Wunsch 12.12.) */
void ui_profile_palette(const profile_t *p, theme_palette_t *out);

lv_obj_t *ui_label(lv_obj_t *parent, const lv_font_t *font, uint32_t color, const char *text);
lv_obj_t *ui_button(lv_obj_t *parent, const char *text, const lv_font_t *font, lv_event_cb_t cb, void *user);
lv_obj_t *ui_plain(lv_obj_t *parent);   /* unsichtbarer Container ohne Rahmen/Abstände */
void      ui_set_statusbar_visible(bool visible);
void      ui_load(lv_obj_t *scr, ui_screen_t which);
uint32_t  ui_profile_rgb(uint8_t profile_id);

/* Bildschirme (ui_list.c / ui_screens.c) */
lv_obj_t *ui_list_screen_create(void);
lv_obj_t *ui_cats_screen_create(void);
void      ui_cats_rebuild(void);
lv_obj_t *ui_detail_screen_create(void);
lv_obj_t *ui_screens_create_rec(void);
lv_obj_t *ui_screens_create_clock(void);
lv_obj_t *ui_screens_create_picker(void);
lv_obj_t *ui_screens_create_menu(void);
void      ui_list_rebuild(void);
void      ui_detail_build(const char *note_id);
void      ui_picker_build(void);
void      ui_menu_build(void);
void      ui_rec_reset(void);

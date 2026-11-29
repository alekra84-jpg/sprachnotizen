/* Aufnahme, Standby-Uhr, Profilauswahl, Menü */
#include <stdio.h>
#include <string.h>
#include <time.h>
#include "ui_priv.h"
#include "app.h"
#include "settings.h"
#include "notes_store.h"
#include "core/daygroup.h"
#include "pairs.h"

/* ---------- Aufnahme ---------- */

static lv_obj_t *s_rec_scr, *s_rec_profile, *s_rec_ring, *s_rec_dot, *s_rec_time;

static void dot_opa_cb(void *obj, int32_t v) { lv_obj_set_style_bg_opa(obj, (lv_opa_t)v, 0); }

lv_obj_t *ui_screens_create_rec(void)
{
    s_rec_scr = lv_obj_create(NULL);
    lv_obj_add_style(s_rec_scr, &g_st_screen, 0);
    lv_obj_set_scrollable(s_rec_scr, false);

    s_rec_profile = ui_label(s_rec_scr, &font_ui_40_semi, COL_TEXT, "");
    lv_obj_align(s_rec_profile, LV_ALIGN_TOP_MID, 0, 22);

    /* Ring in Profilfarbe um den roten Aufnahmepunkt */
    s_rec_ring = lv_obj_create(s_rec_scr);
    lv_obj_remove_style_all(s_rec_ring);
    lv_obj_set_size(s_rec_ring, 230, 230);
    lv_obj_set_style_radius(s_rec_ring, LV_RADIUS_CIRCLE, 0);
    lv_obj_add_style(s_rec_ring, &g_st_accent_border, 0);
    lv_obj_set_style_border_width(s_rec_ring, 10, 0);
    lv_obj_align(s_rec_ring, LV_ALIGN_TOP_MID, 0, 86);

    s_rec_dot = lv_obj_create(s_rec_ring);
    lv_obj_remove_style_all(s_rec_dot);
    lv_obj_set_size(s_rec_dot, 150, 150);
    lv_obj_set_style_radius(s_rec_dot, LV_RADIUS_CIRCLE, 0);
    lv_obj_set_style_bg_color(s_rec_dot, lv_color_hex(REC_RED), 0);
    lv_obj_set_style_bg_opa(s_rec_dot, LV_OPA_COVER, 0);
    lv_obj_center(s_rec_dot);

    s_rec_time = ui_label(s_rec_scr, &font_digits_72, COL_TEXT, "0:00");
    lv_obj_align(s_rec_time, LV_ALIGN_TOP_MID, 0, 324);

    lv_obj_t *hint = ui_label(s_rec_scr, &font_ui_28, COL_TEXT_DIM, "Loslassen zum Speichern");
    lv_obj_align(hint, LV_ALIGN_BOTTOM_MID, 0, -18);

    lv_anim_t a;
    lv_anim_init(&a);
    lv_anim_set_var(&a, s_rec_dot);
    lv_anim_set_exec_cb(&a, dot_opa_cb);
    lv_anim_set_values(&a, LV_OPA_COVER, 110);
    lv_anim_set_duration(&a, 700);
    lv_anim_set_reverse_duration(&a, 700);
    lv_anim_set_repeat_count(&a, LV_ANIM_REPEAT_INFINITE);
    lv_anim_start(&a);
    return s_rec_scr;
}

void ui_rec_reset(void)
{
    /* Tönung des Hintergrunds in Profilfarbe */
    lv_obj_set_style_bg_color(s_rec_scr, lv_color_hex(g_pal.tint), 0);
    lv_label_set_text(s_rec_profile, settings_active_profile()->name);
    lv_obj_set_style_text_color(s_rec_profile, lv_color_hex(g_pal.accent), 0);
    lv_label_set_text(s_rec_time, "0:00");
}

void ui_rec_update(uint32_t elapsed_ms)
{
    char b[16];
    uint32_t s = elapsed_ms / 1000;
    snprintf(b, sizeof(b), "%lu:%02lu", (unsigned long)(s / 60), (unsigned long)(s % 60));
    lv_label_set_text(s_rec_time, b);
}

/* ---------- Standby-Uhr ---------- */

static lv_obj_t *s_clock_scr, *s_clock_time, *s_clock_date, *s_clock_dot, *s_clock_pending;

static void on_clock_tap(lv_event_t *e) { app_post(EV_UI_TAP_CLOCK, 0); }

lv_obj_t *ui_screens_create_clock(void)
{
    s_clock_scr = lv_obj_create(NULL);
    lv_obj_add_style(s_clock_scr, &g_st_screen, 0);
    lv_obj_set_scrollable(s_clock_scr, false);
    lv_obj_add_event_cb(s_clock_scr, on_clock_tap, LV_EVENT_CLICKED, NULL);

    s_clock_time = ui_label(s_clock_scr, &font_clock_150, 0x9A9A9A, "--:--");
    lv_obj_align(s_clock_time, LV_ALIGN_CENTER, 0, -60);
    s_clock_date = ui_label(s_clock_scr, &font_light_40, 0x8A8A8A, "");
    lv_obj_align(s_clock_date, LV_ALIGN_CENTER, 0, 60);

    lv_obj_t *row = ui_plain(s_clock_scr);
    lv_obj_set_flex_flow(row, LV_FLEX_FLOW_ROW);
    lv_obj_set_flex_align(row, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    lv_obj_set_style_pad_column(row, 12, 0);
    lv_obj_align(row, LV_ALIGN_BOTTOM_MID, 0, -40);
    s_clock_dot = lv_obj_create(row);
    lv_obj_remove_style_all(s_clock_dot);
    lv_obj_set_size(s_clock_dot, 16, 16);
    lv_obj_set_style_radius(s_clock_dot, LV_RADIUS_CIRCLE, 0);
    lv_obj_add_style(s_clock_dot, &g_st_accent_bg, 0);
    lv_obj_set_style_bg_opa(s_clock_dot, LV_OPA_70, 0);
    s_clock_pending = ui_label(row, &font_ui_28, 0x7A7A7A, "");
    return s_clock_scr;
}

void ui_clock_update(void)
{
    time_t now = time(NULL);
    char b[40];
    daygroup_time(now, b, sizeof(b));
    lv_label_set_text(s_clock_time, b);
    daygroup_short_date(now, b, sizeof(b));
    lv_label_set_text(s_clock_date, b);
    size_t p = notes_pending_count(settings_get()->active_profile);
    if (p) snprintf(b, sizeof(b), "\xE2\x8F\xB3 %u", (unsigned)p);
    else b[0] = 0;
    lv_label_set_text(s_clock_pending, b);
}

/* ---------- Profilauswahl ---------- */

static lv_obj_t *s_pick_scr, *s_pick_box;

static void on_pick(lv_event_t *e) { app_post(EV_UI_SELECT_PROFILE, (int32_t)(intptr_t)lv_event_get_user_data(e)); }

lv_obj_t *ui_screens_create_picker(void)
{
    s_pick_scr = lv_obj_create(NULL);
    lv_obj_add_style(s_pick_scr, &g_st_screen, 0);
    lv_obj_set_scrollable(s_pick_scr, false);
    s_pick_box = ui_plain(s_pick_scr);
    lv_obj_set_size(s_pick_box, UI_W, UI_H);
    lv_obj_set_style_pad_all(s_pick_box, 24, 0);
    lv_obj_set_style_pad_row(s_pick_box, 22, 0);
    lv_obj_set_flex_flow(s_pick_box, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_flex_align(s_pick_box, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    return s_pick_scr;
}

void ui_picker_build(void)
{
    lv_obj_clean(s_pick_box);
    ui_label(s_pick_box, &font_ui_34, COL_TEXT_DIM, "Profil w\xC3\xA4hlen");
    const settings_t *st = settings_get();
    for (int i = 0; i < st->profile_count; i++) {
        const profile_t *p = &st->profiles[i];
        theme_palette_t pal;
        theme_palette_from_hsv(p->color, &pal);
        bool active = p->id == st->active_profile;
        char txt[40];
        snprintf(txt, sizeof(txt), active ? "%s  \xE2\x9C\x93" : "%s", p->name);
        lv_obj_t *b = ui_button(s_pick_box, txt, &font_ui_40_semi, on_pick, (void *)(intptr_t)p->id);
        lv_obj_set_size(b, UI_W - 48, 120);
        lv_obj_set_style_bg_color(b, lv_color_hex(pal.accent), 0);
        lv_obj_set_style_bg_color(b, lv_color_hex(pal.accent_dim), LV_STATE_PRESSED);
        lv_obj_set_style_radius(b, 28, 0);
        lv_obj_set_style_text_color(lv_obj_get_child(b, 0), lv_color_hex(pal.on_accent), 0);
        if (active) {
            lv_obj_set_style_border_width(b, 5, 0);
            lv_obj_set_style_border_color(b, lv_color_white(), 0);
        }
    }
    lv_obj_t *c = ui_button(s_pick_box, "Abbrechen", &font_ui_28, on_pick, (void *)(intptr_t)-1);
    lv_obj_set_height(c, 60);
}

/* ---------- Menü ---------- */

static lv_obj_t *s_menu_scr, *s_menu_box;

static void on_menu_item(lv_event_t *e) { app_post(EV_UI_MENU_ITEM, (int32_t)(intptr_t)lv_event_get_user_data(e)); }
static void on_menu_back(lv_event_t *e) { app_post(EV_UI_BACK, 0); }

lv_obj_t *ui_screens_create_menu(void)
{
    s_menu_scr = lv_obj_create(NULL);
    lv_obj_add_style(s_menu_scr, &g_st_screen, 0);
    lv_obj_set_scrollable(s_menu_scr, false);
    s_menu_box = lv_obj_create(s_menu_scr);
    lv_obj_remove_style_all(s_menu_box);
    lv_obj_set_pos(s_menu_box, 0, STATUSBAR_H);
    lv_obj_set_size(s_menu_box, UI_W, UI_H - STATUSBAR_H);
    lv_obj_set_style_pad_hor(s_menu_box, PAD, 0);
    lv_obj_set_style_pad_bottom(s_menu_box, 20, 0);
    lv_obj_set_style_pad_row(s_menu_box, 10, 0);
    lv_obj_set_flex_flow(s_menu_box, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_scroll_dir(s_menu_box, LV_DIR_VER);
    return s_menu_scr;
}

static void menu_row(const char *label, const char *value, menu_item_t item)
{
    lv_obj_t *r = lv_obj_create(s_menu_box);
    lv_obj_remove_style_all(r);
    lv_obj_add_style(r, &g_st_card, 0);
    lv_obj_set_style_bg_color(r, lv_color_hex(COL_CARD_PRESSED), LV_STATE_PRESSED);
    lv_obj_set_size(r, lv_pct(100), LV_SIZE_CONTENT);
    lv_obj_set_flex_flow(r, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_scrollable(r, false);
    lv_obj_add_event_cb(r, on_menu_item, LV_EVENT_CLICKED, (void *)(intptr_t)item);
    ui_label(r, &font_ui_28, COL_TEXT_DIM, label);
    ui_label(r, &font_ui_34, g_pal.accent, value);   /* Menü wird bei Profilwechsel neu gebaut */
}

void ui_menu_build(void)
{
    lv_obj_clean(s_menu_box);
    const settings_t *st = settings_get();

    lv_obj_t *head = ui_plain(s_menu_box);
    lv_obj_set_flex_flow(head, LV_FLEX_FLOW_ROW);
    lv_obj_set_flex_align(head, LV_FLEX_ALIGN_START, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    lv_obj_set_style_pad_column(head, 14, 0);
    lv_obj_t *back = ui_button(head, "\xE2\x86\x90", &font_ui_40_semi, on_menu_back, NULL);
    lv_obj_set_size(back, 72, 60);
    ui_label(head, &font_ui_40_semi, COL_TEXT, "Men\xC3\xBC");

    char b[48];
    snprintf(b, sizeof(b), "%s", st->show_both ? "Beide Profile" : settings_active_profile()->name);
    menu_row("Liste zeigt", b, MENU_FILTER);
    menu_row("Piepton bei Aufnahme", st->beep ? "an" : "aus", MENU_BEEP);
    menu_row("Uhr bei Bewegung", st->clock_on_motion ? "an" : "aus", MENU_CLOCK);
    snprintf(b, sizeof(b), "%u Sekunden", st->clock_secs);
    menu_row("Uhr-Anzeigedauer", b, MENU_CLOCK_SECS);
    static const char *SENS[] = { "niedrig", "mittel", "hoch" };
    menu_row("Bewegungs-Empfindlichkeit", SENS[st->motion_sens], MENU_SENS);
    menu_row("Bei Aufnahme automatisch abgleichen", st->auto_sync ? "an" : "aus", MENU_AUTOSYNC);
    snprintf(b, sizeof(b), "%d von 2", pairs_count());
    menu_row("Gekoppelte Handys", b, MENU_PAIRS);

    snprintf(b, sizeof(b), "Firmware %s", APP_VERSION);
    lv_obj_t *info = ui_label(s_menu_box, &font_ui_28, COL_TEXT_FAINT, b);
    lv_obj_set_style_pad_top(info, 10, 0);
}

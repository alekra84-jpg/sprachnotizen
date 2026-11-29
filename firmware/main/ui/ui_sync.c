/* Kopplungsanfrage, gekoppelte Handys, Abgleich-Anzeige */
#include <stdio.h>
#include <string.h>
#include "ui_priv.h"
#include "app.h"
#include "settings.h"
#include "pairs.h"

/* ---------- Kopplungsanfrage ---------- */

static lv_obj_t *s_pair_scr, *s_pair_box;

static void on_decide(lv_event_t *e) { app_post(EV_UI_PAIR_DECIDE, (int32_t)(intptr_t)lv_event_get_user_data(e)); }

static const profile_t *profile_of_type(bool is_private)
{
    const settings_t *st = settings_get();
    for (int i = 0; i < st->profile_count; i++)
        if (st->profiles[i].type == (is_private ? PROFILE_PRIVATE : PROFILE_WORK)) return &st->profiles[i];
    return &st->profiles[0];
}

static lv_obj_t *pair_screen_create(void)
{
    s_pair_scr = lv_obj_create(NULL);
    lv_obj_add_style(s_pair_scr, &g_st_screen, 0);
    lv_obj_set_scrollable(s_pair_scr, false);
    s_pair_box = ui_plain(s_pair_scr);
    lv_obj_set_size(s_pair_box, UI_W, UI_H);
    lv_obj_set_style_pad_all(s_pair_box, 20, 0);
    lv_obj_set_style_pad_row(s_pair_box, 14, 0);
    lv_obj_set_flex_flow(s_pair_box, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_flex_align(s_pair_box, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    return s_pair_scr;
}

void ui_show_pair_request(const char *phone_name, bool is_private, uint32_t code)
{
    if (!s_pair_scr) pair_screen_create();
    lv_obj_clean(s_pair_box);
    const profile_t *p = profile_of_type(is_private);
    uint32_t col = theme_hsv_to_rgb(p->color);
    char b[64];

    snprintf(b, sizeof(b), "Neues Handy: %s", p->name);
    ui_label(s_pair_box, &font_ui_40_semi, col, b);
    lv_obj_t *n = ui_label(s_pair_box, &font_ui_28, COL_TEXT_DIM, phone_name);
    lv_label_set_long_mode(n, LV_LABEL_LONG_MODE_DOTS);
    lv_obj_set_width(n, lv_pct(100));
    lv_obj_set_style_text_align(n, LV_TEXT_ALIGN_CENTER, 0);
    ui_label(s_pair_box, &font_ui_28, COL_TEXT_DIM, "koppeln? Code muss gleich sein:");
    snprintf(b, sizeof(b), "%03u %03u", (unsigned)(code / 1000), (unsigned)(code % 1000));
    ui_label(s_pair_box, &font_digits_72, COL_TEXT, b);

    lv_obj_t *row = ui_plain(s_pair_box);
    lv_obj_set_width(row, lv_pct(100));
    lv_obj_set_flex_flow(row, LV_FLEX_FLOW_ROW);
    lv_obj_set_flex_align(row, LV_FLEX_ALIGN_SPACE_EVENLY, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    lv_obj_t *no = ui_button(row, "Ablehnen", &font_ui_34, on_decide, (void *)0);
    lv_obj_set_size(no, 200, 84);
    lv_obj_t *yes = ui_button(row, "Koppeln", &font_ui_34, on_decide, (void *)1);
    lv_obj_set_size(yes, 200, 84);
    lv_obj_set_style_bg_color(yes, lv_color_hex(col), 0);
    theme_palette_t pal;
    theme_palette_from_hsv(p->color, &pal);
    lv_obj_set_style_text_color(lv_obj_get_child(yes, 0), lv_color_hex(pal.on_accent), 0);
    ui_load(s_pair_scr, UI_PAIR);
}

/* ---------- Gekoppelte Handys ---------- */

static lv_obj_t *s_pairs_scr, *s_pairs_box;

static void on_unpair(lv_event_t *e) { app_post(EV_UI_UNPAIR, (int32_t)(intptr_t)lv_event_get_user_data(e)); }
static void on_back(lv_event_t *e) { app_post(EV_UI_OPEN_MENU, 0); }

void ui_show_pairs(void)
{
    if (!s_pairs_scr) {
        s_pairs_scr = lv_obj_create(NULL);
        lv_obj_add_style(s_pairs_scr, &g_st_screen, 0);
        lv_obj_set_scrollable(s_pairs_scr, false);
        s_pairs_box = lv_obj_create(s_pairs_scr);
        lv_obj_remove_style_all(s_pairs_box);
        lv_obj_set_pos(s_pairs_box, 0, STATUSBAR_H);
        lv_obj_set_size(s_pairs_box, UI_W, UI_H - STATUSBAR_H);
        lv_obj_set_style_pad_hor(s_pairs_box, PAD, 0);
        lv_obj_set_style_pad_row(s_pairs_box, 12, 0);
        lv_obj_set_flex_flow(s_pairs_box, LV_FLEX_FLOW_COLUMN);
    }
    lv_obj_clean(s_pairs_box);
    lv_obj_t *head = ui_plain(s_pairs_box);
    lv_obj_set_flex_flow(head, LV_FLEX_FLOW_ROW);
    lv_obj_set_flex_align(head, LV_FLEX_ALIGN_START, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    lv_obj_set_style_pad_column(head, 14, 0);
    lv_obj_t *back = ui_button(head, "\xE2\x86\x90", &font_ui_40_semi, on_back, NULL);
    lv_obj_set_size(back, 72, 60);
    ui_label(head, &font_ui_40_semi, COL_TEXT, "Handys");

    int n = pairs_count();
    if (n == 0) {
        lv_obj_t *l = ui_label(s_pairs_box, &font_ui_28, COL_TEXT_DIM,
                               "Noch kein Handy gekoppelt.\n\nRekorder per USB-C anstecken und in der App koppeln.");
        lv_obj_set_width(l, lv_pct(100));
        lv_label_set_long_mode(l, LV_LABEL_LONG_MODE_WRAP);
    }
    for (int i = 0; i < n; i++) {
        sync_pair_t p;
        if (!pairs_at(i, &p)) continue;
        const profile_t *pr = profile_of_type(p.type == SYNC_TYPE_PRIVATE);
        lv_obj_t *card = lv_obj_create(s_pairs_box);
        lv_obj_remove_style_all(card);
        lv_obj_add_style(card, &g_st_card, 0);
        lv_obj_set_size(card, lv_pct(100), LV_SIZE_CONTENT);
        lv_obj_set_flex_flow(card, LV_FLEX_FLOW_COLUMN);
        lv_obj_set_scrollable(card, false);
        char b[64];
        snprintf(b, sizeof(b), "\xE2\x97\x8F %s", pr->name);
        ui_label(card, &font_ui_28, theme_hsv_to_rgb(pr->color), b);
        ui_label(card, &font_ui_34, COL_TEXT, p.name);
        lv_obj_t *btn = ui_button(card, "Entkoppeln", &font_ui_28, on_unpair, (void *)(intptr_t)i);
        lv_obj_set_height(btn, 56);
        lv_obj_set_style_margin_top(btn, 8, 0);
    }
    ui_load(s_pairs_scr, UI_PAIRS);
}

/* ---------- Abgleich-Anzeige (über allem, unter der Statusleiste) ---------- */

static lv_obj_t *s_banner;

void ui_sync_banner(const char *text)
{
    if (!text) {
        if (s_banner) lv_obj_set_hidden(s_banner, true);
        return;
    }
    if (!s_banner) {
        s_banner = lv_obj_create(lv_layer_top());
        lv_obj_remove_style_all(s_banner);
        lv_obj_add_style(s_banner, &g_st_accent_bg, 0);
        lv_obj_set_style_radius(s_banner, 24, 0);
        lv_obj_set_style_pad_all(s_banner, 14, 0);
        lv_obj_set_size(s_banner, UI_W - 2 * PAD, LV_SIZE_CONTENT);
        lv_obj_align(s_banner, LV_ALIGN_TOP_MID, 0, STATUSBAR_H + 6);
        lv_obj_t *l = lv_label_create(s_banner);
        lv_obj_set_style_text_font(l, &font_ui_34, 0);
        lv_obj_center(l);
    }
    lv_label_set_text(lv_obj_get_child(s_banner, 0), text);
    lv_obj_set_hidden(s_banner, false);
    lv_obj_move_foreground(s_banner);
}

/* Notizenliste (nach Tag gruppiert, neueste oben) und Vollansicht einer Notiz */
#include <stdio.h>
#include <string.h>
#include <time.h>
#include "ui_priv.h"
#include "app.h"
#include "settings.h"
#include "notes_store.h"
#include "core/daygroup.h"

#define LIST_MAX_CARDS 80   /* Speicher schonen; ältere Notizen stehen in der App */

static lv_obj_t *s_list_scr, *s_list_box, *s_detail_scr, *s_detail_box;

/* ---------- Liste ---------- */

static void on_card(lv_event_t *e)
{
    note_t *n = lv_event_get_user_data(e);
    if (n) app_post_id(EV_UI_OPEN_NOTE, n->id);
}

static void on_sync(lv_event_t *e) { app_post(EV_UI_SYNC, 0); }
static void on_menu(lv_event_t *e) { app_post(EV_UI_OPEN_MENU, 0); }

static void pending_text(const note_t *n, char *buf, size_t len)
{
    char d[16];
    daygroup_duration(n->duration_ms, d, sizeof(d));
    if (n->status == NOTE_TRANSFERRED)
        snprintf(buf, len, "\xE2\x9C\x93 \xC3\xBC" "bertragen, Text folgt (%s)", d);
    else
        snprintf(buf, len, "\xE2\x8F\xB3 wartet auf Abgleich (%s)", d);
}

static void add_card(lv_obj_t *parent, note_t *n, bool show_profile)
{
    lv_obj_t *card = lv_obj_create(parent);
    lv_obj_remove_style_all(card);
    lv_obj_add_style(card, &g_st_card, 0);
    lv_obj_set_style_bg_color(card, lv_color_hex(COL_CARD_PRESSED), LV_STATE_PRESSED);
    lv_obj_set_size(card, lv_pct(100), LV_SIZE_CONTENT);
    lv_obj_set_flex_flow(card, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_scrollable(card, false);
    lv_obj_add_event_cb(card, on_card, LV_EVENT_CLICKED, n);

    bool unread = n->status == NOTE_DONE && !n->read;
    if (unread) {
        /* Ungelesen: Akzentbalken links */
        lv_obj_add_style(card, &g_st_accent_border, 0);
        lv_obj_set_style_border_width(card, 6, 0);
        lv_obj_set_style_border_side(card, LV_BORDER_SIDE_LEFT, 0);
    }

    /* Zeile 1: [●] Uhrzeit · Kategorie */
    lv_obj_t *row = ui_plain(card);
    lv_obj_set_flex_flow(row, LV_FLEX_FLOW_ROW);
    lv_obj_set_style_pad_column(row, 10, 0);
    lv_obj_set_flex_align(row, LV_FLEX_ALIGN_START, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    if (show_profile) ui_label(row, &font_ui_28, ui_profile_rgb(n->profile), "\xE2\x97\x8F");
    char t[16];
    daygroup_time((time_t)n->created, t, sizeof(t));
    ui_label(row, &font_ui_28, unread ? COL_TEXT : COL_TEXT_DIM, t);
    if (n->category != CAT_NONE) {
        ui_label(row, &font_ui_28, COL_TEXT_FAINT, "\xC2\xB7");
        ui_label(row, &font_ui_28, note_category_color(n->category), note_category_label(n->category));
    }

    /* Zeile 2: Textvorschau (2 Zeilen) oder Wartehinweis */
    char buf[64];
    lv_obj_t *txt;
    if (n->status != NOTE_DONE || !n->text) {
        pending_text(n, buf, sizeof(buf));
        txt = ui_label(card, &font_ui_28, COL_TEXT_DIM, n->status != NOTE_DONE ? buf : "(kein Text)");
    } else {
        txt = ui_label(card, &font_ui_34, COL_TEXT, n->text);
        lv_obj_set_height(txt, 2 * font_ui_34.line_height);
    }
    lv_obj_set_width(txt, lv_pct(100));
    lv_label_set_long_mode(txt, LV_LABEL_LONG_MODE_DOTS);
}

void ui_list_rebuild(void)
{
    lv_obj_clean(s_list_box);
    settings_t *st = settings_get();
    int filter = st->show_both ? -1 : st->active_profile;
    time_t now = time(NULL);
    int32_t last_day = INT32_MIN;
    int shown = 0, hidden = 0;

    notes_lock();
    for (size_t i = 0; i < notes_count(); i++) {
        note_t *n = notes_at(i);
        if (!note_visible(n, filter)) continue;
        if (shown >= LIST_MAX_CARDS) { hidden++; continue; }
        int32_t day = daygroup_day_number((time_t)n->created);
        if (day != last_day) {
            char lbl[48];
            daygroup_label((time_t)n->created, now, lbl, sizeof(lbl));
            lv_obj_t *h = ui_label(s_list_box, &font_ui_28, g_pal.accent, lbl);
            lv_obj_set_style_pad_top(h, last_day == INT32_MIN ? 0 : 10, 0);
            last_day = day;
        }
        add_card(s_list_box, n, filter < 0);
        shown++;
    }
    notes_unlock();

    if (shown == 0) {
        lv_obj_t *l = ui_label(s_list_box, &font_ui_34, COL_TEXT_DIM,
                               "Noch keine Notizen.\n\nRechte Taste halten und sprechen.");
        lv_obj_set_width(l, lv_pct(100));
        lv_label_set_long_mode(l, LV_LABEL_LONG_MODE_WRAP);
        lv_obj_set_style_text_align(l, LV_TEXT_ALIGN_CENTER, 0);
        lv_obj_set_style_pad_top(l, 40, 0);
    } else if (hidden) {
        char b[64];
        snprintf(b, sizeof(b), "%d ältere Notizen in der App", hidden);
        lv_obj_t *l = ui_label(s_list_box, &font_ui_28, COL_TEXT_FAINT, b);
        lv_obj_set_style_pad_ver(l, 12, 0);
    }
    lv_obj_scroll_to_y(s_list_box, 0, LV_ANIM_OFF);
}

lv_obj_t *ui_list_screen_create(void)
{
    s_list_scr = lv_obj_create(NULL);
    lv_obj_add_style(s_list_scr, &g_st_screen, 0);
    lv_obj_set_scrollable(s_list_scr, false);

    s_list_box = lv_obj_create(s_list_scr);
    lv_obj_remove_style_all(s_list_box);
    lv_obj_set_pos(s_list_box, 0, STATUSBAR_H);
    lv_obj_set_size(s_list_box, UI_W, UI_H - STATUSBAR_H - BOTTOMBAR_H);
    lv_obj_set_style_pad_hor(s_list_box, PAD, 0);
    lv_obj_set_style_pad_ver(s_list_box, 8, 0);
    lv_obj_set_style_pad_row(s_list_box, 10, 0);
    lv_obj_set_flex_flow(s_list_box, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_scroll_dir(s_list_box, LV_DIR_VER);
    lv_obj_set_scrollbar_mode(s_list_box, LV_SCROLLBAR_MODE_ACTIVE);

    /* Untere Leiste: Abgleichen + Menü */
    lv_obj_t *bar = ui_plain(s_list_scr);
    lv_obj_set_size(bar, UI_W, BOTTOMBAR_H);
    lv_obj_align(bar, LV_ALIGN_BOTTOM_MID, 0, 0);
    lv_obj_set_style_pad_hor(bar, PAD, 0);
    lv_obj_set_style_pad_bottom(bar, 10, 0);
    lv_obj_set_flex_flow(bar, LV_FLEX_FLOW_ROW);
    lv_obj_set_flex_align(bar, LV_FLEX_ALIGN_SPACE_BETWEEN, LV_FLEX_ALIGN_END, LV_FLEX_ALIGN_END);
    lv_obj_t *b = ui_button(bar, "\xE2\x9F\xB3 Abgleichen", &font_ui_28, on_sync, NULL);
    lv_obj_add_style(b, &g_st_accent_border, 0);
    lv_obj_set_style_border_width(b, 3, 0);
    lv_obj_set_height(b, 60);
    b = ui_button(bar, "Men\xC3\xBC", &font_ui_28, on_menu, NULL);
    lv_obj_set_height(b, 60);
    return s_list_scr;
}

/* ---------- Vollansicht ---------- */

static char s_detail_id[NOTE_ID_LEN];

static void on_back(lv_event_t *e) { app_post(EV_UI_BACK, 0); }
static void on_move(lv_event_t *e) { app_post_id(EV_UI_MOVE_NOTE, s_detail_id); }

/* Löschen mit Bestätigung durch zweites Tippen: 1. Tippen -> rot "Wirklich löschen?",
 * 2. Tippen innerhalb von 4 s -> löschen, sonst zurück zum Ausgangszustand. */
#define DELETE_CONFIRM_MS 4000
static lv_obj_t *s_del_btn;
static lv_timer_t *s_del_timer;

static void del_disarm(void)
{
    if (s_del_timer) { lv_timer_delete(s_del_timer); s_del_timer = NULL; }
    if (!s_del_btn) return;
    lv_obj_set_style_bg_color(s_del_btn, lv_color_hex(COL_CARD), 0);
    lv_label_set_text(lv_obj_get_child(s_del_btn, 0), "Aufnahme l\xC3\xB6schen");
}

static void del_timeout(lv_timer_t *t) { s_del_timer = NULL; del_disarm(); }

static void on_delete(lv_event_t *e)
{
    if (s_del_timer) {                    /* zweites Tippen: bestätigt */
        lv_timer_delete(s_del_timer);
        s_del_timer = NULL;
        app_post_id(EV_UI_DELETE_NOTE, s_detail_id);
        return;
    }
    lv_obj_set_style_bg_color(s_del_btn, lv_color_hex(REC_RED), 0);
    lv_label_set_text(lv_obj_get_child(s_del_btn, 0), "Wirklich l\xC3\xB6schen? Nochmal tippen");
    s_del_timer = lv_timer_create(del_timeout, DELETE_CONFIRM_MS, NULL);
    lv_timer_set_repeat_count(s_del_timer, 1);
}

void ui_detail_build(const char *note_id)
{
    if (s_del_timer) { lv_timer_delete(s_del_timer); s_del_timer = NULL; }
    s_del_btn = NULL;
    lv_obj_clean(s_detail_box);
    strlcpy(s_detail_id, note_id, sizeof(s_detail_id));

    /* Kopfzeile: ← Datum · Uhrzeit */
    lv_obj_t *head = ui_plain(s_detail_box);
    lv_obj_set_width(head, lv_pct(100));
    lv_obj_set_flex_flow(head, LV_FLEX_FLOW_ROW);
    lv_obj_set_flex_align(head, LV_FLEX_ALIGN_START, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    lv_obj_set_style_pad_column(head, 14, 0);
    lv_obj_t *back = ui_button(head, "\xE2\x86\x90", &font_ui_40_semi, on_back, NULL);
    lv_obj_set_size(back, 72, 60);
    lv_obj_set_ext_click_area(back, 10);

    notes_lock();
    note_t *n = notes_find(note_id);
    if (!n) {
        notes_unlock();
        ui_label(head, &font_ui_28, COL_TEXT_DIM, "Notiz nicht gefunden");
        return;
    }
    char date[32], t[16], buf[192];
    daygroup_short_date((time_t)n->created, date, sizeof(date));
    daygroup_time((time_t)n->created, t, sizeof(t));
    snprintf(buf, sizeof(buf), "%s \xC2\xB7 %s", date, t);
    ui_label(head, &font_ui_28, COL_TEXT_DIM, buf);

    if (settings_get()->show_both) {
        const profile_t *p = settings_profile(n->profile);
        snprintf(buf, sizeof(buf), "\xE2\x97\x8F %s", p ? p->name : "?");
        ui_label(s_detail_box, &font_ui_28, ui_profile_rgb(n->profile), buf);
    }
    if (n->category != CAT_NONE) {
        ui_label(s_detail_box, &font_ui_40_semi, note_category_color(n->category), note_category_label(n->category));
    }

    lv_obj_t *body;
    if (n->status == NOTE_TRANSFERRED && !n->text) {
        char d[16];
        daygroup_duration(n->duration_ms, d, sizeof(d));
        snprintf(buf, sizeof(buf), "\xE2\x9C\x93 Aufnahme (%s min) ist auf dem Handy.\n\nDer Text erscheint, sobald das Handy ihn zur\xC3\xBC" "ckschickt.", d);
        body = ui_label(s_detail_box, &font_ui_34, COL_TEXT_DIM, buf);
    } else if (n->status == NOTE_PENDING || !n->text) {
        char d[16];
        daygroup_duration(n->duration_ms, d, sizeof(d));
        snprintf(buf, sizeof(buf), "\xE2\x8F\xB3 Wartet auf Abgleich.\nAufnahme %s min.\n\nDer Text erscheint nach dem Abgleich mit dem Handy.", d);
        body = ui_label(s_detail_box, &font_ui_34, COL_TEXT_DIM, buf);
    } else {
        body = ui_label(s_detail_box, &font_ui_34, COL_TEXT, n->text);
    }
    lv_obj_set_width(body, lv_pct(100));
    lv_label_set_long_mode(body, LV_LABEL_LONG_MODE_WRAP);

    /* Ins andere Profil verschieben – nur solange noch nicht abgeglichen */
    if (note_can_move(n)) {
        const settings_t *st = settings_get();
        const profile_t *other = profile_other(st->profiles, st->profile_count, n->profile);
        if (other) {
            snprintf(buf, sizeof(buf), "Nach \xE2\x80\x9E%s\xE2\x80\x9C verschieben", other->name);
            lv_obj_t *b = ui_button(s_detail_box, buf, &font_ui_28, on_move, NULL);
            lv_obj_set_width(b, lv_pct(100));
            lv_obj_set_height(b, 64);
            lv_obj_set_style_border_width(b, 3, 0);
            lv_obj_set_style_border_color(b, lv_color_hex(theme_hsv_to_rgb(other->color)), 0);
            lv_obj_set_style_margin_top(b, 16, 0);
        }
    }

    /* Löschen – nur auf dem Rekorder; eine abgeglichene Kopie auf dem Handy bleibt */
    s_del_btn = ui_button(s_detail_box, "Aufnahme l\xC3\xB6schen", &font_ui_28, on_delete, NULL);
    lv_obj_set_width(s_del_btn, lv_pct(100));
    lv_obj_set_height(s_del_btn, 64);
    lv_obj_set_style_border_width(s_del_btn, 3, 0);
    lv_obj_set_style_border_color(s_del_btn, lv_color_hex(REC_RED), 0);
    lv_obj_set_style_margin_top(s_del_btn, 16, 0);
    notes_unlock();
    lv_obj_scroll_to_y(s_detail_box, 0, LV_ANIM_OFF);
}

lv_obj_t *ui_detail_screen_create(void)
{
    s_detail_scr = lv_obj_create(NULL);
    lv_obj_add_style(s_detail_scr, &g_st_screen, 0);
    lv_obj_set_scrollable(s_detail_scr, false);

    s_detail_box = lv_obj_create(s_detail_scr);
    lv_obj_remove_style_all(s_detail_box);
    lv_obj_set_pos(s_detail_box, 0, STATUSBAR_H);
    lv_obj_set_size(s_detail_box, UI_W, UI_H - STATUSBAR_H);
    lv_obj_set_style_pad_hor(s_detail_box, PAD, 0);
    lv_obj_set_style_pad_top(s_detail_box, 4, 0);
    lv_obj_set_style_pad_bottom(s_detail_box, 24, 0);
    lv_obj_set_style_pad_row(s_detail_box, 12, 0);
    lv_obj_set_flex_flow(s_detail_box, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_scroll_dir(s_detail_box, LV_DIR_VER);
    lv_obj_set_scrollbar_mode(s_detail_box, LV_SCROLLBAR_MODE_ACTIVE);
    return s_detail_scr;
}

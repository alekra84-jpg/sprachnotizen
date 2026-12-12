/* Notizenliste (Tagesbaum, neueste oben) und Vollansicht einer Notiz */
#include <stdint.h>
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

static void page_title(lv_obj_t *box, bool cats);

/* Nach einem Wischen kein Antippen auslösen (LVGL meldet CLICKED auch nach einer Geste) */
static bool swiped(void)
{
    lv_indev_t *in = lv_indev_active();
    return in && lv_indev_get_gesture_dir(in) != LV_DIR_NONE;
}

static void on_gesture(lv_event_t *e)
{
    lv_dir_t d = lv_indev_get_gesture_dir(lv_indev_active());
    if (d == LV_DIR_LEFT) app_post(EV_UI_SWIPE, 1);
    else if (d == LV_DIR_RIGHT) app_post(EV_UI_SWIPE, -1);
}

static void on_card(lv_event_t *e)
{
    if (swiped()) return;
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

/* ---------- Tagesbaum ----------
 * Tag -> Kategorie -> Notizen (0.7.2). Jeder Tag und jede Kategorie darin ist ein Knoten,
 * Antippen klappt auf/zu. Tag: „+ Gestern · 08.12.   12“, darunter eingerückt „+ Hani   3“.
 * Der neueste Tag öffnet sich von selbst (auch nach Mitternacht mit der ersten neuen Notiz),
 * sonst bleibt der Zustand, wie der Nutzer ihn gesetzt hat (bis zum Neustart).
 */
#define DAYS_MAX 64
#define DAYS_OPEN_MAX 16

typedef struct {
    int32_t day;
    size_t  first;          /* Index der ersten (neuesten) Notiz des Tages */
    int     count, unread, waiting;
} day_group_t;

static int32_t s_open[DAYS_OPEN_MAX];
static int     s_open_n;
/* Offene Kategorien als Schlüssel Tag * 16 + Kategorie */
#define CATS_OPEN_MAX 32
static int32_t s_cat_open[CATS_OPEN_MAX];
static int     s_cat_open_n;
/* Reihenfolge der Kategorien innerhalb eines Tages; CAT_NONE = noch nicht umgewandelt */
static const note_category_t CAT_ORDER[] = { CAT_WICHTIG, CAT_HANI, CAT_TERMIN, CAT_AUFGABE, CAT_ERINNERUNG, CAT_EINKAUF,
                                             CAT_IDEE, CAT_NOTIZ, CAT_SONSTIGES, CAT_NONE };

static int32_t cat_key(int32_t day, note_category_t c) { return day * 16 + (int32_t)c; }

static bool cat_is_open(int32_t key)
{
    for (int i = 0; i < s_cat_open_n; i++) if (s_cat_open[i] == key) return true;
    return false;
}

static void cat_toggle(int32_t key)
{
    for (int i = 0; i < s_cat_open_n; i++) {
        if (s_cat_open[i] != key) continue;
        s_cat_open[i] = s_cat_open[--s_cat_open_n];
        return;
    }
    if (s_cat_open_n == CATS_OPEN_MAX) memmove(s_cat_open, s_cat_open + 1, sizeof(s_cat_open[0]) * --s_cat_open_n);
    s_cat_open[s_cat_open_n++] = key;
}
static int32_t s_auto_day = INT32_MIN;   /* zuletzt automatisch geöffneter (neuester) Tag */
static bool    s_keep_scroll;

static bool day_is_open(int32_t day)
{
    for (int i = 0; i < s_open_n; i++) if (s_open[i] == day) return true;
    return false;
}

static void day_set_open(int32_t day, bool open)
{
    for (int i = 0; i < s_open_n; i++) {
        if (s_open[i] != day) continue;
        if (!open) s_open[i] = s_open[--s_open_n];
        return;
    }
    if (!open) return;
    if (s_open_n == DAYS_OPEN_MAX) memmove(s_open, s_open + 1, sizeof(s_open[0]) * --s_open_n);   /* ältesten Eintrag vergessen */
    s_open[s_open_n++] = day;
}

static void on_day(lv_event_t *e)
{
    if (swiped()) return;
    /* Nicht hier neu aufbauen (löscht das Objekt, das gerade das Ereignis bearbeitet) */
    app_post(EV_UI_TOGGLE_DAY, (int32_t)(intptr_t)lv_event_get_user_data(e));
}

/* Ereignis-Argument: Tag >= 0, Kategorie als -(Tag * 16 + Kategorie) - 1 */
static void on_cat(lv_event_t *e)
{
    if (swiped()) return;
    app_post(EV_UI_TOGGLE_DAY, -(int32_t)(intptr_t)lv_event_get_user_data(e) - 1);
}

void ui_list_toggle_day(int32_t day)
{
    if (day < 0) cat_toggle(-day - 1);
    else day_set_open(day, !day_is_open(day));
    s_keep_scroll = true;
    ui_list_rebuild();
}

static void add_day_header(lv_obj_t *parent, const day_group_t *g, time_t created, time_t now, bool open, bool first)
{
    lv_obj_t *row = lv_obj_create(parent);
    lv_obj_remove_style_all(row);
    lv_obj_set_size(row, lv_pct(100), 56);
    lv_obj_set_flex_flow(row, LV_FLEX_FLOW_ROW);
    lv_obj_set_flex_align(row, LV_FLEX_ALIGN_START, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    lv_obj_set_style_pad_column(row, 12, 0);
    lv_obj_set_style_pad_hor(row, 6, 0);
    lv_obj_set_style_radius(row, 12, 0);
    lv_obj_set_style_bg_color(row, lv_color_hex(COL_CARD_PRESSED), LV_STATE_PRESSED);
    lv_obj_set_style_bg_opa(row, LV_OPA_COVER, LV_STATE_PRESSED);
    lv_obj_set_style_margin_top(row, first ? 0 : 6, 0);
    lv_obj_set_scrollable(row, false);
    lv_obj_add_event_cb(row, on_day, LV_EVENT_CLICKED, (void *)(intptr_t)g->day);

    /* + zu / – auf (die Schrift enthält keine Pfeildreiecke) */
    lv_obj_t *sign = ui_label(row, &font_ui_40_semi, g_pal.accent, open ? "\xE2\x80\x93" : "+");
    lv_obj_set_width(sign, 30);
    lv_obj_set_style_text_align(sign, LV_TEXT_ALIGN_CENTER, 0);

    char lbl[48];
    daygroup_label(created, now, lbl, sizeof(lbl));
    lv_obj_t *t = ui_label(row, &font_ui_28, g_pal.accent, lbl);
    lv_obj_set_flex_grow(t, 1);
    lv_label_set_long_mode(t, LV_LABEL_LONG_MODE_DOTS);

    /* rechts: ⏳ wartend · ● ungelesen · Anzahl */
    char b[16];
    if (g->waiting) {
        snprintf(b, sizeof(b), "\xE2\x8F\xB3%d", g->waiting);
        ui_label(row, &font_ui_28, COL_TEXT_DIM, b);
    }
    if (g->unread) {
        snprintf(b, sizeof(b), "\xE2\x97\x8F%d", g->unread);
        ui_label(row, &font_ui_28, g_pal.accent, b);
    }
    snprintf(b, sizeof(b), "%d", g->count);
    ui_label(row, &font_ui_28, COL_TEXT_DIM, b);
}

static void add_cat_header(lv_obj_t *parent, int32_t key, note_category_t c, bool open,
                           int count, int unread, int waiting)
{
    lv_obj_t *row = lv_obj_create(parent);
    lv_obj_remove_style_all(row);
    lv_obj_set_size(row, lv_pct(100), 50);
    lv_obj_set_flex_flow(row, LV_FLEX_FLOW_ROW);
    lv_obj_set_flex_align(row, LV_FLEX_ALIGN_START, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    lv_obj_set_style_pad_column(row, 12, 0);
    lv_obj_set_style_pad_left(row, 34, 0);          /* eingerückt unter dem Tag */
    lv_obj_set_style_pad_right(row, 6, 0);
    lv_obj_set_style_radius(row, 12, 0);
    lv_obj_set_style_bg_color(row, lv_color_hex(COL_CARD_PRESSED), LV_STATE_PRESSED);
    lv_obj_set_style_bg_opa(row, LV_OPA_COVER, LV_STATE_PRESSED);
    lv_obj_set_scrollable(row, false);
    lv_obj_add_event_cb(row, on_cat, LV_EVENT_CLICKED, (void *)(intptr_t)key);

    uint32_t col = c == CAT_NONE ? COL_TEXT_DIM : note_category_color(c);
    lv_obj_t *sign = ui_label(row, &font_ui_34, col, open ? "\xE2\x80\x93" : "+");
    lv_obj_set_width(sign, 26);
    lv_obj_set_style_text_align(sign, LV_TEXT_ALIGN_CENTER, 0);
    lv_obj_t *t = ui_label(row, &font_ui_28, col, c == CAT_NONE ? "Wird umgewandelt" : note_category_label(c));
    lv_obj_set_flex_grow(t, 1);
    lv_label_set_long_mode(t, LV_LABEL_LONG_MODE_DOTS);

    char b[16];
    if (waiting && c != CAT_NONE) {
        snprintf(b, sizeof(b), "\xE2\x8F\xB3%d", waiting);
        ui_label(row, &font_ui_28, COL_TEXT_DIM, b);
    }
    if (unread) {
        snprintf(b, sizeof(b), "\xE2\x97\x8F%d", unread);
        ui_label(row, &font_ui_28, g_pal.accent, b);
    }
    snprintf(b, sizeof(b), "%d", count);
    ui_label(row, &font_ui_28, COL_TEXT_DIM, b);
}

void ui_list_rebuild(void)
{
    int32_t scroll = s_keep_scroll ? lv_obj_get_scroll_y(s_list_box) : 0;
    bool keep = s_keep_scroll;
    s_keep_scroll = false;
    lv_obj_clean(s_list_box);
    page_title(s_list_box, false);
    settings_t *st = settings_get();
    int filter = st->show_both ? -1 : st->active_profile;
    time_t now = time(NULL);

    static day_group_t groups[DAYS_MAX];   /* nur aus der LVGL-/app-Aufgabe benutzt */
    int ng = 0, older = 0, shown = 0, hidden = 0;

    notes_lock();
    /* 1. Durchgang: Tage zählen (Liste ist neueste zuerst sortiert) */
    for (size_t i = 0; i < notes_count(); i++) {
        note_t *n = notes_at(i);
        if (!note_visible(n, filter)) continue;
        int32_t day = daygroup_day_number((time_t)n->created);
        if (!ng || groups[ng - 1].day != day) {
            if (ng == DAYS_MAX) { older++; continue; }
            groups[ng++] = (day_group_t){ .day = day, .first = i };
        }
        day_group_t *g = &groups[ng - 1];
        if (g->day != day) { older++; continue; }
        g->count++;
        if (n->status == NOTE_DONE && !n->read) g->unread++;
        if (n->status != NOTE_DONE) g->waiting++;
    }
    /* Neuester Tag öffnet sich von selbst, sobald er neu ist */
    if (ng && groups[0].day != s_auto_day) {
        s_auto_day = groups[0].day;
        day_set_open(s_auto_day, true);
    }

    /* 2. Durchgang: Kopfzeilen und Karten der offenen Tage */
    for (int k = 0; k < ng; k++) {
        day_group_t *g = &groups[k];
        bool open = day_is_open(g->day);
        add_day_header(s_list_box, g, (time_t)notes_at(g->first)->created, now, open, k == 0);
        if (!open) continue;
        /* Kategorien des Tages zählen */
        int cnt[CAT_COUNT] = {0}, unr[CAT_COUNT] = {0}, wait[CAT_COUNT] = {0};
        size_t last = g->first;
        for (size_t i = g->first; i < notes_count(); i++) {
            note_t *n = notes_at(i);
            if (!note_visible(n, filter)) continue;
            if (daygroup_day_number((time_t)n->created) != g->day) break;
            note_category_t c = (unsigned)n->category < CAT_COUNT ? n->category : CAT_SONSTIGES;
            cnt[c]++;
            if (n->status == NOTE_DONE && !n->read) unr[c]++;
            if (n->status != NOTE_DONE) wait[c]++;
            last = i;
        }
        for (size_t o = 0; o < sizeof(CAT_ORDER) / sizeof(CAT_ORDER[0]); o++) {
            note_category_t c = CAT_ORDER[o];
            if (!cnt[c]) continue;
            int32_t key = cat_key(g->day, c);
            bool copen = cat_is_open(key);
            add_cat_header(s_list_box, key, c, copen, cnt[c], unr[c], wait[c]);
            if (!copen) continue;
            for (size_t i = g->first; i <= last; i++) {
                note_t *n = notes_at(i);
                if (!note_visible(n, filter)) continue;
                note_category_t nc = (unsigned)n->category < CAT_COUNT ? n->category : CAT_SONSTIGES;
                if (nc != c) continue;
                if (shown >= LIST_MAX_CARDS) { hidden++; continue; }
                add_card(s_list_box, n, filter < 0);
                shown++;
            }
        }
    }
    notes_unlock();

    if (ng == 0) {
        lv_obj_t *l = ui_label(s_list_box, &font_ui_34, COL_TEXT_DIM,
                               "Noch keine Notizen.\n\nRechte Taste halten und sprechen.");
        lv_obj_set_width(l, lv_pct(100));
        lv_label_set_long_mode(l, LV_LABEL_LONG_MODE_WRAP);
        lv_obj_set_style_text_align(l, LV_TEXT_ALIGN_CENTER, 0);
        lv_obj_set_style_pad_top(l, 40, 0);
    } else if (hidden || older) {
        char b[64];
        snprintf(b, sizeof(b), "%d weitere Notizen in der App", hidden + older);
        lv_obj_t *l = ui_label(s_list_box, &font_ui_28, COL_TEXT_FAINT, b);
        lv_obj_set_style_pad_ver(l, 12, 0);
    }
    lv_obj_update_layout(s_list_box);
    lv_obj_scroll_to_y(s_list_box, keep ? scroll : 0, LV_ANIM_OFF);
}

/* Seite mit Liste und unterer Leiste (Abgleichen + Menü); Wischen links/rechts wechselt die Seite */
static lv_obj_t *page_create(lv_obj_t **box_out)
{
    lv_obj_t *scr = lv_obj_create(NULL);
    lv_obj_add_style(scr, &g_st_screen, 0);
    lv_obj_set_scrollable(scr, false);
    lv_obj_remove_flag(scr, LV_OBJ_FLAG_GESTURE_BUBBLE);   /* Geste endet hier */
    lv_obj_add_event_cb(scr, on_gesture, LV_EVENT_GESTURE, NULL);

    lv_obj_t *box = lv_obj_create(scr);
    lv_obj_remove_style_all(box);
    lv_obj_set_pos(box, 0, STATUSBAR_H);
    lv_obj_set_size(box, UI_W, UI_H - STATUSBAR_H - BOTTOMBAR_H);
    lv_obj_set_style_pad_hor(box, PAD, 0);
    lv_obj_set_style_pad_ver(box, 8, 0);
    lv_obj_set_style_pad_row(box, 10, 0);
    lv_obj_set_flex_flow(box, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_scroll_dir(box, LV_DIR_VER);
    lv_obj_set_scrollbar_mode(box, LV_SCROLLBAR_MODE_ACTIVE);
    *box_out = box;

    lv_obj_t *bar = ui_plain(scr);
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
    return scr;
}

/* Seitenanzeige oben: „Tage ● ● Kategorien“, die aktive Seite in Akzentfarbe (Schrift hat kein ○) */
static void page_title(lv_obj_t *box, bool cats)
{
    lv_obj_t *row = ui_plain(box);
    lv_obj_set_width(row, lv_pct(100));
    lv_obj_set_flex_flow(row, LV_FLEX_FLOW_ROW);
    lv_obj_set_flex_align(row, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    lv_obj_set_style_pad_column(row, 10, 0);
    ui_label(row, &font_ui_28, cats ? COL_TEXT_FAINT : g_pal.accent, "Tage");
    ui_label(row, &font_ui_28, cats ? COL_TEXT_FAINT : g_pal.accent, "\xE2\x97\x8F");
    ui_label(row, &font_ui_28, cats ? g_pal.accent : COL_TEXT_FAINT, "\xE2\x97\x8F");
    ui_label(row, &font_ui_28, cats ? g_pal.accent : COL_TEXT_FAINT, "Kategorien");
}

lv_obj_t *ui_list_screen_create(void)
{
    s_list_scr = page_create(&s_list_box);
    return s_list_scr;
}

/* ---------- Seite „Kategorien“ ----------
 * Nur eine Erinnerung, welche Schlüsselwörter es im aktiven Profil gibt: die Namen in ihrer Farbe.
 * Arbeit: Wichtig, Termin, Aufgabe, Idee (ohne Schlüsselwort -> Aufgabe); privat: alle.
 */
static lv_obj_t *s_cats_scr, *s_cats_box;

static const note_category_t WORK_CATS[]    = { CAT_WICHTIG, CAT_TERMIN, CAT_AUFGABE, CAT_IDEE };
static const note_category_t PRIVATE_CATS[] = { CAT_WICHTIG, CAT_HANI, CAT_TERMIN, CAT_AUFGABE, CAT_ERINNERUNG,
                                                CAT_EINKAUF, CAT_IDEE, CAT_NOTIZ };

lv_obj_t *ui_cats_screen_create(void)
{
    s_cats_scr = page_create(&s_cats_box);
    return s_cats_scr;
}

void ui_cats_rebuild(void)
{
    lv_obj_clean(s_cats_box);
    page_title(s_cats_box, true);
    const profile_t *prof = settings_active_profile();
    bool work = prof && prof->type == PROFILE_WORK;
    const note_category_t *cats = work ? WORK_CATS : PRIVATE_CATS;
    size_t n = work ? sizeof(WORK_CATS) / sizeof(WORK_CATS[0]) : sizeof(PRIVATE_CATS) / sizeof(PRIVATE_CATS[0]);
    for (size_t i = 0; i < n; i++) {
        lv_obj_t *l = ui_label(s_cats_box, &font_ui_40_semi, note_category_color(cats[i]), note_category_label(cats[i]));
        lv_obj_set_width(l, lv_pct(100));
        lv_obj_set_style_text_align(l, LV_TEXT_ALIGN_CENTER, 0);
    }
    lv_obj_t *h = ui_label(s_cats_box, &font_ui_28, COL_TEXT_FAINT,
                           work ? "Ohne Stichwort: Aufgabe" : "Ohne Stichwort: Sonstiges");
    lv_obj_set_width(h, lv_pct(100));
    lv_obj_set_style_text_align(h, LV_TEXT_ALIGN_CENTER, 0);
    lv_obj_set_style_pad_top(h, 10, 0);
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

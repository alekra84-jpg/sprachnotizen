/* Grundgerüst: Stile, Farbschema, Statusleiste, Hinweise, Bildschirmwechsel */
#include <stdio.h>
#include <string.h>
#include <time.h>
#include "esp_lv_adapter.h"
#include "ui_priv.h"
#include "app.h"
#include "settings.h"
#include "notes_store.h"
#include "axp2101.h"
#include "core/daygroup.h"

lv_style_t g_st_accent_bg, g_st_accent_text, g_st_accent_border, g_st_screen, g_st_card, g_st_btn;
theme_palette_t g_pal;

static ui_screen_t s_current = UI_LIST;
static lv_obj_t *s_scr_cats;
static lv_obj_t *s_scr_list, *s_scr_detail, *s_scr_menu, *s_scr_picker, *s_scr_rec, *s_scr_clock;
static lv_obj_t *s_bar, *s_bar_profile, *s_bar_profile_lbl, *s_bar_time, *s_bar_right;
static lv_obj_t *s_toast;
static lv_timer_t *s_toast_timer;

/* ACHTUNG: bsp_display_lock() im Waveshare-BSP 2.0.1 liefert bei Erfolg false (esp_err_t als bool).
 * Deshalb direkt den Adapter verwenden. */
bool ui_lock(int32_t timeout_ms) { return esp_lv_adapter_lock(timeout_ms) == ESP_OK; }
void ui_unlock(void) { esp_lv_adapter_unlock(); }

ui_screen_t ui_current(void) { return s_current; }

uint32_t ui_profile_rgb(uint8_t profile_id)
{
    const profile_t *p = settings_profile(profile_id);
    if (!p) return COL_TEXT_DIM;
    return p->type == PROFILE_WORK ? 0xFFFFFFu : theme_hsv_to_rgb(p->color);
}

/* ---------- Bausteine ---------- */

lv_obj_t *ui_plain(lv_obj_t *parent)
{
    lv_obj_t *o = lv_obj_create(parent);
    lv_obj_remove_style_all(o);
    lv_obj_set_size(o, LV_SIZE_CONTENT, LV_SIZE_CONTENT);
    return o;
}

lv_obj_t *ui_label(lv_obj_t *parent, const lv_font_t *font, uint32_t color, const char *text)
{
    lv_obj_t *l = lv_label_create(parent);
    lv_obj_set_style_text_font(l, font, 0);
    lv_obj_set_style_text_color(l, lv_color_hex(color), 0);
    lv_label_set_text(l, text ? text : "");
    return l;
}

lv_obj_t *ui_button(lv_obj_t *parent, const char *text, const lv_font_t *font, lv_event_cb_t cb, void *user)
{
    lv_obj_t *b = lv_button_create(parent);
    lv_obj_remove_style_all(b);
    lv_obj_add_style(b, &g_st_btn, 0);
    lv_obj_set_style_bg_color(b, lv_color_hex(COL_CARD_PRESSED), LV_STATE_PRESSED);
    if (cb) lv_obj_add_event_cb(b, cb, LV_EVENT_CLICKED, user);
    lv_obj_t *l = ui_label(b, font, COL_TEXT, text);
    lv_obj_center(l);
    return b;
}

/* ---------- Farbschema ---------- */

static void styles_init(void)
{
    lv_style_init(&g_st_screen);
    lv_style_set_bg_color(&g_st_screen, lv_color_black());
    lv_style_set_bg_opa(&g_st_screen, LV_OPA_COVER);
    lv_style_set_text_color(&g_st_screen, lv_color_hex(COL_TEXT));
    lv_style_set_text_font(&g_st_screen, &font_ui_34);

    lv_style_init(&g_st_card);
    lv_style_set_bg_color(&g_st_card, lv_color_hex(COL_CARD));
    lv_style_set_bg_opa(&g_st_card, LV_OPA_COVER);
    lv_style_set_radius(&g_st_card, 20);
    lv_style_set_pad_all(&g_st_card, 14);
    lv_style_set_pad_left(&g_st_card, 18);
    lv_style_set_pad_row(&g_st_card, 4);
    lv_style_set_border_width(&g_st_card, 0);

    lv_style_init(&g_st_btn);
    lv_style_set_bg_color(&g_st_btn, lv_color_hex(0x1E1E1E));
    lv_style_set_bg_opa(&g_st_btn, LV_OPA_COVER);
    lv_style_set_radius(&g_st_btn, 18);
    lv_style_set_pad_hor(&g_st_btn, 18);
    lv_style_set_pad_ver(&g_st_btn, 10);

    lv_style_init(&g_st_accent_bg);
    lv_style_init(&g_st_accent_text);
    lv_style_init(&g_st_accent_border);
}

void ui_profile_palette(const profile_t *p, theme_palette_t *out)
{
    if (p && p->type == PROFILE_WORK) theme_palette_from_hsv(theme_rgb_to_hsv(0xFFFFFFu), out);
    else theme_palette_from_hsv(p ? p->color : theme_rgb_to_hsv(THEME_PRIVATE_RGB), out);
}

void ui_apply_theme(void)
{
    ui_profile_palette(settings_active_profile(), &g_pal);
    lv_style_set_bg_color(&g_st_accent_bg, lv_color_hex(g_pal.accent));
    lv_style_set_bg_opa(&g_st_accent_bg, LV_OPA_COVER);
    lv_style_set_text_color(&g_st_accent_bg, lv_color_hex(g_pal.on_accent));
    lv_style_set_text_color(&g_st_accent_text, lv_color_hex(g_pal.accent));
    lv_style_set_border_color(&g_st_accent_border, lv_color_hex(g_pal.accent));
    lv_obj_report_style_change(&g_st_accent_bg);
    lv_obj_report_style_change(&g_st_accent_text);
    lv_obj_report_style_change(&g_st_accent_border);
    if (s_bar_profile_lbl) lv_obj_set_style_text_color(s_bar_profile_lbl, lv_color_hex(g_pal.on_accent), 0);
    ui_statusbar_update();
}

/* ---------- Statusleiste ---------- */

static void on_profile_tap(lv_event_t *e) { app_post(EV_UI_OPEN_PICKER, 0); }

static void statusbar_create(void)
{
    s_bar = lv_obj_create(lv_layer_top());
    lv_obj_remove_style_all(s_bar);
    lv_obj_set_size(s_bar, UI_W, STATUSBAR_H);
    lv_obj_set_style_bg_color(s_bar, lv_color_black(), 0);
    lv_obj_set_style_bg_opa(s_bar, LV_OPA_COVER, 0);
    lv_obj_set_style_pad_hor(s_bar, 12, 0);
    lv_obj_set_scrollable(s_bar, false);

    /* Profilfeld links: einziges Bedienelement zum Umschalten */
    s_bar_profile = lv_button_create(s_bar);
    lv_obj_remove_style_all(s_bar_profile);
    lv_obj_add_style(s_bar_profile, &g_st_accent_bg, 0);
    lv_obj_set_style_radius(s_bar_profile, 28, 0);
    lv_obj_set_style_pad_hor(s_bar_profile, 18, 0);
    lv_obj_set_size(s_bar_profile, LV_SIZE_CONTENT, 56);
    lv_obj_align(s_bar_profile, LV_ALIGN_LEFT_MID, 0, 0);
    lv_obj_add_event_cb(s_bar_profile, on_profile_tap, LV_EVENT_CLICKED, NULL);
    lv_obj_set_ext_click_area(s_bar_profile, 8);
    s_bar_profile_lbl = ui_label(s_bar_profile, &font_ui_28, 0xFFFFFF, "");
    lv_obj_center(s_bar_profile_lbl);

    s_bar_time = ui_label(s_bar, &font_ui_40_semi, COL_TEXT, "--:--");
    lv_obj_align(s_bar_time, LV_ALIGN_CENTER, 0, 0);

    s_bar_right = ui_label(s_bar, &font_ui_28, COL_TEXT_DIM, "");
    lv_obj_align(s_bar_right, LV_ALIGN_RIGHT_MID, 0, 0);
}

void ui_statusbar_update(void)
{
    if (!s_bar) return;
    const profile_t *p = settings_active_profile();
    lv_label_set_text(s_bar_profile_lbl, p->name);

    char buf[48];
    daygroup_time(time(NULL), buf, sizeof(buf));
    lv_label_set_text(s_bar_time, buf);

    axp2101_status_t ps = {0};
    axp2101_get_status(&ps);
    size_t pending = notes_pending_count(p->id);
    char bat[16];
    if (ps.percent >= 0) snprintf(bat, sizeof(bat), "%s%d%%", ps.charging ? "+" : "", ps.percent);
    else snprintf(bat, sizeof(bat), "USB");
    if (pending) snprintf(buf, sizeof(buf), "%s  \xE2\x8F\xB3%u", bat, (unsigned)pending);
    else snprintf(buf, sizeof(buf), "%s", bat);
    lv_label_set_text(s_bar_right, buf);
}

void ui_set_statusbar_visible(bool visible)
{
    if (s_bar) lv_obj_set_hidden(s_bar, !visible);
}

/* ---------- Hinweis (Toast) ---------- */

static void toast_hide(lv_timer_t *t)
{
    if (s_toast) lv_obj_set_hidden(s_toast, true);
    s_toast_timer = NULL;
}

void ui_toast(const char *text, uint32_t ms)
{
    if (!s_toast) {
        s_toast = lv_obj_create(lv_layer_top());
        lv_obj_remove_style_all(s_toast);
        lv_obj_set_style_bg_color(s_toast, lv_color_hex(0x2B2B2B), 0);
        lv_obj_set_style_bg_opa(s_toast, LV_OPA_COVER, 0);
        lv_obj_set_style_radius(s_toast, 24, 0);
        lv_obj_set_style_pad_all(s_toast, 16, 0);
        lv_obj_set_width(s_toast, UI_W - 2 * PAD);
        lv_obj_set_height(s_toast, LV_SIZE_CONTENT);
        lv_obj_align(s_toast, LV_ALIGN_BOTTOM_MID, 0, -(BOTTOMBAR_H + 8));
        lv_obj_t *l = ui_label(s_toast, &font_ui_28, COL_TEXT, "");
        lv_obj_set_width(l, lv_pct(100));
        lv_label_set_long_mode(l, LV_LABEL_LONG_MODE_WRAP);
        lv_obj_set_style_text_align(l, LV_TEXT_ALIGN_CENTER, 0);
    }
    lv_label_set_text(lv_obj_get_child(s_toast, 0), text);
    lv_obj_set_hidden(s_toast, false);
    lv_obj_move_foreground(s_toast);
    if (s_toast_timer) lv_timer_delete(s_toast_timer);
    s_toast_timer = lv_timer_create(toast_hide, ms, NULL);
    lv_timer_set_repeat_count(s_toast_timer, 1);
}

/* ---------- Bildschirmwechsel ---------- */

void ui_load(lv_obj_t *scr, ui_screen_t which)
{
    s_current = which;
    ui_set_statusbar_visible(which == UI_LIST || which == UI_CATS || which == UI_DETAIL || which == UI_MENU || which == UI_PAIRS);
    if (which == UI_REC || which == UI_CLOCK || which == UI_PICKER || which == UI_PAIR) toast_hide(NULL);
    if (lv_screen_active() != scr) lv_screen_load(scr);
}

void ui_show_list(void)   { ui_list_rebuild(); ui_load(s_scr_list, UI_LIST); ui_statusbar_update(); }
void ui_show_cats(void)   { ui_cats_rebuild(); ui_load(s_scr_cats, UI_CATS); ui_statusbar_update(); }
void ui_show_detail(const char *id) { ui_detail_build(id); ui_load(s_scr_detail, UI_DETAIL); }
void ui_show_menu(void)   { ui_menu_build(); ui_load(s_scr_menu, UI_MENU); }
void ui_show_picker(void) { ui_picker_build(); ui_load(s_scr_picker, UI_PICKER); }
void ui_show_rec(void)    { ui_rec_reset(); ui_load(s_scr_rec, UI_REC); }
void ui_show_clock(void)  { ui_clock_update(); ui_load(s_scr_clock, UI_CLOCK); }

void ui_init(void)
{
    styles_init();
    s_scr_list = ui_list_screen_create();
    s_scr_cats = ui_cats_screen_create();
    s_scr_detail = ui_detail_screen_create();
    s_scr_menu = ui_screens_create_menu();
    s_scr_picker = ui_screens_create_picker();
    s_scr_rec = ui_screens_create_rec();
    s_scr_clock = ui_screens_create_clock();
    statusbar_create();
    ui_apply_theme();
}

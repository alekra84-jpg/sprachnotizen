/*
 * PC-Simulator der Rekorder-Oberfläche: rendert die echten Bildschirme (ui/*.c) mit LVGL
 * in einen Speicherpuffer und speichert sie als PPM. Beispieldaten statt SD/NVS/PMU.
 *
 *   make -C firmware/test_host sim      -> firmware/test_host/sim/out/*.ppm (+ PNG via Python)
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "lvgl.h"
#include "ui/ui.h"
#include "app.h"
#include "settings.h"
#include "notes_store.h"
#include "axp2101.h"
#include "pairs.h"

/* ---------- Platzhalter für Firmware-Module ---------- */

static settings_t S;
settings_t *settings_get(void) { return &S; }
const profile_t *settings_profile(uint8_t id) { return profile_find(S.profiles, S.profile_count, id); }
const profile_t *settings_active_profile(void) { const profile_t *p = settings_profile(S.active_profile); return p ? p : &S.profiles[0]; }
esp_err_t settings_save(void) { return ESP_OK; }

static note_t N[16];
static note_t *NP[16];
static size_t NC;
void notes_lock(void) {}
void notes_unlock(void) {}
size_t notes_count(void) { return NC; }
note_t *notes_at(size_t i) { return i < NC ? NP[i] : NULL; }
note_t *notes_find(const char *id) { for (size_t i = 0; i < NC; i++) if (!strcmp(NP[i]->id, id)) return NP[i]; return NULL; }
size_t notes_pending_count(int p) { size_t c = 0; for (size_t i = 0; i < NC; i++) if (NP[i]->status == NOTE_PENDING && note_visible(NP[i], p)) c++; return c; }
size_t notes_unread_count(int p) { (void)p; return 0; }

esp_err_t axp2101_get_status(axp2101_status_t *st) { *st = (axp2101_status_t){ .battery_present = true, .percent = 87, .voltage_mv = 3990 }; return ESP_OK; }

void app_post(app_ev_type_t t, int32_t a) { (void)t; (void)a; }
void app_post2(app_ev_type_t t, int32_t a, int32_t b) { (void)t; (void)a; (void)b; }

static sync_pair_t PAIRS[2] = { { "dev-1", {0}, SYNC_TYPE_WORK, "Pixel 9 (Arbeit)" }, { "dev-2", {0}, SYNC_TYPE_PRIVATE, "Galaxy S26" } };
static int NPAIRS = 2;
int pairs_count(void) { return NPAIRS; }
bool pairs_at(int i, sync_pair_t *o) { if (i < 0 || i >= NPAIRS) return false; *o = PAIRS[i]; return true; }
void app_post_id(app_ev_type_t t, const char *id) { (void)t; (void)id; }

static void add(time_t created, int profile, note_status_t st, note_category_t cat, bool read, uint32_t ms, const char *text)
{
    note_t *n = &N[NC];
    memset(n, 0, sizeof(*n));
    n->created = created; n->profile = profile; n->status = st; n->category = cat; n->read = read; n->duration_ms = ms;
    n->text = text ? strdup(text) : NULL;
    snprintf(n->id, sizeof(n->id), "n%zu", NC);
    NP[NC] = n;
    NC++;
}

/* ---------- Anzeige in Speicher ---------- */

static uint32_t s_fb[480 * 480];
static uint32_t s_tick;
static uint32_t tick_cb(void) { return s_tick; }

static void flush_cb(lv_display_t *d, const lv_area_t *a, uint8_t *px)
{
    uint32_t *src = (uint32_t *)px;
    for (int y = a->y1; y <= a->y2; y++)
        for (int x = a->x1; x <= a->x2; x++) s_fb[y * 480 + x] = *src++;
    lv_display_flush_ready(d);
}

static void run(int ms) { for (int i = 0; i < ms / 10; i++) { s_tick += 10; lv_timer_handler(); } }

static void shot(const char *name)
{
    run(400);
    lv_refr_now(NULL);
    char path[128];
    snprintf(path, sizeof(path), "out/%s.ppm", name);
    FILE *f = fopen(path, "wb");
    fprintf(f, "P6 480 480 255\n");
    for (int i = 0; i < 480 * 480; i++) {
        uint32_t c = s_fb[i];
        fputc((c >> 16) & 0xFF, f); fputc((c >> 8) & 0xFF, f); fputc(c & 0xFF, f);
    }
    fclose(f);
    printf("%s\n", path);
}

int main(void)
{
    setenv("TZ", "CET-1CEST,M3.5.0,M10.5.0/3", 1);
    tzset();
    memset(&S, 0, sizeof(S));
    S.profile_count = profiles_defaults(S.profiles, PROFILE_MAX);
    S.active_profile = 1; S.beep = true; S.clock_on_motion = true; S.clock_secs = 8; S.motion_sens = MOTION_SENS_MID; S.auto_sync = true;

    time_t now = time(NULL);
    add(now - 600, 1, NOTE_PENDING, CAT_NONE, false, 23000, NULL);
    add(now - 3600, 1, NOTE_DONE, CAT_AUFGABE, false, 9000, "Spedition Müller anrufen wegen der Lieferung nach Göttingen, Rampe 4 ab 14 Uhr frei");
    add(now - 5400, 2, NOTE_PENDING, CAT_NONE, false, 12000, NULL);
    add(now - 7200, 1, NOTE_DONE, CAT_IDEE, true, 15000, "Palettenplätze im Außenlager nach Größe sortieren");
    add(now - 86400 - 3000, 1, NOTE_DONE, CAT_TERMIN, true, 7000, "Dienstag 9:30 Besprechung mit Frau Özdemir, Tourenplanung KW 49");
    add(now - 86400 - 9000, 2, NOTE_DONE, CAT_EINKAUF, false, 6000, "Milch, Brot, Äpfel, Kaffee");
    add(now - 3 * 86400, 1, NOTE_DONE, CAT_SONSTIGES, true, 4000, "Reifendruck am Stapler prüfen");

    lv_init();
    lv_tick_set_cb(tick_cb);
    lv_display_t *d = lv_display_create(480, 480);
    lv_display_set_color_format(d, LV_COLOR_FORMAT_XRGB8888);
    static uint32_t buf[480 * 480];
    lv_display_set_buffers(d, buf, NULL, sizeof(buf), LV_DISPLAY_RENDER_MODE_FULL);
    lv_display_set_flush_cb(d, flush_cb);

    ui_init();
    ui_show_list();                 shot("01_liste_arbeit");
    lv_obj_scroll_by(lv_obj_get_child(lv_screen_active(), 0), 0, -300, LV_ANIM_OFF);
    shot("02_liste_arbeit_gescrollt");
    S.show_both = true;  ui_show_list(); shot("03_liste_beide");
    S.show_both = false;
    ui_show_detail("n1");           shot("04_detail_text");
    ui_show_detail("n0");           shot("05_detail_wartet");
    ui_show_rec(); ui_rec_update(7400); shot("06_aufnahme");
    ui_show_clock();                shot("07_uhr");
    ui_show_picker();               shot("08_profilwahl");
    ui_show_menu();                 shot("09_menue");
    S.active_profile = 2; ui_apply_theme(); ui_show_list(); ui_toast("Gespeichert \xE2\x80\x93 wartet auf Abgleich", 3000);
    run(50); shot("10_liste_privat_toast");
    ui_show_rec(); ui_rec_update(65000); shot("11_aufnahme_privat");
    S.active_profile = 1; ui_apply_theme();
    N[0].status = NOTE_TRANSFERRED; ui_show_list(); ui_sync_banner("Abgleich \xE2\x80\xA6 1/2"); shot("13_abgleich_banner");
    ui_sync_banner(NULL);
    ui_show_pair_request("Pixel 9 Pro", false, 516942); shot("14_kopplung");
    ui_show_pair_request("Galaxy S26", true, 7051);     shot("15_kopplung_privat");
    ui_show_menu(); lv_obj_scroll_to_y(lv_obj_get_child(lv_screen_active(), 0), 400, LV_ANIM_OFF); shot("16_menue_unten");
    ui_show_pairs(); shot("17_handys");
    NC = 0; ui_show_list(); shot("12_liste_leer");
    return 0;
}

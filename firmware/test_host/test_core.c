/*
 * Unit-Tests der reinen Logik (Tagesgruppierung, Farben, Bewegung, Notiz-Modell).
 * Läuft auf dem PC: make -C firmware/test_host
 */
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "daygroup.h"
#include "theme_color.h"
#include "motion_classify.h"
#include "note_model.h"

static int g_fail, g_run;
#define CHECK(cond) do { g_run++; if (!(cond)) { g_fail++; printf("FEHLER %s:%d: %s\n", __FILE__, __LINE__, #cond); } } while (0)
#define CHECK_STR(a, b) do { g_run++; if (strcmp((a), (b)) != 0) { g_fail++; printf("FEHLER %s:%d: \"%s\" != \"%s\"\n", __FILE__, __LINE__, (a), (b)); } } while (0)

/* Lokale Zeit (Europe/Berlin) -> time_t */
static time_t lt(int y, int mo, int d, int h, int mi)
{
    struct tm tm = { .tm_year = y - 1900, .tm_mon = mo - 1, .tm_mday = d, .tm_hour = h, .tm_min = mi, .tm_isdst = -1 };
    return mktime(&tm);
}

static void test_daygroup(void)
{
    char b[64];
    time_t now = lt(2026, 11, 29, 12, 0);

    daygroup_label(lt(2026, 11, 29, 0, 0), now, b, sizeof b);   CHECK_STR(b, "Heute \xC2\xB7 29.11.");
    daygroup_label(lt(2026, 11, 29, 23, 59), now, b, sizeof b); CHECK_STR(b, "Heute \xC2\xB7 29.11.");
    daygroup_label(lt(2026, 11, 28, 23, 59), now, b, sizeof b); CHECK_STR(b, "Gestern \xC2\xB7 28.11.");
    daygroup_label(lt(2026, 11, 28, 0, 1), now, b, sizeof b);   CHECK_STR(b, "Gestern \xC2\xB7 28.11.");
    daygroup_label(lt(2026, 11, 27, 9, 0), now, b, sizeof b);   CHECK_STR(b, "Freitag, 27.11.2026");
    daygroup_label(lt(2025, 12, 31, 9, 0), now, b, sizeof b);   CHECK_STR(b, "Mittwoch, 31.12.2025");

    /* Jahreswechsel: 1. Januar -> 31. Dezember ist „Gestern“ */
    daygroup_label(lt(2026, 12, 31, 22, 0), lt(2027, 1, 1, 0, 30), b, sizeof b);
    CHECK_STR(b, "Gestern \xC2\xB7 31.12.");

    /* Sommerzeit-Umstellung 29.03.2026: Tage bleiben getrennt und fortlaufend */
    CHECK(daygroup_day_number(lt(2026, 3, 29, 12, 0)) - daygroup_day_number(lt(2026, 3, 28, 12, 0)) == 1);
    CHECK(daygroup_day_number(lt(2026, 3, 29, 1, 30)) == daygroup_day_number(lt(2026, 3, 29, 23, 30)));
    /* Winterzeit 25.10.2026 */
    CHECK(daygroup_day_number(lt(2026, 10, 26, 0, 10)) - daygroup_day_number(lt(2026, 10, 25, 23, 50)) == 1);

    daygroup_short_date(lt(2026, 11, 23, 10, 0), b, sizeof b); CHECK_STR(b, "Mo, 23.11.2026");
    daygroup_time(lt(2026, 11, 23, 9, 5), b, sizeof b);        CHECK_STR(b, "09:05");
    daygroup_duration(23000, b, sizeof b); CHECK_STR(b, "0:23");
    daygroup_duration(400, b, sizeof b);   CHECK_STR(b, "0:00");
    daygroup_duration(61500, b, sizeof b); CHECK_STR(b, "1:02");
    daygroup_duration(725000, b, sizeof b); CHECK_STR(b, "12:05");
}

static int chan_diff(uint32_t a, uint32_t b)
{
    int m = 0;
    for (int s = 0; s < 24; s += 8) {
        int d = abs((int)((a >> s) & 0xFF) - (int)((b >> s) & 0xFF));
        if (d > m) m = d;
    }
    return m;
}

static void test_theme(void)
{
    /* Vorgabefarben müssen über HSV fast exakt wieder herauskommen */
    CHECK(chan_diff(theme_hsv_to_rgb(theme_rgb_to_hsv(THEME_WORK_RGB)), THEME_WORK_RGB) <= 2);
    CHECK(chan_diff(theme_hsv_to_rgb(theme_rgb_to_hsv(THEME_PRIVATE_RGB)), THEME_PRIVATE_RGB) <= 2);
    hsv_color_t w = theme_rgb_to_hsv(THEME_WORK_RGB);
    CHECK(w.hue10 > 2140 && w.hue10 < 2190);          /* ca. 216,5° */
    hsv_color_t p = theme_rgb_to_hsv(THEME_PRIVATE_RGB);
    CHECK(p.hue10 > 1540 && p.hue10 < 1590);          /* ca. 156,4° */

    CHECK(theme_hsv_to_rgb((hsv_color_t){0, 1000, 1000}) == 0xFF0000);
    CHECK(theme_hsv_to_rgb((hsv_color_t){1200, 1000, 1000}) == 0x00FF00);
    CHECK(theme_hsv_to_rgb((hsv_color_t){2400, 1000, 1000}) == 0x0000FF);
    CHECK(theme_hsv_to_rgb((hsv_color_t){0, 0, 0}) == 0x000000);

    theme_palette_t pal;
    theme_palette_from_hsv(w, &pal);
    CHECK(chan_diff(pal.accent, THEME_WORK_RGB) <= 2);
    CHECK(pal.on_accent == 0xFFFFFF);
    CHECK(((pal.tint >> 16) & 0xFF) < 0x20 && (pal.tint & 0xFF) < 0x40);  /* sehr dunkel */
    theme_palette_from_hsv((hsv_color_t){600, 800, 1000}, &pal);          /* helles Gelb */
    CHECK(pal.on_accent == 0x000000);
}

static void fill(int16_t (*buf)[3], int n, int x, int y, int z, int noise)
{
    for (int i = 0; i < n; i++) {
        int j = (i % 2) ? noise : -noise;
        buf[i][0] = x + j; buf[i][1] = y - j; buf[i][2] = z + j;
    }
}

static void test_motion(void)
{
    int16_t buf[25][3];
    accel_window_t w;
    float angle;
    vec3_t flat = { 0, 0, 1 };

    /* Gerät liegt ruhig flach */
    fill(buf, 25, 0, 0, 1000, 5);
    motion_window_stats(buf, 25, &w);
    CHECK(motion_is_still(&w));
    CHECK(!motion_is_lift(flat, true, &w, MOTION_SENS_MID, &angle));   /* keine Lageänderung */

    /* Angehoben und um ca. 60° zum Ablesen gedreht, danach ruhig */
    fill(buf, 25, 0, 866, 500, 8);
    motion_window_stats(buf, 25, &w);
    CHECK(motion_is_still(&w));
    CHECK(motion_is_lift(flat, true, &w, MOTION_SENS_MID, &angle));
    CHECK(angle > 55 && angle < 65);
    CHECK(motion_is_lift(flat, true, &w, MOTION_SENS_LOW, NULL));

    /* Nur ca. 30° gekippt: nur bei hoher Empfindlichkeit */
    fill(buf, 25, 0, 500, 866, 5);
    motion_window_stats(buf, 25, &w);
    CHECK(!motion_is_lift(flat, true, &w, MOTION_SENS_LOW, NULL));
    CHECK(!motion_is_lift(flat, true, &w, MOTION_SENS_MID, NULL));
    CHECK(motion_is_lift(flat, true, &w, MOTION_SENS_HIGH, NULL));

    /* Gehen mit Gerät in der Tasche: starke Schwankung -> nicht ruhig -> keine Uhr */
    for (int i = 0; i < 25; i++) {
        int s = (int)(350 * sin(i * 0.8));
        buf[i][0] = 200 + s / 2; buf[i][1] = 900 + s; buf[i][2] = 300 - s / 3;
    }
    motion_window_stats(buf, 25, &w);
    CHECK(!motion_is_still(&w));
    CHECK(!motion_is_lift(flat, true, &w, MOTION_SENS_HIGH, NULL));

    /* Ohne bekannte Ruhelage nie auslösen */
    fill(buf, 25, 0, 866, 500, 5);
    motion_window_stats(buf, 25, &w);
    CHECK(!motion_is_lift(flat, false, &w, MOTION_SENS_HIGH, NULL));

    CHECK(motion_wom_threshold_mg(MOTION_SENS_LOW) > motion_wom_threshold_mg(MOTION_SENS_HIGH));
    CHECK(fabsf(motion_angle_deg((vec3_t){1, 0, 0}, (vec3_t){0, 1, 0}) - 90.0f) < 0.1f);
}

static void test_notes(void)
{
    note_t n = { .created = 1795949398, .duration_ms = 5540, .profile = 1, .status = NOTE_DONE,
                 .category = CAT_AUFGABE, .read = true };
    strcpy(n.id, "20261129-114958-3fa2");
    strcpy(n.file, "/rec/20261129_114958.wav");
    n.text = strdup("Reifen wechseln – „Müller“ anrufen\nZeile 2 \\ Ende");

    char *json = note_to_json(&n);
    CHECK(json != NULL);
    CHECK(strchr(json, '\n') == NULL);                 /* genau eine Zeile */
    note_t r;
    CHECK(note_from_json(json, &r));
    CHECK_STR(r.id, n.id);
    CHECK(r.created == n.created);
    CHECK(r.duration_ms == 5540);
    CHECK(r.profile == 1);
    CHECK(r.status == NOTE_DONE);
    CHECK(r.category == CAT_AUFGABE);
    CHECK(r.read);
    CHECK_STR(r.text, n.text);
    CHECK_STR(r.file, n.file);
    free(json);
    note_free(&r);

    /* Unbekannte Felder werden ignoriert, fehlender Text ist erlaubt */
    CHECK(note_from_json("{\"id\":\"x1\",\"created\":100,\"status\":\"pending\",\"zukunft\":[1,2]}", &r));
    CHECK(r.status == NOTE_PENDING && r.text == NULL && r.category == CAT_NONE && !r.read);
    note_free(&r);
    /* Unbekannte Kategorie -> Sonstiges */
    CHECK(note_from_json("{\"id\":\"x2\",\"created\":100,\"category\":\"urlaub\"}", &r));
    CHECK(r.category == CAT_SONSTIGES);
    note_free(&r);
    /* Kaputte Zeilen */
    CHECK(!note_from_json("{\"id\":\"x3\"", &r));
    CHECK(!note_from_json("{\"created\":100}", &r));
    CHECK(!note_from_json("", &r));

    /* Sortierung: neueste zuerst */
    note_t a = { .created = 100 }, b = { .created = 300 }, c = { .created = 200 };
    strcpy(a.id, "a"); strcpy(b.id, "b"); strcpy(c.id, "c");
    note_t *arr[] = { &a, &b, &c };
    notes_sort_newest_first(arr, 3);
    CHECK(arr[0] == &b && arr[1] == &c && arr[2] == &a);

    /* Profile und Profiltrennung in der Liste */
    profile_t pr[PROFILE_MAX];
    size_t np = profiles_defaults(pr, PROFILE_MAX);
    CHECK(np == 2);
    CHECK_STR(pr[0].name, "Arbeit");
    CHECK(pr[0].type == PROFILE_WORK && pr[1].type == PROFILE_PRIVATE);
    CHECK(profile_other(pr, np, 1) == &pr[1]);
    CHECK(profile_other(pr, np, 2) == &pr[0]);
    CHECK(profile_find(pr, np, 9) == NULL);

    note_t w = { .profile = 1, .status = NOTE_PENDING }, p = { .profile = 2, .status = NOTE_DONE };
    CHECK(note_visible(&w, 1) && !note_visible(&w, 2) && note_visible(&w, -1));
    CHECK(!note_visible(&p, 1) && note_visible(&p, 2));
    CHECK(note_can_move(&w) && !note_can_move(&p));
    p.status = NOTE_TRANSFERRED;
    CHECK(!note_can_move(&p));

    char id[NOTE_ID_LEN];
    note_make_id(lt(2026, 11, 29, 11, 49), 0x3fa2, id);
    CHECK(strncmp(id, "20261129-1149", 13) == 0);
    CHECK(strlen(id) == 20);

    CHECK_STR(note_category_label(CAT_EINKAUF), "Einkauf");
    CHECK(note_category_color(CAT_IDEE) == CAT_COLOR_IDEE);
    note_free(&n);
}

int main(void)
{
    setenv("TZ", "CET-1CEST,M3.5.0,M10.5.0/3", 1);
    tzset();
    test_daygroup();
    test_theme();
    test_motion();
    test_notes();
    printf("%d Prüfungen, %d fehlgeschlagen\n", g_run, g_fail);
    return g_fail ? 1 : 0;
}

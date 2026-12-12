#include "app.h"
#include <string.h>
#include <time.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/queue.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "lvgl.h"
#include "bsp/esp-bsp.h"
#include "ui/ui.h"
#include "settings.h"
#include "notes_store.h"
#include "recorder.h"
#include "audio.h"
#include "axp2101.h"
#include "pairs.h"
#include "power.h"
#include "usb_link.h"
#include "ble_link.h"

/* Startseite: Liste (Tage) oder Kategorien – dahin führen Zurück und Aktualisierungen */
static ui_screen_t s_home = UI_LIST;
static void show_home(void) { if (s_home == UI_CATS) ui_show_cats(); else ui_show_list(); }

static const char *TAG = "app";

#define DISPLAY_TIMEOUT_MS   20000
#define DOUBLE_PRESS_MS      500
#define TICK_MS              200
#define IDLE_TICK_MS         60000
#define BATTERY_CHECK_MS     15000
#define BATTERY_SHUTDOWN_PCT 5

typedef enum { DISP_OFF, DISP_CLOCK, DISP_ON, DISP_REC } disp_t;
static const char *DISP_NAMES[] = { "aus", "Uhr", "an", "Aufnahme" };

static QueueHandle_t s_q;
static disp_t s_disp = DISP_ON;
static int64_t s_clock_until_ms, s_last_boot_ms, s_last_batt_ms;
static int s_last_minute = -1;

static int64_t now_ms(void) { return esp_timer_get_time() / 1000; }

void app_post(app_ev_type_t type, int32_t arg)
{
    app_event_t ev = { .type = type, .arg = arg };
    if (s_q) xQueueSend(s_q, &ev, 0);
}

void app_post2(app_ev_type_t type, int32_t arg, int32_t arg2)
{
    app_event_t ev = { .type = type, .arg = arg, .arg2 = arg2 };
    if (s_q) xQueueSend(s_q, &ev, 0);
}

void app_post_id(app_ev_type_t type, const char *id)
{
    app_event_t ev = { .type = type };
    strlcpy(ev.id, id ? id : "", sizeof(ev.id));
    if (s_q) xQueueSend(s_q, &ev, 0);
}

/* ---------- Anzeige ---------- */

static void set_disp(disp_t d)
{
    if (d == s_disp) return;
    ESP_LOGI(TAG, "T2: Anzeige %s -> %s", DISP_NAMES[s_disp], DISP_NAMES[d]);
    lv_indev_t *indev = bsp_display_get_input_dev();
    /* Die Hardware (Panel, Touch, LVGL-Task) schaltet apply_display() nach dem Freigeben
     * der LVGL-Sperre um – power_display() wartet auf den LVGL-Task. */
    switch (d) {
    case DISP_OFF:
        if (indev) lv_indev_enable(indev, false);   /* Touch nur bei eingeschaltetem Display */
        break;
    case DISP_CLOCK:
        if (indev) lv_indev_enable(indev, true);
        break;
    default:
        if (indev) lv_indev_enable(indev, true);
        break;
    }
    lv_display_trigger_activity(NULL);
    s_disp = d;
}

/* Standby-Uhr etwas dunkler als die Liste (vorher 35 % zu 80 %) */
static int clock_brightness(void)
{
    int b = settings_get()->brightness * 45 / 100;
    return b < 10 ? 10 : b;
}

static void wake_to_list(void)
{
    ui_show_list();
    set_disp(DISP_ON);
}

static void beep(uint16_t f, uint16_t ms)
{
    if (settings_get()->beep) audio_beep(f, ms);
}

/* Abgleich: kommt mit Phase 3 (USB) und Phase 6 (Bluetooth) */
static void start_sync(void)
{
    beep(1400, 60);
    if (usb_link_connected()) {
        ui_toast("Abgleich l\xC3\xA4uft per USB", 2500);
        return;
    }
    ESP_LOGI(TAG, "T6: ABGLEICH per Bluetooth angefordert");
    ble_link_request();
}

/* ---------- Ereignisse ---------- */

static void on_menu_item(menu_item_t item)
{
    settings_t *st = settings_get();
    switch (item) {
    case MENU_FILTER:     st->show_both = !st->show_both; break;
    case MENU_BEEP:       st->beep = !st->beep; break;
    case MENU_MIC:        st->mic_boost = (motion_sens_t)(((int)st->mic_boost + 1) % 3);
                          audio_set_boost_db((int)st->mic_boost * 6); break;
    case MENU_BRIGHT:     st->brightness = st->brightness >= 100 ? 20 : st->brightness >= 75 ? 100 : st->brightness >= 50 ? 75 : 50;
                          break;   /* apply_display() übernimmt sie nach dem Freigeben der LVGL-Sperre */
    case MENU_CLOCK_SECS: st->clock_secs = st->clock_secs >= 15 ? 5 : (st->clock_secs < 8 ? 8 : st->clock_secs + 2); break;
    case MENU_AUTOSYNC:   st->auto_sync = !st->auto_sync; break;
    case MENU_PAIRS:      ui_show_pairs(); return;
    default: return;
    }
    settings_save();
    ui_show_menu();
}

static void handle(const app_event_t *ev)
{
    settings_t *st = settings_get();
    switch (ev->type) {
    case EV_REC_CONFIRMED:
        ui_show_rec();
        set_disp(DISP_REC);
        beep(1200, 90);
        break;

    case EV_REC_SAVED:
        beep(800, 90);
        ui_show_list();
        set_disp(DISP_ON);
        ui_toast("Gespeichert \xE2\x80\x93 wartet auf Abgleich", 2500);
        break;

    case EV_REC_DISCARDED:
        break;

    case EV_REC_ERROR:
        audio_beep(300, 300);
        wake_to_list();
        ui_toast(ev->arg == REC_ERR_NO_SD ? "Keine SD-Karte \xE2\x80\x93 Aufnahme nicht m\xC3\xB6glich"
                                          : "Aufnahme konnte nicht gespeichert werden", 4000);
        break;

    case EV_PWR_SHORT: {
        /* Abgleich per Doppeldruck liegt ab 0.7.0 auf Taste 1 (BOOT) */
        if (s_disp == DISP_REC) break;
        if (s_disp == DISP_ON) {
            set_disp(DISP_OFF);
        } else {
            wake_to_list();
        }
        break;
    }

    case EV_KEY_BOOT: {
        /* Einmal: Uhr an/aus. Doppelt: Abgleich (Bluetooth 2 min an bzw. USB) */
        int64_t t = now_ms();
        bool dbl = (t - s_last_boot_ms) < DOUBLE_PRESS_MS;
        s_last_boot_ms = dbl ? 0 : t;
        if (s_disp == DISP_REC) break;
        if (dbl) {
            wake_to_list();
            start_sync();
        } else if (s_disp == DISP_OFF) {
            ui_show_clock();
            set_disp(DISP_CLOCK);
            s_clock_until_ms = now_ms() + st->clock_secs * 1000;
        } else if (s_disp == DISP_CLOCK) {
            set_disp(DISP_OFF);
        }
        break;
    }

    case EV_UI_TOGGLE_DAY:
        if (ui_current() == UI_LIST) ui_list_toggle_day(ev->arg);
        break;

    case EV_UI_SWIPE:   /* Liste <-> Kategorien */
        if (ui_current() == UI_LIST && ev->arg > 0) { s_home = UI_CATS; ui_show_cats(); }
        else if (ui_current() == UI_CATS && ev->arg < 0) { s_home = UI_LIST; ui_show_list(); }
        break;

    case EV_UI_TAP_CLOCK:
        if (s_disp == DISP_CLOCK) wake_to_list();
        break;

    case EV_UI_OPEN_PICKER:
        ui_show_picker();
        break;

    case EV_UI_SELECT_PROFILE:
        if (ev->arg >= 0 && ev->arg != st->active_profile && settings_profile((uint8_t)ev->arg)) {
            st->active_profile = (uint8_t)ev->arg;
            settings_save();
            ui_apply_theme();
            beep(1500, 60);
            ESP_LOGI(TAG, "T2: Profil gewechselt auf %s", settings_active_profile()->name);
        }
        ui_show_list();
        break;

    case EV_UI_OPEN_NOTE: {
        notes_lock();
        note_t *n = notes_find(ev->id);
        if (n && n->status == NOTE_DONE && !n->read) {
            n->read = true;
            notes_save_all();
        }
        notes_unlock();
        ui_show_detail(ev->id);
        break;
    }

    case EV_UI_BACK:
        show_home();
        break;

    case EV_UI_OPEN_MENU:
        ui_show_menu();
        break;

    case EV_UI_MENU_ITEM:
        on_menu_item((menu_item_t)ev->arg);
        break;

    case EV_UI_SYNC:
        start_sync();
        break;

    case EV_PAIR_REQUEST: {
        sync_pair_t cand;
        uint32_t code;
        if (pairs_pending(&cand, &code)) {
            ui_show_pair_request(cand.name, cand.type == SYNC_TYPE_PRIVATE, code);
            set_disp(DISP_ON);
            beep(1000, 120);
        } else if (ui_current() == UI_PAIR) {
            ui_show_list();
        }
        break;
    }

    case EV_UI_PAIR_DECIDE: {
        sync_pair_t cand;
        uint32_t code;
        bool had = pairs_pending(&cand, &code);
        esp_err_t err = pairs_decide(ev->arg != 0);
        ui_show_list();
        if (had) {
            char b[80];
            if (ev->arg && err == ESP_OK) snprintf(b, sizeof(b), "Gekoppelt: %s", cand.name);
            else snprintf(b, sizeof(b), ev->arg ? "Kopplung fehlgeschlagen" : "Kopplung abgelehnt");
            ui_toast(b, 3000);
        }
        break;
    }

    case EV_UI_UNPAIR:
        pairs_remove(ev->arg);
        ui_show_pairs();
        ui_toast("Handy entkoppelt", 2000);
        break;

    case EV_SYNC_STATE:
        if (ev->arg == SYNC_UI_CONNECTED) {
            if (ble_link_dark()) break;
            if (s_disp != DISP_REC) wake_to_list();
            ui_sync_banner("Abgleich \xE2\x80\xA6");
        } else if (ev->arg == SYNC_UI_DISCONNECTED) {
            ui_sync_banner(ble_link_active() ? "Bluetooth an \xE2\x80\x93 warte auf Handy \xE2\x80\xA6" : NULL);
        } else if (ev->arg == SYNC_UI_BLE_ON) {
            if (ble_link_dark()) break;
            if (s_disp != DISP_REC) wake_to_list();
            ui_sync_banner("Bluetooth an \xE2\x80\x93 warte auf Handy \xE2\x80\xA6");
            ui_toast("Bluetooth 2 min an. Handy mit Bluetooth in der N\xC3\xA4he?", 3000);
        } else if (ev->arg == SYNC_UI_BLE_OFF) {
            ui_sync_banner(NULL);
        } else if (ev->arg == SYNC_UI_BLE_BUSY) {
            ui_toast("Abgleich l\xC3\xA4uft per USB", 2500);
        } else if (ev->arg == SYNC_UI_AUTH_FAILED) {
            if (s_disp != DISP_REC) wake_to_list();
            ui_toast("Unbekanntes Handy abgewiesen", 3000);
        }
        break;

    case EV_SYNC_PROGRESS: {
        char b[48];
        snprintf(b, sizeof(b), "Abgleich \xE2\x80\xA6 %d/%d", (int)ev->arg, (int)ev->arg2);
        ui_sync_banner(b);
        lv_display_trigger_activity(NULL);
        break;
    }

    case EV_SYNC_DONE: {
        ui_sync_banner(NULL);
        char b[64];
        if (ev->arg > 0) snprintf(b, sizeof(b), "✓ %d Aufnahme%s \xC3\xBC" "bertragen", (int)ev->arg, ev->arg == 1 ? "" : "n");
        else snprintf(b, sizeof(b), "✓ Abgleich fertig, nichts Neues");
        if (s_disp != DISP_REC) {
            if (ui_current() == UI_LIST || ui_current() == UI_CATS) show_home();
            ui_toast(b, 3500);
            lv_display_trigger_activity(NULL);
        }
        break;
    }

    case EV_NOTES_CHANGED:
        if (ui_current() == UI_LIST || ui_current() == UI_CATS) show_home();
        else ui_statusbar_update();
        break;

    case EV_UI_DELETE_NOTE:
        /* Während eines Abgleichs nicht: Die App könnte gerade genau diese Aufnahme holen */
        if (usb_link_connected()) {
            ui_toast("Bitte erst nach dem Abgleich l\xC3\xB6schen", 2500);
            break;
        }
        if (notes_delete(ev->id, true) == ESP_OK) {
            ui_show_list();
            ui_toast("Aufnahme gel\xC3\xB6scht", 2000);
        } else {
            ui_toast("L\xC3\xB6schen fehlgeschlagen", 2500);
        }
        break;

    case EV_UI_MOVE_NOTE: {
        const profile_t *other = NULL;
        notes_lock();
        note_t *n = notes_find(ev->id);
        if (n && note_can_move(n)) {
            other = profile_other(st->profiles, st->profile_count, n->profile);
            if (other) {
                n->profile = other->id;
                notes_save_all();
            }
        }
        notes_unlock();
        ui_show_list();
        if (other) {
            char b[64];
            snprintf(b, sizeof(b), "Verschoben nach \xE2\x80\x9E%s\xE2\x80\x9C", other->name);
            ui_toast(b, 2500);
        }
        break;
    }
    }
}

/* ---------- regelmäßige Aufgaben ---------- */

static void tick(void)
{
    int64_t t = now_ms();
    time_t now = time(NULL);
    struct tm lt;
    localtime_r(&now, &lt);
    bool minute_changed = lt.tm_min != s_last_minute;
    s_last_minute = lt.tm_min;

    switch (s_disp) {
    case DISP_REC:
        ui_rec_update(recorder_elapsed_ms());
        break;
    case DISP_ON:
        if (lv_display_get_inactive_time(NULL) > DISPLAY_TIMEOUT_MS) set_disp(DISP_OFF);
        else if (minute_changed) ui_statusbar_update();
        break;
    case DISP_CLOCK:
        if (t >= s_clock_until_ms) set_disp(DISP_OFF);
        else if (minute_changed) ui_clock_update();
        break;
    default:
        break;
    }

    if (t - s_last_batt_ms >= BATTERY_CHECK_MS) {
        s_last_batt_ms = t;
        axp2101_status_t ps = {0};
        if (axp2101_get_status(&ps) == ESP_OK && s_disp == DISP_ON) ui_statusbar_update();
        if (ps.battery_present && !ps.vbus_present && ps.percent >= 0 && ps.percent < BATTERY_SHUTDOWN_PCT
            && !recorder_active()) {
            ESP_LOGW(TAG, "Akku %d %% – schalte aus", ps.percent);
            wake_to_list();
            ui_toast("Akku leer \xE2\x80\x93 Ger\xC3\xA4t schaltet aus", 5000);
            ui_unlock();
            vTaskDelay(pdMS_TO_TICKS(2500));
            axp2101_power_off();
            ui_lock(-1);
        }
    }
}

/* Display-Hardware passend zum Zustand schalten (ohne LVGL-Sperre aufrufen) */
static void apply_display(void)
{
    switch (s_disp) {
    case DISP_OFF:   power_display(false, 0); break;
    case DISP_CLOCK: power_display(true, clock_brightness()); break;
    default:         power_display(true, settings_get()->brightness); break;
    }
}

static void app_task(void *arg)
{
    app_event_t ev;
    for (;;) {
        /* Display aus: nur noch einmal pro Minute aufwachen (Akku prüfen), sonst 5x pro Sekunde */
        TickType_t wait = pdMS_TO_TICKS(s_disp == DISP_OFF ? IDLE_TICK_MS : TICK_MS);
        power_alive(ALIVE_APP, 1, s_disp);                  /* 1 warten */
        bool got = xQueueReceive(s_q, &ev, wait) == pdTRUE;
        power_alive(ALIVE_APP, 2, got ? ev.type : -1);      /* 2 LVGL-Sperre holen */
        ui_lock(-1);
        if (got) { power_alive(ALIVE_APP, 3, ev.type); handle(&ev); }   /* 3 Ereignis */
        power_alive(ALIVE_APP, 4, s_disp);                  /* 4 tick */
        tick();
        ui_unlock();
        power_alive(ALIVE_APP, 5, s_disp);                  /* 5 Display schalten */
        apply_display();
    }
}

void app_start(void)
{
    s_q = xQueueCreate(16, sizeof(app_event_t));
    xTaskCreatePinnedToCore(app_task, "app", 6144, NULL, 8, NULL, 1);
}

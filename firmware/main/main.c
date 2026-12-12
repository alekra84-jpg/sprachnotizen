/*
 * Sprachnotizen – Rekorder-Firmware
 *
 * Stromsparen (Teil von Phase 7, vorgezogen): Leichtschlaf, Display/Touch/Audio nur bei Bedarf.
 * Phase 3: USB-Abgleich mit der App (Kopplung, Anmeldung, Audio holen), Profiltrennung.
 * Phase 2: Aufnahme + Oberfläche, Profile Arbeit/Privat mit Farbschema, Notizenliste nach Tagen,
 * Vollansicht, Profilauswahl über die Statusleiste, Menü, Standby-Uhr bei Bewegung.
 *
 * Die Inbetriebnahme-Testfirmware aus Phase 1 liegt im Git unter der Markierung „phase1“.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "esp_log.h"
#include "bsp/esp-bsp.h"

#include "board_pins.h"
#include "axp2101.h"
#include "pcf85063.h"
#include "qmi8658.h"
#include "hwdiag.h"
#include "audio.h"
#include "settings.h"
#include "notes_store.h"
#include "recorder.h"
#include "input.h"
#include "app.h"
#include "pairs.h"
#include "usb_link.h"
#include "power.h"
#include "ble_link.h"
#include "ui/ui_perf.h"
#include "tusb.h"
#include "ui/ui.h"

static const char *TAG = "main";
#define TZ_BERLIN "CET-1CEST,M3.5.0,M10.5.0/3"

/* Serielle Befehle für Tests und zum Uhrstellen ohne App (tools/serial_log.py --settime) */
static void console_task(void *arg)
{
    setvbuf(stdin, NULL, _IONBF, 0);
    char line[64];
    for (;;) {
        /* Ohne verbundenes Terminal selten nachsehen (Stromsparen) */
        if (!tud_cdc_connected()) { vTaskDelay(pdMS_TO_TICKS(1000)); continue; }
        if (!fgets(line, sizeof(line), stdin)) { vTaskDelay(pdMS_TO_TICKS(50)); continue; }
        long long t;
        if (sscanf(line, "settime %lld", &t) == 1 && t > 1700000000LL) {
            pcf85063_set_utc((time_t)t);
            pcf85063_sync_system_time();
            ESP_LOGI(TAG, "T2: Zeit gesetzt auf %lld", t);
        } else if (strncmp(line, "status", 6) == 0) {
            const settings_t *st = settings_get();
            ESP_LOGI(TAG, "T2: STATUS profil=%u notizen=%u wartend=%u ungelesen=%u beide=%d piep=%d hell=%d%% uhr=%us mic=+%ddB",
                     st->active_profile, (unsigned)notes_count(), (unsigned)notes_pending_count(-1),
                     (unsigned)notes_unread_count(-1), st->show_both, st->beep, st->brightness,
                     st->clock_secs, (int)st->mic_boost * 6);
        } else if (strncmp(line, "pmlocks", 7) == 0) {
            power_print_pmlocks();
        } else if (strncmp(line, "haenger", 7) == 0) {
            power_print_hangs();
        } else if (strncmp(line, "powercsv", 8) == 0) {
            power_print_log();
        } else if (strncmp(line, "hwcsv", 5) == 0) {
            hwdiag_print();
        } else if (strncmp(line, "hw", 2) == 0) {
            hwdiag_log("befehl");
        } else if (strncmp(line, "power", 5) == 0) {
            power_dump();
            power_log_now("befehl");
        } else if (strncmp(line, "dispbuf ", 8) == 0) {
            settings_set_display_lines(atoi(line + 8));     /* gilt nach Neustart */
            ESP_LOGI(TAG, "Zeichenpuffer %d Zeilen gespeichert \xE2\x80\x93 Neustart", atoi(line + 8));
            vTaskDelay(pdMS_TO_TICKS(200));
            esp_restart();
        } else if (strncmp(line, "fps", 3) == 0) {
            ui_perf_toggle();
        } else if (strncmp(line, "blelog", 6) == 0) {
            ble_link_print_log();
        } else if (strncmp(line, "bletest", 7) == 0) {
            ble_link_test(strstr(line, "dunkel") != NULL);   /* „bletest dunkel“: Display bleibt aus */
        } else if (strncmp(line, "pmu", 3) == 0) {
            axp2101_dump();
        } else if (strncmp(line, "gain ", 5) == 0) {
            audio_set_mic_gain((float)atof(line + 5));
        } else if (strncmp(line, "vol ", 4) == 0) {
            audio_set_volume(atoi(line + 4));
        } else if (strncmp(line, "notes", 5) == 0) {
            notes_lock();
            for (size_t i = 0; i < notes_count() && i < 20; i++) {
                note_t *n = notes_at(i);
                ESP_LOGI(TAG, "T2: NOTIZ %s profil=%u %s %s %lums %s", n->id, n->profile, note_status_str(n->status),
                         note_category_key(n->category), (unsigned long)n->duration_ms, n->file);
            }
            notes_unlock();
        }
    }
}

void app_main(void)
{
    setenv("TZ", TZ_BERLIN, 1);
    tzset();

    /* USB zuerst: Log-Kanal steht damit früh bereit, Flashen über USB bleibt möglich */
    power_init();                                   /* Taktung + Leichtschlaf; hält wach, bis das Display aus ist */
    settings_init();                                /* initialisiert auch NVS */
    pairs_init();
    esp_err_t usb_err = usb_link_start();

    ESP_ERROR_CHECK(bsp_i2c_init());
    bool ok_pmu = axp2101_init() == ESP_OK;         /* schaltet u. a. die Mikrofon-Schiene ein */
    bool ok_rtc = pcf85063_init() == ESP_OK && pcf85063_sync_system_time() == ESP_OK;
    bool ok_imu = qmi8658_init() == ESP_OK;

    bool ok_sd = bsp_sdcard_mount() == ESP_OK;
    if (ok_sd) notes_init();
    else ESP_LOGE(TAG, "Keine SD-Karte");
    recorder_init(ok_sd);
    bool ok_audio = audio_init() == ESP_OK;

    bsp_display_buffer_lines = settings_display_lines();
    lv_display_t *disp = bsp_display_start();
    ui_perf_init(disp);
    if (!disp) ESP_LOGE(TAG, "Display-Start fehlgeschlagen");
    bsp_display_brightness_set(settings_get()->brightness);
    audio_set_boost_db((int)settings_get()->mic_boost * 6);

    ui_lock(-1);
    ui_init();
    ui_show_list();
    if (!ok_sd) ui_toast("Keine SD-Karte gefunden", 6000);
    ui_unlock();

    app_start();
    if (ble_link_init() != ESP_OK) ESP_LOGE(TAG, "Bluetooth-Abgleich nicht verf\xC3\xBC" "gbar");
    input_start();
    /* Bewegungssensor wird nicht gebraucht (Uhr per Taste 1): dauerhaft abschalten */
    if (ok_imu) qmi8658_power_down();
    xTaskCreate(console_task, "console", 4096, NULL, 3, NULL);

    ESP_LOGI(TAG, "T3: BEREIT %s pmu=%d rtc=%d imu=%d sd=%d audio=%d usb=%s notizen=%u handys=%d",
             APP_VERSION, ok_pmu, ok_rtc, ok_imu, ok_sd, ok_audio, esp_err_to_name(usb_err),
             (unsigned)(ok_sd ? notes_count() : 0), pairs_count());
}

#include "usb_link.h"
#include <string.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "esp_log.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "esp_heap_caps.h"
#include "soc/rtc_cntl_reg.h"
#include "tinyusb.h"
#include "tinyusb_default_config.h"
#include "tinyusb_cdc_acm.h"
#include "tinyusb_console.h"
#include "tusb.h"
#include "core/sync_proto.h"
#include "core/sync_session.h"
#include "sync_device.h"
#include "ble_link.h"
#include "recorder.h"
#include "esp_system.h"
#include "app.h"
#include "power.h"
#include "axp2101.h"

static const char *TAG = "usb";

#define IDLE_RESET_US   (60LL * 1000 * 1000)   /* ohne Verkehr: Sitzung zurücksetzen */
#define RX_CHUNK        512
#define VBUS_AWAKE_US   (30LL * 1000 * 1000)   /* Kabel ohne Rechner/Handy (Netzteil): so lange wach */
#define VBUS_RETRY_US   (8LL * 1000 * 1000)    /* bis dahin nicht verbunden: neu anmelden */

static sync_ops_t s_ops;
static sync_session_t s_sess;
static sp_parser_t s_parser;
static uint8_t *s_rx_buf, *s_tx_buf;
static volatile bool s_connected;

bool usb_link_connected(void) { return s_connected && s_sess.authed; }

/* ---------- Neustart in den Download-Modus (Flashen über USB) ---------- */

static void reboot_to_download(const char *why)
{
    ESP_LOGW(TAG, "Neustart in den Download-Modus (%s)", why);
    vTaskDelay(pdMS_TO_TICKS(100));
    tud_disconnect();
    vTaskDelay(pdMS_TO_TICKS(50));
    /* Die USB-Leitungen sind per RTC-Register auf USB-OTG (TinyUSB) geschaltet; das Register
     * übersteht den Neustart. Zurück auf Hardware-Auswahl = USB-Serial-JTAG, damit der
     * ROM-Bootloader dort den Download-Modus anbietet (esptool erkennt ihn wie gewohnt). */
    REG_CLR_BIT(RTC_CNTL_USB_CONF_REG, RTC_CNTL_SW_HW_USB_PHY_SEL | RTC_CNTL_SW_USB_PHY_SEL);
    REG_WRITE(RTC_CNTL_OPTION1_REG, RTC_CNTL_FORCE_DOWNLOAD_BOOT);
    esp_restart();
}

static void on_line_coding(int itf, cdcacm_event_t *ev)
{
    if (ev->line_coding_changed_data.p_line_coding->bit_rate == 1200) reboot_to_download("1200 Baud");
}

/* esptool „classic reset“: (DTR=0,RTS=1) gefolgt von (DTR=1,RTS=0) innerhalb kurzer Zeit */
static void on_line_state(int itf, cdcacm_event_t *ev)
{
    static int64_t t_reset;
    bool dtr = ev->line_state_changed_data.dtr, rts = ev->line_state_changed_data.rts;
    int64_t now = esp_timer_get_time();
    if (!dtr && rts) t_reset = now;
    else if (dtr && !rts && t_reset && now - t_reset < 500000) reboot_to_download("esptool-Reset");
}

/* ---------- Abgleich über Vendor-Bulk ---------- */

static bool usb_send(void *ctx, const uint8_t *data, size_t len)
{
    size_t off = 0;
    int64_t t0 = esp_timer_get_time();
    while (off < len) {
        if (!tud_vendor_mounted()) return false;
        uint32_t avail = tud_vendor_write_available();
        if (avail == 0) {
            tud_vendor_write_flush();
            if (esp_timer_get_time() - t0 > 3000000) { ESP_LOGW(TAG, "Senden: Zeitüberschreitung"); return false; }
            vTaskDelay(1);
            continue;
        }
        uint32_t n = (uint32_t)(len - off) < avail ? (uint32_t)(len - off) : avail;
        off += tud_vendor_write(data + off, n);
    }
    tud_vendor_write_flush();
    return true;
}

static void session_reset(const char *why)
{
    if (s_sess.authed) ESP_LOGI(TAG, "T3: Sitzung beendet (%s)", why);
    bool was = s_sess.authed;
    sync_session_reset(&s_sess);
    sp_parser_init(&s_parser, s_rx_buf, SP_HDR_LEN + SP_MAX_PAYLOAD + SP_CRC_LEN);
    sync_device_close();
    if (was) app_post(EV_SYNC_STATE, SYNC_UI_DISCONNECTED);
}

static void vendor_task(void *arg)
{
    uint8_t chunk[RX_CHUNK];
    int64_t last_rx = 0;
    bool mounted_prev = false;

    /* VBUS (Kabel steckt) über die PMU. Der ESP32-S3 kann aus dem Leichtschlaf nicht über USB
     * geweckt werden: Steckt man das Kabel ein, während er schläft, verpasst er die Anmeldung
     * (Rechner/Handy meldet „Gerät nicht erkannt“, half bisher nur ein Neustart). Deshalb: sobald
     * VBUS da ist, wach bleiben und die Anmeldung neu anstoßen, bis der Host verbunden ist. */
    bool vbus_prev = false, awake = false;
    bool lost_mid_sync = false;         /* Verbindung brach während eines angemeldeten Abgleichs ab */
    int64_t vbus_since = 0, last_retry = 0;
    int retries = 0;

    for (;;) {
        bool mounted = tud_mounted() && !tud_suspended();
        if (mounted != mounted_prev) {
            ESP_LOGI(TAG, "T3: USB %s", mounted ? "verbunden" : "getrennt");
            if (!mounted) { lost_mid_sync = s_sess.authed; session_reset("USB getrennt"); }
            s_connected = mounted;
            mounted_prev = mounted;
            if (mounted) lost_mid_sync = false;
            if (mounted) app_post(EV_SYNC_STATE, SYNC_UI_USB_ATTACHED);
        }
        if (!mounted) {
            axp2101_status_t ps = {0};
            bool vbus = axp2101_get_status(&ps) == ESP_OK && ps.vbus_present;
            int64_t now = esp_timer_get_time();
            if (vbus != vbus_prev) {
                ESP_LOGI(TAG, "T3: Kabel %s", vbus ? "eingesteckt" : "abgezogen");
                vbus_prev = vbus;
                vbus_since = last_retry = now;
                retries = 0;
                lost_mid_sync = false;
                if (vbus) {
                    power_keep_awake(WAKE_USB, true);   /* erst wach, dann neu anmelden */
                    awake = true;
                    tud_disconnect();
                    vTaskDelay(pdMS_TO_TICKS(100));
                    tud_connect();
                }
            } else if (vbus && now - last_retry > VBUS_RETRY_US && now - vbus_since < VBUS_AWAKE_US) {
                ESP_LOGW(TAG, "T3: Kabel steckt, aber keine Verbindung – neu anmelden (%d)", ++retries);
                last_retry = now;
                tud_disconnect();
                vTaskDelay(pdMS_TO_TICKS(100));
                tud_connect();
            }
            /* Abbruch mitten im Abgleich (10.12.): Kabel steckt, die Verbindung riss während eines
             * angemeldeten Abgleichs ab und kommt trotz Neuanmeldung nicht zurück. Half bisher nur ein
             * Neustart – das macht der Rekorder jetzt selbst. Nicht bei bloßem Ruhezustand des Busses
             * (Handy-Display aus: tud_mounted() bleibt wahr) und nie während einer Aufnahme. */
            if (vbus && lost_mid_sync && !tud_mounted() && now - vbus_since >= VBUS_AWAKE_US && !recorder_active()) {
                ESP_LOGE(TAG, "T3: USB kommt nicht zur\xC3\xBC" "ck \xE2\x80\x93 Neustart");
                power_note_problem("usb_kommt_nicht_zurueck_neustart");
                vTaskDelay(pdMS_TO_TICKS(200));
                esp_restart();
            }
            bool want = vbus && now - vbus_since < VBUS_AWAKE_US;
            if (want != awake) { power_keep_awake(WAKE_USB, want); awake = want; }
            vTaskDelay(pdMS_TO_TICKS(want ? 200 : 1000));
            continue;
        }
        /* Verbunden: wach bleiben, damit USB und Abgleich flüssig laufen (Akku lädt ohnehin) */
        if (!awake) { power_keep_awake(WAKE_USB, true); awake = true; }
        vbus_since = esp_timer_get_time();   /* nach Trennung zählt die 30-s-Frist neu */

        uint32_t n = tud_vendor_available() ? tud_vendor_read(chunk, sizeof(chunk)) : 0;
        if (n == 0) {
            if (s_sess.authed && last_rx && esp_timer_get_time() - last_rx > IDLE_RESET_US) {
                session_reset("keine Daten");
                last_rx = 0;
            }
            vTaskDelay(pdMS_TO_TICKS(2));
            continue;
        }
        last_rx = esp_timer_get_time();
        size_t pos = 0;
        while (pos < n) {
            size_t used = 0;
            sp_frame_t f;
            sp_result_t r = sp_parser_feed(&s_parser, chunk + pos, n - pos, &used, &f);
            pos += used;
            if (r == SP_FRAME && ble_link_busy())
                sync_session_send_error(&s_sess, f.seq, f.type, "busy", "Abgleich l\xC3\xA4uft gerade per Bluetooth");
            else if (r == SP_FRAME) sync_session_handle(&s_sess, &f);
            else if (r == SP_BAD_CRC) sync_session_send_error(&s_sess, 0, 0, "bad_frame", "CRC-Fehler");
            else if (r == SP_TOO_LONG) sync_session_send_error(&s_sess, 0, 0, "bad_frame", "Rahmen zu lang");
            else break;   /* SP_NEED_MORE */
        }
    }
}

esp_err_t usb_link_start(void)
{
    s_rx_buf = heap_caps_malloc(SP_HDR_LEN + SP_MAX_PAYLOAD + SP_CRC_LEN, MALLOC_CAP_SPIRAM);
    s_tx_buf = heap_caps_malloc(SYNC_TX_CAP, MALLOC_CAP_SPIRAM);
    if (!s_rx_buf || !s_tx_buf) return ESP_ERR_NO_MEM;

    sync_device_ops(&s_ops);
    s_ops.send = usb_send;
    sync_session_init(&s_sess, &s_ops, s_tx_buf, SYNC_TX_CAP);
    sp_parser_init(&s_parser, s_rx_buf, SP_HDR_LEN + SP_MAX_PAYLOAD + SP_CRC_LEN);

    tinyusb_config_t cfg = TINYUSB_DEFAULT_CONFIG();
    cfg.pm_lock_enable = true;   /* bei aktivem Bus kein Leichtschlaf, im Suspend schon */
    esp_err_t err = tinyusb_driver_install(&cfg);
    if (err != ESP_OK) return err;

    const tinyusb_config_cdcacm_t acm = {
        .cdc_port = TINYUSB_CDC_ACM_0,
        .callback_line_state_changed = on_line_state,
        .callback_line_coding_changed = on_line_coding,
    };
    err = tinyusb_cdcacm_init(&acm);
    if (err != ESP_OK) return err;
    /* Logs und stdin/stdout ab jetzt über den CDC-Kanal */
    tinyusb_console_init(TINYUSB_CDC_ACM_0);

    xTaskCreatePinnedToCore(vendor_task, "usbsync", 6144, NULL, 7, NULL, 0);
    ESP_LOGI(TAG, "USB bereit: CDC (Log) + Vendor (Abgleich)");
    return ESP_OK;
}

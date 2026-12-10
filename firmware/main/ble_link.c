/*
 * Abgleich über Bluetooth LE (Phase 6).
 *
 * Derselbe Byte-Strom wie über USB (docs/protocol.md), nur über GATT:
 *   Dienst  RX: Schreiben (Handy -> Rekorder, verschlüsselt nötig)
 *           TX: Benachrichtigen (Rekorder -> Handy)
 *
 * Bluetooth läuft nur auf Anforderung (Taste 1 (BOOT) doppelt / „Abgleichen“): Stack starten, ca. 2 min
 * werben, nach dem Abgleich bzw. Zeitablauf Stack und Controller wieder ganz abschalten –
 * im Ruhezustand kostet Bluetooth damit nichts.
 *
 * Sicherheit: Schreiben nur über eine verschlüsselte Verbindung (LE Secure Connections,
 * einmalige Kopplung auf Bluetooth-Ebene). Ein neues Handy wird weiterhin nur per USB gekoppelt
 * (PAIR_REQUEST wird hier abgelehnt), danach gilt die gegenseitige HMAC-Anmeldung wie bei USB.
 */
#include "ble_link.h"
#include <string.h>
#include <stdio.h>
#include <stdarg.h>
#include <time.h>
#include <sys/stat.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/stream_buffer.h"
#include "freertos/idf_additions.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "esp_heap_caps.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include "core/sync_proto.h"
#include "core/sync_session.h"
#include "sync_device.h"
#include "usb_link.h"
#include "power.h"
#include "app.h"

static const char *TAG = "ble";

#define ADV_WINDOW_US    (120 * 1000000LL)   /* so lange erreichbar nach der Anforderung */
#define AFTER_BYE_US     (5 * 1000000LL)     /* nach fertigem Abgleich bald abschalten */
#define IDLE_RESET_US    (150 * 1000000LL)   /* angemeldet, aber keine Daten (Handy wartet auf Umwandlung) */
#define RX_BUF_SIZE      8192
#define SEND_TIMEOUT_US  (5 * 1000000LL)

void ble_store_config_init(void);

/* 128-Bit-UUIDs (zufällig erzeugt, Little Endian wie NimBLE sie erwartet)
 * Dienst: 5e7d0001-8c3a-4b8e-9f2d-6a1c2b3d4e5f, RX ...0002, TX ...0003 */
#define UUID128(last) BLE_UUID128_INIT(0x5f, 0x4e, 0x3d, 0x2b, 0x1c, 0x6a, 0x2d, 0x9f, \
                                       0x8e, 0x4b, 0x3a, 0x8c, last, 0x00, 0x7d, 0x5e)
static const ble_uuid128_t SVC_UUID = UUID128(0x01);
static const ble_uuid128_t RX_UUID  = UUID128(0x02);
static const ble_uuid128_t TX_UUID  = UUID128(0x03);

static TaskHandle_t s_task;
static StreamBufferHandle_t s_rx;
static sync_ops_t s_ops;
static sync_session_t s_sess;
static sp_parser_t s_parser;
static uint8_t *s_rx_frame, *s_tx_buf;

static volatile bool s_req;              /* Anforderung aus der Oberfläche */
static volatile bool s_on;               /* Stack läuft */
static volatile bool s_synced;           /* Host bereit (sync_cb) */
static volatile uint16_t s_conn = BLE_HS_CONN_HANDLE_NONE;
static volatile uint16_t s_mtu = 23;
static volatile bool s_disconnected;     /* Ereignis für die Arbeitsaufgabe */
static uint16_t s_tx_handle;
static uint8_t s_own_addr_type;
static int64_t s_until;                  /* Ende des Werbefensters */
static bool s_bye;                       /* Abgleich mit BYE beendet */

bool ble_link_active(void) { return s_on; }
bool ble_link_busy(void) { return s_conn != BLE_HS_CONN_HANDLE_NONE && s_sess.authed; }

/* ---------- GATT ---------- */

static int on_access(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    if (ctxt->op != BLE_GATT_ACCESS_OP_WRITE_CHR) return BLE_ATT_ERR_UNLIKELY;
    uint16_t len = OS_MBUF_PKTLEN(ctxt->om);
    if (xStreamBufferSpacesAvailable(s_rx) < len) return BLE_ATT_ERR_PREPARE_QUEUE_FULL;   /* Handy wiederholt */
    uint8_t buf[256];
    uint16_t off = 0;
    while (off < len) {
        uint16_t n = len - off > sizeof(buf) ? sizeof(buf) : len - off;
        if (os_mbuf_copydata(ctxt->om, off, n, buf) != 0) return BLE_ATT_ERR_UNLIKELY;
        xStreamBufferSend(s_rx, buf, n, 0);
        off += n;
    }
    if (s_task) xTaskNotifyGive(s_task);
    return 0;
}

static const struct ble_gatt_svc_def SVCS[] = {
    {
        .type = BLE_GATT_SVC_TYPE_PRIMARY,
        .uuid = &SVC_UUID.u,
        .characteristics = (struct ble_gatt_chr_def[]) {
            { .uuid = &RX_UUID.u, .access_cb = on_access,
              .flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_ENC },
            { .uuid = &TX_UUID.u, .access_cb = on_access, .val_handle = &s_tx_handle,
              .flags = BLE_GATT_CHR_F_NOTIFY },
            { 0 },
        },
    },
    { 0 },
};

/* ---------- GAP ---------- */

static int gap_event(struct ble_gap_event *ev, void *arg);

static void log_heap(const char *why);

/* ---------- Mitschnitt: solange Bluetooth an ist, geht das ganze Log auch nach /sdcard/ble.txt ----------
 * (ohne Kabel gibt es sonst keine Logs; Befehl „blelog“ zeigt die Datei) */
#define CAP_FILE   "/sdcard/ble.txt"
#define CAP_SIZE   (32 * 1024)
#define CAP_MAXF   (256 * 1024)
static char *s_cap;
static size_t s_cap_len;
static volatile bool s_capturing;
static vprintf_like_t s_prev_vprintf;
static portMUX_TYPE s_cap_mux = portMUX_INITIALIZER_UNLOCKED;

static int cap_vprintf(const char *fmt, va_list ap)
{
    if (s_capturing && s_cap) {
        char line[200];
        va_list cp;
        va_copy(cp, ap);
        int n = vsnprintf(line, sizeof(line), fmt, cp);
        va_end(cp);
        if (n > 0) {
            if (n >= (int)sizeof(line)) n = sizeof(line) - 1;
            portENTER_CRITICAL(&s_cap_mux);
            if (s_cap_len + n <= CAP_SIZE) { memcpy(s_cap + s_cap_len, line, n); s_cap_len += n; }
            portEXIT_CRITICAL(&s_cap_mux);
        }
    }
    return s_prev_vprintf ? s_prev_vprintf(fmt, ap) : vprintf(fmt, ap);
}

/* Gepuffertes an die Datei anhängen (aus der Arbeitsaufgabe, nie aus dem Bluetooth-Stack) */
static void cap_flush(void)
{
    static char *tmp;
    if (!s_cap) return;
    if (!tmp) tmp = heap_caps_malloc(CAP_SIZE, MALLOC_CAP_SPIRAM);
    if (!tmp) return;
    portENTER_CRITICAL(&s_cap_mux);
    size_t n = s_cap_len;
    portEXIT_CRITICAL(&s_cap_mux);
    if (!n) return;
    portENTER_CRITICAL(&s_cap_mux);
    memcpy(tmp, s_cap, s_cap_len);
    n = s_cap_len;
    s_cap_len = 0;
    portEXIT_CRITICAL(&s_cap_mux);
    struct stat st;
    bool big = stat(CAP_FILE, &st) == 0 && st.st_size > CAP_MAXF;
    FILE *f = fopen(CAP_FILE, big ? "w" : "a");
    if (!f) return;
    fwrite(tmp, 1, n, f);
    fclose(f);
}

static void cap_start(void)
{
    if (!s_cap) s_cap = heap_caps_malloc(CAP_SIZE, MALLOC_CAP_SPIRAM);
    if (!s_cap) return;
    if (!s_prev_vprintf) s_prev_vprintf = esp_log_set_vprintf(cap_vprintf);
    s_cap_len = 0;
    s_capturing = true;
    time_t t = time(NULL);
    struct tm tm;
    localtime_r(&t, &tm);
    ESP_LOGI(TAG, "===== Bluetooth an %04d-%02d-%02d %02d:%02d:%02d =====", tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday,
             tm.tm_hour, tm.tm_min, tm.tm_sec);
}

static void cap_stop(void)
{
    s_capturing = false;
    cap_flush();
}

void ble_link_print_log(void)
{
    FILE *f = fopen(CAP_FILE, "r");
    printf("\nBLELOG BEGIN\n");
    if (f) {
        char b[256];
        size_t n;
        while ((n = fread(b, 1, sizeof(b), f)) > 0) fwrite(b, 1, n, stdout);
        fclose(f);
    } else printf("(keine Datei)\n");
    printf("\nBLELOG END\n");
    fflush(stdout);
}

static void advertise(void)
{
    if (!s_synced || s_conn != BLE_HS_CONN_HANDLE_NONE || ble_gap_adv_active()) return;
    struct ble_hs_adv_fields f = {0};
    f.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
    f.uuids128 = (ble_uuid128_t *)&SVC_UUID;
    f.num_uuids128 = 1;
    f.uuids128_is_complete = 1;
    int rc = ble_gap_adv_set_fields(&f);
    if (rc) { ESP_LOGE(TAG, "Werbedaten: %d", rc); return; }
    struct ble_hs_adv_fields sr = {0};
    const char *name = ble_svc_gap_device_name();
    sr.name = (const uint8_t *)name;
    sr.name_len = strlen(name);
    sr.name_is_complete = 1;
    ble_gap_adv_rsp_set_fields(&sr);

    struct ble_gap_adv_params p = {0};
    p.conn_mode = BLE_GAP_CONN_MODE_UND;
    p.disc_mode = BLE_GAP_DISC_MODE_GEN;
    p.itvl_min = BLE_GAP_ADV_ITVL_MS(100);
    p.itvl_max = BLE_GAP_ADV_ITVL_MS(150);
    rc = ble_gap_adv_start(s_own_addr_type, NULL, BLE_HS_FOREVER, &p, gap_event, NULL);
    if (rc) ESP_LOGE(TAG, "Werben fehlgeschlagen: %d", rc);
    else ESP_LOGI(TAG, "T6: Bluetooth wirbt");
}

static int gap_event(struct ble_gap_event *ev, void *arg)
{
    switch (ev->type) {
    case BLE_GAP_EVENT_CONNECT:
        if (ev->connect.status != 0) { advertise(); break; }
        s_conn = ev->connect.conn_handle;
        s_mtu = 23;
        ESP_LOGI(TAG, "T6: Handy verbunden");
        /* Nur Kopplung/Verschlüsselung anstoßen. Kein eigenes „LE Set Data Length“ / PHY-Wechsel mehr:
         * direkt nach dem Verbinden blieb die Bestätigung des Controllers aus (HCI-Zeitüberschreitung,
         * ogf 0x08 ocf 0x22), der Host trennte darauf die Verbindung (10.12.). Android handelt
         * Paketlänge und 2M-PHY selbst aus. */
        ble_gap_security_initiate(s_conn);
        break;
    case BLE_GAP_EVENT_DISCONNECT:
        ESP_LOGI(TAG, "T6: Handy getrennt (Grund %d = 0x%03x)", ev->disconnect.reason, ev->disconnect.reason);
        s_conn = BLE_HS_CONN_HANDLE_NONE;
        s_disconnected = true;
        if (s_task) xTaskNotifyGive(s_task);
        break;
    case BLE_GAP_EVENT_ENC_CHANGE:
        ESP_LOGI(TAG, "T6: Verschlüsselung %s", ev->enc_change.status == 0 ? "aktiv" : "fehlgeschlagen");
        break;
    case BLE_GAP_EVENT_MTU:
        s_mtu = ev->mtu.value;
        ESP_LOGI(TAG, "MTU %u", ev->mtu.value);
        break;
    case BLE_GAP_EVENT_REPEAT_PAIRING: {
        /* Handy hat seine Kopplung gelöscht: alte Schlüssel verwerfen, neu koppeln */
        struct ble_gap_conn_desc d;
        if (ble_gap_conn_find(ev->repeat_pairing.conn_handle, &d) == 0) ble_store_util_delete_peer(&d.peer_id_addr);
        return BLE_GAP_REPEAT_PAIRING_RETRY;
    }
    case BLE_GAP_EVENT_ADV_COMPLETE:
        break;
    case BLE_GAP_EVENT_SUBSCRIBE:
        ESP_LOGI(TAG, "Benachrichtigungen %s", ev->subscribe.cur_notify ? "an" : "aus");
        break;
    case BLE_GAP_EVENT_CONN_UPDATE:
        ESP_LOGI(TAG, "Verbindungsparameter: Status %d", ev->conn_update.status);
        break;
    case BLE_GAP_EVENT_NOTIFY_TX:      /* je gesendetem Paket – nicht protokollieren */
        break;
    default:
        ESP_LOGD(TAG, "GAP-Ereignis %d", ev->type);
        break;
    }
    return 0;
}

static void on_sync(void)
{
    ble_hs_util_ensure_addr(0);
    ble_hs_id_infer_auto(0, &s_own_addr_type);
    s_synced = true;
    advertise();
}

static void on_reset(int reason) { ESP_LOGW(TAG, "Host zurückgesetzt (%d)", reason); s_synced = false; }

static void host_task(void *arg)
{
    nimble_port_run();                   /* kehrt erst nach nimble_port_stop() zurück */
    nimble_port_freertos_deinit();
}

/* ---------- Senden ---------- */

static bool ble_send(void *ctx, const uint8_t *data, size_t len)
{
    int64_t t0 = esp_timer_get_time();
    size_t off = 0;
    while (off < len) {
        uint16_t conn = s_conn;
        if (conn == BLE_HS_CONN_HANDLE_NONE) return false;
        size_t chunk = s_mtu > 3 ? s_mtu - 3 : 20;
        if (chunk > len - off) chunk = len - off;
        struct os_mbuf *om = ble_hs_mbuf_from_flat(data + off, chunk);
        int rc = om ? ble_gatts_notify_custom(conn, s_tx_handle, om) : BLE_HS_ENOMEM;   /* verbraucht om immer */
        if (rc == 0) { off += chunk; continue; }
        if (rc != BLE_HS_ENOMEM && rc != BLE_HS_EBUSY) { ESP_LOGW(TAG, "Senden: %d", rc); return false; }
        if (esp_timer_get_time() - t0 > SEND_TIMEOUT_US) { ESP_LOGW(TAG, "Senden: Zeitüberschreitung"); return false; }
        vTaskDelay(pdMS_TO_TICKS(4));    /* Puffer voll: warten, bis der Controller sendet */
    }
    return true;
}

/* ---------- Ein/Aus ---------- */

static void session_reset(const char *why)
{
    bool was = s_sess.authed;
    if (was) ESP_LOGI(TAG, "T6: Sitzung beendet (%s)", why);
    sync_session_reset(&s_sess);
    sp_parser_init(&s_parser, s_rx_frame, SP_HDR_LEN + SP_MAX_PAYLOAD + SP_CRC_LEN);
    xStreamBufferReset(s_rx);
    sync_device_close();
    if (was) app_post(EV_SYNC_STATE, SYNC_UI_DISCONNECTED);
}

static bool stack_start(void)
{
    power_keep_awake(WAKE_BLE, true);
    esp_err_t err = nimble_port_init();
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "Bluetooth-Start fehlgeschlagen: %s", esp_err_to_name(err));
        power_keep_awake(WAKE_BLE, false);
        return false;
    }
    ble_hs_cfg.sync_cb = on_sync;
    ble_hs_cfg.reset_cb = on_reset;
    ble_hs_cfg.store_status_cb = ble_store_util_status_rr;
    ble_hs_cfg.sm_io_cap = BLE_SM_IO_CAP_NO_IO;      /* „Just Works“ mit Secure Connections */
    ble_hs_cfg.sm_bonding = 1;
    ble_hs_cfg.sm_mitm = 0;
    ble_hs_cfg.sm_sc = 1;
    ble_hs_cfg.sm_our_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
    ble_hs_cfg.sm_their_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;

    ble_svc_gap_init();
    ble_svc_gatt_init();
    ble_svc_gap_device_name_set("Sprachnotizen");
    if (ble_gatts_count_cfg(SVCS) || ble_gatts_add_svcs(SVCS)) ESP_LOGE(TAG, "GATT-Dienst nicht angelegt");
    ble_store_config_init();
    s_synced = false;
    s_conn = BLE_HS_CONN_HANDLE_NONE;
    s_disconnected = false;
    s_bye = false;
    nimble_port_freertos_init(host_task);
    s_on = true;
    log_heap("nach Bluetooth-Start");
    ESP_LOGI(TAG, "T6: Bluetooth an");
    app_post(EV_SYNC_STATE, SYNC_UI_BLE_ON);
    return true;
}

static void stack_stop(void)
{
    if (s_conn != BLE_HS_CONN_HANDLE_NONE) {
        ble_gap_terminate(s_conn, BLE_ERR_REM_USER_CONN_TERM);
        vTaskDelay(pdMS_TO_TICKS(200));
    }
    if (ble_gap_adv_active()) ble_gap_adv_stop();
    session_reset("Bluetooth aus");
    nimble_port_stop();
    nimble_port_deinit();
    s_on = false;
    s_synced = false;
    s_conn = BLE_HS_CONN_HANDLE_NONE;
    power_keep_awake(WAKE_BLE, false);
    ESP_LOGI(TAG, "T6: Bluetooth aus");
    cap_stop();
    app_post(EV_SYNC_STATE, SYNC_UI_BLE_OFF);
}

/* Diagnose: Bluetooth auch bei steckendem USB-Kabel (Befehl „bletest“), damit man am PC mitlesen kann */
static volatile bool s_ignore_usb;
static bool usb_blocks(void) { return usb_link_connected() && !s_ignore_usb; }

static void log_heap(const char *why)
{
    ESP_LOGI(TAG, "T6: Speicher %s: intern frei %u (min %u, grÃ¶Ãtes StÃ¼" "ck %u), DMA frei %u, PSRAM frei %u",
             why, (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL), (unsigned)heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL),
             (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL), (unsigned)heap_caps_get_free_size(MALLOC_CAP_DMA),
             (unsigned)heap_caps_get_free_size(MALLOC_CAP_SPIRAM));
}

static volatile bool s_dark;
bool ble_link_dark(void) { return s_dark; }

void ble_link_test(bool dark)
{
    s_ignore_usb = true;
    s_dark = dark;
    ble_link_request();
}

void ble_link_request(void)
{
    s_req = true;
    if (s_task) xTaskNotifyGive(s_task);
}

/* ---------- Arbeitsaufgabe: Start/Stopp, Daten an die Sitzung ---------- */

static void ble_task(void *arg)
{
    uint8_t chunk[256];
    int64_t last_rx = 0;
    for (;;) {
        if (!s_on) {
            ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
            if (!s_req) continue;
            s_req = false;
            if (usb_blocks()) { app_post(EV_SYNC_STATE, SYNC_UI_BLE_BUSY); continue; }
            cap_start();
            log_heap("vor Bluetooth-Start");
            if (!stack_start()) continue;
            s_until = esp_timer_get_time() + ADV_WINDOW_US;
            last_rx = 0;
        }

        ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(200));
        int64_t now = esp_timer_get_time();
        static int64_t next_heap;
        if (now > next_heap) { next_heap = now + 10000000; log_heap("Bluetooth an"); cap_flush(); }

        if (s_req) {                      /* erneut angefordert: Fenster verlängern */
            s_req = false;
            s_until = now + ADV_WINDOW_US;
            s_bye = false;
            advertise();
        }
        if (s_disconnected) {
            s_disconnected = false;
            session_reset("getrennt");
            if (s_bye) s_until = now + AFTER_BYE_US;   /* fertig: bald abschalten */
            else advertise();                         /* abgebrochen: Handy darf erneut */
        }

        size_t n;
        while ((n = xStreamBufferReceive(s_rx, chunk, sizeof(chunk), 0)) > 0) {
            last_rx = now;
            size_t pos = 0;
            while (pos < n) {
                size_t used = 0;
                sp_frame_t f;
                sp_result_t r = sp_parser_feed(&s_parser, chunk + pos, n - pos, &used, &f);
                pos += used;
                if (r == SP_FRAME) {
                    if (usb_blocks()) {
                        sync_session_send_error(&s_sess, f.seq, f.type, "busy", "Abgleich l\xC3\xA4uft gerade per USB");
                        continue;
                    }
                    if (f.type == SP_BYE) s_bye = true;
                    sync_session_handle(&s_sess, &f);
                } else if (r == SP_BAD_CRC) sync_session_send_error(&s_sess, 0, 0, "bad_frame", "CRC-Fehler");
                else if (r == SP_TOO_LONG) sync_session_send_error(&s_sess, 0, 0, "bad_frame", "Rahmen zu lang");
                else break;
            }
        }

        bool connected = s_conn != BLE_HS_CONN_HANDLE_NONE;
        if (connected && s_sess.authed && last_rx && now - last_rx > IDLE_RESET_US) {
            ESP_LOGW(TAG, "Keine Daten mehr – trenne");
            ble_gap_terminate(s_conn, BLE_ERR_REM_USER_CONN_TERM);
            last_rx = 0;
        }
        if (!connected && now > s_until) stack_stop();
    }
}

esp_err_t ble_link_init(void)
{
    s_rx_frame = heap_caps_malloc(SP_HDR_LEN + SP_MAX_PAYLOAD + SP_CRC_LEN, MALLOC_CAP_SPIRAM);
    s_tx_buf = heap_caps_malloc(SYNC_TX_CAP, MALLOC_CAP_SPIRAM);
    s_rx = xStreamBufferCreateWithCaps(RX_BUF_SIZE, 1, MALLOC_CAP_SPIRAM);   /* interner Speicher bleibt fürs Display */
    if (!s_rx_frame || !s_tx_buf || !s_rx) return ESP_ERR_NO_MEM;
    sync_device_ops(&s_ops);
    s_ops.send = ble_send;
    s_ops.pairing_disabled = true;
    sync_session_init(&s_sess, &s_ops, s_tx_buf, SYNC_TX_CAP);
    sp_parser_init(&s_parser, s_rx_frame, SP_HDR_LEN + SP_MAX_PAYLOAD + SP_CRC_LEN);
    return xTaskCreatePinnedToCore(ble_task, "blesync", 6144, NULL, 7, &s_task, 0) == pdPASS ? ESP_OK : ESP_FAIL;
}

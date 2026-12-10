/*
 * Abgleich-Sitzung auf dem Rekorder: verarbeitet Befehle des Handys (HELLO, Kopplung, AUTH, ...).
 * Unabhängig vom Transport (USB/BLE) und von SD/NVS/Anzeige – alles läuft über sync_ops_t.
 * Dadurch auf dem PC testbar (test_host/test_sync.c).
 */
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include "sync_proto.h"

#define SYNC_DEVICE_ID_LEN 40
#define SYNC_SECRET_LEN    32
#define SYNC_NAME_LEN      24
#define SYNC_MAX_PAIRS     2
#define SYNC_MAX_CHUNK     16384

typedef enum { SYNC_TYPE_WORK = 0, SYNC_TYPE_PRIVATE = 1 } sync_type_t;

typedef struct {
    char    device_id[SYNC_DEVICE_ID_LEN];
    uint8_t secret[SYNC_SECRET_LEN];
    uint8_t type;                       /* sync_type_t: welches Profil-Typ dieses Handy abgleicht */
    char    name[SYNC_NAME_LEN];
} sync_pair_t;

typedef struct {
    char     id[32];
    int64_t  created;
    uint32_t duration_ms;
    uint32_t size;                      /* Bytes der Audiodatei */
    uint8_t  type;                      /* Profil-Typ der Notiz */
    char     file[40];                  /* relativ zur SD, z. B. /rec/....wav */
} sync_note_info_t;

typedef enum { PAIR_NONE = 0, PAIR_PENDING, PAIR_ACCEPTED, PAIR_REJECTED } pair_state_t;

typedef enum {
    SYNC_EV_CONNECTED,   /* a = Profil-Typ */
    SYNC_EV_LISTED,      /* a = Anzahl wartender Notizen */
    SYNC_EV_PROGRESS,    /* a = erledigt, b = gesamt */
    SYNC_EV_DONE,        /* a = Anzahl übertragen */
    SYNC_EV_AUTH_FAILED,
} sync_event_t;

typedef struct {
    void *ctx;
    bool         (*pair_get)(void *ctx, const char *device_id, sync_pair_t *out);
    int          (*pair_count)(void *ctx);
    /* Kopplung am Gerät bestätigen lassen (Anzeige mit Code). 0 = gestartet */
    int          (*pair_begin)(void *ctx, const sync_pair_t *candidate, uint32_t code);
    pair_state_t (*pair_state)(void *ctx, const char *device_id);
    void         (*set_time)(void *ctx, int64_t unix_time);
    size_t       (*list_pending)(void *ctx, uint8_t type, sync_note_info_t *out, size_t max);
    bool         (*note_info)(void *ctx, const char *id, sync_note_info_t *out);
    int          (*read_audio)(void *ctx, const char *file, uint32_t offset, uint8_t *buf, uint32_t max);
    /* 1 = jetzt als übertragen markiert, 0 = war es schon, < 0 = Fehler */
    int          (*mark_transferred)(void *ctx, const char *id);
    /* Phase 5. Rückgabe 0 = ok, -2 = Notiz unbekannt, sonst < 0 = Fehler */
    int          (*put_text)(void *ctx, const char *id, const char *text, const char *category);
    int          (*delete_note)(void *ctx, const char *id);
    size_t       (*list_deleted)(void *ctx, uint8_t type, char (*ids)[32], size_t max);
    void         (*ack_deleted)(void *ctx, const char *id);
    void         (*random)(void *ctx, uint8_t *buf, size_t len);
    void         (*event)(void *ctx, sync_event_t ev, int a, int b);
    bool         (*send)(void *ctx, const uint8_t *data, size_t len);
    const char   *fw_version;
    const char   *serial;
    /* Bluetooth: Koppeln nur per USB (das Geheimnis soll nicht über Funk gehen) */
    bool          pairing_disabled;
} sync_ops_t;

typedef struct {
    const sync_ops_t *ops;
    uint8_t *tx;            /* Sendepuffer, mind. SP_HDR_LEN + 8 + SYNC_MAX_CHUNK + SP_CRC_LEN */
    size_t   tx_cap;
    bool     authed;
    uint8_t  type;
    char     device_id[SYNC_DEVICE_ID_LEN];
    uint8_t  secret[SYNC_SECRET_LEN];
    uint8_t  nonce_dev[16];
    bool     nonce_valid;
    int      listed, acked;
} sync_session_t;

#define SYNC_TX_CAP (SP_HDR_LEN + 8 + SYNC_MAX_CHUNK + SP_CRC_LEN)

void sync_session_init(sync_session_t *s, const sync_ops_t *ops, uint8_t *tx, size_t tx_cap);
void sync_session_reset(sync_session_t *s);   /* Verbindung getrennt */
void sync_session_handle(sync_session_t *s, const sp_frame_t *f);
/* Fehlerantwort für unlesbare Rahmen (falsche CRC usw.) */
void sync_session_send_error(sync_session_t *s, uint16_t seq, uint8_t req_type, const char *code, const char *msg);

const char *sync_type_str(uint8_t type);      /* "work" / "private" */
int         sync_type_parse(const char *s);   /* -1 bei unbekannt */

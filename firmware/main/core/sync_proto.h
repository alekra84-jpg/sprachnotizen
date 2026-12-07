/*
 * Abgleich-Protokoll, Rahmenebene (siehe docs/protocol.md). Gleich für USB und Bluetooth.
 *
 * Rahmen:  'S' 'N' | ver(1) | type(1) | seq(u16 LE) | flags(u16 LE) | len(u32 LE) | payload[len] | crc32(u32 LE)
 *          CRC32 (IEEE 802.3, wie zlib/java.util.zip.CRC32) über Kopf + Nutzdaten.
 */
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define SP_MAGIC0        'S'
#define SP_MAGIC1        'N'
#define SP_VERSION       1
#define SP_HDR_LEN       12
#define SP_CRC_LEN       4
#define SP_MAX_PAYLOAD   (64 * 1024)
#define SP_RESP          0x80   /* Antworttyp = Anfragetyp | 0x80 */

typedef enum {
    SP_HELLO        = 0x01,
    SP_PAIR_REQUEST = 0x02,
    SP_PAIR_STATUS  = 0x03,
    SP_AUTH_BEGIN   = 0x04,
    SP_AUTH         = 0x05,
    SP_SET_TIME     = 0x06,
    SP_LIST_PENDING = 0x10,
    SP_GET_AUDIO    = 0x11,
    SP_ACK_AUDIO    = 0x12,
    SP_PUT_TEXT     = 0x20,
    SP_PUT_UPDATE   = 0x21,
    SP_DELETE       = 0x22,
    SP_LIST_DELETED = 0x23,   /* am Rekorder gelöschte, schon übertragene Notizen (Phase 5) */
    SP_ACK_DELETED  = 0x24,
    SP_BYE          = 0x30,
    SP_AUDIO_DATA   = 0x91,   /* Antwort auf GET_AUDIO, binär */
    SP_ERROR        = 0xFF,
} sp_type_t;

typedef struct {
    uint8_t  version;
    uint8_t  type;
    uint16_t seq;
    uint16_t flags;
    uint32_t len;
    const uint8_t *payload;
} sp_frame_t;

uint32_t sp_crc32(uint32_t crc, const void *data, size_t len);   /* Start mit crc = 0 */

/* Rahmen erzeugen. Gibt die Gesamtlänge zurück, 0 wenn out zu klein. */
size_t sp_encode(uint8_t type, uint16_t seq, const void *payload, uint32_t len, uint8_t *out, size_t out_cap);

/* Zustandsbehafteter Parser: Bytes in beliebigen Stücken hineingeben. */
typedef enum { SP_NEED_MORE = 0, SP_FRAME, SP_BAD_CRC, SP_TOO_LONG } sp_result_t;

typedef struct {
    uint8_t *buf;          /* Puffer für Kopf + Nutzdaten + CRC, Größe cap */
    size_t   cap;
    size_t   have;
    uint32_t resyncs;      /* übersprungene Bytes (Statistik) */
} sp_parser_t;

void        sp_parser_init(sp_parser_t *p, uint8_t *buf, size_t cap);
/* Verarbeitet Bytes ab data; *used = verbrauchte Bytes. Bei SP_FRAME ist *f gültig bis zum nächsten Aufruf. */
sp_result_t sp_parser_feed(sp_parser_t *p, const uint8_t *data, size_t len, size_t *used, sp_frame_t *f);

/* Kopplungscode (6 Ziffern), auf Rekorder und Handy gleich berechnet:
 *   HMAC-SHA256(secret, "SN-PAIR" || device_id), erste 4 Byte big-endian mod 1 000 000 */
uint32_t sp_pair_code(const uint8_t *secret, size_t secret_len, const char *device_id);

/* Gegenseitige Anmeldung (Challenge-Response):
 *   Handy-Nachweis   = HMAC(secret, "SN-AUTH-APP" || nonce_dev || nonce_app || device_id)
 *   Rekorder-Nachweis = HMAC(secret, "SN-AUTH-DEV" || nonce_app || nonce_dev || device_id) */
void sp_auth_mac(const uint8_t *secret, size_t secret_len, bool from_app,
                 const uint8_t nonce_dev[16], const uint8_t nonce_app[16], const char *device_id, uint8_t out[32]);

/* Base64 (Standardalphabet, mit '='). Rückgabe: Länge, 0 bei Fehler. */
size_t sp_b64_encode(const uint8_t *in, size_t len, char *out, size_t out_cap);
size_t sp_b64_decode(const char *in, uint8_t *out, size_t out_cap);

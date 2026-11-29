#include "sync_proto.h"
#include <string.h>
#include "sha256.h"

/* ---------- CRC32 (IEEE, reflektiert, Polynom 0xEDB88320) ---------- */

uint32_t sp_crc32(uint32_t crc, const void *data, size_t len)
{
    static uint32_t table[256];
    static int ready;
    if (!ready) {
        for (uint32_t i = 0; i < 256; i++) {
            uint32_t c = i;
            for (int k = 0; k < 8; k++) c = (c & 1) ? 0xEDB88320u ^ (c >> 1) : c >> 1;
            table[i] = c;
        }
        ready = 1;
    }
    const uint8_t *p = data;
    crc = ~crc;
    while (len--) crc = table[(crc ^ *p++) & 0xFF] ^ (crc >> 8);
    return ~crc;
}

static void put16(uint8_t *p, uint16_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
static void put32(uint8_t *p, uint32_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); p[2] = (uint8_t)(v >> 16); p[3] = (uint8_t)(v >> 24); }
static uint16_t get16(const uint8_t *p) { return (uint16_t)(p[0] | p[1] << 8); }
static uint32_t get32(const uint8_t *p) { return (uint32_t)p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24; }

size_t sp_encode(uint8_t type, uint16_t seq, const void *payload, uint32_t len, uint8_t *out, size_t out_cap)
{
    size_t total = SP_HDR_LEN + (size_t)len + SP_CRC_LEN;
    if (len > SP_MAX_PAYLOAD || total > out_cap) return 0;
    out[0] = SP_MAGIC0; out[1] = SP_MAGIC1; out[2] = SP_VERSION; out[3] = type;
    put16(out + 4, seq);
    put16(out + 6, 0);
    put32(out + 8, len);
    if (len) memmove(out + SP_HDR_LEN, payload, len);
    put32(out + SP_HDR_LEN + len, sp_crc32(0, out, SP_HDR_LEN + len));
    return total;
}

/* ---------- Parser ---------- */

void sp_parser_init(sp_parser_t *p, uint8_t *buf, size_t cap)
{
    p->buf = buf;
    p->cap = cap;
    p->have = 0;
    p->resyncs = 0;
}

/* Verwirft Bytes bis zum nächsten möglichen Rahmenanfang */
static void resync(sp_parser_t *p, size_t skip)
{
    size_t i = skip;
    while (i < p->have && p->buf[i] != SP_MAGIC0) i++;
    p->resyncs += (uint32_t)i;
    memmove(p->buf, p->buf + i, p->have - i);
    p->have -= i;
}

sp_result_t sp_parser_feed(sp_parser_t *p, const uint8_t *data, size_t len, size_t *used, sp_frame_t *f)
{
    size_t u = 0;
    for (;;) {
        /* Kopf vollständig? */
        if (p->have >= 2 && (p->buf[0] != SP_MAGIC0 || p->buf[1] != SP_MAGIC1)) { resync(p, 1); continue; }
        if (p->have == 1 && p->buf[0] != SP_MAGIC0) { resync(p, 1); continue; }

        size_t need;
        if (p->have < SP_HDR_LEN) {
            need = SP_HDR_LEN;
        } else {
            uint32_t plen = get32(p->buf + 8);
            if (plen > SP_MAX_PAYLOAD || SP_HDR_LEN + (size_t)plen + SP_CRC_LEN > p->cap) {
                resync(p, 1);
                *used = u;
                return SP_TOO_LONG;
            }
            need = SP_HDR_LEN + plen + SP_CRC_LEN;
        }
        if (p->have >= need && p->have >= SP_HDR_LEN) {
            uint32_t plen = get32(p->buf + 8);
            uint32_t crc = get32(p->buf + SP_HDR_LEN + plen);
            if (crc != sp_crc32(0, p->buf, SP_HDR_LEN + plen)) {
                resync(p, 1);
                *used = u;
                return SP_BAD_CRC;
            }
            f->version = p->buf[2];
            f->type = p->buf[3];
            f->seq = get16(p->buf + 4);
            f->flags = get16(p->buf + 6);
            f->len = plen;
            f->payload = p->buf + SP_HDR_LEN;
            /* Rahmen bleibt bis zum nächsten Aufruf im Puffer; danach entfernen */
            p->have = 0;          /* nächster Aufruf beginnt leer (Rest wurde noch nicht gelesen) */
            *used = u;
            return SP_FRAME;
        }
        if (u >= len) { *used = u; return SP_NEED_MORE; }
        size_t take = need - p->have;
        if (take > len - u) take = len - u;
        memcpy(p->buf + p->have, data + u, take);
        p->have += take;
        u += take;
    }
}

/* ---------- Kopplung und Anmeldung ---------- */

uint32_t sp_pair_code(const uint8_t *secret, size_t secret_len, const char *device_id)
{
    const void *parts[2] = { "SN-PAIR", device_id };
    size_t lens[2] = { 7, strlen(device_id) };
    uint8_t mac[32];
    hmac_sha256_parts(secret, secret_len, parts, lens, 2, mac);
    uint32_t v = (uint32_t)mac[0] << 24 | (uint32_t)mac[1] << 16 | (uint32_t)mac[2] << 8 | mac[3];
    return v % 1000000u;
}

void sp_auth_mac(const uint8_t *secret, size_t secret_len, bool from_app,
                 const uint8_t nonce_dev[16], const uint8_t nonce_app[16], const char *device_id, uint8_t out[32])
{
    const void *parts[4];
    size_t lens[4];
    parts[0] = from_app ? "SN-AUTH-APP" : "SN-AUTH-DEV";
    lens[0] = 11;
    parts[1] = from_app ? nonce_dev : nonce_app;
    parts[2] = from_app ? nonce_app : nonce_dev;
    lens[1] = lens[2] = 16;
    parts[3] = device_id;
    lens[3] = strlen(device_id);
    hmac_sha256_parts(secret, secret_len, parts, lens, 4, out);
}

/* ---------- Base64 ---------- */

static const char B64[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

size_t sp_b64_encode(const uint8_t *in, size_t len, char *out, size_t out_cap)
{
    size_t need = (len + 2) / 3 * 4;
    if (need + 1 > out_cap) return 0;
    size_t o = 0;
    for (size_t i = 0; i < len; i += 3) {
        uint32_t v = (uint32_t)in[i] << 16 | (i + 1 < len ? (uint32_t)in[i + 1] << 8 : 0) | (i + 2 < len ? in[i + 2] : 0);
        out[o++] = B64[(v >> 18) & 63];
        out[o++] = B64[(v >> 12) & 63];
        out[o++] = i + 1 < len ? B64[(v >> 6) & 63] : '=';
        out[o++] = i + 2 < len ? B64[v & 63] : '=';
    }
    out[o] = 0;
    return o;
}

static int b64val(char c)
{
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return c - 'a' + 26;
    if (c >= '0' && c <= '9') return c - '0' + 52;
    if (c == '+') return 62;
    if (c == '/') return 63;
    return -1;
}

size_t sp_b64_decode(const char *in, uint8_t *out, size_t out_cap)
{
    size_t n = strlen(in);
    if (n % 4) return 0;
    size_t o = 0;
    for (size_t i = 0; i < n; i += 4) {
        int a = b64val(in[i]), b = b64val(in[i + 1]);
        int c = in[i + 2] == '=' ? 0 : b64val(in[i + 2]);
        int d = in[i + 3] == '=' ? 0 : b64val(in[i + 3]);
        if (a < 0 || b < 0 || c < 0 || d < 0) return 0;
        uint32_t v = (uint32_t)a << 18 | (uint32_t)b << 12 | (uint32_t)c << 6 | (uint32_t)d;
        if (o >= out_cap) return 0;
        out[o++] = (uint8_t)(v >> 16);
        if (in[i + 2] != '=') { if (o >= out_cap) return 0; out[o++] = (uint8_t)(v >> 8); }
        if (in[i + 3] != '=') { if (o >= out_cap) return 0; out[o++] = (uint8_t)v; }
    }
    return o;
}

/* SHA-256 und HMAC-SHA-256 (FIPS 180-4, RFC 2104), plattformunabhängig – auf ESP und PC identisch. */
#pragma once
#include <stddef.h>
#include <stdint.h>

typedef struct {
    uint32_t h[8];
    uint64_t len;
    uint8_t  buf[64];
    size_t   used;
} sha256_ctx_t;

void sha256_init(sha256_ctx_t *c);
void sha256_update(sha256_ctx_t *c, const void *data, size_t len);
void sha256_final(sha256_ctx_t *c, uint8_t out[32]);
void sha256(const void *data, size_t len, uint8_t out[32]);

/* HMAC über die Verkettung mehrerer Teile (parts[i], lens[i]) */
void hmac_sha256_parts(const uint8_t *key, size_t key_len, const void *const *parts, const size_t *lens, int n,
                       uint8_t out[32]);
void hmac_sha256(const uint8_t *key, size_t key_len, const void *msg, size_t msg_len, uint8_t out[32]);
/* Vergleich in konstanter Zeit */
int  ct_equal(const uint8_t *a, const uint8_t *b, size_t n);

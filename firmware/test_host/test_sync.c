/*
 * Tests: SHA-256/HMAC, CRC32, Base64, Rahmen-Parser, Abgleich-Sitzung
 * (Kopplung, abgelehntes/fremdes Handy, Anmeldung, Profiltrennung, Audio in Blöcken).
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "sha256.h"
#include "sync_proto.h"
#include "sync_session.h"
#include "cJSON.h"

static int g_fail, g_run;
#define CHECK(c) do { g_run++; if (!(c)) { g_fail++; printf("FEHLER %s:%d: %s\n", __FILE__, __LINE__, #c); } } while (0)

static void hex(const uint8_t *d, size_t n, char *out) { for (size_t i = 0; i < n; i++) sprintf(out + 2 * i, "%02x", d[i]); }

/* ---------- Kryptografie & Kodierung ---------- */

static void test_crypto(void)
{
    uint8_t h[32]; char s[65];
    sha256("abc", 3, h); hex(h, 32, s);
    CHECK(strcmp(s, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad") == 0);
    sha256("", 0, h); hex(h, 32, s);
    CHECK(strcmp(s, "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855") == 0);
    /* 1 Mio. 'a' über mehrere update-Aufrufe */
    sha256_ctx_t c; sha256_init(&c);
    char a[1000]; memset(a, 'a', sizeof a);
    for (int i = 0; i < 1000; i++) sha256_update(&c, a, sizeof a);
    sha256_final(&c, h); hex(h, 32, s);
    CHECK(strcmp(s, "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0") == 0);
    /* RFC 4231, Testfall 2 */
    hmac_sha256((const uint8_t *)"Jefe", 4, "what do ya want for nothing?", 28, h); hex(h, 32, s);
    CHECK(strcmp(s, "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843") == 0);
    /* RFC 4231, Testfall 6: Schlüssel länger als Blockgröße */
    uint8_t key[131]; memset(key, 0xaa, sizeof key);
    const char *m = "Test Using Larger Than Block-Size Key - Hash Key First";
    hmac_sha256(key, sizeof key, m, strlen(m), h); hex(h, 32, s);
    CHECK(strcmp(s, "60e431591ee0b67f0d8a26aacbf5b77f8e0bc6213728c5140546040f0ee37f54") == 0);

    CHECK(sp_crc32(0, "123456789", 9) == 0xCBF43926u);
    CHECK(sp_crc32(sp_crc32(0, "1234", 4), "56789", 5) == 0xCBF43926u);

    char b64[64]; uint8_t back[32];
    CHECK(sp_b64_encode((const uint8_t *)"foobar", 6, b64, sizeof b64) == 8 && strcmp(b64, "Zm9vYmFy") == 0);
    CHECK(sp_b64_encode((const uint8_t *)"fo", 2, b64, sizeof b64) == 4 && strcmp(b64, "Zm8=") == 0);
    CHECK(sp_b64_decode("Zm8=", back, sizeof back) == 2 && memcmp(back, "fo", 2) == 0);
    CHECK(sp_b64_decode("Zm9vYg==", back, sizeof back) == 4 && memcmp(back, "foob", 4) == 0);
    CHECK(sp_b64_decode("Zm9", back, sizeof back) == 0);
    CHECK(sp_b64_decode("Zm9v!!==", back, sizeof back) == 0);
}

/* Gemeinsame Testvektoren für Firmware und App (docs/protocol.md, Android-Unit-Test) */
static void test_vectors(void)
{
    uint8_t secret[32], nd[16], na[16], mac[32];
    for (int i = 0; i < 32; i++) secret[i] = (uint8_t)i;
    for (int i = 0; i < 16; i++) { nd[i] = (uint8_t)(0x10 + i); na[i] = (uint8_t)(0x20 + i); }
    const char *dev = "test-device-0001";
    uint32_t code = sp_pair_code(secret, 32, dev);
    char s[65];
    printf("Testvektor Kopplungscode: %06u\n", code);
    sp_auth_mac(secret, 32, true, nd, na, dev, mac); hex(mac, 32, s);
    printf("Testvektor AUTH Handy:    %s\n", s);
    sp_auth_mac(secret, 32, false, nd, na, dev, mac); hex(mac, 32, s);
    printf("Testvektor AUTH Rekorder: %s\n", s);
    uint8_t fr[64];
    size_t n = sp_encode(SP_HELLO, 7, "{}", 2, fr, sizeof fr);
    hex(fr, n, s);
    printf("Testvektor Rahmen HELLO:  %s\n", s);
    CHECK(code < 1000000);
    CHECK(n == 18);
}

/* ---------- Rahmen-Parser ---------- */

static void test_parser(void)
{
    uint8_t a[128], b[128], stream[512], pbuf[256];
    size_t na = sp_encode(SP_HELLO, 1, "{\"x\":1}", 7, a, sizeof a);
    size_t nb = sp_encode(SP_LIST_PENDING, 2, "", 0, b, sizeof b);
    CHECK(na == SP_HDR_LEN + 7 + SP_CRC_LEN && nb == SP_HDR_LEN + SP_CRC_LEN);

    /* Müll + Rahmen A + Rahmen B, Byte für Byte eingespeist */
    size_t n = 0;
    memcpy(stream + n, "xxSZ\x00", 5); n += 5;
    memcpy(stream + n, a, na); n += na;
    memcpy(stream + n, b, nb); n += nb;
    sp_parser_t p; sp_parser_init(&p, pbuf, sizeof pbuf);
    int frames = 0; uint16_t seqs[2] = {0};
    for (size_t i = 0; i < n; i++) {
        size_t pos = i, used;
        sp_frame_t f;
        while (pos <= i) {
            sp_result_t r = sp_parser_feed(&p, stream + pos, i + 1 - pos, &used, &f);
            pos += used;
            if (r == SP_FRAME) { if (frames < 2) seqs[frames] = f.seq; frames++;
                if (f.seq == 1) CHECK(f.len == 7 && memcmp(f.payload, "{\"x\":1}", 7) == 0 && f.type == SP_HELLO); }
            if (r == SP_NEED_MORE) break;
        }
    }
    CHECK(frames == 2 && seqs[0] == 1 && seqs[1] == 2);
    CHECK(p.resyncs >= 4);

    /* Beide Rahmen in einem Stück */
    sp_parser_init(&p, pbuf, sizeof pbuf);
    memcpy(stream, a, na); memcpy(stream + na, b, nb);
    size_t pos = 0, used; sp_frame_t f; frames = 0;
    while (pos < na + nb) {
        sp_result_t r = sp_parser_feed(&p, stream + pos, na + nb - pos, &used, &f);
        pos += used;
        if (r == SP_FRAME) frames++;
        else if (r == SP_NEED_MORE) break;
    }
    CHECK(frames == 2);

    /* Kaputte CRC -> SP_BAD_CRC, danach wird der nächste gute Rahmen gefunden */
    sp_parser_init(&p, pbuf, sizeof pbuf);
    memcpy(stream, a, na); stream[SP_HDR_LEN + 2] ^= 0x55; memcpy(stream + na, b, nb);
    pos = 0; int bad = 0; frames = 0;
    while (pos < na + nb) {
        sp_result_t r = sp_parser_feed(&p, stream + pos, na + nb - pos, &used, &f);
        pos += used;
        if (r == SP_BAD_CRC) bad++;
        if (r == SP_FRAME) { frames++; CHECK(f.seq == 2); }
        if (r == SP_NEED_MORE) break;
    }
    CHECK(bad == 1 && frames == 1);

    /* Zu lang angekündigter Rahmen */
    uint8_t big[SP_HDR_LEN] = { 'S', 'N', 1, 1, 0, 0, 0, 0, 0xff, 0xff, 0x0f, 0 };
    sp_parser_init(&p, pbuf, sizeof pbuf);
    CHECK(sp_parser_feed(&p, big, sizeof big, &used, &f) == SP_TOO_LONG);
    /* Ausgabepuffer zu klein */
    CHECK(sp_encode(SP_HELLO, 1, "abc", 3, a, 10) == 0);
}

/* ---------- Abgleich-Sitzung mit nachgebildetem Rekorder ---------- */

typedef struct {
    sync_pair_t pairs[3]; int npairs;
    sync_pair_t cand; pair_state_t cand_state; bool cand_active;
    sync_note_info_t notes[4]; int nnotes; bool transferred[4];
    uint8_t audio[40000];
    int64_t time_set;
    int ev_connected, ev_listed, ev_progress, ev_done, ev_authfail;
    /* letzte Antwort */
    uint8_t last[SYNC_TX_CAP]; size_t last_len; uint8_t last_type; uint16_t last_seq; char last_json[4096];
    uint8_t rnd;
    char text[4][64]; char cat[4][16]; bool deleted[4];
    char tombs[2][32]; uint8_t tomb_type[2]; int ntombs;
} fake_t;

static fake_t F;

static bool f_pair_get(void *c, const char *id, sync_pair_t *o)
{ for (int i = 0; i < F.npairs; i++) if (!strcmp(F.pairs[i].device_id, id)) { *o = F.pairs[i]; return true; } return false; }
static int f_pair_count(void *c) { return F.npairs; }
static int f_pair_begin(void *c, const sync_pair_t *cand, uint32_t code) { F.cand = *cand; F.cand_state = PAIR_PENDING; F.cand_active = true; return 0; }
static pair_state_t f_pair_state(void *c, const char *id)
{ if (F.cand_active && !strcmp(F.cand.device_id, id)) return F.cand_state; sync_pair_t p; return f_pair_get(c, id, &p) ? PAIR_ACCEPTED : PAIR_NONE; }
static void f_set_time(void *c, int64_t t) { F.time_set = t; }
static size_t f_list(void *c, uint8_t type, sync_note_info_t *o, size_t max)
{ size_t n = 0; for (int i = 0; i < F.nnotes && n < max; i++) if (F.notes[i].type == type && !F.transferred[i]) o[n++] = F.notes[i]; return n; }
/* Bewusst unvollständig gefiltert: note_info liefert auch fremde Profile – die Sitzung muss selbst filtern */
static bool f_info(void *c, const char *id, sync_note_info_t *o)
{ for (int i = 0; i < F.nnotes; i++) if (!strcmp(F.notes[i].id, id)) { *o = F.notes[i]; return true; } return false; }
static int f_read(void *c, const char *file, uint32_t off, uint8_t *buf, uint32_t max)
{ if (off + max > sizeof F.audio) return -1; memcpy(buf, F.audio + off, max); return (int)max; }
static int f_mark(void *c, const char *id)
{ for (int i = 0; i < F.nnotes; i++) if (!strcmp(F.notes[i].id, id)) { int r = F.transferred[i] ? 0 : 1; F.transferred[i] = true; return r; } return -1; }
static int f_find(const char *id) { for (int i = 0; i < F.nnotes; i++) if (!F.deleted[i] && !strcmp(F.notes[i].id, id)) return i; return -1; }
static int f_put_text(void *c, const char *id, const char *t, const char *cat)
{ int i = f_find(id); if (i < 0) return -2; snprintf(F.text[i], 64, "%s", t); snprintf(F.cat[i], 16, "%s", cat); return 0; }
static int f_delete(void *c, const char *id) { int i = f_find(id); if (i < 0) return -2; F.deleted[i] = true; return 0; }
static size_t f_list_deleted(void *c, uint8_t type, char (*ids)[32], size_t max)
{ size_t n = 0; for (int i = 0; i < F.ntombs && n < max; i++) if (F.tomb_type[i] == type) strcpy(ids[n++], F.tombs[i]); return n; }
static void f_ack_deleted(void *c, const char *id)
{ for (int i = 0; i < F.ntombs; i++) if (!strcmp(F.tombs[i], id)) { F.tombs[i][0] = 0; F.tomb_type[i] = 99; } }
static void f_random(void *c, uint8_t *b, size_t n) { for (size_t i = 0; i < n; i++) b[i] = F.rnd++; }
static void f_event(void *c, sync_event_t e, int a, int b)
{
    switch (e) {
    case SYNC_EV_CONNECTED:   F.ev_connected++; break;
    case SYNC_EV_LISTED:      F.ev_listed = a; break;
    case SYNC_EV_PROGRESS:    F.ev_progress = a; break;
    case SYNC_EV_DONE:        F.ev_done = a + 1; break;
    case SYNC_EV_AUTH_FAILED: F.ev_authfail++; break;
    }
}
static bool f_send(void *c, const uint8_t *d, size_t n)
{
    uint8_t pb[SYNC_TX_CAP]; sp_parser_t p; sp_parser_init(&p, pb, sizeof pb);
    size_t used; sp_frame_t f;
    CHECK(sp_parser_feed(&p, d, n, &used, &f) == SP_FRAME && used == n);
    F.last_type = f.type; F.last_seq = f.seq; F.last_len = f.len;
    memcpy(F.last, f.payload, f.len);
    size_t jl = f.len < sizeof F.last_json - 1 ? f.len : sizeof F.last_json - 1;
    memcpy(F.last_json, f.payload, jl); F.last_json[jl] = 0;
    return true;
}

static const sync_ops_t OPS = { NULL, f_pair_get, f_pair_count, f_pair_begin, f_pair_state, f_set_time, f_list, f_info,
                                f_read, f_mark, f_put_text, f_delete, f_list_deleted, f_ack_deleted, f_random, f_event, f_send, "0.3.0", "TEST01" };

static uint8_t g_tx[SYNC_TX_CAP];
static sync_session_t S;
static uint16_t g_seq;

static void req(uint8_t type, const char *json)
{
    uint8_t fr[1024];
    size_t n = sp_encode(type, ++g_seq, json, (uint32_t)strlen(json), fr, sizeof fr);
    sp_frame_t f = { SP_VERSION, type, g_seq, 0, (uint32_t)strlen(json), fr + SP_HDR_LEN };
    (void)n;
    F.last_type = 0;
    sync_session_handle(&S, &f);
    CHECK(F.last_seq == g_seq);
}

static bool resp_error(const char *code)
{
    if (F.last_type != SP_ERROR) return false;
    cJSON *o = cJSON_Parse(F.last_json);
    bool ok = o && !strcmp(cJSON_GetObjectItem(o, "error")->valuestring, code);
    cJSON_Delete(o);
    return ok;
}

static const char *jget(const char *key, char *buf, size_t len)
{
    cJSON *o = cJSON_Parse(F.last_json);
    cJSON *it = o ? cJSON_GetObjectItem(o, key) : NULL;
    buf[0] = 0;
    if (cJSON_IsString(it)) snprintf(buf, len, "%s", it->valuestring);
    else if (cJSON_IsBool(it)) snprintf(buf, len, "%s", cJSON_IsTrue(it) ? "true" : "false");
    cJSON_Delete(o);
    return buf;
}

/* Handy-Seite: vollständige Anmeldung, gibt true bei Erfolg */
static bool phone_auth(const char *dev, const uint8_t secret[32], bool tamper)
{
    char j[512], b[128], n64[32], m64[64];
    snprintf(j, sizeof j, "{\"device_id\":\"%s\"}", dev);
    req(SP_AUTH_BEGIN, j);
    if (F.last_type != (SP_AUTH_BEGIN | SP_RESP)) return false;
    uint8_t nd[16], na[16], mac[32];
    CHECK(sp_b64_decode(jget("nonce", b, sizeof b), nd, 16) == 16);
    for (int i = 0; i < 16; i++) na[i] = (uint8_t)(0xA0 + i);
    sp_auth_mac(secret, 32, true, nd, na, dev, mac);
    if (tamper) mac[0] ^= 1;
    sp_b64_encode(na, 16, n64, sizeof n64);
    sp_b64_encode(mac, 32, m64, sizeof m64);
    snprintf(j, sizeof j, "{\"device_id\":\"%s\",\"nonce\":\"%s\",\"mac\":\"%s\"}", dev, n64, m64);
    req(SP_AUTH, j);
    if (F.last_type != (SP_AUTH | SP_RESP)) return false;
    /* Rekorder-Nachweis prüfen (gegenseitige Anmeldung) */
    uint8_t dm[32], expect[32];
    CHECK(sp_b64_decode(jget("mac", b, sizeof b), dm, 32) == 32);
    sp_auth_mac(secret, 32, false, nd, na, dev, expect);
    CHECK(memcmp(dm, expect, 32) == 0);
    return true;
}

static void test_session(void)
{
    char j[512], b[128], s64[64];
    memset(&F, 0, sizeof F);
    for (size_t i = 0; i < sizeof F.audio; i++) F.audio[i] = (uint8_t)(i * 7 + 3);
    /* Zwei Notizen Arbeit, eine Privat */
    F.notes[0] = (sync_note_info_t){ "w1", 1000, 3000, 40000, SYNC_TYPE_WORK, "/rec/a.wav" };
    F.notes[1] = (sync_note_info_t){ "p1", 1100, 2000, 30000, SYNC_TYPE_PRIVATE, "/rec/b.wav" };
    F.notes[2] = (sync_note_info_t){ "w2", 1200, 1000, 100, SYNC_TYPE_WORK, "/rec/c.wav" };
    F.nnotes = 3;
    sync_session_init(&S, &OPS, g_tx, sizeof g_tx);

    const char *dev = "a1b2c3d4-0000-4000-8000-000000000001";
    uint8_t secret[32];
    for (int i = 0; i < 32; i++) secret[i] = (uint8_t)(100 + i);
    sp_b64_encode(secret, 32, s64, sizeof s64);

    /* HELLO eines unbekannten Handys */
    snprintf(j, sizeof j, "{\"proto\":1,\"device_id\":\"%s\"}", dev);
    req(SP_HELLO, j);
    CHECK(F.last_type == (SP_HELLO | SP_RESP) && !strcmp(jget("paired", b, sizeof b), "false"));

    /* Ohne Anmeldung keine Daten */
    req(SP_LIST_PENDING, "{}");
    CHECK(resp_error("auth_required"));
    req(SP_GET_AUDIO, "{\"id\":\"w1\"}");
    CHECK(resp_error("auth_required"));

    /* Unbekanntes Handy kann sich nicht anmelden */
    CHECK(!phone_auth(dev, secret, false));
    CHECK(resp_error("not_paired"));

    /* Kopplung als „work“: wartet auf Bestätigung am Gerät */
    snprintf(j, sizeof j, "{\"device_id\":\"%s\",\"profile\":\"work\",\"name\":\"Arbeitshandy\",\"secret\":\"%s\"}", dev, s64);
    req(SP_PAIR_REQUEST, j);
    CHECK(F.last_type == (SP_PAIR_REQUEST | SP_RESP) && !strcmp(jget("status", b, sizeof b), "pending"));
    CHECK(F.cand.type == SYNC_TYPE_WORK && !memcmp(F.cand.secret, secret, 32));
    snprintf(j, sizeof j, "{\"device_id\":\"%s\"}", dev);
    req(SP_PAIR_STATUS, j);
    CHECK(!strcmp(jget("status", b, sizeof b), "pending"));
    CHECK(!phone_auth(dev, secret, false));            /* noch nicht bestätigt */

    /* Bestätigung am Rekorder */
    F.pairs[F.npairs++] = F.cand; F.cand_state = PAIR_ACCEPTED;
    req(SP_PAIR_STATUS, j);
    CHECK(!strcmp(jget("status", b, sizeof b), "accepted"));

    /* Falscher Nachweis wird abgelehnt */
    CHECK(!phone_auth(dev, secret, true));
    CHECK(resp_error("auth_failed") && F.ev_authfail == 1);
    req(SP_LIST_PENDING, "{}");
    CHECK(resp_error("auth_required"));

    /* Fremdes Handy mit erratenem Geheimnis */
    uint8_t wrong[32]; memset(wrong, 0x42, 32);
    CHECK(!phone_auth(dev, wrong, false));
    CHECK(resp_error("auth_failed"));

    /* AUTH ohne vorheriges AUTH_BEGIN (Wiederholung) wird abgelehnt */
    req(SP_AUTH, "{\"device_id\":\"x\",\"nonce\":\"AAAAAAAAAAAAAAAAAAAAAA==\",\"mac\":\"AA==\"}");
    CHECK(resp_error("auth_failed"));

    /* Richtige Anmeldung */
    CHECK(phone_auth(dev, secret, false));
    CHECK(!strcmp(jget("profile", b, sizeof b), "work") && F.ev_connected == 1);

    req(SP_SET_TIME, "{\"unix\":1795952109}");
    CHECK(F.last_type == (SP_SET_TIME | SP_RESP) && F.time_set == 1795952109);
    req(SP_SET_TIME, "{\"unix\":5}");
    CHECK(resp_error("bad_request"));

    /* Profiltrennung: nur Arbeit-Notizen sichtbar */
    req(SP_LIST_PENDING, "{}");
    CHECK(F.last_type == (SP_LIST_PENDING | SP_RESP));
    CHECK(strstr(F.last_json, "\"w1\"") && strstr(F.last_json, "\"w2\"") && !strstr(F.last_json, "p1"));
    CHECK(F.ev_listed == 2);
    req(SP_GET_AUDIO, "{\"id\":\"p1\",\"offset\":0}");
    CHECK(resp_error("not_found"));
    req(SP_ACK_AUDIO, "{\"id\":\"p1\"}");
    CHECK(resp_error("not_found") && !F.transferred[1]);

    /* Audio in Blöcken holen und zusammensetzen */
    static uint8_t got[40000];
    uint32_t off = 0, total = 1;
    int chunks = 0;
    while (off < total) {
        snprintf(j, sizeof j, "{\"id\":\"w1\",\"offset\":%u,\"max\":16384}", off);
        req(SP_GET_AUDIO, j);
        CHECK(F.last_type == SP_AUDIO_DATA);
        uint32_t o = F.last[0] | F.last[1] << 8 | F.last[2] << 16 | (uint32_t)F.last[3] << 24;
        total = F.last[4] | F.last[5] << 8 | F.last[6] << 16 | (uint32_t)F.last[7] << 24;
        CHECK(o == off);
        memcpy(got + off, F.last + 8, F.last_len - 8);
        off += (uint32_t)(F.last_len - 8);
        if (++chunks > 10) break;
    }
    CHECK(chunks == 3 && total == 40000 && memcmp(got, F.audio, 40000) == 0);
    /* Wiederholung eines Blocks (nach Abbruch) liefert dieselben Daten */
    req(SP_GET_AUDIO, "{\"id\":\"w1\",\"offset\":16384,\"max\":100}");
    CHECK(F.last_type == SP_AUDIO_DATA && F.last_len == 108 && !memcmp(F.last + 8, F.audio + 16384, 100));
    /* Offset hinter dem Ende: leerer Block */
    req(SP_GET_AUDIO, "{\"id\":\"w1\",\"offset\":50000}");
    CHECK(F.last_type == SP_AUDIO_DATA && F.last_len == 8);

    req(SP_ACK_AUDIO, "{\"id\":\"w1\"}");
    CHECK(F.last_type == (SP_ACK_AUDIO | SP_RESP) && F.transferred[0] && F.ev_progress == 1);
    req(SP_ACK_AUDIO, "{\"id\":\"w1\"}");                /* wiederholbar */
    CHECK(F.last_type == (SP_ACK_AUDIO | SP_RESP) && F.ev_progress == 1);
    req(SP_LIST_PENDING, "{}");
    CHECK(!strstr(F.last_json, "\"w1\"") && strstr(F.last_json, "\"w2\""));

    /* Phase 5: Text zurück, Änderung, Löschen, Grabsteine */
    req(SP_PUT_TEXT, "{\"id\":\"w1\",\"text\":\"Milch kaufen\",\"category\":\"Einkauf\"}");
    CHECK(F.last_type == (SP_PUT_TEXT | SP_RESP) && !strcmp(F.text[0], "Milch kaufen") && !strcmp(F.cat[0], "Einkauf"));
    req(SP_PUT_UPDATE, "{\"id\":\"w1\",\"text\":\"Milch und Brot\",\"category\":\"einkauf\"}");
    CHECK(F.last_type == (SP_PUT_UPDATE | SP_RESP) && !strcmp(F.text[0], "Milch und Brot"));
    req(SP_PUT_TEXT, "{\"id\":\"w1\"}");
    CHECK(resp_error("bad_request"));
    req(SP_PUT_TEXT, "{\"id\":\"p1\",\"text\":\"x\"}");      /* fremdes Profil */
    CHECK(resp_error("not_found") && !F.text[1][0] && !F.text[2][0]);
    req(SP_DELETE, "{\"id\":\"p1\"}");
    CHECK(resp_error("not_found"));
    req(SP_DELETE, "{\"id\":\"w1\"}");
    CHECK(F.last_type == (SP_DELETE | SP_RESP) && F.deleted[0]);
    req(SP_DELETE, "{\"id\":\"w1\"}");
    CHECK(resp_error("not_found"));
    strcpy(F.tombs[0], "w9"); F.tomb_type[0] = SYNC_TYPE_WORK;
    strcpy(F.tombs[1], "p9"); F.tomb_type[1] = SYNC_TYPE_PRIVATE; F.ntombs = 2;
    req(SP_LIST_DELETED, "{}");
    CHECK(F.last_type == (SP_LIST_DELETED | SP_RESP) && strstr(F.last_json, "\"w9\"") && !strstr(F.last_json, "\"p9\""));
    req(SP_ACK_DELETED, "{\"id\":\"w9\"}");
    CHECK(F.last_type == (SP_ACK_DELETED | SP_RESP) && !F.tombs[0][0]);
    req(SP_LIST_DELETED, "{}");
    CHECK(!strstr(F.last_json, "\"w9\""));

    /* Unbekanntes sauber ablehnen */
    req(0x42, "{}");
    CHECK(resp_error("unknown_command"));
    req(SP_HELLO, "kein json");
    CHECK(resp_error("bad_request"));
    sp_frame_t f = { 9, SP_HELLO, 99, 0, 0, NULL };
    g_seq = 99; sync_session_handle(&S, &f);
    CHECK(resp_error("bad_version"));

    req(SP_BYE, "{}");
    CHECK(F.last_type == (SP_BYE | SP_RESP) && F.ev_done == 2);
    req(SP_LIST_PENDING, "{}");
    CHECK(resp_error("auth_required"));                 /* nach BYE abgemeldet */

    /* Zweites Handy (Privat) koppeln, drittes wird abgewiesen */
    const char *dev2 = "a1b2c3d4-0000-4000-8000-000000000002";
    uint8_t secret2[32]; for (int i = 0; i < 32; i++) secret2[i] = (uint8_t)(200 + i);
    char s64b[64]; sp_b64_encode(secret2, 32, s64b, sizeof s64b);
    snprintf(j, sizeof j, "{\"device_id\":\"%s\",\"profile\":\"private\",\"name\":\"Privat\",\"secret\":\"%s\"}", dev2, s64b);
    req(SP_PAIR_REQUEST, j);
    F.pairs[F.npairs++] = F.cand;
    CHECK(phone_auth(dev2, secret2, false) && !strcmp(jget("profile", b, sizeof b), "private"));
    req(SP_LIST_PENDING, "{}");
    CHECK(strstr(F.last_json, "\"p1\"") && !strstr(F.last_json, "\"w2\""));
    req(SP_GET_AUDIO, "{\"id\":\"w2\"}");
    CHECK(resp_error("not_found"));

    snprintf(j, sizeof j, "{\"device_id\":\"a1b2c3d4-0000-4000-8000-000000000003\",\"profile\":\"work\",\"secret\":\"%s\"}", s64);
    req(SP_PAIR_REQUEST, j);
    CHECK(resp_error("pair_full"));

    /* Abgelehnte Kopplung */
    F.npairs = 1;
    snprintf(j, sizeof j, "{\"device_id\":\"a1b2c3d4-0000-4000-8000-000000000004\",\"profile\":\"private\",\"secret\":\"%s\"}", s64b);
    req(SP_PAIR_REQUEST, j);
    F.cand_state = PAIR_REJECTED;
    req(SP_PAIR_STATUS, "{\"device_id\":\"a1b2c3d4-0000-4000-8000-000000000004\"}");
    CHECK(!strcmp(jget("status", b, sizeof b), "rejected"));
    F.cand_active = false;
    CHECK(!phone_auth("a1b2c3d4-0000-4000-8000-000000000004", secret2, false));
    CHECK(resp_error("not_paired"));

    /* Ungültige Kopplungsanfragen */
    req(SP_PAIR_REQUEST, "{\"device_id\":\"x\",\"profile\":\"work\",\"secret\":\"AA==\"}");
    CHECK(resp_error("bad_request"));
    snprintf(j, sizeof j, "{\"device_id\":\"%s\",\"profile\":\"urlaub\",\"secret\":\"%s\"}", dev2, s64);
    req(SP_PAIR_REQUEST, j);
    CHECK(resp_error("bad_request"));
}

int main(void)
{
    test_crypto();
    test_vectors();
    test_parser();
    test_session();
    printf("%d Prüfungen, %d fehlgeschlagen\n", g_run, g_fail);
    return g_fail ? 1 : 0;
}

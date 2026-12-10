#include "sync_session.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "cJSON.h"
#include "sha256.h"

#define PROTO_VERSION 1

const char *sync_type_str(uint8_t type) { return type == SYNC_TYPE_PRIVATE ? "private" : "work"; }

int sync_type_parse(const char *s)
{
    if (!s) return -1;
    if (strcmp(s, "work") == 0) return SYNC_TYPE_WORK;
    if (strcmp(s, "private") == 0) return SYNC_TYPE_PRIVATE;
    return -1;
}

void sync_session_init(sync_session_t *s, const sync_ops_t *ops, uint8_t *tx, size_t tx_cap)
{
    memset(s, 0, sizeof(*s));
    s->ops = ops;
    s->tx = tx;
    s->tx_cap = tx_cap;
}

void sync_session_reset(sync_session_t *s)
{
    const sync_ops_t *ops = s->ops;
    uint8_t *tx = s->tx;
    size_t cap = s->tx_cap;
    memset(s->secret, 0, sizeof(s->secret));
    sync_session_init(s, ops, tx, cap);
}

/* ---------- Senden ---------- */

static void send_raw(sync_session_t *s, uint8_t type, uint16_t seq, const void *payload, uint32_t len)
{
    size_t n = sp_encode(type, seq, payload, len, s->tx, s->tx_cap);
    if (n) s->ops->send(s->ops->ctx, s->tx, n);
}

static void send_json(sync_session_t *s, uint8_t type, uint16_t seq, cJSON *o)
{
    char *txt = cJSON_PrintUnformatted(o);
    cJSON_Delete(o);
    if (!txt) return;
    send_raw(s, type, seq, txt, (uint32_t)strlen(txt));
    free(txt);
}

void sync_session_send_error(sync_session_t *s, uint16_t seq, uint8_t req_type, const char *code, const char *msg)
{
    cJSON *o = cJSON_CreateObject();
    cJSON_AddStringToObject(o, "error", code);
    cJSON_AddStringToObject(o, "message", msg ? msg : "");
    cJSON_AddNumberToObject(o, "request", req_type);
    send_json(s, SP_ERROR, seq, o);
}

static cJSON *ok_obj(void)
{
    cJSON *o = cJSON_CreateObject();
    cJSON_AddBoolToObject(o, "ok", true);
    return o;
}

static const char *jstr(const cJSON *o, const char *key)
{
    const cJSON *it = cJSON_GetObjectItemCaseSensitive(o, key);
    return cJSON_IsString(it) ? it->valuestring : NULL;
}

static bool b64_field(const cJSON *o, const char *key, uint8_t *out, size_t want)
{
    const char *v = jstr(o, key);
    return v && sp_b64_decode(v, out, want) == want;
}

static void add_b64(cJSON *o, const char *key, const uint8_t *data, size_t len)
{
    char buf[64];
    sp_b64_encode(data, len, buf, sizeof(buf));
    cJSON_AddStringToObject(o, key, buf);
}

static bool valid_device_id(const char *id)
{
    if (!id) return false;
    size_t n = strlen(id);
    if (n < 8 || n >= SYNC_DEVICE_ID_LEN) return false;
    for (size_t i = 0; i < n; i++) {
        char c = id[i];
        if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '-')) return false;
    }
    return true;
}

/* ---------- Befehle ---------- */

static void on_hello(sync_session_t *s, uint16_t seq, const cJSON *req)
{
    sync_pair_t p;
    const char *dev = jstr(req, "device_id");
    bool paired = dev && s->ops->pair_get(s->ops->ctx, dev, &p);
    cJSON *o = cJSON_CreateObject();
    cJSON_AddNumberToObject(o, "proto", PROTO_VERSION);
    cJSON_AddStringToObject(o, "device", "Sprachnotizen Rekorder");
    cJSON_AddStringToObject(o, "fw", s->ops->fw_version);
    cJSON_AddStringToObject(o, "serial", s->ops->serial);
    cJSON_AddBoolToObject(o, "paired", paired);
    if (paired) cJSON_AddStringToObject(o, "profile", sync_type_str(p.type));
    cJSON_AddNumberToObject(o, "max_chunk", SYNC_MAX_CHUNK);
    send_json(s, SP_HELLO | SP_RESP, seq, o);
}

static void on_pair_request(sync_session_t *s, uint16_t seq, const cJSON *req)
{
    sync_pair_t cand = {0};
    const char *dev = jstr(req, "device_id");
    int type = sync_type_parse(jstr(req, "profile"));
    const char *name = jstr(req, "name");
    if (!valid_device_id(dev) || type < 0 || !b64_field(req, "secret", cand.secret, SYNC_SECRET_LEN)) {
        sync_session_send_error(s, seq, SP_PAIR_REQUEST, "bad_request", "device_id, profile, secret erforderlich");
        return;
    }
    strncpy(cand.device_id, dev, sizeof(cand.device_id) - 1);
    strncpy(cand.name, name ? name : "Handy", sizeof(cand.name) - 1);
    cand.type = (uint8_t)type;

    sync_pair_t existing;
    bool known = s->ops->pair_get(s->ops->ctx, dev, &existing);
    if (!known && s->ops->pair_count(s->ops->ctx) >= SYNC_MAX_PAIRS) {
        sync_session_send_error(s, seq, SP_PAIR_REQUEST, "pair_full",
                                "Schon zwei Handys gekoppelt. Am Rekorder im Menü eines entkoppeln.");
        return;
    }
    uint32_t code = sp_pair_code(cand.secret, SYNC_SECRET_LEN, cand.device_id);
    if (s->ops->pair_begin(s->ops->ctx, &cand, code) != 0) {
        sync_session_send_error(s, seq, SP_PAIR_REQUEST, "busy", "Kopplung nicht möglich");
        return;
    }
    cJSON *o = cJSON_CreateObject();
    cJSON_AddStringToObject(o, "status", "pending");
    send_json(s, SP_PAIR_REQUEST | SP_RESP, seq, o);
}

static void on_pair_status(sync_session_t *s, uint16_t seq, const cJSON *req)
{
    static const char *NAMES[] = { "none", "pending", "accepted", "rejected" };
    const char *dev = jstr(req, "device_id");
    pair_state_t st = dev ? s->ops->pair_state(s->ops->ctx, dev) : PAIR_NONE;
    cJSON *o = cJSON_CreateObject();
    cJSON_AddStringToObject(o, "status", NAMES[st]);
    send_json(s, SP_PAIR_STATUS | SP_RESP, seq, o);
}

static void on_auth_begin(sync_session_t *s, uint16_t seq, const cJSON *req)
{
    sync_pair_t p;
    const char *dev = jstr(req, "device_id");
    s->authed = false;
    s->nonce_valid = false;
    if (!dev || !s->ops->pair_get(s->ops->ctx, dev, &p)) {
        sync_session_send_error(s, seq, SP_AUTH_BEGIN, "not_paired", "Handy ist nicht gekoppelt");
        return;
    }
    s->ops->random(s->ops->ctx, s->nonce_dev, sizeof(s->nonce_dev));
    s->nonce_valid = true;
    strncpy(s->device_id, dev, sizeof(s->device_id) - 1);
    cJSON *o = cJSON_CreateObject();
    add_b64(o, "nonce", s->nonce_dev, 16);
    send_json(s, SP_AUTH_BEGIN | SP_RESP, seq, o);
}

static void on_auth(sync_session_t *s, uint16_t seq, const cJSON *req)
{
    sync_pair_t p;
    uint8_t nonce_app[16], mac[32], expect[32];
    const char *dev = jstr(req, "device_id");
    bool ok = s->nonce_valid && dev && strcmp(dev, s->device_id) == 0 &&
              s->ops->pair_get(s->ops->ctx, dev, &p) &&
              b64_field(req, "nonce", nonce_app, 16) && b64_field(req, "mac", mac, 32);
    if (ok) {
        sp_auth_mac(p.secret, SYNC_SECRET_LEN, true, s->nonce_dev, nonce_app, dev, expect);
        ok = ct_equal(mac, expect, 32);
    }
    s->nonce_valid = false;   /* jede Challenge nur einmal */
    if (!ok) {
        s->authed = false;
        s->ops->event(s->ops->ctx, SYNC_EV_AUTH_FAILED, 0, 0);
        sync_session_send_error(s, seq, SP_AUTH, "auth_failed", "Anmeldung fehlgeschlagen");
        return;
    }
    s->authed = true;
    s->type = p.type;
    memcpy(s->secret, p.secret, SYNC_SECRET_LEN);
    s->listed = s->acked = 0;
    uint8_t dev_mac[32];
    sp_auth_mac(p.secret, SYNC_SECRET_LEN, false, s->nonce_dev, nonce_app, dev, dev_mac);
    cJSON *o = ok_obj();
    add_b64(o, "mac", dev_mac, 32);
    cJSON_AddStringToObject(o, "profile", sync_type_str(p.type));
    send_json(s, SP_AUTH | SP_RESP, seq, o);
    s->ops->event(s->ops->ctx, SYNC_EV_CONNECTED, p.type, 0);
}

static void on_set_time(sync_session_t *s, uint16_t seq, const cJSON *req)
{
    const cJSON *t = cJSON_GetObjectItemCaseSensitive(req, "unix");
    if (!cJSON_IsNumber(t) || t->valuedouble < 1700000000.0) {
        sync_session_send_error(s, seq, SP_SET_TIME, "bad_request", "unix fehlt");
        return;
    }
    s->ops->set_time(s->ops->ctx, (int64_t)t->valuedouble);
    send_json(s, SP_SET_TIME | SP_RESP, seq, ok_obj());
}

#define LIST_MAX 64

static void on_list_pending(sync_session_t *s, uint16_t seq)
{
    sync_note_info_t *notes = malloc(sizeof(sync_note_info_t) * LIST_MAX);
    if (!notes) { sync_session_send_error(s, seq, SP_LIST_PENDING, "busy", "Speicher"); return; }
    size_t n = s->ops->list_pending(s->ops->ctx, s->type, notes, LIST_MAX);
    cJSON *o = cJSON_CreateObject();
    cJSON *arr = cJSON_AddArrayToObject(o, "notes");
    size_t shown = 0;
    for (size_t i = 0; i < n; i++) {
        if (notes[i].type != s->type) continue;   /* Profiltrennung: doppelt abgesichert */
        cJSON *e = cJSON_CreateObject();
        cJSON_AddStringToObject(e, "id", notes[i].id);
        cJSON_AddStringToObject(e, "profile", sync_type_str(notes[i].type));   /* App prüft selbst nach */
        cJSON_AddNumberToObject(e, "created", (double)notes[i].created);
        cJSON_AddNumberToObject(e, "duration", notes[i].duration_ms);
        cJSON_AddNumberToObject(e, "size", notes[i].size);
        cJSON_AddItemToArray(arr, e);
        shown++;
    }
    free(notes);
    /* Erneutes Auflisten (z. B. nach Abbruch) zählt den Fortschritt nicht zurück */
    s->listed = s->acked + (int)shown;
    send_json(s, SP_LIST_PENDING | SP_RESP, seq, o);
    s->ops->event(s->ops->ctx, SYNC_EV_LISTED, (int)shown, 0);
}

/* Notiz nachschlagen – Notizen anderer Profile sind für dieses Handy „nicht vorhanden“ */
static bool visible_note(sync_session_t *s, const char *id, sync_note_info_t *info)
{
    return id && s->ops->note_info(s->ops->ctx, id, info) && info->type == s->type;
}

static void on_get_audio(sync_session_t *s, uint16_t seq, const cJSON *req)
{
    sync_note_info_t info;
    const char *id = jstr(req, "id");
    const cJSON *off = cJSON_GetObjectItemCaseSensitive(req, "offset");
    const cJSON *mx = cJSON_GetObjectItemCaseSensitive(req, "max");
    if (!visible_note(s, id, &info)) {
        sync_session_send_error(s, seq, SP_GET_AUDIO, "not_found", "Notiz nicht gefunden");
        return;
    }
    uint32_t offset = cJSON_IsNumber(off) && off->valuedouble >= 0 ? (uint32_t)off->valuedouble : 0;
    uint32_t max = cJSON_IsNumber(mx) && mx->valuedouble > 0 ? (uint32_t)mx->valuedouble : SYNC_MAX_CHUNK;
    if (max > SYNC_MAX_CHUNK) max = SYNC_MAX_CHUNK;
    if (offset > info.size) offset = info.size;
    if (max > info.size - offset) max = info.size - offset;

    /* Daten direkt hinter Kopf + 8 Byte (offset, total) in den Sendepuffer lesen */
    uint8_t *pl = s->tx + SP_HDR_LEN;
    int n = max ? s->ops->read_audio(s->ops->ctx, info.file, offset, pl + 8, max) : 0;
    if (n < 0) {
        sync_session_send_error(s, seq, SP_GET_AUDIO, "io_error", "Audiodatei nicht lesbar");
        return;
    }
    pl[0] = (uint8_t)offset; pl[1] = (uint8_t)(offset >> 8); pl[2] = (uint8_t)(offset >> 16); pl[3] = (uint8_t)(offset >> 24);
    pl[4] = (uint8_t)info.size; pl[5] = (uint8_t)(info.size >> 8); pl[6] = (uint8_t)(info.size >> 16); pl[7] = (uint8_t)(info.size >> 24);
    send_raw(s, SP_AUDIO_DATA, seq, pl, 8 + (uint32_t)n);   /* sp_encode verschiebt in-place (memmove) */
}

static void on_ack_audio(sync_session_t *s, uint16_t seq, const cJSON *req)
{
    sync_note_info_t info;
    const char *id = jstr(req, "id");
    if (!visible_note(s, id, &info)) {
        sync_session_send_error(s, seq, SP_ACK_AUDIO, "not_found", "Notiz nicht gefunden");
        return;
    }
    /* Audio bleibt auf dem Rekorder, bis der Text angekommen ist (PUT_TEXT, Phase 5) */
    int r = s->ops->mark_transferred(s->ops->ctx, id);
    if (r < 0) {
        sync_session_send_error(s, seq, SP_ACK_AUDIO, "io_error", "Status nicht gespeichert");
        return;
    }
    if (r > 0) s->acked++;   /* wiederholtes ACK zählt nicht doppelt */
    send_json(s, SP_ACK_AUDIO | SP_RESP, seq, ok_obj());
    s->ops->event(s->ops->ctx, SYNC_EV_PROGRESS, s->acked, s->listed);
}

/* ---------- Phase 5: Texte zurück, Änderungen, Löschen ---------- */

#define TEXT_MAX 4000

static void on_put_text(sync_session_t *s, uint16_t seq, uint8_t type, const cJSON *req)
{
    sync_note_info_t info;
    const char *id = jstr(req, "id"), *text = jstr(req, "text"), *cat = jstr(req, "category");
    if (!text || strlen(text) > TEXT_MAX) {
        sync_session_send_error(s, seq, type, "bad_request", "Text fehlt oder ist zu lang");
        return;
    }
    if (!visible_note(s, id, &info)) {
        sync_session_send_error(s, seq, type, "not_found", "Notiz nicht gefunden");
        return;
    }
    int r = s->ops->put_text(s->ops->ctx, id, text, cat ? cat : "");
    if (r == -2) sync_session_send_error(s, seq, type, "not_found", "Notiz nicht gefunden");
    else if (r < 0) sync_session_send_error(s, seq, type, "io_error", "Text nicht gespeichert");
    else send_json(s, type | SP_RESP, seq, ok_obj());
}

static void on_delete(sync_session_t *s, uint16_t seq, const cJSON *req)
{
    sync_note_info_t info;
    const char *id = jstr(req, "id");
    if (!visible_note(s, id, &info)) {
        /* Schon weg (oder anderes Profil): für das Handy erledigt */
        sync_session_send_error(s, seq, SP_DELETE, "not_found", "Notiz nicht gefunden");
        return;
    }
    int r = s->ops->delete_note(s->ops->ctx, id);
    if (r == -2) sync_session_send_error(s, seq, SP_DELETE, "not_found", "Notiz nicht gefunden");
    else if (r < 0) sync_session_send_error(s, seq, SP_DELETE, "io_error", "Nicht gelöscht");
    else send_json(s, SP_DELETE | SP_RESP, seq, ok_obj());
}

static void on_list_deleted(sync_session_t *s, uint16_t seq)
{
    char (*ids)[32] = malloc(32 * LIST_MAX);
    if (!ids) { sync_session_send_error(s, seq, SP_LIST_DELETED, "busy", "Speicher"); return; }
    size_t n = s->ops->list_deleted(s->ops->ctx, s->type, ids, LIST_MAX);
    cJSON *o = cJSON_CreateObject();
    cJSON *arr = cJSON_AddArrayToObject(o, "ids");
    for (size_t i = 0; i < n; i++) cJSON_AddItemToArray(arr, cJSON_CreateString(ids[i]));
    free(ids);
    send_json(s, SP_LIST_DELETED | SP_RESP, seq, o);
}

static void on_ack_deleted(sync_session_t *s, uint16_t seq, const cJSON *req)
{
    const char *id = jstr(req, "id");
    if (!id) { sync_session_send_error(s, seq, SP_ACK_DELETED, "bad_request", "id fehlt"); return; }
    s->ops->ack_deleted(s->ops->ctx, id);
    send_json(s, SP_ACK_DELETED | SP_RESP, seq, ok_obj());
}

void sync_session_handle(sync_session_t *s, const sp_frame_t *f)
{
    if (f->version != SP_VERSION) {
        sync_session_send_error(s, f->seq, f->type, "bad_version", "Protokollversion nicht unterstützt");
        return;
    }
    cJSON *req = NULL;
    if (f->len) {
        req = cJSON_ParseWithLength((const char *)f->payload, f->len);
        if (!req || !cJSON_IsObject(req)) {
            cJSON_Delete(req);
            sync_session_send_error(s, f->seq, f->type, "bad_request", "Nutzdaten sind kein JSON-Objekt");
            return;
        }
    } else {
        req = cJSON_CreateObject();
    }

    switch (f->type) {
    case SP_HELLO:        on_hello(s, f->seq, req); break;
    case SP_PAIR_REQUEST:
    case SP_PAIR_STATUS:
        if (s->ops->pairing_disabled)
            sync_session_send_error(s, f->seq, f->type, "pair_usb_only", "Neues Handy bitte einmal per USB-Kabel koppeln");
        else if (f->type == SP_PAIR_REQUEST) on_pair_request(s, f->seq, req);
        else on_pair_status(s, f->seq, req);
        break;
    case SP_AUTH_BEGIN:   on_auth_begin(s, f->seq, req); break;
    case SP_AUTH:         on_auth(s, f->seq, req); break;
    case SP_BYE:
        if (s->authed) s->ops->event(s->ops->ctx, SYNC_EV_DONE, s->acked, 0);
        send_json(s, SP_BYE | SP_RESP, f->seq, ok_obj());
        sync_session_reset(s);
        break;
    case SP_SET_TIME:
    case SP_LIST_PENDING:
    case SP_GET_AUDIO:
    case SP_ACK_AUDIO:
    case SP_PUT_TEXT:
    case SP_PUT_UPDATE:
    case SP_DELETE:
    case SP_LIST_DELETED:
    case SP_ACK_DELETED:
        if (!s->authed) {
            sync_session_send_error(s, f->seq, f->type, "auth_required", "Erst anmelden (AUTH)");
            break;
        }
        if (f->type == SP_SET_TIME) on_set_time(s, f->seq, req);
        else if (f->type == SP_LIST_PENDING) on_list_pending(s, f->seq);
        else if (f->type == SP_GET_AUDIO) on_get_audio(s, f->seq, req);
        else if (f->type == SP_ACK_AUDIO) on_ack_audio(s, f->seq, req);
        else if (f->type == SP_PUT_TEXT || f->type == SP_PUT_UPDATE) on_put_text(s, f->seq, f->type, req);
        else if (f->type == SP_DELETE) on_delete(s, f->seq, req);
        else if (f->type == SP_LIST_DELETED) on_list_deleted(s, f->seq);
        else on_ack_deleted(s, f->seq, req);
        break;
    default:
        sync_session_send_error(s, f->seq, f->type, "unknown_command", "Unbekannter Befehl");
        break;
    }
    cJSON_Delete(req);
}

/*
 * Gekoppelte Handys (max. 2) im NVS: Geräte-ID, Geheimnis, Profil-Typ, Name.
 * Dazu die laufende Kopplungsanfrage, die am Rekorder bestätigt oder abgelehnt wird.
 */
#pragma once
#include <stdbool.h>
#include "esp_err.h"
#include "core/sync_session.h"

esp_err_t    pairs_init(void);
int          pairs_count(void);
bool         pairs_get(const char *device_id, sync_pair_t *out);
bool         pairs_at(int i, sync_pair_t *out);
esp_err_t    pairs_remove(int i);

/* Laufende Anfrage (vom USB/BLE-Task) */
int          pairs_request(const sync_pair_t *cand, uint32_t code);   /* 0 = Anzeige angestoßen */
pair_state_t pairs_request_state(const char *device_id);
bool         pairs_pending(sync_pair_t *cand, uint32_t *code);        /* für die Anzeige */
/* Entscheidung am Gerät (aus app.c) */
esp_err_t    pairs_decide(bool accept);

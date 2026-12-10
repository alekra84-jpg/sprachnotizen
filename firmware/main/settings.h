/* Einstellungen und Profile, dauerhaft im NVS (überleben Neustart und SD-Wechsel). */
#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "esp_err.h"
#include "core/note_model.h"
#include "core/motion_classify.h"

typedef struct {
    uint8_t       active_profile;   /* Profil-id */
    bool          show_both;        /* Liste: beide Profile zeigen */
    bool          beep;             /* Piepton bei Aufnahme */
    uint8_t       brightness;       /* Display-Helligkeit in %: 20/50/75/100 (ab 0.7.0; Platz der früheren „Uhr bei Bewegung“) */
    uint8_t       clock_secs;       /* 5..15 */
    motion_sens_t mic_boost;        /* Mikrofon digital: 0/1/2 = +0/+6/+12 dB (Platz der früheren Bewegungs-Empfindlichkeit) */
    bool          auto_sync;        /* Bei Aufnahme automatisch abgleichen (Phase 6) */
    uint8_t       profile_count;
    profile_t     profiles[PROFILE_MAX];
} settings_t;

esp_err_t        settings_init(void);           /* lädt oder legt Standardwerte an */
settings_t      *settings_get(void);
esp_err_t        settings_save(void);
int              settings_display_lines(void);        /* Streifenhöhe Display (Standard 16, < 0 = PSRAM) */
void             settings_set_display_lines(int lines);
const profile_t *settings_profile(uint8_t id);
const profile_t *settings_active_profile(void);

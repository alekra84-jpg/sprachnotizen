/* Aufnahme einer Notiz: WAV unter /sdcard/rec/, Eintrag in notes.jsonl als „wartet auf Abgleich“. */
#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "esp_err.h"
#include "core/note_model.h"

esp_err_t recorder_init(bool sd_ok);
bool      recorder_sd_ok(void);
/* Startet sofort (Tastendruck). t_press_us = esp_timer-Zeit. */
esp_err_t recorder_begin(int64_t t_press_us);
/* keep=false: verwerfen. keep=true: speichern, id der neuen Notiz in id_out. */
esp_err_t recorder_end(bool keep, char id_out[NOTE_ID_LEN]);
bool      recorder_active(void);
uint32_t  recorder_elapsed_ms(void);

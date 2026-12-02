/*
 * Stromsparen.
 *
 * - Prozessor: dynamische Taktung 40–240 MHz + automatischer Leichtschlaf (tickless idle).
 *   Volle Leistung nur, solange etwas „wach“ hält (Display an, Aufnahme, USB verbunden).
 * - Display aus = AMOLED-Panel schläft, LVGL angehalten, Touch-Controller im Reset.
 * - Wecken über Pegel-Interrupts: Key3 (GPIO18), PMU/PWR (GPIO16), Bewegung (GPIO17).
 * - Akku-Protokoll: alle 15 min eine Zeile in /sdcard/power.csv.
 */
#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "esp_err.h"
#include "driver/gpio.h"

typedef enum {
    WAKE_DISPLAY = 0,   /* Display/Uhr an */
    WAKE_RECORD,        /* Aufnahme läuft */
    WAKE_USB,           /* USB verbunden (lädt ohnehin) */
    WAKE_COUNT
} wake_reason_t;

esp_err_t power_init(void);
/* Hält den Prozessor wach und auf voller Taktung, solange mindestens ein Grund aktiv ist. */
void      power_keep_awake(wake_reason_t why, bool on);

/* Display-Hardware an/aus. NICHT mit gehaltener LVGL-Sperre aufrufen (wartet auf den LVGL-Task). */
void      power_display(bool on, int brightness_percent);
bool      power_display_is_on(void);

/* Pegel-Interrupt als Weckquelle: bei 'level' wird die ISR einmal ausgelöst (danach gesperrt)
 * und weckt 'task'. Nach der Bearbeitung mit power_wake_rearm() wieder scharf schalten. */
esp_err_t power_wake_pin(gpio_num_t pin, bool pullup);
void      power_wake_rearm(gpio_num_t pin, int level, void *task_handle);

/* Zähler für die Laufzeit-Doku */
void      power_count_wake(gpio_num_t pin);
void      power_log_now(const char *why);
void      power_dump(void);

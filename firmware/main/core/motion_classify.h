/*
 * Bewegungsauswertung für die Standby-Uhr (reine Logik, auf dem PC testbar).
 *
 * Ablauf in motion.c: Wake-on-Motion löst aus -> Beschleunigung in Fenstern zu 200 ms messen,
 * bis das Gerät wieder ruhig ist (max. 1,5 s). Ruhig = geringe Schwankung im Fenster.
 *   - Kommt das Gerät nicht zur Ruhe (Gehen mit Gerät in der Tasche) -> keine Uhr.
 *   - Kommt es zur Ruhe und hat sich die Lage gegenüber der letzten Ruhelage deutlich gedreht
 *     (Anheben, Drehen zum Ablesen) -> Uhr anzeigen.
 */
#pragma once
#include <stdbool.h>
#include <stdint.h>

typedef enum { MOTION_SENS_LOW = 0, MOTION_SENS_MID = 1, MOTION_SENS_HIGH = 2 } motion_sens_t;

typedef struct { float x, y, z; } vec3_t;

typedef struct {
    vec3_t mean;     /* Mittelwert im Fenster, in g */
    float  stddev;   /* Standardabweichung des Betrags, in g */
    int    n;
} accel_window_t;

/* Statistik über n Messwerte (in mg) */
void  motion_window_stats(const int16_t (*mg)[3], int n, accel_window_t *out);
/* Winkel zwischen zwei Lagen in Grad */
float motion_angle_deg(vec3_t a, vec3_t b);
/* Gilt das Fenster als „ruhig“? */
bool  motion_is_still(const accel_window_t *w);
/* Entscheidung: Uhr zeigen? ref = letzte Ruhelage (has_ref=false: unbekannt -> nie) */
bool  motion_is_lift(vec3_t ref, bool has_ref, const accel_window_t *settled, motion_sens_t sens, float *angle_out);

/* Parameter je Empfindlichkeit */
float   motion_angle_threshold(motion_sens_t sens);   /* Grad */
uint8_t motion_wom_threshold_mg(motion_sens_t sens);  /* WoM-Schwelle des QMI8658 */

/*
 * Profilfarben: gespeichert wird Farbton/Sättigung/Helligkeit, das Farbschema wird daraus berechnet.
 * So lässt sich später ein Schieberegler für den Farbton anbinden (Projektbeschreibung Abschnitt 10).
 */
#pragma once
#include <stdint.h>

typedef struct {
    uint16_t hue10;  /* Farbton in 1/10 Grad, 0..3599 */
    uint16_t sat10;  /* Sättigung in 1/10 Prozent, 0..1000 */
    uint16_t val10;  /* Helligkeit in 1/10 Prozent, 0..1000 */
} hsv_color_t;

typedef struct {
    uint32_t accent;      /* Akzent: Statusleiste, Profilfeld, Tagesüberschriften, Ungelesen, Rahmen */
    uint32_t accent_dim;  /* gedämpft: Rahmen inaktiver Elemente, Fortschritt im Hintergrund */
    uint32_t tint;        /* sehr dunkle Tönung für den Aufnahmebildschirm */
    uint32_t on_accent;   /* Textfarbe auf Akzentfläche (schwarz oder weiß) */
} theme_palette_t;

/* 0xRRGGBB */
uint32_t theme_hsv_to_rgb(hsv_color_t c);
hsv_color_t theme_rgb_to_hsv(uint32_t rgb);
void theme_palette_from_hsv(hsv_color_t c, theme_palette_t *out);
/* Mischt rgb mit Schwarz: amount 0..255 = Anteil der Farbe */
uint32_t theme_scale(uint32_t rgb, uint8_t amount);

/* Vorgaben der Projektbeschreibung */
#define THEME_WORK_RGB     0x2F7DF6u
#define THEME_PRIVATE_RGB  0x1FB57Au

/* Kategorie-Farben (in beiden Profilen gleich) */
#define CAT_COLOR_IDEE      0xF5C542u
#define CAT_COLOR_AUFGABE   0xFF8A3Du
#define CAT_COLOR_EINKAUF   0xC77DFFu
#define CAT_COLOR_TERMIN    0xFF5C8Au
#define CAT_COLOR_SONSTIGES 0x9AA0A6u
#define CAT_COLOR_NOTIZ     0x7FA7C9u
#define CAT_COLOR_ERINNERUNG 0x3DD6C6u
#define CAT_COLOR_HANI      0x8BD450u
#define CAT_COLOR_WICHTIG   0xFF4040u
#define REC_RED             0xE53935u

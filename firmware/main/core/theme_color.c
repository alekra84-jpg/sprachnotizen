#include "theme_color.h"

static int clampi(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

uint32_t theme_hsv_to_rgb(hsv_color_t c)
{
    /* Ganzzahlig mit Festkomma (Faktor 1000), damit Ergebnis auf PC und ESP identisch ist */
    int h = c.hue10 % 3600;
    int s = clampi(c.sat10, 0, 1000);
    int v = clampi(c.val10, 0, 1000);
    int sector = h / 600;               /* 0..5 */
    int f = (h % 600) * 1000 / 600;     /* 0..999 */
    int p = v * (1000 - s) / 1000;
    int q = v * (1000 - s * f / 1000) / 1000;
    int t = v * (1000 - s * (1000 - f) / 1000) / 1000;
    int r, g, b;
    switch (sector) {
    case 0:  r = v; g = t; b = p; break;
    case 1:  r = q; g = v; b = p; break;
    case 2:  r = p; g = v; b = t; break;
    case 3:  r = p; g = q; b = v; break;
    case 4:  r = t; g = p; b = v; break;
    default: r = v; g = p; b = q; break;
    }
    r = (r * 255 + 500) / 1000;
    g = (g * 255 + 500) / 1000;
    b = (b * 255 + 500) / 1000;
    return ((uint32_t)r << 16) | ((uint32_t)g << 8) | (uint32_t)b;
}

hsv_color_t theme_rgb_to_hsv(uint32_t rgb)
{
    int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
    int mx = r > g ? (r > b ? r : b) : (g > b ? g : b);
    int mn = r < g ? (r < b ? r : b) : (g < b ? g : b);
    int d = mx - mn;
    hsv_color_t c = { 0, 0, (uint16_t)((mx * 1000 + 127) / 255) };
    if (mx > 0) c.sat10 = (uint16_t)((d * 1000 + mx / 2) / mx);
    if (d > 0) {
        int h; /* in 1/10 Grad */
        if (mx == r)      h = 600 * (g - b) / d;
        else if (mx == g) h = 1200 + 600 * (b - r) / d;
        else              h = 2400 + 600 * (r - g) / d;
        if (h < 0) h += 3600;
        c.hue10 = (uint16_t)h;
    }
    return c;
}

uint32_t theme_scale(uint32_t rgb, uint8_t amount)
{
    uint32_t r = ((rgb >> 16) & 0xFF) * amount / 255;
    uint32_t g = ((rgb >> 8) & 0xFF) * amount / 255;
    uint32_t b = (rgb & 0xFF) * amount / 255;
    return (r << 16) | (g << 8) | b;
}

void theme_palette_from_hsv(hsv_color_t c, theme_palette_t *out)
{
    out->accent = theme_hsv_to_rgb(c);
    out->accent_dim = theme_scale(out->accent, 110);
    out->tint = theme_scale(out->accent, 38);
    /* Relative Helligkeit grob nach Rec.601 */
    uint32_t r = (out->accent >> 16) & 0xFF, g = (out->accent >> 8) & 0xFF, b = out->accent & 0xFF;
    uint32_t lum = (r * 299 + g * 587 + b * 114) / 1000;
    out->on_accent = lum > 150 ? 0x000000u : 0xFFFFFFu;
}

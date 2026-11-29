#include "motion_classify.h"
#include <math.h>

#define STILL_STDDEV_G 0.06f   /* Schwankung des Betrags im 200-ms-Fenster */
#define STILL_MAG_MIN  0.75f   /* Betrag nahe 1 g (kein freier Fall / Stoß) */
#define STILL_MAG_MAX  1.25f

void motion_window_stats(const int16_t (*mg)[3], int n, accel_window_t *out)
{
    double sx = 0, sy = 0, sz = 0, sm = 0, smm = 0;
    for (int i = 0; i < n; i++) {
        double x = mg[i][0] / 1000.0, y = mg[i][1] / 1000.0, z = mg[i][2] / 1000.0;
        double m = sqrt(x * x + y * y + z * z);
        sx += x; sy += y; sz += z; sm += m; smm += m * m;
    }
    out->n = n;
    if (n == 0) { out->mean = (vec3_t){0, 0, 0}; out->stddev = 99.0f; return; }
    out->mean = (vec3_t){ (float)(sx / n), (float)(sy / n), (float)(sz / n) };
    double mean_m = sm / n;
    double var = smm / n - mean_m * mean_m;
    out->stddev = (float)sqrt(var > 0 ? var : 0);
}

float motion_angle_deg(vec3_t a, vec3_t b)
{
    float la = sqrtf(a.x * a.x + a.y * a.y + a.z * a.z);
    float lb = sqrtf(b.x * b.x + b.y * b.y + b.z * b.z);
    if (la < 1e-3f || lb < 1e-3f) return 0;
    float c = (a.x * b.x + a.y * b.y + a.z * b.z) / (la * lb);
    if (c > 1) c = 1;
    if (c < -1) c = -1;
    return acosf(c) * 57.29578f;
}

bool motion_is_still(const accel_window_t *w)
{
    if (w->n < 5) return false;
    float m = sqrtf(w->mean.x * w->mean.x + w->mean.y * w->mean.y + w->mean.z * w->mean.z);
    return w->stddev < STILL_STDDEV_G && m > STILL_MAG_MIN && m < STILL_MAG_MAX;
}

float motion_angle_threshold(motion_sens_t sens)
{
    switch (sens) {
    case MOTION_SENS_HIGH: return 20.0f;
    case MOTION_SENS_LOW:  return 50.0f;
    default:               return 35.0f;
    }
}

uint8_t motion_wom_threshold_mg(motion_sens_t sens)
{
    switch (sens) {
    case MOTION_SENS_HIGH: return 100;
    case MOTION_SENS_LOW:  return 250;
    default:               return 160;
    }
}

bool motion_is_lift(vec3_t ref, bool has_ref, const accel_window_t *settled, motion_sens_t sens, float *angle_out)
{
    float angle = has_ref ? motion_angle_deg(ref, settled->mean) : 0;
    if (angle_out) *angle_out = angle;
    if (!has_ref || !motion_is_still(settled)) return false;
    return angle >= motion_angle_threshold(sens);
}

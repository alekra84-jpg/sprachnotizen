/*
 * Standby-Uhr bei Bewegung: QMI8658 Wake-on-Motion an INT1 (GPIO17).
 * Bei einem Ereignis wird kurz gemessen und mit core/motion_classify entschieden,
 * ob das Gerät angehoben/gedreht wurde (-> EV_LIFT) oder nur bewegt wird (Gehen, Tasche).
 */
#pragma once
#include <stdbool.h>
#include "esp_err.h"
#include "core/motion_classify.h"

/** active = false: Sensor aus, keine Weckungen (Menü „Uhr bei Bewegung“ aus) */
esp_err_t motion_start(bool active);
void      motion_set_active(bool active);
void      motion_set_sensitivity(motion_sens_t sens);
void      motion_set_enabled(bool en);

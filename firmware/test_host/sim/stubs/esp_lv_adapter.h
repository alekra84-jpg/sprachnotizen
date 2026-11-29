/* Simulator: kein RTOS, Sperre immer frei */
#pragma once
#include <stdint.h>
#include "esp_err.h"
static inline esp_err_t esp_lv_adapter_lock(int32_t t) { (void)t; return ESP_OK; }
static inline void esp_lv_adapter_unlock(void) {}

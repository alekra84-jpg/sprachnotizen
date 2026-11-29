/* PCF85063 Echtzeituhr. Zeit wird als UTC gespeichert, Anzeige über TZ Europe/Berlin. */
#pragma once
#include <stdbool.h>
#include <time.h>
#include "esp_err.h"

esp_err_t pcf85063_init(void);
/* Liest die RTC als UTC. *valid=false, wenn das Oszillator-Stopp-Flag gesetzt ist (Zeit ungültig). */
esp_err_t pcf85063_get_utc(time_t *t, bool *valid);
esp_err_t pcf85063_set_utc(time_t t);
/* Halbminuten-Interrupt (Pin-Sonde Phase 1): INT geht alle 30 s auf low, bis es gelöscht wird. */
esp_err_t pcf85063_enable_half_minute_irq(bool enable);
/* Löscht das Interrupt-Flag (TF), gibt true zurück, wenn es gesetzt war. */
bool      pcf85063_clear_irq(void);
/* Systemzeit aus der RTC setzen (beim Start / Aufwachen). */
esp_err_t pcf85063_sync_system_time(void);
/* Steuerregister ins Log schreiben (Diagnose). */
void      pcf85063_dump(void);

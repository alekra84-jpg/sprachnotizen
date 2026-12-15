/* Tasten: Key3 (Aufnahme, GPIO18) und PWR (über AXP2101). Läuft als eigener Task mit hoher Priorität. */
#pragma once
#include <stdbool.h>
#include "esp_err.h"

#define REC_MIN_MS   400          /* kürzer = verwerfen (Schutz in der Tasche) */
#define REC_MAX_MS   (5 * 60 * 1000)

esp_err_t input_start(void);
/* PMU-IRQ-Leitung hängt low (Abfrage statt Interrupt) */
bool input_pmu_stuck(void);

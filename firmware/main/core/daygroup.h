/*
 * Tagesgruppierung der Notizenliste (reine Logik, auf dem PC testbar).
 *
 *   Heute · 29.11.
 *   Gestern · 28.11.
 *   Freitag, 27.11.2026
 */
#pragma once
#include <stddef.h>
#include <stdint.h>
#include <time.h>

/* Kalendertag als fortlaufende Nummer (lokale Zeit). Gleiche Nummer = gleicher Tag. */
int32_t daygroup_day_number(time_t t);

/* Überschrift für den Tag von `t`, bezogen auf `now` (beides lokale Zeit über localtime_r). */
void daygroup_label(time_t t, time_t now, char *out, size_t len);

/* Kurzform für Detailansicht/Uhr: "Mo, 23.11.2026" */
void daygroup_short_date(time_t t, char *out, size_t len);

/* Uhrzeit "HH:MM" */
void daygroup_time(time_t t, char *out, size_t len);

/* Dauer in ms als "0:23" bzw. "12:05" */
void daygroup_duration(uint32_t ms, char *out, size_t len);

#include "daygroup.h"
#include <stdio.h>

static const char *WEEKDAY_LONG[7]  = { "Sonntag", "Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag" };
static const char *WEEKDAY_SHORT[7] = { "So", "Mo", "Di", "Mi", "Do", "Fr", "Sa" };

/* days_from_civil (H. Hinnant): Tage seit 1970-01-01 für ein Kalenderdatum */
static int32_t days_from_civil(int y, int m, int d)
{
    y -= m <= 2;
    int era = (y >= 0 ? y : y - 399) / 400;
    unsigned yoe = (unsigned)(y - era * 400);
    unsigned doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
    unsigned doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    return era * 146097 + (int32_t)doe - 719468;
}

int32_t daygroup_day_number(time_t t)
{
    struct tm lt;
    localtime_r(&t, &lt);
    return days_from_civil(lt.tm_year + 1900, lt.tm_mon + 1, lt.tm_mday);
}

void daygroup_label(time_t t, time_t now, char *out, size_t len)
{
    struct tm lt;
    localtime_r(&t, &lt);
    int32_t diff = daygroup_day_number(now) - daygroup_day_number(t);
    if (diff == 0) {
        snprintf(out, len, "Heute \xC2\xB7 %02d.%02d.", lt.tm_mday, lt.tm_mon + 1);
    } else if (diff == 1) {
        snprintf(out, len, "Gestern \xC2\xB7 %02d.%02d.", lt.tm_mday, lt.tm_mon + 1);
    } else {
        snprintf(out, len, "%s, %02d.%02d.%04d", WEEKDAY_LONG[lt.tm_wday], lt.tm_mday, lt.tm_mon + 1, lt.tm_year + 1900);
    }
}

void daygroup_short_date(time_t t, char *out, size_t len)
{
    struct tm lt;
    localtime_r(&t, &lt);
    snprintf(out, len, "%s, %02d.%02d.%04d", WEEKDAY_SHORT[lt.tm_wday], lt.tm_mday, lt.tm_mon + 1, lt.tm_year + 1900);
}

void daygroup_time(time_t t, char *out, size_t len)
{
    struct tm lt;
    localtime_r(&t, &lt);
    snprintf(out, len, "%02d:%02d", lt.tm_hour, lt.tm_min);
}

void daygroup_duration(uint32_t ms, char *out, size_t len)
{
    uint32_t s = (ms + 500) / 1000;
    snprintf(out, len, "%lu:%02lu", (unsigned long)(s / 60), (unsigned long)(s % 60));
}

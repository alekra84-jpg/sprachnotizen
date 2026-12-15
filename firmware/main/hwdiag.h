/* Hardware-Diagnose: Zustand der Stromverbraucher (Befehle „hw“, „hwcsv“, alle 15 min nach /sdcard/hw.csv) */
#pragma once
#include <stdint.h>

typedef struct {
    int      pmu_temp_c10, chip_temp_c10;   /* Zehntel Grad */
    uint16_t vsys_mv;
    uint8_t  dcdc, ldo0, ldo1;              /* PMU-Schienen an/aus (0x80, 0x90, 0x91) */
    int      disp_fw, panel_pm, touch_rst;  /* panel_pm -1 = nicht gelesen (Display an) */
    int      codec_open, pa_en, sd;
    int      pmu_irq, pmu_stuck;            /* 0.7.4: Pegel GPIO16, Firmware fragt per I2C ab */
    long     sleeps, rejects;               /* Leichtschlaf / abgelehnt seit Start (-1 = unbekannt) */
} hwdiag_t;

void hwdiag_init(void);
void hwdiag_log(const char *why);
void hwdiag_print(void);

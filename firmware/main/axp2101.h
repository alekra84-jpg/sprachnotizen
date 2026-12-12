/* Schlanker AXP2101-Treiber: Akku, Laden, PWR-Taste (PWRON-IRQs), Mikrofon-Schiene. */
#pragma once
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>
#include "esp_err.h"

typedef struct {
    bool     battery_present;
    bool     vbus_present;     /* USB-Spannung liegt an */
    bool     charging;
    int      percent;          /* 0..100, -1 = unbekannt */
    uint16_t voltage_mv;
} axp2101_status_t;

/* Ereignisse der PWR-Taste (Bitmaske, siehe axp2101_poll_key) */
#define AXP_KEY_PRESS     (1u << 0)   /* fallende Flanke (gedrückt) */
#define AXP_KEY_RELEASE   (1u << 1)   /* steigende Flanke (losgelassen) */
#define AXP_KEY_LONG      (1u << 2)   /* lang gedrückt (PMU-Zeit, Standard 1,5 s) */
#define AXP_KEY_SHORT     (1u << 3)   /* kurz gedrückt */

esp_err_t axp2101_init(void);
esp_err_t axp2101_get_status(axp2101_status_t *st);
/* Liest und löscht die PWRON-IRQ-Flags. Rückgabe: AXP_KEY_*-Bitmaske. */
uint32_t  axp2101_poll_key(void);
/* Rohwerte der IRQ-Statusregister 0x48..0x4A (Diagnose). */
esp_err_t axp2101_read_irq_raw(uint8_t out[3]);
/* Ausschalten über die PMU (Notfall/unter 5 %). */
void      axp2101_power_off(void);
/* Schienen-Register ins Log schreiben (Diagnose). */
void      axp2101_dump(void);
/* Alle IRQ-Statusflags löschen (IRQ-Leitung freigeben). */
void      axp2101_clear_all_irq(void);
/* Diagnose: beliebige Register lesen */
esp_err_t axp2101_read_regs(uint8_t reg, uint8_t *out, size_t len);
esp_err_t axp2101_write_reg(uint8_t reg, uint8_t val);

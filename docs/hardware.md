# Hardware: Waveshare ESP32-S3-Touch-AMOLED-2.16

Stand 29.11.2026. Die Pins wurden geprüft gegen:

- **[BSP]** `waveshare/esp32_s3_touch_amoled_2_16` v2.0.1 (GitHub: waveshareteam/Waveshare-ESP32-components, `bsp/…`)
- **[YAML]** waveshareteam/waveshare_boards, `boards/esp32_s3_touch_amoled_2_16/*.yaml`
- **[DEMO]** waveshareteam/ESP32-S3-Touch-AMOLED-2.16 (Arduino `pin_config.h`, ESP-IDF-Beispiele)
- **[COM]** Community-Projekte für dasselbe Board (agenttouch, focus-timer, TamaNest, esp32-2.16), nur zur Gegenprobe

Die Online-Doku docs.waveshare.com war aus der Entwicklungsumgebung nicht erreichbar.
Den Schaltplan dort bitte bei Gelegenheit gegen die Punkte unter „Offen“ halten.

## Belegung

| Funktion | Signal | GPIO | Quelle | Bemerkung |
|---|---|---|---|---|
| I2C (gemeinsam) | SDA / SCL | 15 / 14 | BSP, YAML, DEMO | Touch, PMU, IMU, RTC, ES8311, ES7210 |
| Display CO5300 (QSPI) | CS / CLK | 12 / 38 | BSP | SPI2_HOST |
| | D0–D3 | 4, 5, 6, 7 | BSP | |
| | RST | 39 | BSP | keine Hintergrundbeleuchtung (AMOLED) |
| Touch CST9217 | INT / RST | 11 / 40 | BSP | Treiber `esp_lcd_touch_cst9217` (meldet Chip 0x9220) |
| I2S | MCLK / BCLK / WS | 42 / 9 / 45 | BSP | |
| | DOUT (→ES8311) / DIN (←ES7210) | 8 / 10 | BSP | |
| Lautsprecher-Verstärker | EN | 46 | BSP | high = an |
| microSD | CLK / CMD / D0 | 2 / 1 / 3 | BSP, YAML | **BSP nutzt SDMMC 1-Bit**, nicht SPI |
| | CS (nur SPI-Modus) | 41 | COM | im SDMMC-Modus ungenutzt |
| Key3 (Aufnahme) | | 18 | COM (mehrfach) | low aktiv, 10 k Pull-up |
| BOOT | | 0 | DEMO, COM | Strapping-Pin, nicht belegen |
| PWR | | – | COM | **kein GPIO**, nur über AXP2101-PWRON-IRQs (I2C) lesbar |

### I2C-Adressen (7 Bit)

AXP2101 0x34 · PCF85063 0x51 · QMI8658 0x6B (oder 0x6A) · ES8311 0x18 · ES7210 0x40 · CST9217 0x5A

## Abweichungen von der Projektbeschreibung

1. **microSD:** Die Projektbeschreibung nennt SPI (MOSI 1, CLK 2, MISO 3, CS 41). Waveshares BSP bindet die
   Karte per **SDMMC 1-Bit** an (CMD 1, CLK 2, D0 3), das ist schneller. Wir nutzen den BSP. Falls eine Karte
   nur per SPI antwortet, gibt es SD-SPI auf SPI3 mit CS 41 als Rückfallweg.
2. **PWR-Taste:** hat keinen GPIO, sondern hängt am PWRON-Eingang des AXP2101. Die Firmware liest sie über die
   PMU-Interrupt-Register (gedrückt / losgelassen / kurz / lang). Folgen:
   - Doppelklick (BLE-Abgleich) wird aus zwei „kurz“-Ereignissen innerhalb ~400 ms erkannt.
   - Hält man PWR **6 s**, schaltet der AXP2101 hart ab (lässt sich nicht abschalten). Das ist zugleich
     der Notaus, falls die Firmware hängt.
   - Die IRQ-Leitung der PMU liegt an GPIO16 (Phase 1 bestätigt), PWR kann den ESP32-S3 also wecken.
3. **Mikrofon-Versorgung:** ES7210 und Mics hängen an der PMU-Schiene **ALDO1**. Die Firmware schaltet sie ein
   und ändert dabei nur dieses Bit.

## Am Gerät bestätigt (Phase 1, 29.11.2026)

- Gehäusetasten: **links = BOOT (GPIO0), Mitte = PWR (AXP2101), rechts = Key3 (GPIO18)**
- Key3: Aufnahme startet ca. 2 ms nach dem Druck, Schwelle 0,4 s greift
- PWR: PMU meldet gedrückt / kurz / losgelassen, zwei Drücke im Abstand von 320 ms werden getrennt erkannt (Doppelklick möglich)
- RTC: Zeit stellen und lange Dateinamen (`20261129_112225.wav`) funktionieren
- **RTC INT = GPIO13** (Halbminuten-Interrupt exakt alle 30 s; Flag ist CTRL2 Bit 3 TF)
- **IMU INT1 = GPIO17, INT2 = GPIO21** (Wake-on-Motion)
- WoM mit 150 mg Schwelle löst beim Bewegen etwa alle 90 ms aus → Empfindlichkeit in Phase 2 abstimmen
- **PMU-IRQ = GPIO16**: genau eine fallende Flanke pro PWR-Druck, ca. 170 ms nach dem Druck (mit „kurz“);
  Key3 löst dort nichts aus. GPIO16 ist ein RTC-GPIO und taugt damit als Weckquelle (ext1) im Tiefschlaf.
- Alle I2C-Chips antworten: 0x18, 0x34, 0x40, 0x51, 0x5a, 0x6b

### BSP-Fehler: `bsp_display_lock()`

Im Waveshare-BSP 2.0.1 gibt `bsp_display_lock()` den `esp_err_t` von `esp_lv_adapter_lock()` direkt als `bool`
zurück: **Erfolg = false, Fehler = true**. Wer das Ergebnis prüft, gibt die Sperre nie frei und blockiert die
LVGL-Task (Anzeige friert ein, Touch wird nicht mehr gelesen). Unsere Firmware nutzt deshalb
`esp_lv_adapter_lock()` direkt (`ui_lock()` in `main.c`). Außerdem bedeutet Timeout 0 „nicht warten“, nicht „unbegrenzt“.

## Offen (klärt Phase 1 am Gerät)

| Frage | Widersprüchliche Angaben | Test |
|---|---|---|

Kandidaten in der Pin-Sonde: GPIO 13, 16, 17, 21, 47, 48 (Eingang mit Pull-up, fallende Flanken).

## Notfall: Download-Modus

BOOT-Taste gedrückt halten, USB-C einstecken (oder bei angestecktem Gerät BOOT halten und kurz PWR / Reset),
BOOT loslassen. Der ESP32-S3 meldet sich dann im ROM-Bootloader und lässt sich immer flashen, auch mit
kaputter Firmware.

## Werksfirmware sichern / wiederherstellen

```bash
esptool --chip esp32s3 -p <Port> read-flash 0 0x1000000 werksfirmware_backup.bin
```

```bash
esptool --chip esp32s3 -p <Port> write-flash 0 werksfirmware_backup.bin
```

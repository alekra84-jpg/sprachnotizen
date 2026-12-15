# Eigene Kopie des Waveshare-BSP

Quelle: waveshare/esp32_s3_touch_amoled_2_16 v2.0.1 (Apache-2.0, siehe LICENSE),
Commit bfeb6e6d5737178cdde78b630c8118074da0a657.

Änderungen für Sprachnotizen:
1. `bsp_display_lock()` gab `esp_err_t` als `bool` zurück (Erfolg = false). Korrigiert.
2. Neu: `bsp_display_panel_sleep()` – AMOLED-Panel aus und in den Schlafmodus (Stromsparen). Sendet DISPOFF+SLPIN / SLPOUT+DISPON direkt, ohne den Tiefschlaf (DSTBON) des CO5300-Treibers – sonst Neu-Init mit grünem Aufblitzen.
3. Neu: `bsp_touch_power()` – Touch-Controller über die Reset-Leitung stilllegen.
4. `bsp_audio_init()` schaltet die I2S-Kanäle nicht mehr ein (0.7.4): ein aktiver Kanal hält die APB-Sperre und verhinderte den Leichtschlaf bis zur ersten Aufnahme. `esp_codec_dev_open()` schaltet bei Bedarf selbst ein.

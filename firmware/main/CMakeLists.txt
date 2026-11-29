idf_component_register(
    SRCS "main.c" "i2c_dev.c" "axp2101.c" "pcf85063.c" "qmi8658.c" "audio.c"
    INCLUDE_DIRS "."
    REQUIRES esp_driver_gpio esp_driver_i2c esp_driver_i2s esp_driver_usb_serial_jtag esp_timer fatfs vfs
)

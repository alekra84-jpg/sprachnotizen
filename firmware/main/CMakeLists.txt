file(GLOB FONT_SRCS "fonts/*.c")
idf_component_register(
    SRCS "main.c" "app.c" "input.c" "recorder.c" "motion.c" "settings.c" "notes_store.c"
         "i2c_dev.c" "axp2101.c" "pcf85063.c" "qmi8658.c" "audio.c"
         "core/daygroup.c" "core/theme_color.c" "core/motion_classify.c" "core/note_model.c"
         "ui/ui_main.c" "ui/ui_list.c" "ui/ui_screens.c"
         ${FONT_SRCS}
    INCLUDE_DIRS "." "core"
    REQUIRES esp_driver_gpio esp_driver_i2c esp_driver_i2s esp_driver_usb_serial_jtag esp_timer
             fatfs vfs nvs_flash json
)

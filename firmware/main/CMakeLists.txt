file(GLOB FONT_SRCS "fonts/*.c")
idf_component_register(
    SRCS "main.c" "app.c" "input.c" "recorder.c" "settings.c" "notes_store.c"
         "pairs.c" "sync_device.c" "usb_link.c" "ble_link.c" "power.c" "hwdiag.c"
         "i2c_dev.c" "axp2101.c" "pcf85063.c" "qmi8658.c" "audio.c"
         "core/daygroup.c" "core/theme_color.c" "core/motion_classify.c" "core/note_model.c"
         "core/sha256.c" "core/sync_proto.c" "core/sync_session.c"
         "ui/ui_main.c" "ui/ui_list.c" "ui/ui_screens.c" "ui/ui_perf.c" "ui/ui_sync.c"
         ${FONT_SRCS}
    INCLUDE_DIRS "." "core"
    REQUIRES bsp_amoled216 esp_driver_gpio esp_driver_i2c esp_driver_i2s esp_timer
             fatfs vfs nvs_flash json bt espcoredump esp_driver_tsens sdmmc
)

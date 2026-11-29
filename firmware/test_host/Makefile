# Unit-Tests der reinen Logik auf dem PC:  make -C firmware/test_host
IDF_PATH ?= /opt/esp/esp-idf
CORE := ../main/core
CJSON := $(IDF_PATH)/components/json/cJSON

CFLAGS := -std=gnu11 -Wall -Wextra -Werror -O1 -g -I$(CORE) -I$(CJSON) -fsanitize=address,undefined
SRCS := test_core.c $(CORE)/daygroup.c $(CORE)/theme_color.c $(CORE)/motion_classify.c $(CORE)/note_model.c $(CJSON)/cJSON.c

SYNC_SRCS := test_sync.c $(CORE)/sha256.c $(CORE)/sync_proto.c $(CORE)/sync_session.c $(CJSON)/cJSON.c

test: test_core test_sync
	./test_core
	./test_sync

test_sync: $(SYNC_SRCS)
	$(CC) $(CFLAGS) -Wno-error=unused-parameter -Wno-unused-parameter -Wno-missing-field-initializers $(SYNC_SRCS) -lm -o $@

test_core: $(SRCS)
	$(CC) $(CFLAGS) -Wno-error=unused-parameter $(SRCS) -lm -o $@

clean:
	rm -f test_core test_sync

.PHONY: test clean

# ---------- Oberflächen-Simulator (rendert alle Bildschirme als Bild) ----------
LVGL := ../managed_components/lvgl__lvgl
MAIN := ../main
LVGL_SRCS := $(shell find $(LVGL)/src -name '*.c')
LVGL_OBJS := $(patsubst $(LVGL)/%.c,sim/build/lvgl/%.o,$(LVGL_SRCS))
SIM_SRCS := sim/sim.c $(MAIN)/ui/ui_main.c $(MAIN)/ui/ui_list.c $(MAIN)/ui/ui_screens.c $(MAIN)/ui/ui_sync.c \
            $(wildcard $(MAIN)/fonts/*.c) $(CORE)/daygroup.c $(CORE)/theme_color.c $(CORE)/note_model.c \
            $(CORE)/motion_classify.c $(CJSON)/cJSON.c
SIM_CFLAGS := -std=gnu11 -O1 -g -DLV_CONF_INCLUDE_SIMPLE -Isim -Isim/stubs -I$(LVGL) -I$(MAIN) -I$(CORE) -I$(CJSON) -w

sim/build/lvgl/%.o: $(LVGL)/%.c sim/lv_conf.h
	@mkdir -p $(dir $@)
	@$(CC) $(SIM_CFLAGS) -c $< -o $@

sim/sim: $(LVGL_OBJS) $(SIM_SRCS)
	$(CC) $(SIM_CFLAGS) $(SIM_SRCS) $(LVGL_OBJS) -lm -o $@

sim: sim/sim
	@mkdir -p sim/out
	cd sim && ./sim
	python3 -c "import glob; from PIL import Image; [Image.open(p).save(p[:-4]+'.png') for p in glob.glob('sim/out/*.ppm')]"
	rm -f sim/out/*.ppm

.PHONY: sim

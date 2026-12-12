#include "audio.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <unistd.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/queue.h"
#include "freertos/semphr.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "esp_heap_caps.h"
#include "driver/i2s_std.h"
#include "esp_codec_dev.h"
#include "bsp/esp-bsp.h"
#include "wav.h"

static const char *TAG = "audio";

#define SAMPLE_RATE     16000
#define CHUNK_FRAMES    320            /* 20 ms */
#define FILE_BUF_SIZE   (32 * 1024)

static esp_codec_dev_handle_t s_mic, s_spk;
static SemaphoreHandle_t s_lock;
static audio_rec_info_t s_info;
static FILE *s_file;
static char *s_file_buf;
static volatile bool s_rec_run;
static TaskHandle_t s_rec_task;
static SemaphoreHandle_t s_rec_done;
static int64_t s_t_press;
static int s_volume = 80;
static float s_gain_db = 36.0f;
static volatile float s_boost = 1.0f;   /* digitale Zusatzverstärkung (Menü „Mikrofon lauter“) */
static volatile int s_boost_db;

void audio_set_boost_db(int db)
{
    s_boost_db = db;
    s_boost = powf(10.0f, db / 20.0f);
    ESP_LOGI(TAG, "T1: Mikrofon digital +%d dB", db);
}

/* Weiche Begrenzung ab ca. -2 dBFS statt hartem Abschneiden (kein Knacken bei lauten Stellen) */
static inline float soft_limit(float y, uint32_t *limited)
{
    const float knee = 26000.0f, room = 32767.0f - knee;
    float a = fabsf(y);
    if (a <= knee) return y;
    (*limited)++;
    float o = knee + room * (a - knee) / (a - knee + room);
    return y < 0 ? -o : o;
}   /* Phase 1: bei 30 dB nur ca. 5 % Pegel */

static bool s_open;
#define IDLE_CLOSE_MS 3000

/* Einschaltknacken: Nach dem Einschalten der Codecs springt das Mikrofonsignal ca. 10–40 ms auf
 * Vollausschlag und klingt dann über ca. 200 ms tieffrequent aus (Mikrofon-Vorspannung + Eingangs-
 * filter des ES7210). Abhilfe: Hochpass 80 Hz (Sprache bleibt, Ausklingen/Rumpeln weg) und – nur
 * wenn die Codecs gerade erst eingeschaltet wurden – die ersten 70 ms stumm, dann 20 ms einblenden. */
#define HPF_HZ          80.0f
#define WARMUP_MUTE_MS  70
#define WARMUP_FADE_MS  20
static bool s_fresh_open;          /* Codecs wurden für diese Aufnahme neu eingeschaltet */
#define TRIM_END_MS     50         /* Ende abschneiden (Klick beim Loslassen von Key3) */

/* Bestätigungspiep während der Aufnahme: Er übersteuert das Mikrofon (ca. 90 ms bei 0,4 s).
 * play_tone() merkt sich Beginn/Ende (ms seit Start, 32 Bit = atomar), rec_task blendet die
 * Aufnahme ab Piep-Beginn aus, bis der Piep vorbei ist UND das Mikrofon 15 ms lang nichts Lautes
 * mehr hört (Lautsprecher-/Mikrofonverzögerung). Ausblenden 5 ms, Einblenden 10 ms. */
#define BEEP_PLAYING      INT32_MAX
#define BEEP_HOT_LEVEL    8000          /* Rohpegel, ab dem der Piep im Mikrofon "laut" ist */
#define BEEP_TAIL_MS      30            /* nach Piep-Ende mindestens so lange stumm */
#define BEEP_HOT_HOLD_MS  15            /* nach dem letzten lauten Sample stumm */
#define BEEP_SEARCH_MS    150           /* bis so lange nach Piep-Ende nach lauten Samples suchen */
static volatile int32_t s_beep_start_ms, s_beep_end_ms;   /* 0 = kein Piep in dieser Aufnahme */

static inline int32_t now_ms(void) { return (int32_t)(esp_timer_get_time() / 1000); }

typedef struct { float b0, b1, b2, a1, a2, x1, x2, y1, y2; } biquad_t;

static void hpf_init(biquad_t *f, float fc, float fs)
{
    /* Butterworth-Hochpass 2. Ordnung (RBJ-Kochbuch, Q = 1/sqrt(2)) */
    float w0 = 2.0f * (float)M_PI * fc / fs, c = cosf(w0), alpha = sinf(w0) / (2.0f * 0.70710678f);
    float a0 = 1.0f + alpha;
    f->b0 = (1.0f + c) / 2.0f / a0;
    f->b1 = -(1.0f + c) / a0;
    f->b2 = f->b0;
    f->a1 = -2.0f * c / a0;
    f->a2 = (1.0f - alpha) / a0;
    f->x1 = f->x2 = f->y1 = f->y2 = 0.0f;
}

static inline float hpf_run(biquad_t *f, float x)
{
    float y = f->b0 * x + f->b1 * f->x1 + f->b2 * f->x2 - f->a1 * f->y1 - f->a2 * f->y2;
    f->x2 = f->x1; f->x1 = x;
    f->y2 = f->y1; f->y1 = y;
    return y;
}

/* Codecs + Verstärker einschalten (Aufruf mit s_lock). Ca. 30–60 ms. */
static esp_err_t codecs_open(void)
{
    if (s_open) return ESP_OK;
    esp_codec_dev_sample_info_t fs = { .sample_rate = SAMPLE_RATE, .channel = 2, .bits_per_sample = 16 };
    if (esp_codec_dev_open(s_spk, &fs) != ESP_CODEC_DEV_OK) return ESP_FAIL;
    if (esp_codec_dev_open(s_mic, &fs) != ESP_CODEC_DEV_OK) { esp_codec_dev_close(s_spk); return ESP_FAIL; }
    esp_codec_dev_set_in_gain(s_mic, s_gain_db);
    esp_codec_dev_set_out_vol(s_spk, s_volume);
    s_open = true;
    return ESP_OK;
}

/* Codecs + Verstärker aus (Stromsparen). Aufruf mit s_lock. */
static void codecs_close(void)
{
    if (!s_open || s_info.recording) return;
    esp_codec_dev_close(s_mic);
    esp_codec_dev_close(s_spk);   /* schaltet auch den Verstärker (GPIO46) ab */
    s_open = false;
    ESP_LOGI(TAG, "Audio aus (Stromsparen)");
}

typedef enum { CMD_BEEP, CMD_PLAY } cmd_type_t;
typedef struct { cmd_type_t type; uint16_t freq, ms; char path[64]; } audio_cmd_t;
static QueueHandle_t s_cmd_q;

/* ---------- Aufnahme ---------- */

static void rec_task(void *arg)
{
    int16_t *buf = heap_caps_malloc(CHUNK_FRAMES * 2 * sizeof(int16_t), MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA);
    int16_t *mono = heap_caps_malloc(CHUNK_FRAMES * sizeof(int16_t), MALLOC_CAP_INTERNAL);
    bool first = true;
    int pk_l = 0, pk_r = 0, pk_n = 0;
    biquad_t hpf;
    hpf_init(&hpf, HPF_HZ, SAMPLE_RATE);
    const uint32_t mute_n = s_fresh_open ? WARMUP_MUTE_MS * SAMPLE_RATE / 1000 : 0;
    const uint32_t fade_n = s_fresh_open ? WARMUP_FADE_MS * SAMPLE_RATE / 1000 : 0;
    uint32_t pos = 0;                  /* Samples seit Aufnahmebeginn */
    float gain = 1.0f;                 /* Piep-Ausblendung, gleitend */
    const uint32_t hot_hold = BEEP_HOT_HOLD_MS * SAMPLE_RATE / 1000;
    uint32_t last_hot = 0;
    bool have_hot = false;
    uint32_t mute_from = 0, mute_to = 0;
    bool muting = false, beep_logged = false;
    /* Pegel-Auswertung: Spitze, Histogramm der 100-ms-Blöcke in dBFS, begrenzte Samples */
    float out_peak = 0.0f;
    double blk_ss = 0.0;
    uint32_t hist[91] = {0}, blocks = 0, limited = 0;

    while (s_rec_run) {
        int ret = esp_codec_dev_read(s_mic, buf, CHUNK_FRAMES * 2 * sizeof(int16_t));
        if (ret != ESP_CODEC_DEV_OK) {
            ESP_LOGE(TAG, "Mic-Lesefehler %d", ret);
            s_info.last_error = ESP_FAIL;
            continue;
        }
        if (first) {
            s_info.start_latency_ms = (uint32_t)((esp_timer_get_time() - s_t_press) / 1000);
            first = false;
        }
        int ml = 0, mr = 0;
        const int32_t t_read = now_ms();   /* ungefähr Zeitpunkt des letzten Samples im Block */
        const int32_t bs = s_beep_start_ms, be = s_beep_end_ms;
        for (int i = 0; i < CHUNK_FRAMES; i++) {
            int l = buf[2 * i], r = buf[2 * i + 1];
            /* Phase 1: beide Mikrofone mitteln. Phase 2: ESP-SR AFE (Rauschunterdrückung) prüfen. */
            int raw = (l + r) / 2;
            float y = hpf_run(&hpf, (float)raw);
            if (pos < mute_n) y = 0.0f;
            else if (pos < mute_n + fade_n) y *= (float)(pos - mute_n) / (float)fade_n;

            /* Piep ausblenden. Die Sample-Zeit wird eher zu spät geschätzt (Eingangsverzögerung),
             * daher beginnt das Ausblenden sicher nicht nach dem Piep. */
            bool in_beep = false;
            if (bs) {
                int32_t t = t_read - (int32_t)((CHUNK_FRAMES - 1 - i) * 1000 / SAMPLE_RATE);
                bool playing = (be == BEEP_PLAYING);
                if (t >= bs && (playing || t <= be + BEEP_SEARCH_MS) && abs(raw) > BEEP_HOT_LEVEL) {
                    last_hot = pos;
                    have_hot = true;
                }
                in_beep = t >= bs && (playing || t <= be + BEEP_TAIL_MS ||
                                      (have_hot && pos - last_hot < hot_hold));
            }
            if (in_beep) {
                if (!muting) { muting = true; mute_from = pos; }
                mute_to = pos;
                gain -= 1.0f / (5 * SAMPLE_RATE / 1000);
                if (gain < 0.0f) gain = 0.0f;
            } else if (gain < 1.0f) {
                gain += 1.0f / (10 * SAMPLE_RATE / 1000);
                if (gain > 1.0f) gain = 1.0f;
            }
            y *= gain * s_boost;
            y = soft_limit(y, &limited);
            if (fabsf(y) > out_peak) out_peak = fabsf(y);
            blk_ss += (double)y * y;
            if (muting && !in_beep && !beep_logged) {
                beep_logged = true;
                ESP_LOGI(TAG, "Piep ausgeblendet: %lu–%lu ms der Aufnahme",
                         (unsigned long)(mute_from * 1000 / SAMPLE_RATE), (unsigned long)(mute_to * 1000 / SAMPLE_RATE));
            }
            pos++;
            if (y > 32767.0f) y = 32767.0f;
            else if (y < -32768.0f) y = -32768.0f;
            mono[i] = (int16_t)lrintf(y);
            if (abs(l) > ml) ml = abs(l);
            if (abs(r) > mr) mr = abs(r);
        }
        if (ml > pk_l) pk_l = ml;
        if (mr > pk_r) pk_r = mr;
        if (++pk_n >= 5) { /* ~100 ms */
            s_info.peak_l = pk_l; s_info.peak_r = pk_r;
            pk_l = pk_r = pk_n = 0;
            double rms = sqrt(blk_ss / (5.0 * CHUNK_FRAMES));
            int db = rms > 0 ? (int)lrint(-20.0 * log10(rms / 32768.0)) : 90;
            hist[db < 0 ? 0 : db > 90 ? 90 : db]++;
            blocks++;
            blk_ss = 0.0;
        }
        if (fwrite(mono, sizeof(int16_t), CHUNK_FRAMES, s_file) != CHUNK_FRAMES) {
            ESP_LOGE(TAG, "SD-Schreibfehler");
            s_info.last_error = ESP_FAIL;
        } else {
            s_info.samples += CHUNK_FRAMES;
        }
    }
    /* Sprachpegel = Grenze, über der die lautesten 20 % der 100-ms-Blöcke liegen (Pausen zählen kaum) */
    if (blocks) {
        uint32_t want = blocks / 5 + 1, acc = 0;
        int sp = 90;
        for (int d = 0; d <= 90; d++) { acc += hist[d]; if (acc >= want) { sp = d; break; } }
        ESP_LOGI(TAG, "T1: Pegel: Spitze %.1f dBFS, Sprache -%d dBFS, begrenzt %lu Samples (Mic %.1f dB + %d dB digital)",
                 out_peak > 0 ? 20.0 * log10(out_peak / 32768.0) : -90.0, sp, (unsigned long)limited, s_gain_db, s_boost_db);
        s_info.speech_dbfs = -sp;
    }
    free(buf);
    free(mono);
    s_rec_task = NULL;
    xSemaphoreGive(s_rec_done);
    vTaskDelete(NULL);
}

esp_err_t audio_rec_start(const char *path, int64_t t_press_us)
{
    xSemaphoreTake(s_lock, portMAX_DELAY);
    if (s_info.recording) { xSemaphoreGive(s_lock); return ESP_ERR_INVALID_STATE; }
    s_fresh_open = !s_open;
    if (codecs_open() != ESP_OK) {
        ESP_LOGE(TAG, "Codecs lassen sich nicht einschalten");
        xSemaphoreGive(s_lock);
        return ESP_FAIL;
    }
    s_file = fopen(path, "wb");
    if (!s_file) {
        ESP_LOGE(TAG, "Kann %s nicht anlegen", path);
        xSemaphoreGive(s_lock);
        return ESP_FAIL;
    }
    setvbuf(s_file, s_file_buf, _IOFBF, FILE_BUF_SIZE);
    wav_header_t hdr;
    wav_header_fill(&hdr, SAMPLE_RATE, 1, 16, 0);
    fwrite(&hdr, sizeof(hdr), 1, s_file);

    memset(&s_info, 0, sizeof(s_info));
    strlcpy(s_info.path, path, sizeof(s_info.path));
    s_beep_start_ms = 0;
    s_beep_end_ms = 0;
    s_info.recording = true;
    s_t_press = t_press_us;
    s_rec_run = true;
    xSemaphoreTake(s_rec_done, 0); /* evtl. alten Zustand verwerfen */
    xTaskCreatePinnedToCore(rec_task, "rec", 4096, NULL, 10, &s_rec_task, 1);
    xSemaphoreGive(s_lock);
    ESP_LOGI(TAG, "Aufnahme -> %s", path);
    return ESP_OK;
}

static void stop_task_and_close(void)
{
    s_rec_run = false;
    xSemaphoreTake(s_rec_done, pdMS_TO_TICKS(500));
}

uint32_t audio_rec_stop(void)
{
    xSemaphoreTake(s_lock, portMAX_DELAY);
    if (!s_info.recording) { xSemaphoreGive(s_lock); return 0; }
    stop_task_and_close();
    /* Das Loslassen von Key3 klickt hörbar ins Mikrofon (ca. 2 ms Vollausschlag kurz vor Schluss):
     * die letzten TRIM_END_MS abschneiden. */
    const uint32_t trim = TRIM_END_MS * SAMPLE_RATE / 1000;
    s_info.samples = s_info.samples > trim ? s_info.samples - trim : 0;
    fflush(s_file);
    if (ftruncate(fileno(s_file), (off_t)(sizeof(wav_header_t) + s_info.samples * sizeof(int16_t))) != 0) {
        ESP_LOGW(TAG, "Aufnahme-Ende ließ sich nicht kürzen");   /* WAV-Kopf begrenzt trotzdem */
    }
    wav_header_t hdr;
    wav_header_fill(&hdr, SAMPLE_RATE, 1, 16, s_info.samples * sizeof(int16_t));
    fseek(s_file, 0, SEEK_SET);
    fwrite(&hdr, sizeof(hdr), 1, s_file);
    fflush(s_file);
    fsync(fileno(s_file));
    fclose(s_file);
    s_file = NULL;
    s_info.recording = false;
    uint32_t ms = s_info.samples * 1000 / SAMPLE_RATE;
    xSemaphoreGive(s_lock);
    ESP_LOGI(TAG, "Aufnahme fertig: %lu ms, Latenz %lu ms", (unsigned long)ms,
             (unsigned long)s_info.start_latency_ms);
    return ms;
}

void audio_rec_discard(void)
{
    xSemaphoreTake(s_lock, portMAX_DELAY);
    if (s_info.recording) {
        stop_task_and_close();
        fclose(s_file);
        s_file = NULL;
        s_info.recording = false;
        unlink(s_info.path);
        ESP_LOGI(TAG, "Aufnahme verworfen");
    }
    xSemaphoreGive(s_lock);
}

void audio_rec_get_info(audio_rec_info_t *out)
{
    *out = s_info;
}

/* ---------- Wiedergabe ---------- */

static void play_tone(uint16_t freq, uint16_t ms)
{
    const int frames = SAMPLE_RATE * ms / 1000;
    int16_t buf[CHUNK_FRAMES * 2];
    const int fade = SAMPLE_RATE / 200; /* 5 ms Ein-/Ausblenden gegen Knacken */
    const bool rec = s_info.recording;
    if (rec) {                          /* Reihenfolge: erst "läuft", dann Beginn (rec_task liest bs zuerst) */
        s_beep_end_ms = BEEP_PLAYING;
        int32_t t = now_ms();
        s_beep_start_ms = t ? t : 1;
    }
    for (int done = 0; done < frames; ) {
        int n = frames - done < CHUNK_FRAMES ? frames - done : CHUNK_FRAMES;
        for (int i = 0; i < n; i++) {
            int k = done + i;
            float env = 1.0f;
            if (k < fade) env = (float)k / fade;
            else if (k > frames - fade) env = (float)(frames - k) / fade;
            int16_t v = (int16_t)(sinf(2.0f * (float)M_PI * freq * k / SAMPLE_RATE) * 12000.0f * env);
            buf[2 * i] = buf[2 * i + 1] = v;
        }
        int r = esp_codec_dev_write(s_spk, buf, n * 2 * sizeof(int16_t));
        if (r != ESP_CODEC_DEV_OK) ESP_LOGE(TAG, "Lautsprecher-Schreibfehler %d", r);
        done += n;
    }
    if (rec) s_beep_end_ms = now_ms();   /* letzter Block übergeben; hörbar evtl. noch kurz länger */
}

static void play_file(const char *path)
{
    FILE *f = fopen(path, "rb");
    if (!f) { ESP_LOGE(TAG, "Kann %s nicht öffnen", path); return; }
    fseek(f, sizeof(wav_header_t), SEEK_SET);
    int16_t in[CHUNK_FRAMES], out[CHUNK_FRAMES * 2];
    size_t n;
    int peak = 0; uint32_t total = 0;
    while ((n = fread(in, sizeof(int16_t), CHUNK_FRAMES, f)) > 0) {
        for (size_t i = 0; i < n; i++) {
            out[2 * i] = out[2 * i + 1] = in[i];
            if (abs(in[i]) > peak) peak = abs(in[i]);
        }
        total += n;
        esp_codec_dev_write(s_spk, out, n * 2 * sizeof(int16_t));
    }
    fclose(f);
    ESP_LOGI(TAG, "T1: Abgespielt %s: %lu ms, Spitze %d%%", path, (unsigned long)(total / 16), peak * 100 / 32768);
}

static void play_task(void *arg)
{
    audio_cmd_t cmd;
    for (;;) {
        if (xQueueReceive(s_cmd_q, &cmd, pdMS_TO_TICKS(IDLE_CLOSE_MS))) {
            xSemaphoreTake(s_lock, portMAX_DELAY);
            esp_err_t err = codecs_open();
            xSemaphoreGive(s_lock);
            if (err != ESP_OK) continue;
            if (cmd.type == CMD_BEEP) play_tone(cmd.freq, cmd.ms);
            else play_file(cmd.path);
        } else {
            /* 3 s nichts zu tun: Codecs abschalten (nicht während einer Aufnahme) */
            xSemaphoreTake(s_lock, portMAX_DELAY);
            codecs_close();
            xSemaphoreGive(s_lock);
        }
    }
}

void audio_beep(uint16_t freq_hz, uint16_t ms)
{
    audio_cmd_t c = { .type = CMD_BEEP, .freq = freq_hz, .ms = ms };
    xQueueSend(s_cmd_q, &c, 0);
}

esp_err_t audio_play_wav(const char *path)
{
    audio_cmd_t c = { .type = CMD_PLAY };
    strlcpy(c.path, path, sizeof(c.path));
    return xQueueSend(s_cmd_q, &c, 0) == pdTRUE ? ESP_OK : ESP_ERR_TIMEOUT;
}

void audio_set_mic_gain(float db)
{
    s_gain_db = db;
    if (s_mic) {
        int r = s_open ? esp_codec_dev_set_in_gain(s_mic, db) : 0;
        ESP_LOGI(TAG, "T1: Mic-Verstaerkung %.1f dB (%d)", db, r);
    }
}

void audio_set_volume(int percent)
{
    ESP_LOGI(TAG, "T1: Lautstaerke %d %%", percent);
    s_volume = percent;
    if (s_spk && s_open) esp_codec_dev_set_out_vol(s_spk, percent);
}

/* ---------- Init ---------- */

esp_err_t audio_init(void)
{
    s_lock = xSemaphoreCreateMutex();
    s_rec_done = xSemaphoreCreateBinary();
    s_cmd_q = xQueueCreate(4, sizeof(audio_cmd_t));
    s_file_buf = heap_caps_malloc(FILE_BUF_SIZE, MALLOC_CAP_SPIRAM);

    /* I2S vollduplex, 16 kHz, 16 bit, Stereo (ES7210 liefert MIC1 links, MIC2 rechts) */
    const i2s_std_config_t i2s_cfg = {
        .clk_cfg = I2S_STD_CLK_DEFAULT_CONFIG(SAMPLE_RATE),
        .slot_cfg = I2S_STD_PHILIPS_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO),
        .gpio_cfg = {
            .mclk = BSP_I2S_MCLK, .bclk = BSP_I2S_SCLK, .ws = BSP_I2S_LCLK,
            .dout = BSP_I2S_DOUT, .din = BSP_I2S_DSIN,
            .invert_flags = { .mclk_inv = false, .bclk_inv = false, .ws_inv = false },
        },
    };
    esp_err_t err = bsp_audio_init(&i2s_cfg);
    if (err != ESP_OK) return err;

    s_spk = bsp_audio_codec_speaker_init();
    s_mic = bsp_audio_codec_microphone_init();
    if (!s_spk || !s_mic) {
        ESP_LOGE(TAG, "Codec-Init fehlgeschlagen (spk=%p mic=%p)", s_spk, s_mic);
        return ESP_FAIL;
    }

    esp_codec_dev_sample_info_t fs = {
        .sample_rate = SAMPLE_RATE,
        .channel = 2,
        .bits_per_sample = 16,
    };
    (void)fs;   /* Codecs werden erst bei Bedarf geöffnet (codecs_open) */

    xTaskCreatePinnedToCore(play_task, "play", 4096, NULL, 6, NULL, 1);
    ESP_LOGI(TAG, "Audio bereit (16 kHz, 2 Mics)");
    return ESP_OK;
}

bool audio_codecs_open(void) { return s_open; }

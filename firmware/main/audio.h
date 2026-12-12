/* Audio: Aufnahme 16 kHz / 16 bit mono WAV auf SD (beide Mics gemittelt), Pieptöne. */
#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "esp_err.h"

typedef struct {
    bool     recording;
    uint32_t samples;          /* bisher geschriebene Mono-Samples */
    int      peak_l, peak_r;   /* Spitzenpegel 0..32767 der letzten ~100 ms je Mikrofon */
    uint32_t start_latency_ms; /* Tastendruck -> erste Audiodaten */
    char     path[64];
    esp_err_t last_error;
    int      speech_dbfs;      /* nach der Aufnahme: Sprachpegel in dBFS (negativ) */
} audio_rec_info_t;

esp_err_t audio_init(void);
/* Startet die Aufnahme in path (Datei wird angelegt). t_press_us = esp_timer-Zeit des Tastendrucks. */
esp_err_t audio_rec_start(const char *path, int64_t t_press_us);
/* Beendet die Aufnahme, schreibt den WAV-Kopf. Liefert Dauer in ms. */
uint32_t  audio_rec_stop(void);
/* Bricht ab und löscht die Datei (z. B. bei < 0,4 s). */
void      audio_rec_discard(void);
void      audio_rec_get_info(audio_rec_info_t *out);

/* Piepton, blockiert nicht (läuft im Audio-Task). */
void      audio_beep(uint16_t freq_hz, uint16_t ms);
/* WAV-Datei abspielen (nur Testzwecke). */
esp_err_t audio_play_wav(const char *path);
void      audio_set_volume(int percent);
/* Mikrofonverstärkung des ES7210 in dB (0..37,5). */
void      audio_set_mic_gain(float db);
void      audio_set_boost_db(int db);
bool      audio_codecs_open(void);    /* Diagnose: Codecs/Verstärker gerade geöffnet */   /* digitale Zusatzverstärkung 0/6/12 dB */

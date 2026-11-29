/* Minimaler 44-Byte-PCM-WAV-Kopf. */
#pragma once
#include <stdint.h>
#include <string.h>

typedef struct __attribute__((packed)) {
    char     riff[4];
    uint32_t riff_size;
    char     wave[4];
    char     fmt[4];
    uint32_t fmt_size;
    uint16_t format;
    uint16_t channels;
    uint32_t sample_rate;
    uint32_t byte_rate;
    uint16_t block_align;
    uint16_t bits;
    char     data[4];
    uint32_t data_size;
} wav_header_t;

_Static_assert(sizeof(wav_header_t) == 44, "WAV-Kopf muss 44 Byte haben");

static inline void wav_header_fill(wav_header_t *h, uint32_t rate, uint16_t ch, uint16_t bits, uint32_t data_bytes)
{
    memcpy(h->riff, "RIFF", 4);
    h->riff_size = 36 + data_bytes;
    memcpy(h->wave, "WAVE", 4);
    memcpy(h->fmt, "fmt ", 4);
    h->fmt_size = 16;
    h->format = 1;
    h->channels = ch;
    h->sample_rate = rate;
    h->bits = bits;
    h->block_align = ch * bits / 8;
    h->byte_rate = rate * h->block_align;
    memcpy(h->data, "data", 4);
    h->data_size = data_bytes;
}

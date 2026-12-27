#ifndef NEKO_AUDIO_DSP_H
#define NEKO_AUDIO_DSP_H
#include <stdint.h>
#include <stddef.h>
#ifdef __cplusplus
extern "C" {
#endif

typedef struct { double b0, b1, b2, a1, a2, z1_l, z2_l, z1_r, z2_r; } Biquad;

typedef struct {
    Biquad eq[12];
    Biquad eq_ch[8][12]; /* per-channel EQ state for 3rd/4th speakers */
    int eq_count;
    Biquad exc_band1, exc_band2; /* L/R bandpass for exciter source (2.5kHz - 7kHz) */
    Biquad k1, k2;
    float width;
    float exciter_amount;
    double auto_cutoff_hz;
    int cutoff_checked;
    float ceiling_lin;
    float target_lufs;
    float bass_db;
    float treble_db;
    int preset;
    int channels;
    uint32_t sample_rate;

    double limiter_env;
    double gain_smooth;
    double subblock_ms[10];
    int subblock_pos, subblock_filled;
    size_t subblock_frames;
    double subblock_sum_l, subblock_sum_r;
    double integrated_gated_sum, integrated_gated_n;
    double max_gain_reduction_db;
    double peak_max;
    double clip_samples;
    double total_samples;
    double lufs_before_acc;
    double hf_out_power, mid_power;
    int enabled;
    int bypass;
} NekoAudioMaxDsp;

enum { NEKO_AUDIO_PRESET_HIFI = 0, NEKO_AUDIO_PRESET_DOLBY_COPROC = 1, NEKO_AUDIO_PRESET_HARMAN = 2, NEKO_AUDIO_PRESET_FLAT = 3 };

void nekoaudio_init(NekoAudioMaxDsp* d, uint32_t sample_rate, int channels);
void nekoaudio_reset(NekoAudioMaxDsp* d);
void nekoaudio_set_params(NekoAudioMaxDsp* d, int preset, int width_pct, int exciter_pct,
                        float bass_db, float treble_db, float target_lufs, float ceiling_dbtp);
void nekoaudio_process_float(NekoAudioMaxDsp* d, float* io, size_t frames, int channels, int bypass);
void nekoaudio_get_stats(const NekoAudioMaxDsp* d, double* lufs_m, double* lufs_s, double* lufs_i,
                       double* gr_db, double* peak_db, double* hf_ratio_db, double* clipped_pct);
#ifdef __cplusplus
}
#endif
#endif

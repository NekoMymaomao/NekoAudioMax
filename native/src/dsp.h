#ifndef AURALIS_DSP_H
#define AURALIS_DSP_H
#include <stdint.h>
#include <stddef.h>
#ifdef __cplusplus
extern "C" {
#endif

typedef struct { double b0, b1, b2, a1, a2, z1_l, z2_l, z1_r, z2_r; } Biquad;

typedef struct {
    Biquad eq[12];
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
} AuralisDsp;

enum { AURALIS_PRESET_HIFI = 0, AURALIS_PRESET_DOLBY_COPROC = 1, AURALIS_PRESET_HARMAN = 2, AURALIS_PRESET_FLAT = 3 };

void auralis_init(AuralisDsp* d, uint32_t sample_rate, int channels);
void auralis_reset(AuralisDsp* d);
void auralis_set_params(AuralisDsp* d, int preset, int width_pct, int exciter_pct,
                        float bass_db, float treble_db, float target_lufs, float ceiling_dbtp);
void auralis_process_float(AuralisDsp* d, float* io, size_t frames, int channels, int bypass);
void auralis_get_stats(const AuralisDsp* d, double* lufs_m, double* lufs_s, double* lufs_i,
                       double* gr_db, double* peak_db, double* hf_ratio_db, double* clipped_pct);
#ifdef __cplusplus
}
#endif
#endif

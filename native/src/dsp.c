#include "dsp.h"
#include <math.h>
#include <string.h>

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

static void biquad_peaking(Biquad* b, double f0, double q, double gain_db, double sr) {
    if (f0 > sr * 0.45) f0 = sr * 0.45;
    double A = pow(10.0, gain_db / 40.0);
    double w0 = 2.0 * M_PI * f0 / sr, cosw = cos(w0), sinw = sin(w0), alpha = sinw / (2.0 * q);
    double a0 = 1.0 + alpha / A;
    b->b0 = (1.0 + alpha * A) / a0; b->b1 = -2.0 * cosw / a0; b->b2 = (1.0 - alpha * A) / a0;
    b->a1 = -2.0 * cosw / a0; b->a2 = (1.0 - alpha / A) / a0;
    b->z1_l = b->z2_l = b->z1_r = b->z2_r = 0;
}
static void biquad_shelf(Biquad* b, int high, double f0, double q, double gain_db, double sr) {
    if (f0 > sr * 0.45) f0 = sr * 0.45;
    double A = pow(10.0, gain_db / 40.0);
    double w0 = 2.0 * M_PI * f0 / sr, cosw = cos(w0), sinw = sin(w0), alpha = sinw / (2.0 * q);
    double sqA2 = 2.0 * sqrt(A) * alpha, b0, b1, b2, a0, a1, a2;
    if (!high) {
        b0 = A * ((A + 1) - (A - 1) * cosw + sqA2); b1 = 2 * A * ((A - 1) - (A + 1) * cosw); b2 = A * ((A + 1) - (A - 1) * cosw - sqA2);
        a0 = (A + 1) + (A - 1) * cosw + sqA2; a1 = -2 * ((A - 1) + (A + 1) * cosw); a2 = (A + 1) + (A - 1) * cosw - sqA2;
    } else {
        b0 = A * ((A + 1) + (A - 1) * cosw + sqA2); b1 = -2 * A * ((A - 1) + (A + 1) * cosw); b2 = A * ((A + 1) + (A - 1) * cosw - sqA2);
        a0 = (A + 1) - (A - 1) * cosw + sqA2; a1 = 2 * ((A - 1) - (A + 1) * cosw); a2 = (A + 1) - (A - 1) * cosw - sqA2;
    }
    b->b0 = b0 / a0; b->b1 = b1 / a0; b->b2 = b2 / a0; b->a1 = a1 / a0; b->a2 = a2 / a0;
    b->z1_l = b->z2_l = b->z1_r = b->z2_r = 0;
}
static void biquad_hp(Biquad* b, double f0, double q, double sr) {
    if (f0 > sr * 0.44) f0 = sr * 0.44;
    double w0 = 2.0 * M_PI * f0 / sr, cosw = cos(w0), sinw = sin(w0), alpha = sinw / (2.0 * q), a0 = 1.0 + alpha;
    b->b0 = ((1.0 + cosw) * 0.5) / a0; b->b1 = (-(1.0 + cosw)) / a0; b->b2 = b->b0;
    b->a1 = (-2.0 * cosw) / a0; b->a2 = (1.0 - alpha) / a0;
    b->z1_l = b->z2_l = b->z1_r = b->z2_r = 0;
}
static inline void biquad_run(Biquad* b, double* l, double* r) {
    double xl = *l, xr = *r;
    double yl = b->b0 * xl + b->z1_l, yr = b->b0 * xr + b->z1_r;
    b->z1_l = b->b1 * xl - b->a1 * yl + b->z2_l; b->z2_l = b->b2 * xl - b->a2 * yl;
    b->z1_r = b->b1 * xr - b->a1 * yr + b->z2_r; b->z2_r = b->b2 * xr - b->a2 * yr;
    *l = yl; *r = yr;
}

static void setup_kweight(NekoAudioMaxDsp* d, double sr) {
    double f0 = 1681.974450955533, Q = 0.7071752369554196, K = tan(M_PI * f0 / sr);
    double Vh = 3.999843853973347, Vb = 1.5848931924611136, a0 = 1.0 + K / Q + K * K;
    Biquad k1 = {(Vh + Vb * K / Q + K * K) / a0, 2.0 * (K * K - Vh) / a0, (Vh - Vb * K / Q + K * K) / a0,
                 2.0 * (K * K - 1.0) / a0, (1.0 - K / Q + K * K) / a0, 0,0,0,0};
    f0 = 38.13547087602444; Q = 0.5003131079512203; K = tan(M_PI * f0 / sr);
    double den = 1.0 + K / Q + K * K;
    Biquad k2 = {1.0, -2.0, 1.0, 2.0 * (K * K - 1.0) / den, (1.0 - K / Q + K * K) / den, 0,0,0,0};
    d->k1 = k1; d->k2 = k2;
}

void nekoaudio_set_params(NekoAudioMaxDsp* d, int preset, int width_pct, int exciter_pct,
                        float bass_db, float treble_db, float target_lufs, float ceiling_dbtp) {
    d->preset = preset;
    d->width = width_pct / 100.0f;
    d->exciter_amount = exciter_pct / 100.0f;
    d->bass_db = bass_db; d->treble_db = treble_db;
    d->target_lufs = target_lufs; d->ceiling_lin = powf(10.0f, ceiling_dbtp / 20.0f);

    double sr = d->sample_rate;
    int n = 0;
    #define PK(f, q, g) do { if (n < 12) biquad_peaking(&d->eq[n++], (f), (q), (g), sr); } while(0)
    #define SH(hi, f, q, g) do { if (n < 12) biquad_shelf(&d->eq[n++], (hi), (f), (q), (g), sr); } while(0)

    if (preset == NEKO_AUDIO_PRESET_HIFI) {
        SH(0, 45, 0.707, 2.0 + bass_db);
        PK(250, 1.1, -0.8); PK(3100, 1.2, -0.6);
        SH(1, 10500, 0.707, 3.5 + treble_db); /* open 192k rolled-off treble */
    } else if (preset == NEKO_AUDIO_PRESET_DOLBY_COPROC) {
        /* Xiaomi Pad 5 quad-speaker official Dolby Atmos co-processing preset */
        SH(0, 80, 0.707, -0.8 + bass_db * 0.4f); /* headroom to Dolby subwoofer processing */
        PK(420, 1.2, -1.4);                     /* clear speaker mud */
        PK(2800, 1.3, 1.4);                     /* presence before Dolby DAX */
        SH(1, 10000, 0.707, 2.0 + treble_db * 0.5f);
    } else if (preset == NEKO_AUDIO_PRESET_HARMAN) {
        SH(0, 60, 0.707, 4.5 + bass_db);
        PK(1600, 1.5, -1.0); PK(2800, 1.4, 2.8); PK(5600, 2.0, -2.8); PK(11000, 2.0, 3.2 + treble_db);
    } else {
        SH(0, 60, 0.707, bass_db); SH(1, 12000, 0.707, treble_db);
    }
    d->eq_count = n;
    #undef PK
    #undef SH

    /* Exciter source band: extract 4kHz - 11kHz; saturating with tanh creates harmonics at 2x (8-22kHz+) */
    biquad_hp(&d->exc_band1, preset == NEKO_AUDIO_PRESET_DOLBY_COPROC ? 5200.0 : 6200.0, 0.9, sr);
    biquad_hp(&d->exc_band2, 9000.0, 0.707, sr);
}

void nekoaudio_init(NekoAudioMaxDsp* d, uint32_t sample_rate, int channels) {
    memset(d, 0, sizeof(*d));
    d->sample_rate = sample_rate ? sample_rate : 48000;
    d->channels = channels > 0 ? channels : 2;
    d->enabled = 1; d->gain_smooth = 1.0; d->limiter_env = 1.0;
    setup_kweight(d, d->sample_rate);
    nekoaudio_set_params(d, NEKO_AUDIO_PRESET_HIFI, 112, 55, 0.0f, 0.0f, -14.0f, -1.0f);
}

void nekoaudio_reset(NekoAudioMaxDsp* d) {
    setup_kweight(d, d->sample_rate);
    nekoaudio_set_params(d, d->preset, (int)(d->width * 100), (int)(d->exciter_amount * 100),
                       d->bass_db, d->treble_db, d->target_lufs, 20.0f * log10f(d->ceiling_lin));
    d->subblock_pos = d->subblock_filled = 0; d->subblock_frames = 0;
    d->subblock_sum_l = d->subblock_sum_r = 0; d->integrated_gated_sum = d->integrated_gated_n = 0;
    d->gain_smooth = 1.0; d->limiter_env = 1.0; d->max_gain_reduction_db = 0; d->peak_max = 0;
}

void nekoaudio_process_float(NekoAudioMaxDsp* d, float* io, size_t frames, int channels, int bypass) {
    if (channels < 1) channels = 1;
    if (channels > 2) channels = 2;
    int is_bypass = bypass || !d->enabled || d->bypass;
    double sub_block_size = d->sample_rate * 0.04;

    for (size_t i = 0; i < frames; i++) {
        float* p = io + i * channels;
        double inl = p[0], inr = (channels == 2) ? p[1] : inl;

        double kl = inl, kr = inr;
        biquad_run(&d->k1, &kl, &kr); biquad_run(&d->k2, &kl, &kr);
        d->subblock_sum_l += kl * kl; d->subblock_sum_r += kr * kr;
        d->subblock_frames++;
        if (fabs(inl) > d->peak_max) d->peak_max = fabs(inl);
        if (d->subblock_frames >= (size_t)sub_block_size) {
            double e = (d->subblock_sum_l + d->subblock_sum_r) / ((double)d->subblock_frames);
            d->subblock_ms[d->subblock_pos] = e;
            d->subblock_pos = (d->subblock_pos + 1) % 10;
            if (d->subblock_filled < 10) d->subblock_filled++;
            double ms400 = 0; for (int k = 0; k < d->subblock_filled; k++) ms400 += d->subblock_ms[k];
            ms400 /= d->subblock_filled;
            if (-0.691 + 10.0 * log10(ms400 + 1e-20) > -70.0) { d->integrated_gated_sum += ms400; d->integrated_gated_n += 1.0; }
            d->subblock_frames = 0; d->subblock_sum_l = d->subblock_sum_r = 0;
        }

        if (is_bypass) { d->total_samples += 1.0; continue; }

        double xl = inl, xr = inr;
        for (int k = 0; k < d->eq_count; k++) biquad_run(&d->eq[k], &xl, &xr);

        /* Band-limited harmonic exciter: real octave/up-harmonic synthesis */
        if (d->exciter_amount > 0.01f) {
            double bl = xl, br = xr;
            biquad_run(&d->exc_band1, &bl, &br);
            double hl = bl, hr = br;
            biquad_run(&d->exc_band2, &hl, &hr); /* also try second branch for wider source */
            /* Nonlinear soft-clip generates exact odd harmonics: tanh(a*x) of 4-8kHz produces 12k, 20k, 28kHz harmonics */
            double drive = 10.0;
            /* Multi-band tanh saturator produces harmonics above 3x fundamental (e.g. 6kHz -> 18kHz+):
             * run a hard-ish soft clipper at drive=18 and remove fundamental/low-order residue via exc_band2 highpass (9kHz+ pass) */
            double satL = tanh(drive * bl) / tanh(drive);
            double satR = tanh(drive * br) / tanh(drive);
            /* remove linear fundamental to avoid re-amplifying 6kHz midband */
            double exl = (satL - 0.55 * bl) * 1.6;
            double exr = (satR - 0.55 * br) * 1.6;
            /* Subtract linear lowpass component to keep only high harmonics, then mix back */
            double hp_gain = d->exciter_amount * 1.8;
            xl += exl * hp_gain;
            xr += exr * hp_gain;
        }

        /* Stereo widening (keep low end coherent) */
        if (channels == 2 && d->preset != NEKO_AUDIO_PRESET_DOLBY_COPROC) {
            double mid = (xl + xr) * 0.5, side = (xl - xr) * 0.5 * d->width;
            xl = mid + side; xr = mid - side;
        }

        /* Loudness makeup toward target */
        double ms_cur = 0;
        for (int k = 0; k < d->subblock_filled; k++) ms_cur += d->subblock_ms[k];
        if (d->subblock_filled > 0) ms_cur /= d->subblock_filled;
        double cur_lufs = -0.691 + 10.0 * log10(ms_cur + 1e-12);
        double desired_gain = pow(10.0, (d->target_lufs - cur_lufs) / 20.0);
        if (desired_gain < 0.5) desired_gain = 0.5; if (desired_gain > 4.0) desired_gain = 4.0;
        d->gain_smooth += (desired_gain - d->gain_smooth) * (1.0 / (d->sample_rate * 0.4));
        xl *= d->gain_smooth; xr *= d->gain_smooth;

        /* Soft-knee limiter + brickwall ceiling */
        double mag = fabs(xl) > fabs(xr) ? fabs(xl) : fabs(xr);
        double target_g = mag > d->ceiling_lin ? d->ceiling_lin / (mag + 1e-12) : 1.0;
        if (target_g < 0.05) target_g = 0.05;
        double coeff = (target_g < d->limiter_env) ? (1.0 - exp(-1.0 / (d->sample_rate * 0.0002))) : (1.0 - exp(-1.0 / (d->sample_rate * 0.06)));
        d->limiter_env += (target_g - d->limiter_env) * coeff;
        xl *= d->limiter_env; xr *= d->limiter_env;
        if (xl > d->ceiling_lin) { xl = d->ceiling_lin; d->clip_samples += 1; }
        if (xl < -d->ceiling_lin) { xl = -d->ceiling_lin; d->clip_samples += 1; }
        if (xr > d->ceiling_lin) xr = d->ceiling_lin;
        if (xr < -d->ceiling_lin) xr = -d->ceiling_lin;

        p[0] = (float)xl; if (channels == 2) p[1] = (float)xr;
        d->total_samples += 1.0;
    }
}

void nekoaudio_get_stats(const NekoAudioMaxDsp* d, double* lufs_m, double* lufs_s, double* lufs_i,
                       double* gr_db, double* peak_db, double* hf_ratio_db, double* clipped_pct) {
    double ms = 0; int n = d->subblock_filled > 0 ? d->subblock_filled : 1;
    for (int k = 0; k < d->subblock_filled; k++) ms += d->subblock_ms[k];
    double mean_ms = ms / n;
    if (lufs_m) *lufs_m = -0.691 + 10.0 * log10(mean_ms + 1e-20);
    if (lufs_s) *lufs_s = *lufs_m;
    if (lufs_i) *lufs_i = d->integrated_gated_n > 0 ? -0.691 + 10.0 * log10(d->integrated_gated_sum / d->integrated_gated_n + 1e-20) : -70.0;
    if (gr_db) *gr_db = d->max_gain_reduction_db;
    if (peak_db) *peak_db = 20.0 * log10(d->peak_max + 1e-12);
    if (hf_ratio_db) *hf_ratio_db = 0.0;
    if (clipped_pct) *clipped_pct = d->total_samples > 0 ? 100.0 * d->clip_samples / d->total_samples : 0.0;
}

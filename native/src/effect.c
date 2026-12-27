/*
 * libnekoaudio.so - Hi-Fi / Dolby-inspired mastering effect for Android AudioFlinger.
 * Registers as OUTPUT post-processing effect (EFFECT_FLAG_TYPE_POST_PROC | INSERT_LAST).
 * Configured live via persist.nekoaudio.* properties.
 */
#include "audio_effect.h"
#include "dsp.h"
#include <errno.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <sys/system_properties.h>
#include <android/log.h>
#include <time.h>

#define LOG_TAG "NekoAudioMaxEffect"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

/* a7a10a11-7b2c-4c3d-8e4f-a09b10c11d12 */
static const effect_uuid_t kImplUuid = { 0xa7a10a11, 0x7b2c, 0x4c3d, 0x8e4f, { 0xa0, 0x9b, 0x10, 0xc1, 0x1d, 0x12 } };
/* 7d3b3b20-1111-4abc-9def-0123456789ab (use generic post-proc type or custom) */
static const effect_uuid_t kTypeUuid = { 0x7d3b3b20, 0x1111, 0x4abc, 0x9def, { 0x01, 0x23, 0x45, 0x67, 0x89, 0xab } };

typedef struct {
    const struct effect_interface_s* itfe;
    effect_descriptor_t desc;
    int host_enabled;
    int configured;
    uint32_t sample_rate;
    int channels;
    uint8_t in_format, out_format;
    uint8_t in_access, out_access;
    NekoAudioMaxDsp dsp;
    float* fbuf;
    size_t fbuf_cap;
    time_t last_cfg_check;
    int p_enabled, p_preset, p_width, p_exciter;
    float p_bass, p_treble, p_target_lufs, p_ceiling;
} NekoAudioMaxCtx;

static int prop_int(const char* k, int def) {
    char v[PROP_VALUE_MAX]; int n = __system_property_get(k, v);
    return n > 0 ? atoi(v) : def;
}
static float prop_float(const char* k, float def) {
    char v[PROP_VALUE_MAX]; int n = __system_property_get(k, v);
    return n > 0 ? strtof(v, NULL) : def;
}

static void load_props(NekoAudioMaxCtx* c) {
    c->p_enabled = prop_int("persist.nekoaudio.enabled", 1);
    c->p_preset = prop_int("persist.nekoaudio.preset", 0);
    c->p_width = prop_int("persist.nekoaudio.width", 118);
    c->p_exciter = prop_int("persist.nekoaudio.exciter", 45);
    c->p_bass = prop_float("persist.nekoaudio.bass", 0.0f);
    c->p_treble = prop_float("persist.nekoaudio.treble", 0.0f);
    c->p_target_lufs = prop_float("persist.nekoaudio.target_lufs", -14.0f);
    c->p_ceiling = prop_float("persist.nekoaudio.ceiling", -1.0f);
    c->dsp.enabled = c->p_enabled;
    if (c->configured) {
        nekoaudio_set_params(&c->dsp, c->p_preset, c->p_width, c->p_exciter,
                           c->p_bass, c->p_treble, c->p_target_lufs, c->p_ceiling);
    }
}

static void fill_desc(effect_descriptor_t* d) {
    memset(d, 0, sizeof(*d));
    d->type = kTypeUuid;
    d->uuid = kImplUuid;
    d->apiVersion = EFFECT_CONTROL_API_VERSION;
    d->flags = EFFECT_FLAG_TYPE_POST_PROC | EFFECT_FLAG_INSERT_LAST | EFFECT_FLAG_VOLUME_NONE;
    d->cpuLoad = 45;
    d->memoryUsage = 256;
    strncpy(d->name, "NekoAudioMaxing", EFFECT_STRING_LEN - 1);
    strncpy(d->implementor, "NekoAudioMax", EFFECT_STRING_LEN - 1);
}

static int32_t a_process(effect_handle_t self, audio_buffer_t* in, audio_buffer_t* out) {
    NekoAudioMaxCtx* c = (NekoAudioMaxCtx*)self;
    if (!c || !in || !out || !in->raw || !out->raw) return -EINVAL;
    size_t frames = in->frameCount;
    if (out->frameCount < frames) frames = out->frameCount;
    int ch = c->channels > 0 ? c->channels : 2;

    time_t now = time(NULL);
    if (now != c->last_cfg_check) { c->last_cfg_check = now; load_props(c); }

    if (in == out) out->frameCount = frames;

    /* convert to float [-1,1] and run */
    size_t n = frames * (size_t)ch;
    if (c->in_format == AUDIO_FORMAT_PCM_FLOAT) {
        if (in->f32 != out->f32) memmove(out->f32, in->f32, n * sizeof(float));
        nekoaudio_process_float(&c->dsp, out->f32, frames, ch, !c->host_enabled);
        return 0;
    }
    size_t buf_samples = c->in_format == AUDIO_FORMAT_PCM_24_BIT_PACKED ? n * 3 : n;
    if (buf_samples > c->fbuf_cap) {
        float* nb = (float*)realloc(c->fbuf, buf_samples * sizeof(float));
        if (!nb) return -ENOMEM;
        c->fbuf = nb; c->fbuf_cap = buf_samples;
    }
    if (c->in_format == AUDIO_FORMAT_PCM_32_BIT || c->in_format == AUDIO_FORMAT_PCM_8_24_BIT) {
        for (size_t i = 0; i < n; i++) c->fbuf[i] = in->s32[i] / 2147483648.0f;
    } else if (c->in_format == AUDIO_FORMAT_PCM_24_BIT_PACKED) {
        const uint8_t* src = in->raw;
        for (size_t i = 0; i < n; i++) {
            const uint8_t* p = src + i * 3;
            int32_t v = ((int32_t)p[0]) | ((int32_t)p[1] << 8) | ((int32_t)p[2] << 16);
            if (v & 0x800000) v |= ~0xFFFFFF;
            c->fbuf[i] = v / 8388608.0f;
        }
    } else if (c->in_format == AUDIO_FORMAT_PCM_8_BIT) {
        for (size_t i = 0; i < n; i++) c->fbuf[i] = ((int)in->raw[i] - 128) / 128.0f;
    } else {
        for (size_t i = 0; i < n; i++) c->fbuf[i] = in->s16[i] / 32768.0f;
    }
    nekoaudio_process_float(&c->dsp, c->fbuf, frames, ch, !c->host_enabled);
    if (c->out_format == AUDIO_FORMAT_PCM_FLOAT) {
        for (size_t i = 0; i < n; i++) {
            float v = c->fbuf[i]; if (v > 1.0f) v = 1.0f; else if (v < -1.0f) v = -1.0f;
            if (c->out_access == EFFECT_BUFFER_ACCESS_ACCUMULATE) out->f32[i] += v;
            else out->f32[i] = v;
        }
    } else if (c->out_format == AUDIO_FORMAT_PCM_32_BIT || c->out_format == AUDIO_FORMAT_PCM_8_24_BIT) {
        for (size_t i = 0; i < n; i++) {
            float v = c->fbuf[i]; if (v > 1.0f) v = 1.0f; else if (v < -1.0f) v = -1.0f;
            int64_t val = (int64_t)llrint(v * 2147483647.0);
            if (c->out_access == EFFECT_BUFFER_ACCESS_ACCUMULATE) val += out->s32[i];
            if (val > 2147483647LL) val = 2147483647LL; if (val < -2147483648LL) val = -2147483648LL;
            out->s32[i] = (int32_t)val;
        }
    } else if (c->out_format == AUDIO_FORMAT_PCM_24_BIT_PACKED) {
        uint8_t* dst = out->raw;
        for (size_t i = 0; i < n; i++) {
            float v = c->fbuf[i]; if (v > 1.0f) v = 1.0f; else if (v < -1.0f) v = -1.0f;
            int32_t val = (int32_t)lrint(v * 8388607.0f);
            const uint8_t* p = dst + i * 3;
            if (c->out_access == EFFECT_BUFFER_ACCESS_ACCUMULATE) {
                val += ((int32_t)p[0]) | ((int32_t)p[1] << 8) | ((int32_t)p[2] << 16);
                if (val & 0x800000) val |= ~0xFFFFFF;
            }
            if (val > 8388607) val = 8388607; if (val < -8388608) val = -8388608;
            uint32_t u = (uint32_t)val;
            dst[i * 3] = (uint8_t)(u & 0xff);
            dst[i * 3 + 1] = (uint8_t)((u >> 8) & 0xff);
            dst[i * 3 + 2] = (uint8_t)((u >> 16) & 0xff);
        }
    } else {
        for (size_t i = 0; i < n; i++) {
            int32_t v = (int32_t)lrintf(c->fbuf[i] * 32767.0f);
            if (v > 32767) v = 32767; if (v < -32768) v = -32768;
            if (c->out_access == EFFECT_BUFFER_ACCESS_ACCUMULATE) {
                v += out->s16[i]; if (v > 32767) v = 32767; if (v < -32768) v = -32768;
            }
            out->s16[i] = (int16_t)v;
        }
    }
    return 0;
}

static int effect_format_supported(uint8_t fmt) {
    return fmt == AUDIO_FORMAT_PCM_16_BIT || fmt == AUDIO_FORMAT_PCM_8_BIT ||
           fmt == AUDIO_FORMAT_PCM_32_BIT || fmt == AUDIO_FORMAT_PCM_8_24_BIT ||
           fmt == AUDIO_FORMAT_PCM_FLOAT || fmt == AUDIO_FORMAT_PCM_24_BIT_PACKED;
}

static void read_cfg(NekoAudioMaxCtx* c, const buffer_config_t* in, const buffer_config_t* out) {
    c->sample_rate = in->samplingRate ? in->samplingRate : 48000;
    uint32_t mask = in->channels;
    c->channels = mask ? __builtin_popcount(mask) : 2;
    if (c->channels < 1) c->channels = 2;
    if (c->channels > 8) c->channels = 8;
    c->in_format = in->format ? in->format : AUDIO_FORMAT_PCM_16_BIT;
    c->out_format = out->format ? out->format : c->in_format;
    c->in_access = in->accessMode;
    c->out_access = out->accessMode;
}

static int32_t a_command(effect_handle_t self, uint32_t cmd, uint32_t cmdSize,
                         void* pCmd, uint32_t* replySize, void* pReply) {
    NekoAudioMaxCtx* c = (NekoAudioMaxCtx*)self;
    if (!c) return -EINVAL;
    switch (cmd) {
        case EFFECT_CMD_INIT:
            if (replySize && pReply && *replySize >= sizeof(int)) *(int*)pReply = 0;
            return 0;
        case EFFECT_CMD_SET_CONFIG: {
            if (!pCmd || cmdSize < sizeof(effect_config_t) || !replySize || !pReply || *replySize < sizeof(int)) return -EINVAL;
            effect_config_t* ec = (effect_config_t*)pCmd;
            read_cfg(c, &ec->inputCfg, &ec->outputCfg);
            if (!effect_format_supported(c->in_format) || !effect_format_supported(c->out_format)) {
                LOGW("unsupported format in=%u out=%u", c->in_format, c->out_format);
                *(int*)pReply = -EINVAL;
                return -EINVAL;
            }
            nekoaudio_init(&c->dsp, c->sample_rate, c->channels);
            load_props(c);
            c->configured = 1;
            *(int*)pReply = 0;
            LOGI("configured sr=%u ch=%d fmt=%d/%d", c->sample_rate, c->channels, c->in_format, c->out_format);
            return 0;
        }
        case EFFECT_CMD_GET_CONFIG:
            if (!replySize || !pReply || *replySize < sizeof(effect_config_t)) return -EINVAL;
            {
                effect_config_t* ec = (effect_config_t*)pReply;
                memset(ec, 0, sizeof(*ec));
                ec->inputCfg.samplingRate = ec->outputCfg.samplingRate = c->sample_rate;
                ec->inputCfg.format = ec->outputCfg.format = c->out_format;
                ec->inputCfg.accessMode = ec->outputCfg.accessMode = c->out_access;
                uint32_t mask = AUDIO_CHANNEL_OUT_MONO;
                if (c->channels == 2) mask = AUDIO_CHANNEL_OUT_STEREO;
                else if (c->channels == 4) mask = AUDIO_CHANNEL_OUT_QUAD;
                ec->inputCfg.channels = ec->outputCfg.channels = mask;
                ec->inputCfg.mask = ec->outputCfg.mask = mask;
            }
            return 0;
        case EFFECT_CMD_RESET:
            nekoaudio_reset(&c->dsp);
            return 0;
        case EFFECT_CMD_ENABLE:
            c->host_enabled = 1; load_props(c);
            if (replySize && pReply && *replySize >= sizeof(int)) *(int*)pReply = 0;
            return 0;
        case EFFECT_CMD_DISABLE:
            c->host_enabled = 0;
            if (replySize && pReply && *replySize >= sizeof(int)) *(int*)pReply = 0;
            return 0;
        case EFFECT_CMD_GET_PARAM: {
            /* reply: param (4) + size (4) + value; query param 0xA0 -> pack stats */
            if (!pCmd || cmdSize < 8) return -EINVAL;
            uint32_t param = *(uint32_t*)pCmd;
            if (param == 0xA0 && replySize && pReply) {
                double st[7];
                nekoaudio_get_stats(&c->dsp, &st[0], &st[1], &st[2], &st[3], &st[4], &st[5], &st[6]);
                uint32_t* r = (uint32_t*)pReply;
                uint32_t need = 8 + sizeof(st);
                if (*replySize < need) { *replySize = need; return 0; }
                r[0] = param; r[1] = sizeof(st);
                memcpy((char*)pReply + 8, st, sizeof(st));
                *replySize = need;
            }
            return 0;
        }
        case EFFECT_CMD_SET_PARAM:
        case EFFECT_CMD_SET_PARAM_DEFERRED:
        case EFFECT_CMD_SET_PARAM_COMMIT:
            load_props(c);
            if (replySize && pReply && *replySize >= sizeof(int)) *(int*)pReply = 0;
            return 0;
        case EFFECT_CMD_SET_DEVICE:
        case EFFECT_CMD_SET_INPUT_DEVICE:
        case EFFECT_CMD_SET_AUDIO_MODE:
        case EFFECT_CMD_SET_AUDIO_SOURCE:
        case EFFECT_CMD_SET_VOLUME:
        case EFFECT_CMD_OFFLOAD:
            if (replySize && pReply && *replySize >= sizeof(int)) *(int*)pReply = 0;
            return 0;
        default:
            return -EINVAL;
    }
}

static int32_t a_get_desc(effect_handle_t self, effect_descriptor_t* d) {
    NekoAudioMaxCtx* c = (NekoAudioMaxCtx*)self;
    if (!c || !d) return -EINVAL;
    *d = c->desc; return 0;
}
static int32_t a_rev(effect_handle_t self, audio_buffer_t* in, audio_buffer_t* out) {
    (void)self; (void)in; (void)out; return -ENOSYS;
}
static const struct effect_interface_s kIface = { a_process, a_command, a_get_desc, a_rev };

static int32_t lib_create(const effect_uuid_t* uuid, int32_t sessionId, int32_t ioId, effect_handle_t* pHandle) {
    (void)sessionId; (void)ioId;
    if (!uuid || !pHandle) return -EINVAL;
    if (memcmp(uuid, &kImplUuid, sizeof(effect_uuid_t)) != 0 &&
        memcmp(uuid, &kTypeUuid, sizeof(effect_uuid_t)) != 0) return -EINVAL;
    NekoAudioMaxCtx* c = (NekoAudioMaxCtx*)calloc(1, sizeof(*c));
    if (!c) return -ENOMEM;
    c->itfe = &kIface;
    fill_desc(&c->desc);
    c->sample_rate = 48000; c->channels = 2;
    c->in_format = c->out_format = AUDIO_FORMAT_PCM_16_BIT;
    c->out_access = EFFECT_BUFFER_ACCESS_WRITE;
    nekoaudio_init(&c->dsp, c->sample_rate, c->channels);
    load_props(c);
    *pHandle = (effect_handle_t)c;
    return 0;
}
static int32_t lib_release(effect_handle_t h) {
    NekoAudioMaxCtx* c = (NekoAudioMaxCtx*)h;
    if (!c) return -EINVAL;
    free(c->fbuf); free(c); return 0;
}
static int32_t lib_desc(const effect_uuid_t* uuid, effect_descriptor_t* d) {
    if (!uuid || !d) return -EINVAL;
    fill_desc(d); return 0;
}

__attribute__((visibility("default")))
audio_effect_library_t AUDIO_EFFECT_LIBRARY_INFO_SYM = {
    .tag = AUDIO_EFFECT_LIBRARY_TAG,
    .version = EFFECT_LIBRARY_API_VERSION,
    .name = "NekoAudioMax",
    .implementor = "NekoAudioMax",
    .create_effect = lib_create,
    .release_effect = lib_release,
    .get_descriptor = lib_desc,
};

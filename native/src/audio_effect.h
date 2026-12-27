/*
 * Minimal AOSP Audio Effect HAL v3 ABI definitions for libnekoaudio.so.
 * Kept dependency-free so the module compiles with the NDK clang driver alone.
 */
#ifndef NEKO_AUDIO_EFFECT_H
#define NEKO_AUDIO_EFFECT_H
#include <stdint.h>
#include <stddef.h>
#include <sys/types.h>

#ifdef __cplusplus
extern "C" {
#endif

#define EFFECT_CONTROL_API_VERSION 0x0200
#define EFFECT_LIBRARY_API_VERSION 0x0200
#define EFFECT_STRING_LEN 64
#define PROP_VALUE_MAX 92

#define EFFECT_FLAG_TYPE_MASK 0x000f
#define EFFECT_FLAG_TYPE_POST_PROC 0x0002
#define EFFECT_FLAG_INSERT_LAST 0x0200
#define EFFECT_FLAG_VOLUME_NONE 0x0000

#define EFFECT_BUFFER_ACCESS_WRITE 0x0
#define EFFECT_BUFFER_ACCESS_ACCUMULATE 0x1

#define EFFECT_CONFIG_ALL 0x7f
#define AUDIO_FORMAT_PCM_16_BIT 0x1u
#define AUDIO_FORMAT_PCM_8_BIT 0x2u
#define AUDIO_FORMAT_PCM_32_BIT 0x3u
#define AUDIO_FORMAT_PCM_8_24_BIT 0x4u
#define AUDIO_FORMAT_PCM_FLOAT 0x5u
#define AUDIO_FORMAT_PCM_24_BIT_PACKED 0x6u

#define AUDIO_CHANNEL_OUT_MONO 0x1u
#define AUDIO_CHANNEL_OUT_STEREO 0x3u
#define AUDIO_CHANNEL_OUT_QUAD 0x33u

#define EFFECT_CMD_INIT 0
#define EFFECT_CMD_SET_CONFIG 1
#define EFFECT_CMD_RESET 2
#define EFFECT_CMD_ENABLE 3
#define EFFECT_CMD_DISABLE 4
#define EFFECT_CMD_SET_PARAM 5
#define EFFECT_CMD_SET_PARAM_DEFERRED 6
#define EFFECT_CMD_SET_PARAM_COMMIT 7
#define EFFECT_CMD_GET_PARAM 8
#define EFFECT_CMD_SET_DEVICE 9
#define EFFECT_CMD_SET_VOLUME 10
#define EFFECT_CMD_SET_AUDIO_MODE 11
#define EFFECT_CMD_SET_AUDIO_SOURCE 12
#define EFFECT_CMD_SET_INPUT_DEVICE 13
#define EFFECT_CMD_OFFLOAD 14
#define EFFECT_CMD_GET_CONFIG 15

typedef struct {
    uint32_t timeLow;
    uint16_t timeMid;
    uint16_t timeHiAndVersion;
    uint16_t clockSeq;
    uint8_t node[6];
} effect_uuid_t;

typedef struct {
    uint32_t samplingRate;
    uint32_t format;
    uint32_t channels;
    uint32_t mask;
    int32_t accessMode;
} buffer_config_t;

typedef struct {
    buffer_config_t inputCfg;
    buffer_config_t outputCfg;
    int32_t accessMode;
} effect_config_t;

typedef struct {
    union { uint8_t* raw; int16_t* s16; int32_t* s32; float* f32; };
    size_t frameCount;
} audio_buffer_t;

typedef struct {
    effect_uuid_t type;
    effect_uuid_t uuid;
    uint32_t apiVersion;
    uint32_t flags;
    int16_t cpuLoad;
    int16_t memoryUsage;
    char name[EFFECT_STRING_LEN];
    char implementor[EFFECT_STRING_LEN];
} effect_descriptor_t;

struct effect_interface_s;
typedef struct effect_interface_s effect_interface_t;
typedef effect_interface_t* effect_handle_t;

struct effect_interface_s {
    int32_t (*process)(effect_handle_t self, audio_buffer_t* in, audio_buffer_t* out);
    int32_t (*command)(effect_handle_t self, uint32_t cmdCode, uint32_t cmdSize,
                       void* pCmdData, uint32_t* replySize, void* pReplyData);
    int32_t (*get_descriptor)(effect_handle_t self, effect_descriptor_t* pDescriptor);
    int32_t (*process_reverse)(effect_handle_t self, audio_buffer_t* in, audio_buffer_t* out);
};

typedef struct audio_effect_library_s {
    uint32_t tag;
    uint32_t version;
    const char* name;
    const char* implementor;
    int32_t (*create_effect)(const effect_uuid_t* uuid, int32_t sessionId, int32_t ioId, effect_handle_t* pHandle);
    int32_t (*release_effect)(effect_handle_t handle);
    int32_t (*get_descriptor)(const effect_uuid_t* uuid, effect_descriptor_t* pDescriptor);
} audio_effect_library_t;

#define AUDIO_EFFECT_LIBRARY_TAG 0x656C6966u /* 'file' */
#define AUDIO_EFFECT_LIBRARY_INFO_SYM AUDIO_EFFECT_LIBRARY_INFO_SYM

#ifdef __cplusplus
}
#endif
#endif

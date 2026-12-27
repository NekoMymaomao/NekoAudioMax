#ifndef NEKO_AUDIO_GPU_MASTERING_H
#define NEKO_AUDIO_GPU_MASTERING_H
#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    char backend_name[64];   /* "Vulkan" | "OpenCL" | "CPU-NEON-Fallback" */
    int device_available;    /* 1 if hardware compute initialized */
    int channels_used;       /* compute units / workgroups */
    unsigned long total_global_mem_mb;
} NekoAudioMaxGpuInfo;

/* backend: 0 = auto (Vulkan -> OpenCL -> CPU), 1 = Vulkan only, 2 = OpenCL only, 3 = CPU only */
int nekoaudio_gpu_query(int backend, NekoAudioMaxGpuInfo* info);

/* Batch spectral-domain gain shaping + harmonic extension on GPU/CPU.
 * interleaved L/R (or mono) in [-1,1], frames multiple of hop for full chunks.
 * Returns output peak (0..1) and writes output to out. */
int nekoaudio_gpu_process_chunk(int backend, float* io, int frames, int channels, int sample_rate,
                              float exciter_amount, float air_shelf_db, NekoAudioMaxGpuInfo* info);
#ifdef __cplusplus
}
#endif
#endif

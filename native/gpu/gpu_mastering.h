#ifndef AURALIS_GPU_MASTERING_H
#define AURALIS_GPU_MASTERING_H
#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    char backend_name[64];   /* "Vulkan" | "OpenCL" | "CPU-NEON-Fallback" */
    int device_available;    /* 1 if hardware compute initialized */
    int channels_used;       /* compute units / workgroups */
    unsigned long total_global_mem_mb;
} AuralisGpuInfo;

/* backend: 0 = auto (Vulkan -> OpenCL -> CPU), 1 = Vulkan only, 2 = OpenCL only, 3 = CPU only */
int auralis_gpu_query(int backend, AuralisGpuInfo* info);

/* Batch spectral-domain gain shaping + harmonic extension on GPU/CPU.
 * interleaved L/R (or mono) in [-1,1], frames multiple of hop for full chunks.
 * Returns output peak (0..1) and writes output to out. */
int auralis_gpu_process_chunk(int backend, float* io, int frames, int channels, int sample_rate,
                              float exciter_amount, float air_shelf_db, AuralisGpuInfo* info);
#ifdef __cplusplus
}
#endif
#endif

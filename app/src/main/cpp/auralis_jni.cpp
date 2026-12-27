#include <jni.h>
#include <cstdlib>
#include <cstring>
#include <cstdio>
#include "dsp.h"
#include "gpu_mastering.h"

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_auralis_hifi_dsp_NativeMaster_nativeCreate(JNIEnv*, jclass, jint sr, jint ch) {
    AuralisDsp* d = new AuralisDsp();
    auralis_init(d, (uint32_t)sr, ch);
    return reinterpret_cast<jlong>(d);
}

JNIEXPORT void JNICALL
Java_com_auralis_hifi_dsp_NativeMaster_nativeSetParams(JNIEnv*, jclass, jlong handle,
    jint preset, jint widthPct, jint exciterPct, jfloat bassDb, jfloat trebleDb,
    jfloat targetLufs, jfloat ceilingDb) {
    AuralisDsp* d = reinterpret_cast<AuralisDsp*>(handle);
    if (d) auralis_set_params(d, preset, widthPct, exciterPct, bassDb, trebleDb, targetLufs, ceilingDb);
}

JNIEXPORT jfloatArray JNICALL
Java_com_auralis_hifi_dsp_NativeMaster_nativeProcess(JNIEnv* env, jclass, jlong handle,
    jfloatArray input, jint channels, jboolean bypass) {
    jsize n = (*env)->GetArrayLength(env, input);
    jfloat* in = (*env)->GetFloatArrayElements(env, input, nullptr);
    jfloatArray outArr = (*env)->NewFloatArray(env, n);
    jfloat* out = (*env)->GetFloatArrayElements(env, outArr, nullptr);
    memcpy(out, in, n * sizeof(float));
    AuralisDsp* d = reinterpret_cast<AuralisDsp*>(handle);
    int ch = channels < 1 ? 1 : (channels > 2 ? 2 : channels);
    if (d) auralis_process_float(d, out, (size_t)(n / ch), ch, bypass == JNI_TRUE ? 1 : 0);
    (*env)->ReleaseFloatArrayElements(env, input, in, JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, outArr, out, 0);
    return outArr;
}

JNIEXPORT void JNICALL
Java_com_auralis_hifi_dsp_NativeMaster_nativeRelease(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<AuralisDsp*>(handle);
}

JNIEXPORT jstring JNICALL
Java_com_auralis_hifi_dsp_NativeMaster_nativeGpuInfo(JNIEnv* env, jclass, jint backend) {
    AuralisGpuInfo info;
    auralis_gpu_query(backend, &info);
    char buf[256];
    snprintf(buf, sizeof(buf), "%s | available=%d | units=%d", info.backend_name, info.device_available, info.channels_used);
    return env->NewStringUTF(buf);
}

JNIEXPORT jfloatArray JNICALL
Java_com_auralis_hifi_dsp_NativeMaster_nativeGpuProcess(JNIEnv* env, jclass, jfloatArray input,
    jint channels, jint sampleRate, jfloat exciter, jfloat airDb, jint backend) {
    jsize n = (*env)->GetArrayLength(env, input);
    jfloat* in = (*env)->GetFloatArrayElements(env, input, nullptr);
    int ch = channels < 1 ? 1 : (channels > 2 ? 2 : channels);
    auralis_gpu_process_chunk(backend, in, n / ch, ch, sampleRate, exciter, airDb, nullptr);
    (*env)->ReleaseFloatArrayElements(env, input, in, 0);
    return input;
}

}

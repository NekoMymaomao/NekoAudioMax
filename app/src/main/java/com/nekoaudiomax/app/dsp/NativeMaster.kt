package com.nekoaudiomax.app.dsp

object NativeMaster {
    init { System.loadLibrary("nekoaudio_jni") }

    const val PRESET_HIFI = 0
    const val PRESET_DOLBY_COPROC = 1
    const val PRESET_HARMAN = 2
    const val PRESET_FLAT = 3

    external fun nativeCreate(sr: Int, channels: Int): Long
    external fun nativeSetParams(handle: Long, preset: Int, widthPct: Int, exciterPct: Int,
        bassDb: Float, trebleDb: Float, targetLufs: Float, ceilingDb: Float)
    external fun nativeProcess(handle: Long, input: FloatArray, channels: Int, bypass: Boolean): FloatArray
    external fun nativeRelease(handle: Long)
    external fun nativeGpuInfo(backend: Int): String
    external fun nativeGpuProcess(input: FloatArray, channels: Int, sampleRate: Int, exciter: Float, airDb: Float, backend: Int): FloatArray
    external fun nativeDecodeToWav(inPath: String, outPath: String): String

    class Session(
        val sampleRate: Int,
        val channels: Int,
        var preset: Int = PRESET_HIFI,
        var widthPct: Int = 112,
        var exciterPct: Int = 65,
        var bassDb: Float = 0f,
        var trebleDb: Float = 0f,
        var targetLufs: Float = -14f,
        var ceilingDb: Float = -1.2f
    ) : AutoCloseable {
        private var handle: Long = nativeCreate(sampleRate, channels)
        private var lastKey = ""

        fun process(input: FloatArray, bypass: Boolean = false): FloatArray {
            val key = "$preset|$widthPct|$exciterPct|$bassDb|$trebleDb|$targetLufs|$ceilingDb"
            if (key != lastKey) {
                nativeSetParams(handle, preset, widthPct, exciterPct, bassDb, trebleDb, targetLufs, ceilingDb)
                lastKey = key
            }
            return nativeProcess(handle, input, channels, bypass)
        }

        override fun close() {
            if (handle != 0L) { nativeRelease(handle); handle = 0L }
        }
    }
}

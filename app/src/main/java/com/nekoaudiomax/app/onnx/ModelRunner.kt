package com.nekoaudiomax.app.onnx

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.nio.FloatBuffer

class TinyModelRunner(context: Context) : AutoCloseable {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(1) // low CPU & RAM footprint
            setInterOpNumThreads(1)
        }
        val bytes = context.assets.open("nekoaudio_quality.onnx").use { it.readBytes() }
        session = env.createSession(bytes, opts)
        opts.close()
    }

    fun predict(features: FloatArray): FloatArray {
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(features), longArrayOf(1, features.size.toLong()))
        tensor.use {
            val out = session.run(mapOf("features" to tensor))
            out.use {
                @Suppress("UNCHECKED_CAST")
                val arr = out.get(0).value as Array<FloatArray>
                return arr[0].clone()
            }
        }
    }

    override fun close() { session.close() }
}

/** Optional Audiobox Aesthetics PQ inference (on-demand loaded, released immediately after use). */
class AudioboxRunner(private val modelFile: File) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(modelFile.absolutePath, opts)
        opts.close()
    }

    /** wav16kMono: 16 kHz mono PCM. Returns floatArrayOf(CE, CU, PC, PQ) on 1-10 scale. */
    fun score(wav16kMono: FloatArray): FloatArray {
        val means = doubleArrayOf(5.06865, 5.73633, 3.18591, 6.57505)
        val stds = doubleArrayOf(1.93029, 1.75669, 1.86637, 1.51466)
        val win = 160000
        val weights = FloatArray(4)
        var sumW = 0.0
        var pos = 0
        while (pos < wav16kMono.size) {
            val len = minOf(win, wav16kMono.size - pos)
            val slice = wav16kMono.copyOfRange(pos, pos + len)
            val t = OnnxTensor.createTensor(env, FloatBuffer.wrap(slice), longArrayOf(1, 1, len.toLong()))
            t.use {
                val out = session.run(mapOf("wav" to t)); out.use {
                    @Suppress("UNCHECKED_CAST")
                    val v = out.get(0).value as Array<FloatArray>
                    for (k in 0 until 4) weights[k] += ((v[0][k] * stds[k] + means[k]) * (len.toDouble() / win)).toFloat()
                }
            }
            sumW += len.toDouble() / win
            pos += win
        }
        return FloatArray(4) { (weights[it] / sumW.coerceAtLeast(1e-6)).toFloat() }
    }

    override fun close() { session.close() }
}

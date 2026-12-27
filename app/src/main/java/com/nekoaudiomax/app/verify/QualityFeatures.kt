package com.nekoaudiomax.app.verify

import kotlin.math.*

/**
 * Exact 40-dim feature extractor matching scripts/train_quality_model.py.
 */
object QualityFeatures {
    private const val N_FFT = 2048
    private val freqs = DoubleArray(N_FFT / 2 + 1) { it.toDouble() * 48000.0 / N_FFT }
    private val edges = DoubleArray(33) { 60.0 * ((24000.0 / 60.0).pow(it.toDouble() / 32.0)) }

    private fun resampleTo48kMono(x: FloatArray, sr: Int, channels: Int, outLen: Int = SR_LEN): FloatArray {
        val ch = channels.coerceIn(1, 2)
        val frames = x.size / ch
        val out = FloatArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i.toDouble() * sr / 48000.0
            val idx = srcPos.toInt().coerceIn(0, (frames - 1).coerceAtLeast(0))
            val next = (idx + 1).coerceAtMost((frames - 1).coerceAtLeast(0))
            val frac = srcPos - idx
            val s0 = if (ch == 2) (x[idx * 2] + x[idx * 2 + 1]) * 0.5f else x[idx]
            val s1 = if (ch == 2) (x[next * 2] + x[next * 2 + 1]) * 0.5f else x[next]
            out[i] = s0 + ((s1 - s0) * frac).toFloat()
        }
        return out
    }

    private const val SR_LEN = 48000 * 6 / 10

    fun extract(input: FloatArray, sampleRate: Int, channels: Int): FloatArray {
        val mono = resampleTo48kMono(input, sampleRate, channels)
        val psd = DoubleArray(N_FFT / 2 + 1)
        val hop = 2048
        val nFrames = maxOf(1, (mono.size - N_FFT) / hop + 1)
        val re = DoubleArray(N_FFT); val im = DoubleArray(N_FFT)
        for (f in 0 until nFrames) {
            val off = minOf(f * hop, mono.size - N_FFT)
            for (i in 0 until N_FFT) {
                re[i] = mono[off + i] * (0.5 - 0.5 * cos(2.0 * PI * i / (N_FFT - 1)))
                im[i] = 0.0
            }
            fft(re, im)
            for (k in 0..N_FFT / 2) psd[k] += re[k] * re[k] + im[k] * im[k]
        }
        for (k in psd.indices) psd[k] = psd[k] / nFrames + 1e-12
        val total = psd.sum() + 1e-12
        val bands = FloatArray(32) { b ->
            var e = 0.0
            for (k in freqs.indices) if (freqs[k] >= edges[b] && freqs[k] < edges[b + 1]) e += psd[k]
            (ln(e / total + 1e-10) / ln(10.0)).toFloat()
        }
        val maxB = bands.max()
        for (i in 0 until 32) bands[i] = (bands[i] - maxB) / 8.0f

        fun bs(lo: Double, hi: Double): Double {
            var s = 0.0
            for (k in freqs.indices) if (freqs[k] >= lo && freqs[k] < hi) s += psd[k]
            return s + 1e-12
        }
        val hfRatio = (ln(bs(16500.0, 24000.0) / total + 1e-10) / ln(10.0) / 10.0).toFloat()
        val umRatio = (ln(bs(10000.0, 16000.0) / bs(4000.0, 10000.0) + 1e-10) / ln(10.0) / 10.0).toFloat()
        var logSum = 0.0; var linSum = 0.0
        for (p in psd) { logSum += ln(p); linSum += p }
        val flatness = (exp(logSum / psd.size) / (linSum / psd.size)).toFloat()

        var peak = 1e-12; var sq = 0.0
        val ch = channels.coerceIn(1, 2)
        var clipCnt = 0
        for (v in input) {
            val av = abs(v)
            if (av > peak) peak = av.toDouble()
            sq += v.toDouble() * v
            if (av > 0.95f) clipCnt++
        }
        val rms = sqrt(sq / maxOf(1, input.size)) + 1e-12
        val crest = (min(peak / rms, 20.0) / 20.0).toFloat()
        val clipFrac = (clipCnt.toDouble() / maxOf(1, input.size) * 50.0).toFloat()

        val frames = input.size / ch
        var midSq = 0.0; var sideSq = 0.0
        if (ch == 2) {
            for (i in 0 until frames) {
                val m = (input[2 * i] + input[2 * i + 1]) * 0.5
                val s = (input[2 * i] - input[2 * i + 1]) * 0.5
                midSq += m * m; sideSq += s * s
            }
        }
        val sideMid = sqrt(sideSq / (midSq + 1e-12)).toFloat()
        val sbMid = (ln(bs(20.0, 60.0) / bs(250.0, 2000.0) + 1e-10) / ln(10.0) / 10.0).toFloat()

        return FloatArray(40).also { out ->
            System.arraycopy(bands, 0, out, 0, 32)
            out[32] = hfRatio; out[33] = umRatio; out[34] = flatness
            out[35] = crest; out[36] = clipFrac; out[37] = sideMid
            out[38] = sbMid; out[39] = 0.0f
        }
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) {
                val t = re[i]; re[i] = re[j]; re[j] = t
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            val half = len / 2
            for (i in 0 until n step len) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until half) {
                    val uRe = re[i + k]; val uIm = im[i + k]
                    val vRe = re[i + k + half] * cr - im[i + k + half] * ci
                    val vIm = re[i + k + half] * ci + im[i + k + half] * cr
                    re[i + k] = uRe + vRe; im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe; im[i + k + half] = uIm - vIm
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr; cr = ncr
                }
            }
            len = len shl 1
        }
    }
}

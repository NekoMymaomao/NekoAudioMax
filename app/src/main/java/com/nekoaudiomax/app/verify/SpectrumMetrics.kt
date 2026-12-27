package com.nekoaudiomax.app.verify

import kotlin.math.*

object SpectrumMetrics {

    data class SpectrumReport(
        val cutoffHz: Double,
        val above20kRatioDb: Double,
        val above15kRatioDb: Double,
        val estimatedThdPlusNPercent: Double,
        val spectralFlatness: Double
    )

    /** In-place radix-2 FFT for real signals padded to power of two. Returns magnitude spectrum (size N/2+1). */
    fun magnitudeSpectrum(samples: FloatArray): DoubleArray {
        var n = 1
        while (n * 2 <= samples.size) n *= 2
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        val win = 0.5 * (1.0 - cos(2.0 * PI)) // computed below properly
        for (i in 0 until n) {
            val w = 0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))
            re[i] = samples[i].toDouble() * w
        }
        fftInPlace(re, im)
        val out = DoubleArray(n / 2 + 1)
        for (k in 0 until out.size) out[k] = sqrt(re[k] * re[k] + im[k] * im[k])
        return out
    }

    private fun fftInPlace(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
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

    fun analyze(interleaved: FloatArray, sampleRate: Int, channels: Int): SpectrumReport {
        val ch = channels.coerceIn(1, 2)
        val mono = FloatArray(minOf(interleaved.size / ch, 65536))
        for (i in mono.indices) {
            mono[i] = if (ch == 2) (interleaved[i * 2] + interleaved[i * 2 + 1]) * 0.5f else interleaved[i]
        }
        val spec = magnitudeSpectrum(mono)
        val binHz = sampleRate.toDouble() / (spec.size * 2 - 2)

        fun energy(lo: Double, hi: Double): Double {
            val a = (lo / binHz).toInt().coerceIn(0, spec.size - 1)
            val b = (hi / binHz).toInt().coerceIn(a, spec.size - 1)
            var s = 0.0
            for (k in a..b) s += spec[k] * spec[k]
            return s
        }

        val total = energy(20.0, sampleRate / 2.0) + 1e-20
        val e20k = energy(20000.0, minOf(40000.0, sampleRate / 2.0))
        val e15k = energy(15000.0, sampleRate / 2.0)
        val above20kDb = 10.0 * log10((e20k / total) + 1e-20)
        val above15kDb = 10.0 * log10((e15k / total) + 1e-20)

        // Estimate spectral cutoff: highest frequency band whose energy exceeds 1e-4 of peak band energy
        val bandHz = 1000.0
        val nBands = (sampleRate / 2.0 / bandHz).toInt()
        val bandE = DoubleArray(nBands) { b -> energy(b * bandHz, (b + 1) * bandHz) }
        val maxBandE = bandE.max()
        var cutoff = sampleRate / 2.0
        if (maxBandE > 0) {
            for (b in nBands - 1 downTo 0) {
                if (bandE[b] > maxBandE * 1e-3 && (b * bandHz) < sampleRate * 0.42) {
                    cutoff = (b + 1) * bandHz
                    break
                }
            }
        }

        // Simple THD+N estimate around dominant fundamental
        var peakBin = 1
        for (k in max(1, (40.0 / binHz).toInt())..minOf(spec.size - 2, (2000.0 / binHz).toInt())) {
            if (spec[k] > spec[peakBin]) peakBin = k
        }
        val f0 = peakBin * binHz
        val fundamental = energy(f0 - binHz * 3, f0 + binHz * 3)
        val allSig = energy(maxOf(20.0, f0 - 20), minOf(sampleRate / 2.0, f0 * 12.0)) + 1e-20
        val distortion = sqrt(max(0.0, (allSig - fundamental) / allSig)) * 100.0

        var logSum = 0.0; var linSum = 0.0; var count = 0
        for (k in max(1, (100.0 / binHz).toInt())..minOf(spec.size - 1, (16000.0 / binHz).toInt())) {
            val p = spec[k] * spec[k] + 1e-20
            logSum += ln(p); linSum += p; count++
        }
        val flatness = exp(logSum / max(1, count)) / (linSum / max(1, count) + 1e-20)

        return SpectrumReport(cutoff, above20kDb, above15kDb, distortion, flatness)
    }
}

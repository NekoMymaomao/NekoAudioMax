package com.auralis.hifi.verify

import kotlin.math.*

/**
 * ITU-R BS.1770-4 / EBU R128 loudness + true-peak + LRA implementation.
 * Pure Kotlin, unit-testable on JVM.
 */
object ItuBs1770 {

    data class LoudnessResult(
        val integratedLufs: Double,
        val shortTermMaxLufs: Double,
        val momentaryMaxLufs: Double,
        val loudnessRangeLu: Double,
        val truePeakDbtp: Double,
        val samplePeakDb: Double
    )

    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        private var z1 = 0.0
        private var z2 = 0.0
        fun step(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    private fun kFilterStage1(sr: Double): Biquad {
        val f0 = 1681.974450955533
        val G = 3.999843853973347
        val Q = 0.7071752369554196
        val K = tan(PI * f0 / sr)
        val Vh = 10.0.pow(G / 20.0)
        val Vb = 10.0.pow(G / 40.0)
        val a0 = 1.0 + K / Q + K * K
        return Biquad((Vh + Vb * K / Q + K * K) / a0, 2.0 * (K * K - Vh) / a0, (Vh - Vb * K / Q + K * K) / a0,
            2.0 * (K * K - 1.0) / a0, (1.0 - K / Q + K * K) / a0)
    }

    private fun kFilterStage2(sr: Double): Biquad {
        val f0 = 38.13547087602444
        val Q = 0.5003131079512203
        val K = tan(PI * f0 / sr)
        val den = 1.0 + K / Q + K * K
        return Biquad(1.0, -2.0, 1.0, 2.0 * (K * K - 1.0) / den, (1.0 - K / Q + K * K) / den)
    }

    fun measure(interleaved: FloatArray, sampleRate: Int, channels: Int): LoudnessResult {
        val ch = channels.coerceIn(1, 2)
        val sr = sampleRate.toDouble()
        val s1L = kFilterStage1(sr); val s2L = kFilterStage2(sr)
        val s1R = kFilterStage1(sr); val s2R = kFilterStage2(sr)
        val totalFrames = interleaved.size / ch
        val blockSize = (sr * 0.4).toInt().coerceAtLeast(1)
        val step = (sr * 0.1).toInt().coerceAtLeast(1) // 75% overlap per EBU R128

        val subMs = DoubleArray(10) // 40 ms sub-blocks to build 400 ms windows cheaply
        val subBlocks = ArrayList<Double>()
        val subFrames = (sr * 0.04).toInt().coerceAtLeast(1)
        var accL = 0.0; var accR = 0.0; var framesInSub = 0
        var maxSampleSq = 0.0

        for (i in 0 until totalFrames) {
            val xL = interleaved[i * ch].toDouble()
            val xR = if (ch == 2) interleaved[i * ch + 1].toDouble() else xL
            val maxAbs = max(abs(xL), abs(xR))
            if (maxAbs * maxAbs > maxSampleSq) maxSampleSq = maxAbs * maxAbs
            val kl = s2L.step(s1L.step(xL))
            val kr = if (ch == 2) s2R.step(s1R.step(xR)) else kl
            accL += kl * kl; accR += kr * kr
            framesInSub++
            if (framesInSub >= subFrames) {
                subBlocks.add((accL + accR) / (2.0 * framesInSub))
                accL = 0.0; accR = 0.0; framesInSub = 0
            }
        }
        if (framesInSub > 0) subBlocks.add((accL + accR) / (2.0 * framesInSub))

        val blockEnergies = ArrayList<Pair<Double, Double>>() // energy, loudness
        val blocksPer400 = 10
        val stride = 2 // 80 ms step is fine approximation when subs are 40 ms; use 1 for exact 40ms -> still >=75% overlap
        var i = 0
        while (i + blocksPer400 <= subBlocks.size) {
            var s = 0.0
            for (j in 0 until blocksPer400) s += subBlocks[i + j]
            val e = s / blocksPer400
            blockEnergies.add(Pair(e, -0.691 + 10.0 * log10(e + 1e-20)))
            i += stride
        }
        val absGated = blockEnergies.filter { it.second > -70.0 }
        if (absGated.isEmpty()) {
            return LoudnessResult(-70.0, -70.0, -70.0, 0.0, -120.0, -120.0)
        }
        val meanAbs = absGated.map { it.first }.average()
        val relThreshold = -0.691 + 10.0 * log10(meanAbs + 1e-20) - 10.0
        val relGated = absGated.filter { it.second > relThreshold }
        val integrated = -0.691 + 10.0 * log10(relGated.map { it.first }.average() + 1e-20)

        val sorted = relGated.map { it.second }.sorted()
        val p10 = percentile(sorted, 0.10)
        val p95 = percentile(sorted, 0.95)

        val truePeak = truePeakDb(interleaved, sampleRate, ch)
        return LoudnessResult(
            integratedLufs = integrated,
            shortTermMaxLufs = sorted.last(),
            momentaryMaxLufs = sorted.last(),
            loudnessRangeLu = max(0.0, p95 - p10),
            truePeakDbtp = truePeak,
            samplePeakDb = 10.0 * log10(maxSampleSq + 1e-20)
        )
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return -70.0
        val idx = (p * (sorted.size - 1)).coerceIn(0.0, (sorted.size - 1).toDouble())
        val lo = floor(idx).toInt(); val hi = ceil(idx).toInt()
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (idx - lo)
    }

    /** 4x polyphase windowed-sinc oversampled peak estimation (simplified Kaiser-like window). */
    fun truePeakDb(x: FloatArray, sr: Int, channels: Int): Double {
        val ch = channels.coerceIn(1, 2)
        val frames = x.size / ch
        if (frames < 16) return 10.0 * log10(x.maxOf { it * it }.toDouble() + 1e-20)
        val taps = 48
        val coeffs = Array(4) { FloatArray(taps) }
        for (phase in 0 until 4) {
            val frac = phase / 4.0
            for (t in 0 until taps) {
                val n = t - taps / 2 + 1 - frac
                val sinc = if (abs(n) < 1e-9) 1.0 else sin(PI * n) / (PI * n)
                val winPos = (t + 0.5) / taps
                val window = 0.5 * (1.0 + cos(2.0 * PI * (winPos - 1.0))) // Hann window centered
                // normalize for unity DC gain at frac=0
                coeffs[phase][t] = (sinc * window).toFloat()
            }
            var sum = 0.0
            for (t in 0 until taps) {
                val n = t - taps / 2 + 1 - frac
                sum += sincVal(n)
            }
            for (t in 0 until taps) coeffs[phase][t] = (coeffs[phase][t] / sum).toFloat()
        }
        var maxSq = 0.0
        for (f in 8 until (frames - taps).coerceAtMost(frames - 8)) {
            for (c in 0 until ch) {
                val base = f * ch + c
                val v0 = x[base]
                val v1 = x[base + 1 * ch]
                for (phase in 0 until 4) {
                    var acc = 0.0
                    for (t in 0 until taps) acc += x[base + t * ch] * coeffs[phase][t]
                    val sq = acc * acc
                    if (sq > maxSq) maxSq = sq
                }
                if (max(abs(v0.toDouble()), abs(v1.toDouble())) * max(abs(v0.toDouble()), abs(v1.toDouble())) > maxSq) {
                    maxSq = max(abs(v0.toDouble()), abs(v1.toDouble())).pow(2)
                }
            }
        }
        return 10.0 * log10(maxSq + 1e-20)
    }

    private fun sincVal(n: Double): Double = if (abs(n) < 1e-9) 1.0 else sin(PI * n) / (PI * n)
}

package com.nekoaudiomax.app.dsp

import com.nekoaudiomax.app.verify.ItuBs1770
import com.nekoaudiomax.app.verify.QualityFeatures
import com.nekoaudiomax.app.verify.SpectrumMetrics
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class LoudnessTest {
    @Test
    fun test1kHzCalibrationToneMatchesItuReference() {
        // ITU-R BS.1770 reference: 1 kHz sine at -3 dBFS on both L and R -> -3.0 LKFS (+/-0.1)
        val sr = 48000
        val amp = 10.0.pow(-3.0 / 20.0)
        val buf = FloatArray(sr * 4 * 2)
        for (i in 0 until sr * 4) {
            val s = (amp * sin(2.0 * PI * 1000.0 * i / sr)).toFloat()
            buf[2 * i] = s; buf[2 * i + 1] = s
        }
        val r = ItuBs1770.measure(buf, sr, 2)
        assertEquals(-3.0, r.integratedLufs, 0.15)
        assertTrue("True peak should be around -3 dBTP, got ${r.truePeakDbtp}", r.truePeakDbtp in -3.3..-2.7)
    }

    @Test
    fun testFeaturesAre40DimAndFinite() {
        val sr = 48000
        val raw = FloatArray(sr * 3 * 2)
        for (i in 0 until sr * 3) {
            val t = i.toDouble() / sr
            val s = (0.3 * sin(2.0 * PI * 1000.0 * t) + 0.15 * sin(2.0 * PI * 8000.0 * t) + 0.05 * sin(2.0 * PI * 14000.0 * t)).toFloat()
            raw[2 * i] = s; raw[2 * i + 1] = s
        }
        val f = QualityFeatures.extract(raw, sr, 2)
        assertEquals(40, f.size)
        assertTrue(f.all { it.isFinite() })
        val spec = SpectrumMetrics.analyze(raw, sr, 2)
        assertTrue("cutoff should be between 14kHz and 17kHz, got ${spec.cutoffHz}", spec.cutoffHz in 14000.0..17000.0)
    }
}

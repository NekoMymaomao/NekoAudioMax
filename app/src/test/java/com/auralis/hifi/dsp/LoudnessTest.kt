package com.auralis.hifi.dsp

import com.auralis.hifi.verify.ItuBs1770
import com.auralis.hifi.verify.QualityFeatures
import com.auralis.hifi.verify.SpectrumMetrics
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
        val raw = TestSignalGenerator.generate192kStyle(48000, 2.0)
        val f = QualityFeatures.extract(raw, 48000, 2)
        assertEquals(40, f.size)
        assertTrue(f.all { it.isFinite() })
        val spec = SpectrumMetrics.analyze(raw, 48000, 2)
        assertTrue("cutoff=${spec.cutoffHz}", spec.cutoffHz in 8000.0..20000.0)
    }
}

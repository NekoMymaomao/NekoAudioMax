package com.nekoaudiomax.app.dsp

import java.io.File
import kotlin.math.*

/** Synthesizes a musical chord progression low-passed at 15.5kHz (simulating 192kbps AAC/MP3 cutoff). */
object TestSignalGenerator {
    fun generate192kStyle(sampleRate: Int = 48000, seconds: Double = 8.0): FloatArray {
        val n = (sampleRate * seconds).toInt()
        val out = FloatArray(n * 2)
        val chords = arrayOf(
            doubleArrayOf(261.63, 329.63, 392.0, 523.25),
            doubleArrayOf(220.0, 261.63, 329.63, 440.0),
            doubleArrayOf(174.61, 220.0, 261.63, 349.23),
            doubleArrayOf(196.0, 246.94, 293.66, 392.0)
        )
        // Simple state-variable lowpass at 15.5kHz to emulate codec brickwall cutoff
        var ic1eq = 0.0; var ic2eq = 0.0
        val cutoff = 15500.0
        val g = tan(PI * cutoff / sampleRate)
        val k = 1.0
        val a1 = 1.0 / (1.0 + g * (g + k)); val a2 = g * a1; val a3 = g * a2

        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            val chord = chords[((t / 2.0).toInt()) % chords.size]
            var v = 0.0
            for (f in chord) {
                v += 0.11 * sin(2 * PI * f * t) + 0.055 * sin(2 * PI * f * 2 * t) +
                    0.03 * sin(2 * PI * f * 3 * t) + 0.022 * sin(2 * PI * f * 4 * t)
                if (f * 5 < cutoff) v += 0.018 * sin(2 * PI * f * 5 * t)
            }
            // soft envelope
            val env = 0.85 + 0.15 * sin(2 * PI * 2.0 * t)
            val x = v * env
            val v3 = x - ic2eq
            val v1 = a1 * ic1eq + a2 * v3
            val v2 = ic2eq + a2 * ic1eq + a3 * v3
            ic1eq = 2.0 * v1 - ic1eq
            ic2eq = 2.0 * v2 - ic2eq
            out[2 * i] = (v2 * 1.3).toFloat()
            out[2 * i + 1] = (v2 * 1.15).toFloat()
        }
        return out
    }
}

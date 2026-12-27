package com.nekoaudiomax.app.dsp

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavIoTest {
    @Test
    fun readsAndPreservesFloatWavHeader() {
        val tmp = File.createTempFile("neko_wav", ".wav")
        tmp.deleteOnExit()
        val frames = 480
        val dataBytes = frames * 2 * 4
        FileOutputStream(tmp).use { fos ->
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt(36 + dataBytes); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(3); h.putShort(2); h.putInt(48000)
            h.putInt(48000 * 2 * 4); h.putShort(8); h.putShort(32)
            h.put("data".toByteArray()); h.putInt(dataBytes)
            fos.write(h.array())
            val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) { pcm.putFloat(0.25f); pcm.putFloat(-0.25f) }
            fos.write(pcm.array())
        }
        val hdr = WavIo.readHeader(tmp)
        assertEquals(48000, hdr.sampleRate)
        assertEquals(2, hdr.channels)
        assertEquals(32, hdr.bitsPerSample)
        assertEquals(3, hdr.formatTag)
        assertEquals(44L, hdr.dataOffset)
        assertEquals(dataBytes.toLong(), hdr.dataBytes)
    }

    @Test
    fun reads24BitWavAndMastersTo96kWithoutCrash() {
        val tmp = File.createTempFile("neko_wav24", ".wav")
        val out = File.createTempFile("neko_out", ".wav")
        tmp.deleteOnExit(); out.deleteOnExit()
        val sr = 48000
        val frames = sr / 2
        val dataBytes = frames * 2 * 3
        FileOutputStream(tmp).use { fos ->
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt(36 + dataBytes); h.put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(2); h.putInt(sr)
            h.putInt(sr * 2 * 3); h.putShort(6); h.putShort(24)
            h.put("data".toByteArray()); h.putInt(dataBytes)
            fos.write(h.array())
            val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) {
                val v = (kotlin.math.sin(2.0 * kotlin.math.PI * 1000.0 * i / sr) * 0.2 * 8388607).toInt()
                for (c in 0 until 2) { pcm.put((v and 255).toByte()); pcm.put(((v shr 8) and 255).toByte()); pcm.put(((v shr 16) and 255).toByte()) }
            }
            fos.write(pcm.array())
        }
        val info = WavIo.masterWavStream(tmp, out, 0, 20, 100, -14f, -1.2f, 96000, false, 3)
        assertTrue(info.contains("96000"))
        val oh = WavIo.readHeader(out)
        assertEquals(96000, oh.sampleRate)
        assertEquals(32, oh.bitsPerSample)
        assertTrue("output should have data, got ${oh.dataBytes}", oh.dataBytes > 0)
    }
}

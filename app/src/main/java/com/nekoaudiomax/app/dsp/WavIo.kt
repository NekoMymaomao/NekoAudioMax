package com.nekoaudiomax.app.dsp

import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

object WavIo {
    private fun intLE(v: Int): ByteArray = byteArrayOf((v and 255).toByte(), ((v shr 8) and 255).toByte(), ((v shr 16) and 255).toByte(), ((v shr 24) and 255).toByte())
    data class Header(val sampleRate: Int, val channels: Int, val bitsPerSample: Int, val dataOffset: Long, val dataBytes: Long, val formatTag: Int)

    fun readHeader(file: File): Header {
        RandomAccessFile(file, "r").use { raf ->
            val hdr = ByteArray(12); raf.readFully(hdr)
            require(String(hdr, 0, 4) == "RIFF" && String(hdr, 8, 4) == "WAVE") { "非标准 WAV RIFF 文件" }
            var pos = 12L
            var fmt: ByteArray? = null
            while (pos + 8 <= raf.length()) {
                raf.seek(pos)
                val chunkId = ByteArray(4); raf.readFully(chunkId)
                val szB = ByteArray(4); raf.readFully(szB)
                val sz = ByteBuffer.wrap(szB).order(ByteOrder.LITTLE_ENDIAN).int.toLong()
                val id = String(chunkId)
                if (id == "fmt ") {
                    fmt = ByteArray(sz.toInt().coerceAtMost(64)); raf.readFully(fmt)
                    pos += 8 + sz + (sz % 2)
                } else if (id == "data") {
                    require(fmt != null) { "WAV 缺少 fmt 块" }
                    val bb = ByteBuffer.wrap(fmt!!).order(ByteOrder.LITTLE_ENDIAN)
                    val tag = bb.short.toInt() and 0xffff
                    val ch = bb.short.toInt() and 0xffff
                    val sr = bb.int
                    bb.int
                    bb.short
                    val bits = bb.short.toInt() and 0xffff
                    return Header(sr, ch, bits, pos + 8, sz, tag)
                } else {
                    pos += 8 + sz + (sz % 2)
                }
            }
            throw IOException("WAV 中未找到 data 块")
        }
    }

    /** Stream convert input WAV to float32 WAV, chunk by chunk, with optional 2x oversampling. */
    fun masterWavStream(input: File, output: File, preset: Int, exciter: Int, width: Int, targetLufs: Float, ceilingDb: Float, outSampleRate: Int, useGpu: Boolean, gpuBackend: Int, bassDb: Float = 0f): String {
        val h = readHeader(input)
        val ch = h.channels.coerceIn(1, 2)
        val finalSr = if (outSampleRate > h.sampleRate) outSampleRate else h.sampleRate
        output.parentFile?.mkdirs()
        val chunkFrames = 16384
        val bytesPerSample = (h.bitsPerSample / 8).coerceAtLeast(2)
        val inBuf = ByteArray(chunkFrames * ch * bytesPerSample)
        val outBytesPerFrame = ch * 4
        var totalFrames = 0L

        FileOutputStream(output).use { fos ->
            writeWavHeader(fos, finalSr, ch, 32, 3, 0)
            val outStage = ByteArray(32768 * outBytesPerFrame)
            var outLen = 0
            val outBB = ByteBuffer.allocate(outBytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
            fun flushOut() { if (outLen > 0) { fos.write(outStage, 0, outLen); outLen = 0 } }
            fun pushFrame(l: Float, r: Float) {
                outBB.clear()
                outBB.putFloat(l.coerceIn(-0.999f, 0.999f))
                if (ch == 2) outBB.putFloat(r.coerceIn(-0.999f, 0.999f))
                val arr = outBB.array()
                if (outLen + arr.size > outStage.size) flushOut()
                System.arraycopy(arr, 0, outStage, outLen, arr.size)
                outLen += arr.size
                totalFrames++
            }

            // Master at the output rate so generated harmonics >24 kHz are represented in the 96 kHz container.
            NativeMaster.Session(finalSr, ch, preset = preset, exciterPct = exciter, widthPct = width,
                bassDb = bassDb, targetLufs = targetLufs, ceilingDb = ceilingDb).use { session ->
                var carry = FloatArray(0)
                RandomAccessFile(input, "r").use { raf ->
                    raf.seek(h.dataOffset)
                    var remaining = h.dataBytes
                    while (remaining > 0) {
                        val toRead = minOf(inBuf.size.toLong(), remaining).toInt()
                        val read = raf.read(inBuf, 0, toRead)
                        if (read <= 0) break
                        remaining -= read
                        val frameBytes = ch * bytesPerSample
                        val frames = read / frameBytes
                        if (frames == 0) break
                        val raw = FloatArray(frames * ch)
                        val bb = ByteBuffer.wrap(inBuf, 0, read).order(ByteOrder.LITTLE_ENDIAN)
                        for (f in 0 until frames) for (c in 0 until ch) {
                            raw[f * ch + c] = when {
                                h.formatTag == 3 && h.bitsPerSample == 32 -> bb.float
                                h.formatTag == 3 && h.bitsPerSample == 64 -> bb.double.toFloat()
                                h.bitsPerSample == 16 -> bb.short / 32768f
                                h.bitsPerSample == 32 -> bb.int / 2147483648f
                                h.bitsPerSample == 24 -> {
                                    val b0 = bb.get().toInt() and 255
                                    val b1 = bb.get().toInt() and 255
                                    val b2 = bb.get().toInt()
                                    (((b2 shl 16) or (b1 shl 8) or b0) shl 8) / 2147483648f
                                }
                                else -> 0f
                            }
                        }
                        val step = h.sampleRate.toDouble() / finalSr.toDouble()
                        val ratio = finalSr.toDouble() / h.sampleRate.toDouble()
                        val resampled: FloatArray
                        val nextCarry: FloatArray
                        if (finalSr == h.sampleRate) {
                            resampled = raw; nextCarry = FloatArray(0)
                        } else {
                            val combined = FloatArray(carry.size + raw.size)
                            System.arraycopy(carry, 0, combined, 0, carry.size)
                            System.arraycopy(raw, 0, combined, carry.size, raw.size)
                            val srcFrames = combined.size / ch
                            val outCount = ((srcFrames - 1) * ratio).toInt().coerceAtLeast(0)
                            resampled = FloatArray(outCount * ch)
                            for (i in 0 until outCount) {
                                val pos = i / ratio
                                val idx = pos.toInt().coerceIn(0, srcFrames - 2)
                                val fr = (pos - idx).toFloat()
                                for (c in 0 until ch) resampled[i * ch + c] = combined[idx * ch + c] * (1f - fr) + combined[(idx + 1) * ch + c] * fr
                            }
                            // Retain the last source frame for the next chunk's first interpolation interval.
                            nextCarry = FloatArray(ch) { combined[(srcFrames - 1) * ch + it] }
                        }
                        carry = nextCarry
                        val processed = session.process(resampled)
                        val out = if (useGpu && processed.isNotEmpty()) NativeMaster.nativeGpuProcess(processed, ch, finalSr, exciter / 250f, 1.5f, gpuBackend) else processed
                        var i = 0
                        while (i < out.size / ch) {
                            val l = out[i * ch]
                            val r = if (ch == 2) out[i * ch + 1] else l
                            pushFrame(l, r)
                            i++
                        }
                    }
                }
            }
            flushOut()
        }
        RandomAccessFile(output, "rw").use { patch ->
            patch.seek(4)
            patch.write(intLE((36 + totalFrames * outBytesPerFrame).toInt()))
            patch.seek(40)
            patch.write(intLE((totalFrames * outBytesPerFrame).toInt()))
        }
        return "采样率: ${h.sampleRate} Hz → ${finalSr} Hz, 声道: $ch, 输出位深: 32-bit float WAV"
    }

    private fun writeWavHeader(fos: FileOutputStream, sr: Int, ch: Int, bits: Int, tag: Int, dataBytes: Long) {
        val bb = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray())
        bb.putInt((36 + dataBytes).coerceAtMost(0xffffffffL).toInt())
        bb.put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()); bb.putInt(16)
        bb.putShort(tag.toShort()); bb.putShort(ch.toShort()); bb.putInt(sr)
        bb.putInt(sr * ch * (bits / 8)); bb.putShort((ch * bits / 8).toShort()); bb.putShort(bits.toShort())
        bb.put("data".toByteArray()); bb.putInt(dataBytes.coerceAtMost(0xffffffffL).toInt())
        fos.write(bb.array())
    }
}

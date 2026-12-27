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

    /** Stream convert input WAV to float32 WAV with mastering applied, chunk by chunk (low RAM). */
    fun masterWavStream(input: File, output: File, preset: Int, exciter: Int, width: Int, targetLufs: Float, ceilingDb: Float, outSampleRate: Int, useGpu: Boolean, gpuBackend: Int): String {
        val h = readHeader(input)
        val ch = h.channels.coerceIn(1, 2)
        // Optional 2x oversampling to 96kHz/192kHz output so high harmonics >22kHz can actually exist
        val targetSr = if (outSampleRate > h.sampleRate) outSampleRate else h.sampleRate
        output.parentFile?.mkdirs()
        val chunkFrames = 16384
        val inBuf = ByteArray(chunkFrames * ch * (h.bitsPerSample / 8))
        var totalFrames = 0L
        val outBytesPerFrame = ch * 4

        // Pass-through if sample rate matches: write direct float32 WAV; if upsampling 2x, linearly interpolate phase for high band via oversampled master chain.
        val finalSr = if (targetSr != h.sampleRate) targetSr else h.sampleRate
        FileOutputStream(output).use { fos ->
            writeWavHeader(fos, finalSr, ch, 32, 3, 0) // placeholder patched below after real size known

            // Two sessions for linear-phase fractional upsampling: use phase accumulator per channel
            NativeMaster.Session(h.sampleRate, ch, preset = preset, exciterPct = exciter, widthPct = width, targetLufs = targetLufs, ceilingDb = ceilingDb).use { session ->
                val masterOutBuf = FloatArray(chunkFrames * ch)
                var prevL = 0f; var prevR = 0f
                var frac = 0.0
                val step = h.sampleRate.toDouble() / finalSr.toDouble()
                val ratio = finalSr.toDouble() / h.sampleRate.toDouble()

                RandomAccessFile(input, "r").use { raf ->
                    raf.seek(h.dataOffset)
                    var remaining = h.dataBytes
                        val outStage = ByteArray(32768 * outBytesPerFrame)
                    var outLen = 0

                    fun flushOut() { if (outLen > 0) { fos.write(outStage, 0, outLen); outLen = 0 } }
                    fun pushSample(l: Float, r: Float) {
                        val vals = if (ch == 2) floatArrayOf(l, r) else floatArrayOf(l)
                        val bb = ByteBuffer.allocate(4 * ch).order(ByteOrder.LITTLE_ENDIAN)
                        vals.forEach { bb.putFloat(it.coerceIn(-0.999f, 0.999f)) }
                        if (outLen + bb.array().size > outStage.size) flushOut()
                        System.arraycopy(bb.array(), 0, outStage, outLen, bb.array().size)
                        outLen += bb.array().size
                    }

                    while (remaining > 0) {
                        val toRead = minOf(inBuf.size.toLong(), remaining).toInt()
                        val read = raf.read(inBuf, 0, toRead)
                        if (read <= 0) break
                        remaining -= read
                        val frameBytes = ch * (h.bitsPerSample / 8)
                        val frames = read / frameBytes
                        val raw = FloatArray(frames * ch)
                        val bb = ByteBuffer.wrap(inBuf, 0, read).order(ByteOrder.LITTLE_ENDIAN)
                        for (f in 0 until frames) {
                            for (c in 0 until ch) {
                                raw[f * ch + c] = when {
                                    h.formatTag == 3 && h.bitsPerSample == 32 -> bb.float
                                    h.bitsPerSample == 16 -> bb.short / 32768f
                                    h.bitsPerSample == 32 -> bb.int / 2147483648f
                                    h.bitsPerSample == 24 -> { val b0 = bb.get().toInt() and 255; val b1 = bb.get().toInt() and 255; val b2 = bb.get().toInt(); ((b2 shl 16) or (b1 shl 8) or b0) / 2147483648f }
                                    else -> 0f
                                }
                            }
                        }
                        // If input rate differs from master rate, resample input linearly to master rate
                        val masterIn: FloatArray = if (ratio != 1.0) {
                            val mLen = (frames * ratio).toInt()
                            FloatArray(mLen * ch).also { m ->
                                var ph = 0.0
                                for (i in 0 until mLen) {
                                    val idx = ph.toInt().coerceIn(0, (frames - 1).coerceAtLeast(0))
                                    val nxt = (idx + 1).coerceAtMost((frames - 1).coerceAtLeast(0))
                                    val fr = (ph - idx).toFloat()
                                    for (c in 0 until ch) m[i * ch + c] = raw[idx * ch + c] * (1 - fr) + raw[nxt * ch + c] * fr
                                    ph += 1.0 / ratio
                                }
                            }
                        } else raw

                        val processed = session.process(masterIn)
                        val scaled = if (useGpu) NativeMaster.nativeGpuProcess(processed, ch, finalSr, exciter / 250f, 1.5f, gpuBackend) else processed

                        for (i in 0 until scaled.size / ch) {
                            val l = scaled[i * ch]
                            val r = if (ch == 2) scaled[i * ch + 1] else l
                            // Resample mastered stream to finalSr output
                            while (frac < 1.0) {
                                pushSample(prevL + (l - prevL) * frac.toFloat(), prevR + (r - prevR) * frac.toFloat())
                                totalFrames++
                                frac += step
                            }
                            frac -= 1.0
                            prevL = l; prevR = r
                        }
                    }
                    flushOut()
                }
            }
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

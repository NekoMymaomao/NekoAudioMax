package com.nekoaudiomax.app.io

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Streams any Android-supported container/codec (M4A/AAC, OGG, OPUS, FLAC, MP3, WAV)
 * into a 32-bit float WAV using MediaExtractor + MediaCodec, with bounded RAM.
 */
object MediaDecoder {
    private const val TIMEOUT_US = 10_000L

    fun decodeToFloatWav(ctx: Context, uri: Uri, outFile: File, maxSeconds: Int = 0): String {
        val extractor = MediaExtractor()
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw java.io.IOException("无法打开音频文件")
        pfd.use { extractor.setDataSource(it.fileDescriptor) }
        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) { trackIndex = i; format = f; break }
        }
        require(trackIndex >= 0 && format != null) { "文件中没有音频轨道" }
        extractor.selectTrack(trackIndex)

        val mime = format!!.getString(MediaFormat.KEY_MIME)!!
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val maxFrames = if (maxSeconds > 0) sampleRate.toLong() * maxSeconds else Long.MAX_VALUE
        var framesWritten = 0L
        val outBytesPerFrame = channels * 4
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        fun writeHeader(fos: FileOutputStream, dataBytes: Long) {
            header.clear()
            header.put("RIFF".toByteArray()); header.putInt((36 + dataBytes).coerceAtMost(0xffffffffL).toInt())
            header.put("WAVE".toByteArray()); header.put("fmt ".toByteArray()); header.putInt(16)
            header.putShort(3); header.putShort(channels.toShort()); header.putInt(sampleRate)
            header.putInt(sampleRate * channels * 4); header.putShort((channels * 4).toShort()); header.putShort(32)
            header.put("data".toByteArray()); header.putInt(dataBytes.coerceAtMost(0xffffffffL).toInt())
            fos.write(header.array())
        }

        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { fos ->
            writeHeader(fos, 0)
            val stage = ByteBuffer.allocate(32768 * outBytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
            fun flushStage() { if (stage.position() > 0) { fos.write(stage.array(), 0, stage.position()); stage.clear() } }
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)!!
                    outBuf.position(info.offset); outBuf.limit(info.offset + info.size)
                    if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        val encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                        val bps = when (encoding) {
                            android.media.AudioFormat.ENCODING_PCM_FLOAT -> 4
                            android.media.AudioFormat.ENCODING_PCM_32BIT -> 4
                            else -> 2
                        }
                        val frames = info.size / (channels * bps)
                        if (stage.remaining() < frames * outBytesPerFrame) flushStage()
                        outBuf.order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until frames) {
                            for (c in 0 until channels) {
                                val v = when (encoding) {
                                    android.media.AudioFormat.ENCODING_PCM_FLOAT -> outBuf.float
                                    android.media.AudioFormat.ENCODING_PCM_32BIT -> outBuf.int / 2147483648f
                                    else -> outBuf.short / 32768f
                                }
                                stage.putFloat(v)
                            }
                        }
                        framesWritten += frames
                        if (framesWritten >= maxFrames) outputDone = true
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (inputDone && info.flags == 0) { /* keep draining */ }
                }
            }
            flushStage()
            fos.fd.sync()
        }
        val dataBytes = framesWritten * outBytesPerFrame
        java.io.RandomAccessFile(outFile, "rw").use { raf ->
            val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            hdr.put("RIFF".toByteArray()); hdr.putInt((36 + dataBytes).coerceAtMost(0xffffffffL).toInt())
            hdr.put("WAVE".toByteArray()); hdr.put("fmt ".toByteArray()); hdr.putInt(16)
            hdr.putShort(3); hdr.putShort(channels.toShort()); hdr.putInt(sampleRate)
            hdr.putInt(sampleRate * channels * 4); hdr.putShort((channels * 4).toShort()); hdr.putShort(32)
            hdr.put("data".toByteArray()); hdr.putInt(dataBytes.coerceAtMost(0xffffffffL).toInt())
            raf.seek(0); raf.write(hdr.array())
        }
        codec.stop(); codec.release(); extractor.release()
        return "OK:mediacodec:$mime:sr=$sampleRate:ch=$channels:frames=$framesWritten"
    }
}

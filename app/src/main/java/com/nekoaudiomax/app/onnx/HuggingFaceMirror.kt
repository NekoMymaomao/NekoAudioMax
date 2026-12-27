package com.nekoaudiomax.app.onnx

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object HuggingFaceMirror {
    const val BASE = "https://hf-mirror.com"

    data class ModelPackage(
        val id: String,
        val repo: String,
        val file: String,
        val sizeHint: String,
        val sha256: String? = null,
        val expectedBytes: Long = -1L
    )

    val PRESETS = listOf(
        ModelPackage(
            id = "audiobox_pq",
            repo = "Microck/audiobox-aesthetics-onnx",
            file = "aes.int8.onnx",
            sizeHint = "约 126 MB (Meta Audiobox Aesthetics 音乐/全频段制作质量 PQ 模型, CC-BY-4.0)",
            sha256 = "902acb8eaa2aefc87285e74a10a7a898d703df76eea97d58356a7da2428939ef",
            expectedBytes = 132591987L
        ),
        ModelPackage(
            id = "dtln_quant",
            repo = "litert-community/dtln-denoiser",
            file = "dtln_fused_dynamic_wi8_afp32.tflite",
            sizeHint = "约 1.0 MB (DTLN 实时降噪模型, MIT, 用于麦克风/语音方向实验)",
            sha256 = "3c8ea1d48cce244761c78cce454523b6772a54f349091b0839266e4932cc1152",
            expectedBytes = 1020928L
        )
    )

    fun urlFor(repo: String, file: String): String = "$BASE/$repo/resolve/main/$file"

    fun targetDir(ctx: android.content.Context): File = File(ctx.filesDir, "hf_models").apply { mkdirs() }
    fun localFile(ctx: android.content.Context, m: ModelPackage): File = File(targetDir(ctx), "${m.id}_${m.file}")

    /**
     * Resumable download with HTTP Range. The .part file is retained across interruptions,
     * and a completed file is verified against size and SHA-256 before being renamed into place.
     */
    fun download(ctx: android.content.Context, m: ModelPackage, onProgress: (Long, Long) -> Unit): File {
        val dest = localFile(ctx, m)
        if (dest.exists() && verify(dest, m)) return dest
        if (dest.exists()) dest.delete()
        val tmp = File(dest.parent, dest.name + ".part")
        var offset = if (tmp.exists()) tmp.length() else 0L

        var lastError: Throwable? = null
        repeat(4) { attempt ->
            try {
                val url = URL(urlFor(m.repo, m.file))
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 45000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "NekoAudioMaxHiFi/1.1")
                    if (offset > 0) setRequestProperty("Range", "bytes=$offset-")
                }
                try {
                    val code = conn.responseCode
                    if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                        throw java.io.IOException("hf-mirror HTTP $code")
                    }
                    if (code == HttpURLConnection.HTTP_OK && offset > 0) {
                        // Server ignored Range: restart from zero safely.
                        offset = 0L
                        RandomAccessFile(tmp, "rw").use { it.setLength(0) }
                    }
                    val total = if (code == HttpURLConnection.HTTP_PARTIAL) {
                        val cr = conn.getHeaderField("Content-Range")
                        cr?.substringAfterLast('/')?.toLongOrNull() ?: (offset + conn.contentLengthLong.coerceAtLeast(1L))
                    } else conn.contentLengthLong.coerceAtLeast(1L)
                    conn.inputStream.use { input ->
                        FileOutputStream(tmp, true).use { out ->
                            val buf = ByteArray(64 * 1024)
                            var read: Int
                            while (input.read(buf).also { read = it } > 0) {
                                out.write(buf, 0, read)
                                offset += read
                                onProgress(offset, total)
                            }
                            out.fd.sync()
                        }
                    }
                    if (m.expectedBytes > 0 && tmp.length() != m.expectedBytes) {
                        throw java.io.IOException("模型大小不完整: ${tmp.length()} / ${m.expectedBytes}")
                    }
                    verify(tmp, m) || throw SecurityException("SHA-256 校验不匹配: ${sha256(tmp)}")
                    if (!tmp.renameTo(dest)) throw java.io.IOException("重命名模型文件失败")
                    return dest
                } finally {
                    conn.disconnect()
                }
            } catch (t: Throwable) {
                lastError = t
                if (attempt < 3) Thread.sleep(800L * (attempt + 1))
            }
        }
        throw lastError ?: java.io.IOException("模型下载失败")
    }

    private fun verify(f: File, m: ModelPackage): Boolean {
        if (!f.exists()) return false
        if (m.expectedBytes > 0 && f.length() != m.expectedBytes) return false
        return m.sha256?.let { sha256(f).equals(it, ignoreCase = true) } ?: true
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            val b = ByteArray(65536)
            var r: Int
            while (ins.read(b).also { r = it } > 0) md.update(b, 0, r)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

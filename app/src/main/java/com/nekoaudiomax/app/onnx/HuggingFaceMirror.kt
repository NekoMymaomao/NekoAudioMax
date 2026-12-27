package com.nekoaudiomax.app.onnx

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object HuggingFaceMirror {
    const val BASE = "https://hf-mirror.com"

    data class ModelPackage(val id: String, val repo: String, val file: String, val sizeHint: String, val sha256: String? = null)

    val PRESETS = listOf(
        ModelPackage(
            id = "audiobox_pq",
            repo = "Microck/audiobox-aesthetics-onnx",
            file = "aes.int8.onnx",
            sizeHint = "约 126 MB (Meta Audiobox Aesthetics 音乐/全频段制作质量 PQ 模型, CC-BY-4.0)",
            sha256 = null
        ),
        ModelPackage(
            id = "dtln_quant",
            repo = "litert-community/dtln-denoiser",
            file = "dtln_fused_dynamic_wi8_afp32.tflite",
            sizeHint = "约 1.0 MB (DTLN 实时降噪模型, MIT, 用于麦克风/语音方向实验)"
        )
    )

    fun urlFor(repo: String, file: String): String = "$BASE/$repo/resolve/main/$file"

    fun targetDir(ctx: android.content.Context): File = File(ctx.filesDir, "hf_models").apply { mkdirs() }
    fun localFile(ctx: android.content.Context, m: ModelPackage): File = File(targetDir(ctx), "${m.id}_${m.file}")

    fun download(ctx: android.content.Context, m: ModelPackage, onProgress: (Long, Long) -> Unit): File {
        val dest = localFile(ctx, m)
        val tmp = File(dest.parent, dest.name + ".part")
        if (dest.exists()) return dest
        val url = URL(urlFor(m.repo, m.file))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 45000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "NekoAudioMaxHiFi/1.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw java.io.IOException("hf-mirror HTTP $code")
            val total = conn.contentLengthLong.coerceAtLeast(1L)
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var read: Int
                    var done = 0L
                    while (input.read(buf).also { read = it } > 0) {
                        out.write(buf, 0, read)
                        done += read
                        onProgress(done, total)
                    }
                    out.fd.sync()
                }
            }
            if (!tmp.renameTo(dest)) throw java.io.IOException("重命名模型文件失败")
            m.sha256?.let { expected ->
                val actual = sha256(dest)
                if (!actual.equals(expected, ignoreCase = true)) {
                    dest.delete()
                    throw SecurityException("SHA-256 校验不匹配: $actual")
                }
            }
            return dest
        } finally {
            conn.disconnect()
        }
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

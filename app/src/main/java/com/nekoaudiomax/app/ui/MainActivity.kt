package com.nekoaudiomax.app.ui

import com.nekoaudiomax.app.R

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.nekoaudiomax.app.dsp.NativeMaster
import com.nekoaudiomax.app.dsp.TestSignalGenerator
import com.nekoaudiomax.app.dsp.WavIo
import com.nekoaudiomax.app.io.MediaDecoder
import com.nekoaudiomax.app.verify.SpectrumMetrics
import com.nekoaudiomax.app.onnx.AudioboxRunner
import com.nekoaudiomax.app.onnx.HuggingFaceMirror
import com.nekoaudiomax.app.onnx.TinyModelRunner
import com.nekoaudiomax.app.verify.CertificationVerifier
import com.nekoaudiomax.app.verify.ItuBs1770
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var logView: TextView
    private var presetIndex: () -> Int = { 0 }
    private lateinit var exciterSeek: SeekBar
    private lateinit var widthSeek: SeekBar
    private lateinit var targetSeek: SeekBar
    private lateinit var ceilingSeek: SeekBar
    private lateinit var bassSeek: SeekBar
    private lateinit var statusText: TextView
    private val prefs by lazy { getSharedPreferences("nekoaudio_settings", Context.MODE_PRIVATE) }

    private var lastReportText = ""
    private val PICK_WAV = 1001
    private val PICK_EQ = 1002
    private var lastMasteredFile: File? = null
    private var lastMasteredInput: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            buildUi()
        } catch (t: Throwable) {
            android.util.Log.e("NekoAudioMax", "buildUi failed", t)
            val fallback = TextView(this).apply {
                text = "NekoAudioMax 启动失败：${t.javaClass.simpleName}: ${t.message}\n${t.stackTraceToString().take(2500)}"
                textSize = 13f
                setPadding(24, 24, 24, 24)
            }
            setContentView(ScrollView(this).apply { addView(fallback) })
        }
    }

    private fun buildUi() {
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 24, 28, 48)
        }
        scroll.addView(root)

        fun card(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.neko_glass_card)
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = 16
            layoutParams = lp
            setPadding(24, 20, 24, 20)
        }
        fun tv(text: String, size: Float = 15f, bold: Boolean = false, color: Int = 0xFFF2F6FF.toInt()) = TextView(this).apply {
            this.text = text; this.textSize = size
            if (bold) setTypeface(null, 1)
            setTextColor(color)
            setPadding(0, 8, 0, 6)
        }
        fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            setTextColor(0xFFF2F6FF.toInt())
            setBackgroundResource(R.drawable.neko_glass_button)
            setPadding(20, 14, 20, 14)
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = 12
            layoutParams = lp
            setOnClickListener { onClick() }
        }

        root.addView(tv("Neko的AI音质增强", 24f, true, 0xFF2DD4BF.toInt()))
        root.addView(tv("NekoAudioMax · 小米 / 欧加 母带级实时强化", 13f, false, 0xFF9FC7BE.toInt()))

        val header = card()
        statusText = tv(getStatusSummary(), 13f, false, 0xFFC7D6EE.toInt())
        header.addView(statusText)
        root.addView(header)

        val tuning = card()
        tuning.addView(tv("母带参数", 17f, true))
        val presets = arrayOf("HiFi 清透母带", "Dolby 协同前级", "Harman Reference", "纯母带限制器")
        val presetGrid = GridLayout(this).apply { columnCount = 2; rowCount = 2 }
        val presetButtons = ArrayList<Button>(4)
        presets.forEachIndexed { idx, label ->
            val b = Button(this).apply {
                text = label
                textSize = 13f
                setTextColor(0xFFF2F6FF.toInt())
                setBackgroundResource(R.drawable.neko_glass_button)
                val lp = GridLayout.LayoutParams().apply {
                    width = 0; height = GridLayout.LayoutParams.WRAP_CONTENT
                    columnSpec = GridLayout.spec(idx % 2, 1f)
                    rowSpec = GridLayout.spec(idx / 2)
                    setMargins(4, 6, 4, 6)
                }
                layoutParams = lp
            }
            presetButtons.add(b)
            presetGrid.addView(b)
        }
        var selectedPreset = prefs.getInt("preset", defaultPresetForDevice()).coerceIn(0, 3)
        fun refreshPresetGrid() {
            presetButtons.forEachIndexed { idx, b ->
                b.setBackgroundColor(if (idx == selectedPreset) 0xFF2DD4BF.toInt() else 0x00000000)
                b.setTextColor(if (idx == selectedPreset) 0xFF08201C.toInt() else 0xFFF2F6FF.toInt())
            }
        }
        refreshPresetGrid()
        presetButtons.forEachIndexed { idx, b -> b.setOnClickListener { selectedPreset = idx; refreshPresetGrid() } }
        presetIndex = { selectedPreset }
        tuning.addView(presetGrid)
        tuning.addView(tv("超重低音强化 (0-6 dB):"))
        bassSeek = SeekBar(this).apply { max = 60; progress = (prefs.getFloat("bass_db", 0f) * 10).toInt().coerceIn(0, 60) }
        tuning.addView(bassSeek)

        tuning.addView(tv("高频泛音延展强度 (0-100): "))
        exciterSeek = SeekBar(this).apply { max = 100; progress = prefs.getInt("exciter", 65) }
        tuning.addView(exciterSeek)

        tuning.addView(tv("立体声声场宽度 (80-150%):"))
        widthSeek = SeekBar(this).apply { max = 70; progress = prefs.getInt("width", 112) - 80 }
        tuning.addView(widthSeek)

        tuning.addView(tv("目标响度 (-24 ~ -10 LUFS):"))
        targetSeek = SeekBar(this).apply { max = 14; progress = (prefs.getFloat("target_lufs", -14f) + 24f).toInt().coerceIn(0, 14) }
        tuning.addView(targetSeek)

        tuning.addView(tv("真峰值天花板 (-3.0 ~ 0.0 dBTP):"))
        ceilingSeek = SeekBar(this).apply { max = 30; progress = ((3.0 + prefs.getFloat("ceiling_db", -1.2f)) * 10).toInt().coerceIn(0, 30) }
        tuning.addView(ceilingSeek)
        tuning.addView(tv("均衡器备份 / AutoEq 导入导出"))
        val eqRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun smallBtn(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label; textSize = 12f; setTextColor(0xFFF2F6FF.toInt())
            setBackgroundResource(R.drawable.neko_glass_button)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(4, 6, 4, 6) }
            setOnClickListener { onClick() }
        }
        eqRow.addView(smallBtn("导出 EQ") { exportEqPreset() })
        eqRow.addView(smallBtn("导入 EQ") { importEqPreset() })
        tuning.addView(eqRow)
        root.addView(tuning)

        val actions = card()
        actions.addView(tv("强化与验证", 17f, true))
        actions.addView(btn("1. 保存设置并同步到 KSU 模块 (需 root)") { saveSettings(); syncToRoot() })
        actions.addView(btn("2. 立即运行 192k 有损模拟对比测试 + 标准/小模型验证") { runSyntheticTest() })
        actions.addView(btn("3. 选择本地音乐 (WAV/FLAC/MP3/M4A) 离线强化 + 达标验证 (输出 96k)") { pickWav() })
        actions.addView(btn("4. 通过 hf-mirror 镜像下载 Audiobox 音质模型 (PQ 制作质量分, 约126MB)") { downloadAudiobox() })
        actions.addView(btn("5. 用已下载的 Audiobox PQ 模型给最近母带/测试信号打分 (可选大模型抽检)") { runAudioboxScore() })
        actions.addView(btn("6. 真机音频链路诊断 (AudioFlinger / 属性 / GPU)") { runDiagnostics() })
        actions.addView(btn("7. 澄音式只读校验 (AudioEffect 枚举 + 审计文件)") { runChengyinStyleVerify() })
        root.addView(actions)

        val logs = card()
        logs.addView(tv("运行日志 / 验证报告:", 17f, true))
        logView = tv("就绪。提示：小米平板5 请优先选「Dolby 协同前级」预设，保留并增强原厂杜比全景声。", 12f, false, 0xFFB8C9E4.toInt())
        logs.addView(logView)
        root.addView(logs)

        setContentView(scroll)
    }

    private fun defaultPresetForDevice(): Int {
        val fp = "${Build.MANUFACTURER} ${Build.BRAND} ${Build.DEVICE} ${Build.MODEL}".lowercase()
        return if (fp.contains("nabu") || fp.contains("xiaomi") || fp.contains("redmi")) NativeMaster.PRESET_DOLBY_COPROC else NativeMaster.PRESET_HIFI
    }

    private fun getStatusSummary(): String {
        val fp = "${Build.MANUFACTURER} ${Build.BRAND} ${Build.MODEL} (${Build.DEVICE})"
        val fam = when {
            Build.MANUFACTURER.equals("Xiaomi", true) || Build.BRAND.equals("redmi", true) -> "小米系 (适配 MiSound / 哈曼卡顿 / 杜比)"
            Build.BRAND.equals("OPPO", true) || Build.BRAND.equals("OnePlus", true) || Build.BRAND.equals("realme", true) -> "欧加系 (适配 AudioX / OReality / Spatializer)"
            else -> "其他品牌 (仅通用母带链有效)"
        }
        val gpu = runCatching { NativeMaster.nativeGpuInfo(0) }.getOrElse { "GPU 不可用 (${it.javaClass.simpleName})" }
        return "设备: $fp\n识别: $fam\n计算后端: $gpu"
    }

    private fun currentParams() = intArrayOf(presetIndex(), exciterSeek.progress, widthSeek.progress + 80).let {
        floatArrayOf(it[0].toFloat(), it[1].toFloat(), it[2].toFloat(), -24f + targetSeek.progress, -3f + ceilingSeek.progress / 10f)
    }

    private fun currentBassDb(): Float = bassSeek.progress / 10f

    private fun exportEqPreset() {
        val f = currentParams()
        val json = """{"app":"NekoAudioMax","version":1,"preset":${f[0].toInt()},"exciter":${f[1].toInt()},"width":${f[2].toInt()},"bass_db":${bassSeek.progress / 10f},"target_lufs":${f[3]},"ceiling_db":${f[4]}}"""
        val dir = File(getExternalFilesDir(null), "eq"); dir.mkdirs()
        val out = File(dir, "NekoAudioMax_EQ_${System.currentTimeMillis()}.json")
        out.writeText(json)
        appendLog("✅ EQ 备份已导出: ${out.absolutePath}\n")
    }

    private fun importEqPreset() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply { type = "application/json"; addCategory(Intent.CATEGORY_OPENABLE) }
        startActivityForResult(Intent.createChooser(intent, "导入 EQ / AutoEq JSON"), PICK_EQ)
    }

    private fun applyEqJson(text: String) {
        fun num(key: String): MatchResult? = Regex("\"" + key + "\"\\s*:\\s*(-?[0-9.]+)").find(text)
        val preset = num("preset")?.groupValues?.get(1)?.toIntOrNull()
        val exciter = num("exciter")?.groupValues?.get(1)?.toIntOrNull()
        val width = num("width")?.groupValues?.get(1)?.toIntOrNull()
        val bass = num("bass_db")?.groupValues?.get(1)?.toFloatOrNull()
        val target = num("target_lufs")?.groupValues?.get(1)?.toFloatOrNull()
        val ceiling = num("ceiling_db")?.groupValues?.get(1)?.toFloatOrNull()
        if (preset == null && exciter == null && bass == null && target == null) {
            appendLog("⚠️ 不是受支持的 EQ JSON（需 preset/exciter/bass_db/target_lufs 字段）\n"); return
        }
        preset?.let { prefs.edit().putInt("preset", it.coerceIn(0, 3)).apply() }
        exciter?.let { exciterSeek.progress = it.coerceIn(0, 100) }
        width?.let { widthSeek.progress = (it - 80).coerceIn(0, 70) }
        bass?.let { bassSeek.progress = (it * 10).toInt().coerceIn(0, 60) }
        target?.let { targetSeek.progress = (it + 24f).toInt().coerceIn(0, 14) }
        ceiling?.let { ceilingSeek.progress = ((3f + it) * 10f).toInt().coerceIn(0, 30) }
        appendLog("✅ EQ 配置已导入，请点按钮 1 同步到 KSU 实时链。\n")
        recreate()
    }

    private fun saveSettings() {
        val f = currentParams()
        prefs.edit()
            .putInt("preset", f[0].toInt())
            .putInt("exciter", f[1].toInt())
            .putInt("width", f[2].toInt())
            .putFloat("target_lufs", f[3])
            .putFloat("ceiling_db", f[4])
            .putFloat("bass_db", currentBassDb())
            .apply()
    }

    private fun syncToRoot() {
        val f = currentParams()
        val preset = f[0].toInt(); val exc = f[1].toInt(); val w = f[2].toInt()
        val tl = f[3]; val ceil = f[4]
        val bass = currentBassDb()
        thread {
            val cmd = """
                mkdir -p /data/adb/nekoaudio
                [ -f /data/adb/nekoaudio/config.conf ] || touch /data/adb/nekoaudio/config.conf
                for kv in enabled=1 preset=$preset width=$w exciter=$exc bass=$bass treble=0 target_lufs=$tl ceiling=$ceil; do
                  k=${'$'}{kv%%=*}; v=${'$'}{kv#*=}
                  if grep -q "^${'$'}k=" /data/adb/nekoaudio/config.conf; then
                    sed -i "s|^${'$'}k=.*|${'$'}k=${'$'}v|" /data/adb/nekoaudio/config.conf
                  else
                    echo "${'$'}k=${'$'}v" >> /data/adb/nekoaudio/config.conf
                  fi
                done
                chmod 666 /data/adb/nekoaudio/config.conf
                for kv in enabled preset width exciter bass treble target_lufs ceiling; do
                  v=$(grep "^${'$'}kv=" /data/adb/nekoaudio/config.conf | tail -n1 | cut -d= -f2)
                  resetprop -n -p "persist.nekoaudio.${'$'}kv" "${'$'}v" 2>/dev/null || setprop "persist.nekoaudio.${'$'}kv" "${'$'}v"
                done
            """.trimIndent()
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val rc = p.waitFor()
            runOnUiThread { appendLog(if (rc == 0) "✅ 已通过 root 同步到 KSU 模块属性 (persist.nekoaudio.*)，全局实时生效。\n" else "⚠️ 未获取 root (su 返回 $rc)。你仍可在本 App 内做离线母带和验证。\n") }
        }
    }

    private fun runSyntheticTest() {
        statusText.text = "正在生成测试信号并运行强化引擎…"
        thread {
            try {
                val sr = 48000
                val raw = TestSignalGenerator.generate192kStyle(sr, 10.0)
                val f = currentParams()
                val targetLufs = f[3]
                val out: FloatArray = NativeMaster.Session(
                    sr, 2, preset = f[0].toInt(), exciterPct = f[1].toInt(), widthPct = f[2].toInt(),
                    bassDb = currentBassDb(), targetLufs = targetLufs, ceilingDb = f[4]
                ).use { it.process(raw) }

                val verifier = CertificationVerifier { feats ->
                    TinyModelRunner(this).use { m -> m.predict(feats) }
                }
                val report = verifier.verify(raw, out, sr, 2, targetLufs.toDouble())

                // Write test output wav to cache so user can pull/listen if desired
                val dir = File(getExternalFilesDir(null), "tests")
                dir.mkdirs()
                val wavFile = File(dir, "enhanced_test_${System.currentTimeMillis()}.wav")
                // Re-master to file not needed (out is already float array); save compact report + wav via helper
                saveFloatWav(wavFile, out, sr, 2)

                lastReportText = report.toMarkdown() + "\n测试母带音频已保存: ${wavFile.absolutePath}\n"
                runOnUiThread {
                    appendLog(lastReportText)
                    statusText.text = "测试完成: ${if (report.overallPass) "达标" else "部分指标待调"}"
                }
            } catch (t: Throwable) {
                runOnUiThread { appendLog("测试失败: ${t.stackTraceToString()}\n") }
            }
        }
    }

    private fun saveFloatWav(file: File, data: FloatArray, sr: Int, ch: Int) {
        java.io.FileOutputStream(file).use { fos ->
            val bytes = data.size * 4
            val bb = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bb.put("RIFF".toByteArray()); bb.putInt(36 + bytes); bb.put("WAVE".toByteArray())
            bb.put("fmt ".toByteArray()); bb.putInt(16); bb.putShort(3.toShort()); bb.putShort(ch.toShort()); bb.putInt(sr)
            bb.putInt(sr * ch * 4); bb.putShort((ch * 4).toShort()); bb.putShort(32.toShort())
            bb.put("data".toByteArray()); bb.putInt(bytes)
            fos.write(bb.array())
            val buf = java.nio.ByteBuffer.allocate(8192 * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            var off = 0
            while (off < data.size) {
                buf.clear()
                val n = minOf(8192, data.size - off)
                for (i in 0 until n) buf.putFloat(data[off + i])
                fos.write(buf.array(), 0, n * 4)
                off += n
            }
        }
    }

    private fun pickWav() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply { type = "audio/*"; addCategory(Intent.CATEGORY_OPENABLE) }
        startActivityForResult(Intent.createChooser(intent, "选择 WAV / FLAC / MP3 / M4A 音乐"), PICK_WAV)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_WAV && resultCode == Activity.RESULT_OK && data?.data != null) {
            masterLocalFile(data.data!!)
        } else if (requestCode == PICK_EQ && resultCode == Activity.RESULT_OK && data?.data != null) {
            contentResolver.openInputStream(data.data!!)?.use { applyEqJson(it.bufferedReader().readText()) }
        }
    }

    private fun masterLocalFile(uri: Uri) {
        statusText.text = "正在离线母带处理中（流式低内存模式）…"
        thread {
            try {
                lastMasteredInput?.takeIf { it.exists() }?.delete()
                cacheDir.listFiles()?.filter { it.name.startsWith("decoded_") && it.name.endsWith(".wav") }?.forEach { it.delete() }
                val picked = File(cacheDir, "input_pick.bin")
                lastMasteredFile = null
                lastMasteredInput = null
                contentResolver.openInputStream(uri)!!.use { ins -> FileOutputStream(picked).use { ins.copyTo(it) } }
                val name = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: "input.wav"
                val ext = name.substringAfterLast('.', "").lowercase()
                val safeExt = if (ext.matches(Regex("[a-z0-9]{1,5}"))) ext else "bin"
                val src = File(cacheDir, "input_pick.$safeExt")
                if (src.exists()) src.delete()
                picked.renameTo(src)
                val f = currentParams()
                val outDir = File(getExternalFilesDir(null), "mastered"); outDir.mkdirs()
                val ts = SimpleDateFormat("MMdd_HHmmss", Locale.US).format(Date())
                val outFile = File(outDir, "NekoAudioMax_${ts}.wav")

                var decodedInfo = ""
                val inputForMaster: File = when (safeExt) {
                    "wav" -> {
                        val copy = File(cacheDir, "decoded_$ts.wav")
                        src.copyTo(copy, overwrite = true)
                        copy
                    }
                    "flac", "mp3" -> {
                        val tmp = File(cacheDir, "decoded_$ts.wav")
                        val r = NativeMaster.nativeDecodeToWav(src.absolutePath, tmp.absolutePath)
                        if (!r.startsWith("OK:")) {
                            decodedInfo = "原生解码未命中($r)，改用 MediaCodec"
                            MediaDecoder.decodeToFloatWav(this, uri, tmp)
                        } else decodedInfo = r
                        tmp
                    }
                    else -> {
                        val tmp = File(cacheDir, "decoded_$ts.wav")
                        decodedInfo = MediaDecoder.decodeToFloatWav(this, uri, tmp)
                        tmp
                    }
                }
                val h = WavIo.readHeader(inputForMaster)
                val gpuReady = runCatching { NativeMaster.nativeGpuInfo(0) }.getOrDefault("").contains("available=1")
                val info = WavIo.masterWavStream(inputForMaster, outFile, f[0].toInt(), f[1].toInt(), f[2].toInt(), f[3], f[4], 96000, gpuReady, 0, currentBassDb())

                val outHeader = WavIo.readHeader(outFile)
                val sampleFrames = minOf(outHeader.sampleRate * 20, (outHeader.dataBytes / (outHeader.channels * 4)).toInt())
                val sample = FloatArray(sampleFrames * outHeader.channels)
                val raf = java.io.RandomAccessFile(outFile, "r"); raf.seek(outHeader.dataOffset)
                val readBytes = minOf((sample.size * 4).toLong(), outHeader.dataBytes).toInt()
                val bytes = ByteArray(readBytes); raf.readFully(bytes); raf.close()
                val bb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                val nF = minOf(sample.size, bytes.size / 4)
                for (i in 0 until nF) sample[i] = bb.float
                val lufs = ItuBs1770.measure(sample, outHeader.sampleRate, outHeader.channels)
                val spec = SpectrumMetrics.analyze(sample, outHeader.sampleRate, outHeader.channels)
                lastMasteredFile = outFile
                lastMasteredInput = inputForMaster
                src.delete()

                runOnUiThread {
                    appendLog("""🎵 离线母带完成: ${outFile.absolutePath}
$decodedInfo
$info
成品大小: %.1f MB
抽样响度: %.2f LUFS | 真峰值: %.2f dBTP | LRA: %.1f LU
频谱截止估计: %.0f Hz | 20kHz 以上相对能量: %.1f dB
（已在 96kHz 容器内生成 >24kHz 谐波，可直接播放试听）
""".format(outFile.length() / 1048576.0, lufs.integratedLufs, lufs.truePeakDbtp, lufs.loudnessRangeLu, spec.cutoffHz, spec.above20kRatioDb))
                    statusText.text = "离线母带已导出到 Android/data/com.nekoaudiomax.app/files/mastered/"
                }
            } catch (t: Throwable) {
                runOnUiThread { appendLog("离线母带失败: ${t.message}\n") }
            }
        }
    }

    private fun downloadAudiobox() {
        statusText.text = "正在从 hf-mirror.com 下载 Audiobox 模型…"
        thread {
            try {
                val m = HuggingFaceMirror.PRESETS[0]
                val file = HuggingFaceMirror.download(this, m) { done, total ->
                    runOnUiThread { statusText.text = "HF 镜像下载中: %.1f / %.1f MB" .format(done / 1048576.0, total / 1048576.0) }
                }
                runOnUiThread { appendLog("✅ 模型已下载并验证 SHA-256: ${file.absolutePath}\n") }
            } catch (t: Throwable) {
                runOnUiThread { appendLog("下载失败: ${t.message}\n") }
            }
        }
    }

    private fun runAudioboxScore() {
        thread {
            try {
                val m = HuggingFaceMirror.PRESETS[0]
                val f = HuggingFaceMirror.localFile(this, m)
                if (!f.exists()) { runOnUiThread { appendLog("请先用按钮 4 下载 Audiobox 模型。\n") }; return@thread }
                runOnUiThread { statusText.text = "Audiobox 模型加载中（单实例按需，完成即释放 RAM）…" }
                // Score the most recent real mastered file if available; otherwise fall back to a synthetic 192k-style signal.
                val mastered = lastMasteredFile?.takeIf { it.exists() }
                val sBefore: FloatArray
                val sAfter: FloatArray
                val sourceLabel: String
                val runner = AudioboxRunner(f)
                try {
                    if (mastered != null) {
                        sourceLabel = mastered.name
                        val h = WavIo.readHeader(mastered)
                        val frames = minOf(h.sampleRate * 10, (h.dataBytes / (h.channels * 4)).toInt())
                        val after = readFloatWav(mastered, frames, h.channels)
                        val input = lastMasteredInput?.takeIf { it.exists() }
                        val before = if (input != null) {
                            val ih = WavIo.readHeader(input)
                            val frames10 = minOf(ih.sampleRate * 10, (ih.dataBytes / (ih.channels * (ih.bitsPerSample / 8))).toInt())
                            resampleTo16kMono(readInputAudio(input, ih, frames10), ih.sampleRate, ih.channels)
                        } else resampleTo16kMono(after, h.sampleRate, h.channels)
                        sBefore = runner.score(before)
                        sAfter = runner.score(resampleTo16kMono(after, h.sampleRate, h.channels))
                    } else {
                        sourceLabel = "合成 192k 模拟信号"
                        val raw = TestSignalGenerator.generate192kStyle(16000, 10.0)
                        val enh = NativeMaster.Session(16000, 2).use { it.process(raw) }
                        sBefore = runner.score(resampleTo16kMono(raw, 16000, 2))
                        sAfter = runner.score(resampleTo16kMono(enh, 16000, 2))
                    }
                } finally {
                    runner.close()
                }
                val sbText = sBefore.joinToString(" ") { String.format(Locale.US, "%.2f", it) }
                val saText = sAfter.joinToString(" ") { String.format(Locale.US, "%.2f", it) }
                runOnUiThread {
                    appendLog("🧠 Meta Audiobox Aesthetics (CE/CU/PC/PQ, 1-10)\n样本: $sourceLabel\n强化前: $sbText\n强化后: $saText\n模型内存已释放。")
                }
            } catch (t: Throwable) {
                runOnUiThread { appendLog("Audiobox 推理失败: ${t.message}\n") }
            }
        }
    }

    private fun runChengyinStyleVerify() {
        thread {
            val out = StringBuilder("=== NekoAudioMax 澄音式只读校验 ===\n")
            try {
                val classes = arrayOf(
                    "android.media.audiofx.BassBoost", "android.media.audiofx.Virtualizer",
                    "android.media.audiofx.Equalizer", "android.media.audiofx.LoudnessEnhancer"
                )
                val desc = android.media.audiofx.AudioEffect.queryEffects()
                out.appendLine("AudioEffect.queryEffects() 条目: ${desc.size}")
                for (d in desc) out.appendLine("  ${d.name} | ${d.implementor} | ${d.uuid}")
                val audit = java.io.File("/sdcard/Download/nekoaudio-audit.txt")
                out.appendLine("只读审计文件: ${if (audit.exists()) "存在 ${audit.length()} B" else "未生成（先刷入 KSU 模块触发 customize.sh）"}")
                val conf = java.io.File("/data/adb/nekoaudio/config.conf")
                out.appendLine("模块配置: ${if (conf.canRead()) conf.readText().trim().replace("\n", "; ") else "不可读（需 root / 未安装模块）"}")
                out.appendLine("判定: ${if (desc.any { it.implementor.contains("NekoAudioMax", true) || it.name.contains("NekoAudioMax", true) }) "已发现 NekoAudioMax 音效" else "尚未发现 NekoAudioMax 音效，请检查 KSU 挂载与 SELinux"}")
            } catch (t: Throwable) {
                out.appendLine("校验失败: ${t.javaClass.simpleName}: ${t.message}")
            }
            runOnUiThread { appendLog(out.toString()) }
        }
    }

    private fun runDiagnostics() {
        thread {
            val out = StringBuilder()
            out.appendLine("=== NekoAudioMax 真机诊断 ===")
            out.appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}) / Android ${Build.VERSION.RELEASE} SDK ${Build.VERSION.SDK_INT}")
            out.appendLine("GPU: " + runCatching { NativeMaster.nativeGpuInfo(0) }.getOrDefault("error"))
            val cmds = listOf(
                "getprop persist.nekoaudio.enabled; getprop persist.nekoaudio.preset; getprop persist.nekoaudio.exciter; getprop persist.nekoaudio.ceiling",
                "grep -l nekoaudio /vendor/etc/audio_effects*.xml /odm/etc/audio_effects*.xml /product/etc/audio_effects*.xml /system/product/etc/audio_effects*.xml /system_ext/etc/audio_effects*.xml /system/etc/audio_effects*.xml /system/vendor/etc/audio_effects*.xml 2>/dev/null",
                "dumpsys media.audio_flinger 2>/dev/null | grep -iE 'nekoaudio|Effect|postprocess|sampling rate|sample rate' | head -40",
                "ls -l /system/lib64/soundfx/libnekoaudio.so /system/vendor/lib64/soundfx/libnekoaudio.so /vendor/lib64/soundfx/libnekoaudio.so 2>/dev/null",
                "getprop | grep -iE 'dolby|hires|hi-res|audiox|spatializer|harmankardon|nekoaudio' | head -50",
                "dumpsys media.audio_flinger 2>/dev/null | grep -iE 'nekoaudio|libnekoaudio|post process|postprocess' | head -30"
            )
            for (cmd in cmds) {
                val r = runCatching {
                    val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
                    p.inputStream.bufferedReader().readText().also { p.waitFor() }
                }.getOrDefault("(执行失败)")
                out.appendLine("$ $cmd\n${r.trim().take(2500)}")
            }
            runOnUiThread {
                appendLog(out.toString())
                statusText.text = "诊断完成，可复制日志到反馈中"
            }
        }
    }

    private fun readFloatWav(file: File, maxFrames: Int, channels: Int): FloatArray {
        val h = WavIo.readHeader(file)
        val frames = minOf(maxFrames, (h.dataBytes / (h.channels * 4)).toInt())
        val out = FloatArray(frames * channels)
        java.io.RandomAccessFile(file, "r").use { raf ->
            raf.seek(h.dataOffset)
            val bytes = ByteArray(frames * channels * 4)
            raf.readFully(bytes)
            val bb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            for (i in out.indices) out[i] = bb.float
        }
        return out
    }

    private fun readInputAudio(file: File, h: WavIo.Header, maxFrames: Int): FloatArray {
        val ch = h.channels.coerceIn(1, 2)
        val frames = minOf(maxFrames, (h.dataBytes / (ch * (h.bitsPerSample / 8).coerceAtLeast(2))).toInt())
        val bytesPer = (h.bitsPerSample / 8).coerceAtLeast(2)
        val bytes = ByteArray(frames * ch * bytesPer)
        java.io.RandomAccessFile(file, "r").use { raf -> raf.seek(h.dataOffset); raf.readFully(bytes) }
        val bb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(frames * ch)
        for (i in out.indices) out[i] = when {
            h.formatTag == 3 && h.bitsPerSample == 32 -> bb.float
            h.bitsPerSample == 16 -> bb.short / 32768f
            h.bitsPerSample == 32 -> bb.int / 2147483648f
            h.bitsPerSample == 24 -> {
                val b0 = bb.get().toInt() and 255; val b1 = bb.get().toInt() and 255; val b2 = bb.get().toInt()
                (((b2 shl 16) or (b1 shl 8) or b0) shl 8) / 2147483648f
            }
            else -> 0f
        }
        return out
    }

    private fun resampleTo16kMono(input: FloatArray, sampleRate: Int, channels: Int): FloatArray {
        val ch = channels.coerceIn(1, 2)
        val frames = input.size / ch
        val outFrames = (frames.toLong() * 16000 / sampleRate).toInt().coerceAtLeast(1)
        val out = FloatArray(outFrames)
        for (i in 0 until outFrames) {
            val pos = i.toDouble() * sampleRate / 16000.0
            val idx = pos.toInt().coerceIn(0, (frames - 1).coerceAtLeast(0))
            val nxt = (idx + 1).coerceAtMost((frames - 1).coerceAtLeast(0))
            val fr = (pos - idx).toFloat()
            val s0 = if (ch == 2) (input[idx * 2] + input[idx * 2 + 1]) * 0.5f else input[idx]
            val s1 = if (ch == 2) (input[nxt * 2] + input[nxt * 2 + 1]) * 0.5f else input[nxt]
            out[i] = s0 + (s1 - s0) * fr
        }
        return out
    }

    private fun appendLog(s: String) {
        logView.append(s + "\n")
    }
}

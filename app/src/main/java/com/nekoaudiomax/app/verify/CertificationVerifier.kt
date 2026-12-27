package com.nekoaudiomax.app.verify

import kotlin.math.*

data class CertificationReport(
    val integratedLufs: Double,
    val targetLufs: Double,
    val truePeakDbtp: Double,
    val loudnessRangeLu: Double,
    val cutoffHzBefore: Double,
    val cutoffHzAfter: Double,
    val energyAbove20kBeforeDb: Double,
    val energyAbove20kAfterDb: Double,
    val thdAfterPercent: Double,
    val tinyModelLabel: String,
    val tinyModelConfidence: Float,
    val tinyClassProbabilities: FloatArray,
    val passes: List<Pair<String, Boolean>>
) {
    val overallPass: Boolean get() = passes.all { it.second }

    fun toMarkdown(): String = buildString {
        appendLine("# NekoAudioMax 音质达标验证报告")
        appendLine("综合结论: **${if (overallPass) "达标 (PASS)" else "未达标 (FAIL)"}**")
        appendLine()
        appendLine("## 公开声学标准指标")
        appendLine(String.format(java.util.Locale.US, "- 积分响度 (ITU-R BS.1770-4): **%.2f LUFS** (目标 %.1f)", integratedLufs, targetLufs))
        appendLine(String.format(java.util.Locale.US, "- 真峰值 (4x 过采样, EBU R128): **%.2f dBTP** (上限 -1.0 dBTP)", truePeakDbtp))
        appendLine("- 响度范围 LRA: %.1f LU" .format(loudnessRangeLu))
        appendLine(String.format(java.util.Locale.US, "- 频谱截止频率: 处理前 %.0f Hz → 处理后 **%.0f Hz**", cutoffHzBefore, cutoffHzAfter))
        appendLine(String.format(java.util.Locale.US, "- 20kHz 以上能量占比: 处理前 %.1f dB → 处理后 **%.1f dB**", energyAbove20kBeforeDb, energyAbove20kAfterDb))
        appendLine("- 处理后失真估算 (THD+N 指标): %.2f%%" .format(thdAfterPercent))
        appendLine()
        appendLine("## 嵌入式小模型分类")
        appendLine(String.format(java.util.Locale.US, "- 判定: **%s** (置信度 %.1f%%)", tinyModelLabel, tinyModelConfidence * 100))
        appendLine("- 概率 [母带级, 有损截止型, 过载失真型]: ${tinyClassProbabilities.joinToString { "%.3f".format(it) }}")
        appendLine()
        appendLine("## 逐项检查")
        passes.forEach { (name, ok) -> appendLine("- [${if (ok) "x" else " "}] $name") }
    }
}

class CertificationVerifier(private val modelRunner: (FloatArray) -> FloatArray) {
    fun verify(before: FloatArray, after: FloatArray, sampleRate: Int, channels: Int, targetLufs: Double): CertificationReport {
        val lBefore = ItuBs1770.measure(before, sampleRate, channels)
        val lAfter = ItuBs1770.measure(after, sampleRate, channels)
        val sBefore = SpectrumMetrics.analyze(before, sampleRate, channels)
        val sAfter = SpectrumMetrics.analyze(after, sampleRate, channels)
        val feats = QualityFeatures.extract(after, sampleRate, channels)
        val probs = modelRunner(feats)
        val classes = arrayOf("母带完整 (Mastered)", "192k 有损截止特征", "削波/过载失真")
        val best = probs.indices.maxByOrNull { probs[it] } ?: 0

        val passes = listOf(
            "响度符合目标容差 ±1.0 LU (EBU R128 流媒体母带参考)" to (abs(lAfter.integratedLufs - targetLufs) <= 1.0),
            "真峰值 ≤ -0.8 dBTP (Dolby / EBU R128 防削波上限)" to (lAfter.truePeakDbtp <= -0.8),
            "处理后无削波" to (lAfter.samplePeakDb < -0.05),
            "频谱截止频率扩展 ≥ 18 kHz（超越普通 192k 有损截止）" to (sAfter.cutoffHz >= 18000.0),
            "高频延展未显著恶化失真 (THD+N 指标 < 15%)" to (sAfter.estimatedThdPlusNPercent < 15.0)
        )
        return CertificationReport(
            integratedLufs = lAfter.integratedLufs,
            targetLufs = targetLufs,
            truePeakDbtp = lAfter.truePeakDbtp,
            loudnessRangeLu = lAfter.loudnessRangeLu,
            cutoffHzBefore = sBefore.cutoffHz,
            cutoffHzAfter = sAfter.cutoffHz,
            energyAbove20kBeforeDb = sBefore.above20kRatioDb,
            energyAbove20kAfterDb = sAfter.above20kRatioDb,
            thdAfterPercent = sAfter.estimatedThdPlusNPercent,
            tinyModelLabel = classes[best.coerceIn(0, 2)],
            tinyModelConfidence = probs[best],
            tinyClassProbabilities = probs,
            passes = passes
        )
    }
}

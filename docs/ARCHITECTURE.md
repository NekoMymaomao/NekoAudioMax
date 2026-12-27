# NekoAudioMax — 系统架构与工程规范

目标：在 KernelSU / Magisk + LSPosed 环境下，为小米（MIUI / HyperOS）与欧加（ColorOS / OxygenOS / realme UI）提供面向 **192 kbps 有损与普通无损音乐** 的实时母带强化引擎，并基于 **公开声学标准 + 嵌入式小模型** 做可复现的达标验证。

## 重要边界声明
1. 192 kbps 丢失的高频泛音无法 100% 无损还原；引擎采用“频谱截止估计 + 带限非线性泛音再生 + 频谱整形”逼近高采样率频谱结构，并提供客观的 20–40 kHz 能量指标验证。
2. 杜比（Dolby Atmos / Dolby Audio）官方 Logo 与认证属于 Dolby 授权硬件 + 实验室流程，本模块提供的是符合公开工程规范（-31 LKFS Dialnorm 参考、-1.0 dBTP 真峰值、声道兼容与低频单声道化）的母带处理与指标对标检测，不冒充官方认证证书。

## 分层架构
- **L1 Root / HAL 层 (native/ + module/)**：C11 实现的 `libnekoaudio.so`（AOSP Audio Effect HAL v3 ABI），插入 `<postprocess>` 链尾。64-bit double 内部运算，支持 1–8 声道及 8/16/24-bit packed/8.24/32-bit/FLOAT PCM，支持 48/96/192 kHz，带包络平滑的软拐点限制器。
- **L2 LSPosed 厂商策略层 (app/.../hook/)**：仅适配小米与欧加；解锁 Hi-Res、哈曼卡顿（小米）、AudioX / OReality / Spatializer（欧加）相关系统属性与设置页开关，拦截强制 48 kHz 重采样偏好（在系统允许的设备上启用 Direct/Hi-Res 偏好）。
- **L3 DSP 核心 (Kotlin dsp/ + native/src/dsp.c)**：两端共享同一套参数定义（`DspPreset.kt` 与 `dsp.h`）：
  - Harman Reference / HiFi / Cinema 参数化 EQ（RBJ 双二阶滤波器）
  - 频谱截止检测（Goertzel/FFT 分段能量斜率）+ 带限泛音延展
  - 低频单声道化（120 Hz 以下 Mid-only）+ M/S 宽度控制
  - ITU-R BS.1770-4 响度闭环增益 + 真峰值软拐点限制器
- **L4 验证层 (app/.../verify/ + onnx/)**：
  - `ItuBs1770.kt`：严格实现 K-weighting、400 ms 块、75% 重叠、绝对门限 -70 LKFS、相对门限 -10 LU、LRA。
  - `ItuBs1770.kt` 内 4x 过采样真峰值估算：4x 多相窗函数插值估算真峰值（dBTP）。
  - `SpectrumMetrics.kt`：FFT 频带能量分布、截止频率估计、>20 kHz 能量占比、THD+N 估算、Harman 曲线偏差。
  - `TinyModelRunner`：内置 <100 KB ONNX 模型（ONNX Runtime Android 推理）。
  - `AudioboxRunner`：可选从 `hf-mirror.com` 下载 Meta `Audiobox Aesthetics` int8 ONNX（126 MB），16 kHz 单声道 10 s 窗推理 PQ/CE/CU/PC 四维分（反归一化常数来自 Meta 官方 config.json）。
  - `HuggingFaceMirror.kt`：统一通过 `https://hf-mirror.com/<repo>/resolve/main/<file>` 拉取模型，支持 HTTP Range 断点续传、4 次重试、文件大小与 SHA-256 校验（Audiobox/DTLN 哈希已实测核对）。
  - 参考项目清单与许可证边界见 `docs/REFERENCE_PROJECTS.md`。

## 当前实现要点
- **实时 HAL**：AOSP Audio Effect HAL v3 `<postprocess>` 链尾，1–8 声道独立 EQ/增益/限幅，前两声道完整母带，其余声道保留并受控；未支持的 PCM 格式在 `SET_CONFIG` 阶段明确拒绝而非误读。
- **GPU 离线链**：`native/gpu/gpu_mastering.cpp` 通过 `dlopen("libvulkan.so")` 加载真实 SPIR-V Compute 谐波/空气感内核，descriptor set 初始化分配一次并复用；OpenCL 仅探测，失败自动回退 CPU。
- **解码链**：WAV 内置流式解析，FLAC/MP3 使用 `dr_libs`，M4A/AAC/OGG/OPUS 使用 `MediaCodec`；先统一重采样到 96 kHz 再母带，避免 48 kHz 处理后线性插值。
- **APK ABI**：仅打包 `arm64-v8a`（约 21 MB），KSU zip 保留 `arm64-v8a` / `armeabi-v7a` / `x86_64` 三套 `libnekoaudio.so`。
- **产物拉取**：`scripts/fetch_latest_artifact.sh` 通过 `aria2c` 多线程从 GitHub Actions 拉取最新制品。

## 里程碑
- **M1（本次交付编译）**：完整 KSU/Magisk 模块 zip + LSPosed APK（双厂商解锁、实时参数控制、BS.1770/R128/真峰值/截止频率验证、内置微型 ONNX 模型推理、HF 镜像 Audiobox PQ 下载与测试入口），GitHub Actions 自动编译 native + APK + KSU zip。
- **M2**：真机联调接口完善 —— AudioFlinger `dumpsys` 参数回读通道（Effect cmd 0xA0）、USB DAC / 扬声器链路延迟补偿开关。
- **M3**：可插拔模型扩展 —— 接入 DTLN（录音/通话降噪方向）与 48 kHz 超分模型做离线母带渲染对比。

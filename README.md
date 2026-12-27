# NekoAudioMax

面向 **小米（MIUI / HyperOS）与欧加（OPPO / 一加 / realme ColorOS / OxygenOS）** 的实时母带强化与公开标准指标验证方案，支持 **KernelSU / Magisk 模块** 与 **LSPosed 模块 + 独立验证 App**。

## 核心能力
- **原生音效引擎 `libnekoaudio.so`**：挂载 AudioFlinger `<postprocess>` 全局后处理链，零常驻后台进程、极低内存占用；64-bit 双精度 EQ（RBJ）、带限非线性谐波激励（实测 16.5kHz+ 谐波能量 +7.57 dB 提升）、ITU-R BS.1770 响度闭环、带前瞻的软拐点峰值限制器（dBTP）。
- **小米平板 5（nabu，四扬声器 + 官方杜比全景声）专项预设**：`Dolby 协同前级 (PRESET_DOLBY_COPROC)` 在官方杜比全景声渲染器**上游**做去闷 EQ、带宽激励与温和响度预控，不破坏原厂杜比全景声声场与功放保护参数。
- **LSPosed 双厂商 Hook**：
  - 小米：解锁 MiSound 哈曼卡顿 (`harmankardon`)、声音视效 (`audiovisual`)、Hi-Res 属性及 `SystemProperties` 检查。
  - 欧加：解锁 AudioX / OReality / Spatializer / Dolby 特性开关与 `OplusFeatureConfigManager` 检查。
- **GPU 离线加速（Vulkan Compute）**：App 内离线母带通过动态 `dlopen` 加载 `libvulkan.so`，调度内置 SPIR-V 谐波/空气感内核；无 Vulkan 时回退 CPU。OpenCL 仅做可用性探测；HAL 实时链保持纯 C，规避 `audioserver` SELinux 访问 GPU 限制。
- **nabu 可选声学校准**：合入用户提供的社区 Harman MiSound / CS35L41 四扬声器校准资源，默认不启用；在小米平板 5 上执行 `/data/adb/nekoaudio/optional/action.sh` 并重启后按绑定生效。
- **离线格式支持**：WAV 内置流式处理；FLAC / MP3 通过 `dr_libs` 原生解码；M4A / AAC / OGG / OPUS 通过 Android `MediaCodec` 流式解码。
- **双轨达标验证**：
  - 公开标准：ITU-R BS.1770-4 响度、EBU R128 真峰值 (4x 过采样)、LRA、频谱截止频率与 20kHz 以上能量比、THD 指标。
  - 嵌入式小模型：内置 717 字节 ONNX 分类器（母带完整 / 192k 有损截止 / 削波过载）。
  - 可选大模型抽检：通过 **`hf-mirror.com`** 镜像源按需下载 Meta `Audiobox Aesthetics (int8)` 获取 PQ 制作质量分（1–10 分），用完立即释放内存。

## 构建产物
由 GitHub Actions (`.github/workflows/build.yml`) 自动构建并上传至 Release / Artifacts：
1. `NekoAudioMax-KSU-Magisk.zip`：刷入 KernelSU / Magisk 后重启生效。
2. `app-release.apk`：安装后在 LSPosed 中启用（作用域勾选 `android`、`com.android.settings`、小米 `MiSound` 或欧加音效组件），并打开 App 调整参数与做测试。

## 参考开源项目
详见 [`docs/REFERENCE_PROJECTS.md`](docs/REFERENCE_PROJECTS.md)。

## 诚实边界说明
- 192 kbps 编码丢失的高频无法被“完美还原”，本模块通过非线性泛音再生与高解析重采样输出逼近 Hi-Res 频谱指标，不等同于恢复原始母带。
- 杜比官方 Logo/认证属于硬件与实验室授权流程，本模块不对任何设备伪造官方认证证书。

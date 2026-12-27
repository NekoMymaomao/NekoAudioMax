# 参考开源项目与采用策略

> 原则：优先采用许可证宽松、体积小、可流式低内存运行、能在 Android NDK / proot 环境编译的实现；不引入需要本地编译大型 C/C++ 工程的依赖。所有 GitHub 拉取均走 `gh-proxy.org`，HuggingFace 模型走 `hf-mirror.com`。

## 1. 已直接采用或正在采用
| 项目 | 许可证 | 用途 | 采用方式 |
|---|---|---|---|
| [mackron/dr_libs](https://github.com/mackron/dr_libs) (`dr_flac.h` / `dr_mp3.h` / `dr_wav.h`) | 公有领域或 MIT-0 | App 离线导入 FLAC / MP3 / WAV，纯头文件解码 | 已放入 `app/src/main/cpp/third_party/`，NDK 编译 |
| [jiixyj/libebur128](https://github.com/jiixyj/libebur128) | MIT | ITU-R BS.1770 / EBU R128 响度与真峰值参考实现 | 以 `ItuBs1770.kt` 对齐其算法与门限 |
| [DTolm/VkFFT](https://github.com/DTolm/VkFFT) | MIT | Vulkan/OpenCL FFT 与频域处理参考 | 当前先实现轻量 SPIR-V 谐波/空气感内核；重型 FFT 不引入 HAL |
| [ThePBone/RootlessJamesDSP](https://github.com/ThePBone/RootlessJamesDSP) | GPL-3.0 | 系统级 Android 音效挂载、AudioEffect 兼容思路 | 仅参考架构与兼容性处理，不复制 GPL 代码 |
| [lsp-plugins/lsp-plugins](https://github.com/lsp-plugins/lsp-plugins) | GPL-3.0 | 母带 EQ、动态与限制器参数设计参考 | 仅参考公开母带曲线，不复制代码 |
| [google/oboe](https://github.com/google/oboe) | Apache-2.0 | Android 低延迟音频 I/O 参考 | 后续实时监听/测试链路参考 |
| [Pittvandewitt/Wavelet](https://github.com/Pittvandewitt/Wavelet) | 文档仓库（应用源码未开源） | 小米/欧加系统均衡器与 AutoEQ 交互参考 | 仅参考产品行为 |

## 2. 评估后暂不直接引入
| 项目 | 许可证 | 结论 |
|---|---|---|
| [breizhn/DTLN](https://github.com/breizhn/DTLN) | MIT | 语音降噪强，但会误伤音乐高频；保留 `litert-community/dtln-denoiser` 作为可选语音实验 |
| [Rikorose/DeepFilterNet](https://github.com/Rikorose/DeepFilterNet) | Apache-2.0 / MIT 双许可 | 面向语音增强，模型与运行时对“音乐高频延展”收益有限 |
| [xiph/rnnoise](https://github.com/xiph/rnnoise) | BSD-3-Clause | 适合通话降噪，不适合作为音乐母带链 |
| [haoheliu/wellsolve_audio_super_resolution_48k](https://huggingface.co/haoheliu/wellsolve_audio_super_resolution_48k) | CC-BY-NC-4.0 | 非商用且模型约 6GB，不适合手机端 |
| [laion/FlashSR](https://huggingface.co/laion/FlashSR_One-step_Versatile_Audio_Super-resolution) | 未声明明确许可证 | 扩散超分模型体积/算力不适合当前低 RAM 目标，且许可证不清晰 |
| [Intel/versatile_audio_super_resolution_openvino](https://huggingface.co/Intel/versatile_audio_super_resolution_openvino) | MIT（模型卡） | OpenVINO 多模型合计 >1GB，手机端不现实 |

## 3. 验证与模型参考
| 项目/模型 | 许可证 | 用途 |
|---|---|---|
| [Microck/audiobox-aesthetics-onnx](https://huggingface.co/Microck/audiobox-aesthetics-onnx) | CC-BY-4.0 | 通过 `hf-mirror.com` 按需下载的 Meta Audiobox Aesthetics int8，输出 CE/CU/PC/PQ |
| [litert-community/dtln-denoiser](https://huggingface.co/litert-community/dtln-denoiser) | MIT | 约 1MB TFLite，保留作语音/环境降噪可选模型 |
| ITU-R BS.1770-4 / EBU R128 / JAS Hi-Res 公开规范 | 公开标准 | 响度、真峰值、LRA、频响/采样率指标验证 |

## 4. 当前工程取舍
- **实时 HAL 链**：保持纯 C、零常驻进程、低内存，不依赖 Vulkan/OpenCL，避免 `audioserver` SELinux 访问 GPU 节点失败。
- **离线母带 App**：可用真实 Vulkan Compute（SPIR-V 内核）+ CPU 回退；大模型/重型 FFT 按需加载并立即释放。
- **解码**：WAV 走内置解析，FLAC/MP3 走 `dr_libs`，M4A/AAC/OGG/OPUS 走 Android `MediaCodec`。
- **边界**：192 kbps 丢失的高频只能通过谐波再生逼近，不能宣称“恢复原始无损”；杜比官方认证属于授权实验室流程，本模块只做公开指标对标。

## 5. 用户提供的 nabu 声学参考轮子（2026-12-27）
| 来源 | 用途 | 采用方式 |
|---|---|---|
| `MIPadSoundBoostX_v2025beta1.467.zip` | 小米平板 5 (nabu) 四扬声器 Harman 响应资源、CS35L41 校准/保护固件、Dolby DAX EQ 曲线 | 精选资源放入 `module/optional/`，仅 `persist.nekoaudio.nabu_assets=1` 且设备为 `nabu` 时绑定；默认不覆盖 OEM 配置，未复制其闭源 APK |
| `米板5 音质最佳（音质音效不可用）.zip` | 真实 nabu `audio_effects.xml` / `audio_effects.conf` 结构与 `system.prop`（AAudio mmap） | 参考其 `<postprocess>` 与 `output_session_processing` 结构，补齐 NekoAudioMax 对 `.conf` 旧格式的注入支持 |

## 6. 用户提供的 ChengYin 澄音 2.0 参考（2026-12-27）
| 来源 | 许可 | 借鉴点（仅思路，未复制代码） |
|---|---|---|
| `lbao39913-png/Chengyin` v2.0 | 仓库仅发布安装包，无开源许可证 | 宫格预设 + 超重低音格、EQ 备份/导入导出、墨绿配色、只读 `sonic_audit.sh` 审计、`:fx` 进程的退避保活思想、安装前备份与失败回滚。NekoAudioMax 以零常驻 HAL 为主，审计脚本默认只读，不复制其闭源 APK 或代码。 |

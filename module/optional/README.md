# NekoAudioMax 可选小米平板 5 (nabu) 声学校准资源

来源：用户提供的 `MIPadSoundBoostX_v2025beta1.467.zip`（社区校准资源，非 NekoAudioMax 原创）。
仅当用户在 `persist.nekoaudio.nabu_assets=1` 时由 `customize.sh` 按设备型号 `nabu` 选择性启用；默认不覆盖任何 OEM 配置。

- `misound_res_spk.bin` / `misound_res_spk4ch.bin`：MiSound 扬声器响应资源。
- `*-cs35l41-dsp1-spk-cali.bin` / `*-cs35l41-dsp1-spk-prot.bin`：CS35L41 四扬声器校准/保护固件（BIN/5 for nabu）。
- `mi_sound_preference.xml` / `normal.xml`：Dolby EQ 预设（HyperOS / MIUI）。
- `dax-default.xml`：Dolby DAX 参考 EQ 曲线。

参考：`米板5 音质最佳（音质音效不可用）.zip` 中的 `audio_effects.xml`、`audio_effects.conf` 与 `system.prop`，
用于 `.conf` 旧格式注入与 AAudio mmap 参数参考，未复制其第三方闭源 APK 与固件。

# PinyinStar 第三方许可证与署名要求

本项目坚持"全离线、免费、可审计"原则。所有模型与数据均按各自上游许可使用；分发 APK 或再分发资源时**必须保留下列署名、许可文本与 NOTICE**。

## 1. 必须重点标注的许可

### 1.1 audio-cmn 真人普通话音节包 — CC BY-SA 4.0

- 资源：1100 条声母/韵母/音节/词语真人录音，索引见 `app/src/main/assets/cmn_index.json` 与 `app/src/main/assets/audio/cmn/manifest.json`，下载清单见 `tools/download_urls.json`。
- 许可：Creative Commons Attribution-ShareAlike 4.0 International（CC BY-SA 4.0）。
- **署名声明（与 `tools/cmn_packager.py` 输出一致）**：
  > audio-cmn 真人普通话音节包：Copyright (c) PinyinStar / audio-cmn contributors，采用 Creative Commons Attribution-ShareAlike 4.0 International (CC BY-SA 4.0) 许可。再分发或改编须保留本署名、注明修改并以相同许可共享；Kokoro-82M 语音合成模型采用 Apache-2.0 许可，须保留其原始 LICENSE 与 NOTICE。
- 义务：署名、标注改动、以相同许可（CC BY-SA 4.0）共享衍生录音包；不得用本许可条款限制他人合法使用。

### 1.2 SenseVoice / FunASR 模型 — FunASR 模型开源协议 v1.1

- 若启用 SenseVoice 系列作为备选 ASR 后端，适用阿里巴巴集团《FunASR 模型开源协议》（FunASR Model Open Source License Agreement, Version 1.1，Copyright (C) 2023–2028 Alibaba Group）。
- 允许在遵守协议前提下自由使用、复制、修改与分享模型权重及其微调衍生品。
- **强制义务**：使用、复制、修改与分享时必须注明出处与作者信息，并保留模型名称；不得违反社区行为准则（否则许可自动终止）；协议仅作参考与学习用途，风险自担；协议更新后继续使用即视为接受新版本。
-  FunASR 工具链代码以 MIT 为主并含 Apache-2.0 等第三方组件，模型权重与工具链代码许可**相互独立**，不可混淆；将模型上传至第三方平台分发需按协议另行申请许可。
- 本项目默认 ASR 方案为 sherpa-onnx Paraformer（Apache-2.0），SenseVoice 仅作为可选参考方案，不随 APK 内置。

### 1.3 Kokoro-82M 与 Qwen3-0.6B — Apache-2.0

- **Kokoro-82M**：`kokoro_int8_gpu_fp16.litertlm` / `kokoro_int8_fp16.litertlm`（约 295 MB，中文音色 `zf_xiaoxiao`），Apache-2.0，原始作品 Kokoro-82M / hexgrad 及 LiteRT Community 转换版；须保留原始 LICENSE 与 NOTICE，修改处需注明。封装见 `app/src/main/java/com/pinyinstar/audio/KokoroTts.kt`。
- **Qwen3-0.6B**：`Qwen3-0.6B-Q4_K_M.gguf`（约 380 MB），Apache-2.0，Copyright (c) Alibaba Cloud / Qwen Team；须保留 LICENSE 与 NOTICE。封装见 `app/src/main/java/com/pinyinstar/engine/LlmQuestionEnhancer.kt`。

### 1.4 pinyin-pro / pypinyin — MIT

- 拼音标注与切分参考数据生成工具 `pinyin-pro` 与 `pypinyin`（MIT License），用于校对 `app/src/main/assets/pinyin_seed.json` 中声母/韵母/音节与汉字读音映射。
- 义务：再分发源码或衍生工具时保留版权声明与 MIT 许可文本；本项目仅使用其产出的数据校对结果，不内置其源码。

### 1.5 宝宝字帖拼音字体 — SIL OFL-1.1

- 标准四线三格与带调拼音字形参考「宝宝字帖拼音字体」，采用 SIL Open Font License 1.1（OFL-1.1）。
- 义务：随字体分发时必须附带 OFL-1.1 全文与原版权声明；不得单独出售字体本身；修改版不得使用保留字体名（Reserved Font Name，如有标注），且须以 OFL-1.1 继续授权。
- 当前 UI 默认使用系统字体 `FontFamily.Default`；若后续集成该字体，须将字体文件与 OFL-1.1 文本一并随包分发。

## 2. 其他第三方组件

| 组件 | 许可 | 用途 |
| --- | --- | --- |
| AndroidX Core / Activity Compose / Lifecycle / Jetpack Compose / Material3 | Apache-2.0 | UI 与生命周期 |
| Kotlin / Kotlin Coroutines | Apache-2.0 | 语言与后台任务 |
| MediaPipe Tasks Audio / Tasks Text（可选 AAR） | Apache-2.0 | Kokoro TTS / 端侧 LLM 备选运行时 |
| sherpa-onnx Android（可选 AAR） | Apache-2.0 | 离线中文 ASR 推理 |
| ONNX Runtime Android（可选 AAR） | MIT | 可选推理后端 |
| llama.cpp（可选原生桥接） | MIT | Qwen3-0.6B GGUF 推理 |

## 3. 应用内致谢与分发检查清单

- 家长中心「开源许可证致谢」弹窗（见 `app/src/main/java/com/pinyinstar/ui/screen/ParentScreen.kt`）与 `app/src/main/res/values/strings.xml` 已列出主要模型与许可。
- 发布前检查：
  1. `docs/LICENSES.md` 随仓库分发。
  2. `audio-cmn` 的 CC BY-SA 4.0 署名与相同方式共享声明保留在 `app/src/main/assets/audio/cmn/manifest.json` 与分发说明中。
  3. Apache-2.0 模型的 LICENSE / NOTICE 文件随下载包或发布说明提供。
  4. 若启用 SenseVoice，按 FunASR 模型开源协议 v1.1 注明出处、作者与模型名。
  5. 若打包宝宝字帖拼音字体，附带 OFL-1.1 全文并核对保留字体名。

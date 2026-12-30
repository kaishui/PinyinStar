# 拼音星球 PinyinStar

面向 4–8 岁儿童的**全离线、免费、无广告**汉语拼音启蒙 Android 应用。全部题库、真人音节、声调判题与自适应调度均在本地完成；模型仅在 Wi-Fi 下按需下载，不上传任何儿童数据。

## 核心功能

- **8 个闯关关卡**：声母启蒙 / 声母进阶 / 易混声母辨正 / 单韵母与四声 / 复韵母与鼻韵母 / 两拼与三拼 / 整体认读音节 / 常用汉字词语与描红；每关 3 颗星，共 24 颗星，前置关卡满 1 星解锁下一关。
- **7 种互动题型**：点读卡（`READ_CARD`）、四声训练（`TONE_DRILL`）、拼读积木（`BLEND`）、听音选卡（`LISTEN_PICK`）、跟读评测（`FOLLOW_READ`）、描红手写（`TRACE`）、看图选字（`PICK_HANZI`）。
- **全离线音频链路**：`audio-cmn` 真人普通话音节包 → Kokoro-82M 离线 TTS → Android 系统中文 TTS；支持 0.5x–2.0x 变速、音频焦点管理与防叠播。
- **端侧判题**：YIN + 半音归一化 F0 曲线 DTW 声调评分、ASR 声韵比对与最小对立对错因标签、笔顺等弧长重采样 DTW。低置信度不惩罚掌握度，仅安排复听。
- **自适应闭环**：SM-2 间隔重复 + 错音标签加权 + 近 3 次答错率 + 课程难度带衰减采样；客观题干扰项取自最小对立对池，端侧 LLM 仅做温柔题干包装，绝不决定答案或分数。
- **家长中心**：学习报告（掌握度、练习次数、作答延迟、薄弱音标签）、模型下载管理、音量与语速设置、隐私与许可证说明。
- **儿童友好视觉**：低饱和樱花粉 / 香芋紫 / 薄荷绿配色，大圆角大字号，自绘吉祥物与四角星装饰，不跟随系统深色模式。

## 全离线免费模型与资源清单

| 资源 | 用途 | 体积 | 许可证 | 是否默认下载 |
| --- | --- | --- | --- | --- |
| `audio-cmn` 真人普通话音节包（1100 条） | 声母/韵母/音节/词语点读 | 按需增量 | CC BY-SA 4.0 | 否，Wi-Fi 按需 |
| Kokoro-82M `.litertlm`（GPU / CPU 双版本） | 离线中文 TTS 兜底 | 约 295 MB ×2 | Apache-2.0 | 否，家长中心下载 |
| Qwen3-0.6B-Q4_K_M `.gguf` | 端侧题干温柔包装与错因说明 | 约 380 MB | Apache-2.0 | 否，仅高端机 |
| sherpa-onnx Paraformer 中文 ASR INT8 | 跟读声韵识别 | 约 80 MB | Apache-2.0 | 否，家长中心下载 |
| SenseVoice（FunASR 模型，可选参考） | 备选 ASR 方案 | 视模型而定 | FunASR 模型开源协议 v1.1 | 否 |
| `pinyin_seed.json` / `tone_templates.json` | 本地种子题库与四声 F0 模板 | 内置 | 项目自建数据；字表生成参考 pinyin-pro / pypinyin（MIT） | 内置 |
| 拼音字体（宝宝字帖拼音字体） | 标准四线三格与标调字形 | 可选 | SIL OFL-1.1 | 可选 |

完整许可条款与署名要求见 `docs/LICENSES.md`。

## 目录结构

```
PinyinStar/
├── settings.gradle.kts                 # Gradle 8.x + 仓库配置
├── build.gradle.kts                    # AGP 8.6 + Kotlin 2.0 插件版本
├── gradle.properties
├── app/
│   ├── build.gradle.kts                # SDK 35 / minSdk 26 / Compose / 可选依赖
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/pinyinstar/
│       │   ├── PinyinStarApp.kt        # Application + AppContainer + LearnerStore
│       │   ├── MainActivity.kt         # Compose 入口 + 自适应闭环
│       │   ├── core/CoreContracts.kt   # 全局共享数据契约与端口
│       │   ├── data/PinyinRepository.kt
│       │   ├── engine/                 # PinyinRules / AdaptiveEngine / SM2Scheduler / Judgement / LlmQuestionEnhancer
│       │   ├── audio/                  # AudioRouter / CmnAudioPlayer / KokoroTts / ModelDownloader
│       │   ├── judge/                  # ToneScorer / AsrJudge / StrokeDtw / JudgePipeline
│       │   └── ui/                     # theme / components / screen
│       ├── res/values/                 # strings.xml / themes.xml
│       └── assets/                     # pinyin_seed.json / cmn_index.json / tone_templates.json / audio/cmn/manifest.json
├── docs/
│   ├── schema.sql                      # 本地 SQLite 表结构
│   ├── PRD.md                          # 产品需求规格
│   ├── ARCHITECTURE.md                 # 架构图与判题闭环
│   └── LICENSES.md                     # 第三方许可与署名
└── tools/
    ├── cmn_packager.py                 # audio-cmn 校验与清单生成
    ├── download_urls.json              # 模型与音节下载清单
    └── verify_project.py               # 工程一致性校验
```

## 构建与运行

要求：JDK 17、Android SDK 35、Gradle 8.7（AGP 8.6.1）。

```bash
# 若工程尚未附带 gradle-wrapper，先生成一次（Android Studio 亦会自动生成）
gradle wrapper --gradle-version 8.7

# 构建 Debug APK
./gradlew assembleDebug

# 数据清单一致性校验（可选）
python3 tools/cmn_packager.py --check

# 工程完整性校验
python3 tools/verify_project.py
```

APK 输出路径：`app/build/outputs/apk/debug/app-debug.apk`。

## 模型按需下载说明

1. 首次启动显示隐私同意弹窗，说明麦克风权限与本地存储，同意后才初始化 `ModelDownloader` 与 `AudioRouter`。
2. 进入「家长中心 → 模型下载管理」查看 Wi-Fi 状态与 5 类可下载条目；下载走 HttpURLConnection + `.part` 断点续传 + SHA-256 校验（配置来自 `tools/download_urls.json`），非 Wi-Fi 自动暂停。
3. 推荐顺序：先下载 `audio_cmn_pack`（真人音节，体验最稳定）→ 需要自由朗读时再下载 `kokoro_gpu` 或 `kokoro_cpu` → 需要跟读声韵识别时下载 `sherpa_onnx_asr_zh_int8` → 高端机可选 `qwen3_0_6b`。
4. 任何条目均可随时删除，已下载文件位于应用私有 `filesDir/models` 与 `filesDir/audio/cmn`，不污染公共存储。
5. 可选原生依赖的启用方式见 `app/build.gradle.kts` 注释：默认全部注释以保证最小 APK 与纯离线可运行；引入对应 AAR 后反射后端自动生效，无需改动业务类。

## 低端机降级策略

按设备总内存分三档（`AppContainer.detectDeviceTier`）：

- **HIGH（≥6 GB）**：启用 `LlmQuestionEnhancer(JniLlmBackend())`；可下载 Kokoro GPU 版 + Qwen3-0.6B；预热 Kokoro 模型。
- **MID（4–6 GB）**：LLM 使用 `NoopLlmBackend`，规则模板 100% 兜底；Kokoro 仅在已下载时预热，优先使用真人音节包。
- **LOW（<4 GB）**：LLM 关闭、不做 Kokoro 预热；仅用 `audio-cmn` 真人音节包 + 系统中文 TTS；ASR 无模型时 `NoopBackend` 返回 `LOW_CONFIDENCE`，不惩罚儿童掌握度。
- **权限降级**：拒绝 `RECORD_AUDIO` 后仍可玩点读、四声、拼读、听音选卡、描红、看图选字等全部非录音题型；无麦克风硬件设备安装不受限。
- **判分降级**：任何判分端口异常由 `JudgePipeline` catch 兜底为 `needReview = true`，App 不崩溃。

## 真机验收清单

- [ ] 首次启动弹出隐私同意弹窗；同意前无联网与音频初始化；同意后弹窗不再出现。
- [ ] 首页 8 关地图正确展示星星，前置关卡未通关时锁定，通关后解锁。
- [ ] 点读卡、四声训练、拼读积木、听音选卡、看图选字均可作答、显示反馈并自动进入下一题。
- [ ] 听音选卡支持 0.7x 慢速播放；真人音节缺失时自动回退离线/系统 TTS，无叠播。
- [ ] 跟读评测：首次请求麦克风权限；拒绝后返回仍可玩非录音题型；授权后按住录音有音量波形与评分反馈。
- [ ] 描红手写：`TraceCanvas` 显示笔顺引导，提交后给出笔顺分数与 `STROKE_ORDER` 诊断。
- [ ] 答错后错音标签进入学习报告，下一题权重向薄弱音倾斜；低置信度不扣掌握度。
- [ ] 退出重进后星星、掌握度、音量与语速从本地 SharedPreferences 恢复。
- [ ] 家长中心：Wi-Fi 状态正确；下载单个音节包可断点续传与删除；关闭 Wi-Fi 后下载被阻止并给出提示。
- [ ] 断网飞行模式下全部基础题型仍可正常学习与判分。
- [ ] 低端机（<4GB）不崩溃、无黑屏、无 LLM 进程拉起。

# PinyinStar 架构设计

## 1. 分层总览

```mermaid
flowchart TB
    subgraph Entry["入口与导航"]
        App["PinyinStarApp / AppContainer"]
        Main["MainActivity / Compose"]
    end
    subgraph UI["表现层 ui"]
        Home["HomeScreen"]
        Lesson["LessonScreen"]
        Parent["ParentScreen"]
        Theme["Theme / KidComponents / TraceCanvas"]
    end
    subgraph Core["契约与数据 core + data"]
        Contracts["CoreContracts 数据类与端口"]
        Repo["PinyinRepository 本地种子仓储"]
    end
    subgraph Engine["引擎层 engine"]
        Rules["PinyinRules 拼写规则"]
        Adaptive["AdaptiveEngine 自适应出题"]
        SM2["SM2Scheduler 间隔重复"]
        Enhancer["LlmQuestionEnhancer 端侧增强"]
        JudgeDom["JudgementDomain 判分聚合"]
    end
    subgraph Judge["判题层 judge"]
        Pipeline["JudgePipeline 判题总入口"]
        Tone["ToneScorer YIN + F0 DTW"]
        Asr["AsrJudge + SherpaOnnxBackend"]
        Stroke["StrokeDtw 笔顺 DTW"]
    end
    subgraph Audio["音频与下载 audio"]
        Router["AudioRouter 音频路由"]
        Cmn["CmnAudioPlayer 真人音节与录音"]
        Kokoro["KokoroTts MediaPipe 反射封装"]
        Downloader["ModelDownloader Wi-Fi 按需下载"]
    end
    subgraph Store["本地持久化"]
        Prefs["LearnerStore SharedPreferences"]
        Assets["assets JSON 与音节包"]
    end

    App --> Main
    App --> Router
    App --> Downloader
    App --> Prefs
    Main --> Home
    Main --> Lesson
    Main --> Parent
    Main --> Adaptive
    Main --> Pipeline
    Home --> Theme
    Lesson --> Theme
    Parent --> Theme
    Lesson --> Cmn
    Adaptive --> Repo
    Adaptive --> Rules
    Adaptive --> SM2
    Adaptive --> Enhancer
    Pipeline --> Rules
    Pipeline --> Tone
    Pipeline --> Asr
    Pipeline --> Stroke
    Router --> Cmn
    Router --> Kokoro
    Repo --> Assets
    Downloader --> Assets
    Contracts -.-> Main
    Contracts -.-> Pipeline
    Contracts -.-> Adaptive
```

## 2. 自适应判题闭环

```mermaid
flowchart LR
    Start["AdaptiveEngine.nextQuestion"] --> Q["LessonQuestion 规则题目"]
    Q --> Enh["LlmQuestionEnhancer 可选温柔包装"]
    Enh --> Guard["护栏校验与规则兜底"]
    Guard --> Show["LessonScreen 渲染题型"]
    Show -->|"客观题 exactAnswer"| Pipe["JudgePipeline.judge"]
    Show -->|"跟读 16kHz PCM"| Pipe
    Show -->|"描红归一化笔迹"| Pipe
    Pipe --> Port["ToneScorer / AsrJudge / StrokeDtw"]
    Port --> J["Judgement 分数 标签 needReview"]
    J --> Rec["AdaptiveEngine.recordResult"]
    Rec --> Sm2["SM2Scheduler.update"]
    Sm2 --> State["LearnerState 与错音标签"]
    State --> Prefs["LearnerStore 本地持久化"]
    State --> Start
    J --> Feedback["反馈卡与星星"]
    Feedback -->|"1.8 秒自动或点击下一题"| Start
```

## 3. 关键时序

```mermaid
sequenceDiagram
    participant U as 用户
    participant M as MainActivity
    participant P as JudgePipeline
    participant A as AdaptiveEngine
    participant S as LearnerStore
    U->>M: 首次启动
    M->>U: 展示隐私同意弹窗
    U->>M: 同意并授权麦克风
    M->>M: PinyinStarApp.initialize / AppContainer
    M->>A: nextQuestion(states, lessonId)
    A-->>M: LessonQuestion
    M->>U: LessonScreen 出题
    U->>M: 作答或录音或描红
    M->>P: judge(item, question, pcm, strokes, answer, ports)
    P-->>M: Judgement
    M->>A: recordResult(state, judgement, latencyMs)
    A-->>M: LearnerState
    M->>S: saveLearnerState / saveLessonBestScores
    M->>U: 显示反馈并自动进入下一题
```

## 4. 模块职责与依赖边界

| 模块 | 职责 | 关键约束 |
| --- | --- | --- |
| `core/CoreContracts.kt` | 全局数据类、枚举、端口接口、阈值常量 | 纯 Kotlin 零第三方依赖，所有 Agent 严格对齐 |
| `data/PinyinRepository.kt` | 懒加载解析 `pinyin_seed.json` 等资产，提供只读索引 | 仅使用 Android 内置 `org.json` |
| `engine/PinyinRules.kt` | 声韵拆分、ü 规则、标调、最小对立对诊断 | 纯 Kotlin，可 JVM 单测 |
| `engine/AdaptiveEngine.kt` | 权重采样、题型偏好、干扰项构造、笔顺模板提取 | 确定性 seed；规则模板始终兜底 |
| `engine/SM2Scheduler.kt` | 标准 SM-2 质量分、EF、间隔与标签衰减 | 低置信度不惩罚掌握度 |
| `engine/LlmQuestionEnhancer.kt` | 端侧 LLM 节流包装与 JSON 护栏 | 可插拔 `LlmBackend`，无模型时 `NoopLlmBackend` |
| `judge/*` | 声调/声韵/笔顺评分与统一分派 | 全部异常兜底为 `needReview` |
| `audio/*` | 音频路由、音节播放、16kHz 录音、按需下载 | 反射探测可选 AAR，缺依赖时优雅降级 |
| `ui/*` | 少女风主题、自绘组件、3 个主屏 | 固定浅色护眼配色，不引入图片资源依赖 |

## 5. 依赖注入与设备分档

`PinyinStarApp` 在首次隐私同意后创建 `AppContainer`，统一装配并持有 `repository`、`rules`、`audioRouter`、`cmnPlayer`、`toneScorer`、`asrJudge`、`strokeJudge`、`adaptiveEngine`、`judgePipeline`、`modelDownloader`、`learnerStore`。`MainActivity` 只消费容器，不直接构造音频/判题实现。

设备内存分档决定端侧 LLM 是否启用：`HIGH (≥6GB)` 使用 `LlmQuestionEnhancer(JniLlmBackend())`；`MID (4–6GB)` 与 `LOW (<4GB)` 使用 `NoopLlmBackend`。`LOW` 还跳过 Kokoro 模型预热，仅依赖真人音节包与系统 TTS。

可选 AAR 的启用说明集中在 `app/build.gradle.kts`：`com.google.mediapipe:tasks-audio`（Kokoro）、`com.google.mediapipe:tasks-text`（端侧 LLM 备选）、`ai.onnxruntime:onnxruntime-android` 与 `com.k2fsa.sherpa.onnx:sherpa-onnx-android`（ASR 二选一）。反射封装见 `app/src/main/java/com/pinyinstar/audio/KokoroTts.kt` 与 `app/src/main/java/com/pinyinstar/judge/AsrJudge.kt`。

## 6. 数据与工具链

- 客户端运行时持久化：`LearnerStore`（SharedPreferences + `org.json`），无 Room / DataStore 依赖。
- 关系型结构参考：`docs/schema.sql`，8 张表与 `CoreContracts` 字段一一对应，可在 `:memory:` SQLite 中直接建表校验。
- 音频清单校验与打包：`tools/cmn_packager.py` 读取 `app/src/main/assets/pinyin_seed.json` 与 `app/src/main/assets/cmn_index.json`，生成 `app/src/main/assets/audio/cmn/manifest.json` 与 `tools/download_urls.json`。
- 工程一致性校验：`tools/verify_project.py`。

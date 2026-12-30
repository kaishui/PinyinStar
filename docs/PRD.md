# PinyinStar 产品需求规格（PRD）

## 1. 产品定位

- **目标用户**：4–8 岁汉语拼音启蒙儿童及其家长；由家长在 Wi-Fi 下按需下载离线资源。
- **核心承诺**：全离线可用、免费、无广告、无账号、不上传儿童数据。
- **合规与隐私**：首次启动展示隐私同意；麦克风仅用于端侧跟读评测，录音不落盘、不上传；学习记录保存在本地 SharedPreferences；`usesCleartextTraffic=false`。

## 2. 课程与内容规格

种子数据见 `app/src/main/assets/pinyin_seed.json`，音频索引见 `app/src/main/assets/cmn_index.json`，四声 F0 曲线见 `app/src/main/assets/tone_templates.json`。

| 维度 | 规模 | 说明 |
| --- | --- | --- |
| 音素 | 63 | 23 声母 + 24 韵母 + 16 整体认读音节，含 TTS 代理字与顺口溜 |
| 带调音节 | 1031 | `plain` 无调、`toneMark` 带调，声调 0–4，标注两拼/三拼/整体认读 |
| 分级汉字 | 1042 | 1–12 级，含归一化笔顺模板 JSON 与配图路径 |
| 词语 | 57 | 与字表对应的双字词/短语 |
| 真人音节 | 1100 | `audio-cmn` 包，CC BY-SA 4.0 |
| 关卡 | 8 | 每关 3 星，满分 24 星；星阈值来自 `Lesson.starThresholds` |

8 关路径：
1. `les_01` 声母启蒙：b p m f d t n l
2. `les_02` 声母进阶：g k h j q x（前置 `les_01`）
3. `les_03` 易混声母辨正：平翘舌与 n/l（前置 `les_01`、`les_02`）
4. `les_04` 单韵母与四声练习（前置 `les_01`）
5. `les_05` 复韵母与鼻韵母（前置 `les_04`）
6. `les_06` 两拼与三拼拼读（前置 `les_02`、`les_05`）
7. `les_07` 整体认读音节（前置 `les_04`、`les_06`）
8. `les_08` 常用汉字、词语与描红（前置 `les_06`、`les_07`）

解锁规则：某关全部 `prerequisiteIds` 均获得 ≥1 星时解锁；每日挑战使用跨关卡混合出题（`lessonId = null`）。

## 3. 题型规格

| 题型 | 交互 | 判分入口 | 反馈要素 |
| --- | --- | --- | --- |
| `READ_CARD` 点读卡 | 点喇叭听示范、点读、点「我会读啦」 | `JudgePipeline.judge` 直接通过（100 分） | 口型提示、示范重听 |
| `TONE_DRILL` 四声训练 | 听示范后选带调音节 | `fromExact`，错因由 `PinyinRules.errorTagFor` 诊断 | 声调曲线、调类标签 |
| `BLEND` 拼读积木 | 声母 + 韵母组合或直接点选 | `fromBlend`，按最小对立对归类 | 拼写规则（ü 去两点等） |
| `LISTEN_PICK` 听音选卡 | 播放 1x / 0.7x 后选卡 | `fromExact` | 慢速重听、声母/韵母错因 |
| `FOLLOW_READ` 跟读评测 | 按住录音，16kHz PCM 端侧评分 | `fromFollowRead`（声调 50% + 声韵 50%） | 调型分、声韵分、鼓励提示 |
| `TRACE` 描红手写 | 沿笔顺模板描画并提交 | `fromTrace`（笔顺 40% + 轨迹 60%） | 笔顺分、`STROKE_ORDER` 标签 |
| `PICK_HANZI` 看图选字 | 看图片/听读音后选汉字 | `fromExact` | 图文对应、重听 |

## 4. 判分与自适应规则

### 4.1 阈值

定义于 `app/src/main/java/com/pinyinstar/core/CoreContracts.kt` 与 `app/src/main/java/com/pinyinstar/engine/Judgement.kt`：

- 通过线 `PASS_SCORE = 80`；声调及格 `TONE_FAIL = 70f`；声韵及格 `PHONE_FAIL = 70f`；单题最多重试 `MAX_RETRY = 3`；掌握度满级 `MASTERY_PASS = 3`。
- 低置信度：`phoneScore < 40f`，或声调与声韵均 < 40f，或有效帧不足/ASR 置信度 < 0.6；标记 `LOW_CONFIDENCE` 与 `needReview = true`，**不惩罚 mastery / EF / 间隔**。
- 错音标签：`TONE_ERROR`、`INITIAL_CONFUSION`、`FINAL_CONFUSION`、`RETROFLEX`、`FRONT_BACK_NASAL`、`U_VS_Ü`、`STROKE_ORDER`、`LOW_CONFIDENCE`。

### 4.2 SM-2 与出题权重

- `SM2Scheduler`：质量分 q∈[0,5]；`EF' = EF + (0.1 - (5-q)(0.08 + (5-q)0.02))`，下限 1.3；成功间隔 1 → 6 → round(I×EF) 天；失败重置 mastery/间隔并保留错音标签；连续成功按固定节奏衰减最旧标签。
- `AdaptiveEngine.nextQuestion(states, lessonId)`：确定性权重采样 `SM2_urgency × (1 + 2×命中标签数) × (1 + 0.5×近3次答错率) × 课程难度带衰减`；曾出错的跨关卡条目可回流复习。
- 题型偏好：笔顺错优先描红/看图选字，声调错优先跟读/四声，声韵错优先听音选卡/拼读/跟读，连续正确优先输出型题型。
- 端侧 LLM 边界：`LlmQuestionEnhancer` 仅包装题干与展示性说明，题型、选项集合、正确答案与分数完全由规则与本地数据决定；3 秒超时或护栏失败即回退规则模板。

## 5. 数据表设计

SQLite 结构定义于 `docs/schema.sql`，字段与 `app/src/main/java/com/pinyinstar/core/CoreContracts.kt` 一一对应，共 8 张表：

| 表 | 主键 | 关键字段 | 说明 |
| --- | --- | --- | --- |
| `audio_asset` | `id` | `relativePath`, `durationMs`, `license`, `text` | 音频资产清单，与 `cmn_index.json` 对齐 |
| `phoneme` | `id` | `type`, `code`, `display`, `calloutHanzi`, `groupId`, `mouthAsset`, `mnemonic`, `audioId` | 63 个音素与易混组 |
| `syllable` | `id` | `plain`, `toneMark`, `tone`, `initialId`, `finalId`, `splitPattern`, `isCommon`, `exampleHanziId`, `audioId` | 与 `hanzi` 循环引用，导入时关闭外键后校验 |
| `hanzi` | `id` | `char`, `syllableId`, `level`, `strokes`, `strokeOrderJson`, `imageAsset` | 笔顺模板为归一化坐标 JSON |
| `word` | `id` | `text`, `pinyinJson`, `hanziIdsJson`, `audioText`, `audioId` | 词语与逐字拼音/字 id 数组 |
| `lesson` | `id` | `unit`, `title`, `prerequisiteIdsJson`, `modesJson`, `starThresholdsJson` | `List<T>` 以 JSON 数组字符串存储 |
| `lesson_item` | `id` | `lessonId`, `itemType`, `itemId`, `"order"` | 关卡题目项，`(lessonId, itemType, itemId)` 唯一 |
| `learner_state` | `itemId` | `mastery`, `easeFactor`, `intervalDays`, `nextReviewAt`, `lastToneScore`, `lastPhoneScore`, `errorTagsJson`, `attemptCount`, `avgLatencyMs` | SM-2 掌握状态 |

运行时进度持久化采用 `LearnerStore`（`app/src/main/java/com/pinyinstar/PinyinStarApp.kt`）中的 SharedPreferences + `org.json`，与上述 `learner_state` 字段语义一致，无需在客户端建库即可离线运行；`docs/schema.sql` 可作为后续 SQLite 化或数据导入的正式结构。

## 6. 验收标准

1. 首次启动隐私同意前不创建 `AppContainer`；同意后正常进入首页且弹窗不再出现。
2. 7 种题型均可完成「出题 → 作答 → 判题 → 反馈 → 自动下一题」闭环，反馈 1.8 秒后自动推进，也可点「下一题」立即推进。
3. 拒绝麦克风权限后非录音题型全部可玩，录音按钮触发权限说明。
4. 答错标签体现在家长中心报告，并影响下一题采样；低置信度不降低掌握度。
5. 星星与掌握度在进程重启后保留；前置关卡未得星时锁定。
6. 飞行模式下基础学习、判题与本地语音（已下载音节包）均可用。
7. 非 Wi-Fi 状态下模型下载被阻止并给出明确提示。

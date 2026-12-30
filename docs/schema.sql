-- PinyinStar 本地 SQLite 数据库结构
-- 字段名与类型严格对齐 app/src/main/java/com/pinyinstar/core/CoreContracts.kt
-- 说明：
--   * SQLite 无原生数组/列表类型，CoreContracts 中的 List<T> 统一以 JSON 数组字符串存储，
--     列名使用 <field>Json 后缀，读取端用 org.json 或 kotlinx.serialization 解析。
--   * Boolean 以 INTEGER 0/1 存储，Float/Double 以 REAL 存储，Long 以 INTEGER 存储。
--   * syllable 与 hanzi 互相持有对方 id（syllable.exampleHanziId / hanzi.syllableId），
--     导入种子数据时建议 PRAGMA foreign_keys=OFF 批量写入，随后 PRAGMA foreign_keys=ON
--     并执行 PRAGMA foreign_key_check 校验。

PRAGMA foreign_keys = ON;
PRAGMA journal_mode = WAL;

-- 音频资产清单：与 app/src/main/assets/cmn_index.json、pinyin_seed.json 的 audio_assets 对应
CREATE TABLE IF NOT EXISTS audio_asset (
    id            TEXT PRIMARY KEY,                  -- 如 cmn_ba1，与 CoreContracts 中 audioId 对应
    relativePath  TEXT NOT NULL UNIQUE,              -- 相对 assets 路径，如 audio/cmn/cmn_ba1.mp3
    durationMs    INTEGER NOT NULL CHECK (durationMs > 0),
    license       TEXT NOT NULL DEFAULT 'CC BY-SA',
    text          TEXT NOT NULL DEFAULT ''           -- 合成兜底朗读文本（汉字/音节/词语）
);

-- 音素：23 声母 INITIAL / 24 韵母 FINAL / 16 整体认读音节 WHOLE
CREATE TABLE IF NOT EXISTS phoneme (
    id            TEXT PRIMARY KEY,                  -- ini_b / fin_a / whl_zhi
    type          TEXT NOT NULL CHECK (type IN ('INITIAL', 'FINAL', 'WHOLE')), -- PhonemeType
    code          TEXT NOT NULL UNIQUE,              -- b / a / zhi
    display       TEXT NOT NULL,                     -- 展示用写法
    calloutHanzi  TEXT NOT NULL,                     -- TTS 代理字，如 b -> 波
    groupId       TEXT NOT NULL,                     -- 易混组 id，如 grp_bp
    mouthAsset    TEXT NOT NULL,                     -- 口型图/动画资源路径
    mnemonic      TEXT NOT NULL,                     -- 顺口溜记忆口诀
    audioId       TEXT NOT NULL REFERENCES audio_asset(id)
);
CREATE INDEX IF NOT EXISTS idx_phoneme_group ON phoneme(groupId);
CREATE INDEX IF NOT EXISTS idx_phoneme_type_code ON phoneme(type, code);

-- 带调音节：plain 无调、toneMark 带调，audioId 格式 cmn_<plain><tone>
CREATE TABLE IF NOT EXISTS syllable (
    id              TEXT PRIMARY KEY,                -- syl_ba1
    plain           TEXT NOT NULL,                   -- ba
    toneMark        TEXT NOT NULL,                   -- bā
    tone            INTEGER NOT NULL CHECK (tone BETWEEN 0 AND 4), -- 0=轻声
    initialId       TEXT NOT NULL REFERENCES phoneme(id),
    finalId         TEXT NOT NULL REFERENCES phoneme(id),
    splitPattern    INTEGER NOT NULL CHECK (splitPattern IN (0, 2, 3)), -- 0=整体认读/零声母, 2=两拼, 3=三拼
    isCommon        INTEGER NOT NULL CHECK (isCommon IN (0, 1)),        -- 是否常用
    exampleHanziId  TEXT NOT NULL REFERENCES hanzi(id),
    audioId         TEXT NOT NULL REFERENCES audio_asset(id),
    UNIQUE (plain, tone)
);
CREATE INDEX IF NOT EXISTS idx_syllable_plain_tone ON syllable(plain, tone);
CREATE INDEX IF NOT EXISTS idx_syllable_initial_final ON syllable(initialId, finalId);
CREATE INDEX IF NOT EXISTS idx_syllable_tone ON syllable(tone);

-- 汉字：strokeOrderJson 为 JSON 数组字符串，形如 [[[x0,y0],[x1,y1]], ...]
-- 顶层数组按笔顺排列，每一笔为归一化到 [0,1] 的 points 坐标数组，供描红 DTW 使用
CREATE TABLE IF NOT EXISTS hanzi (
    id               TEXT PRIMARY KEY,               -- hz_八_ba1
    char             TEXT NOT NULL,
    syllableId       TEXT NOT NULL REFERENCES syllable(id),
    level            INTEGER NOT NULL CHECK (level BETWEEN 1 AND 12),
    strokes          INTEGER NOT NULL CHECK (strokes > 0),
    strokeOrderJson  TEXT NOT NULL,                  -- 笔顺模板 JSON 字符串
    imageAsset       TEXT NOT NULL                   -- 看图选字图片资源路径
);
CREATE INDEX IF NOT EXISTS idx_hanzi_syllable ON hanzi(syllableId);
CREATE INDEX IF NOT EXISTS idx_hanzi_level ON hanzi(level);

-- 词语：pinyinJson / hanziIdsJson 为 JSON 字符串数组，与 text 单字一一对应
CREATE TABLE IF NOT EXISTS word (
    id             TEXT PRIMARY KEY,                 -- wrd_01
    text           TEXT NOT NULL,                    -- 爸爸
    pinyinJson     TEXT NOT NULL,                    -- ["bà","ba"]
    hanziIdsJson   TEXT NOT NULL,                    -- ["hz_爸_ba4","hz_爸_ba4"]
    audioText      TEXT NOT NULL,                    -- TTS 兜底朗读文本
    audioId        TEXT NOT NULL REFERENCES audio_asset(id)
);
CREATE INDEX IF NOT EXISTS idx_word_text ON word(text);

-- 课程关卡：List<String> / List<ItemType> / List<Int> 以 JSON 数组字符串存储
CREATE TABLE IF NOT EXISTS lesson (
    id                  TEXT PRIMARY KEY,            -- les_01
    unit                INTEGER NOT NULL CHECK (unit > 0),
    title               TEXT NOT NULL,
    prerequisiteIdsJson TEXT NOT NULL DEFAULT '[]',  -- Lesson.prerequisiteIds
    modesJson           TEXT NOT NULL DEFAULT '[]',  -- Lesson.modes (ItemType 名称数组)
    starThresholdsJson  TEXT NOT NULL DEFAULT '[60,80,95]' -- Lesson.starThresholds
);
CREATE INDEX IF NOT EXISTS idx_lesson_unit ON lesson(unit);

-- 关卡题目项：itemId 指向 phoneme / syllable / hanzi / word 的 id
CREATE TABLE IF NOT EXISTS lesson_item (
    id        TEXT PRIMARY KEY,                      -- li_01_01
    lessonId  TEXT NOT NULL REFERENCES lesson(id) ON DELETE CASCADE,
    itemType  TEXT NOT NULL CHECK (itemType IN (
                  'READ_CARD', 'TONE_DRILL', 'BLEND', 'LISTEN_PICK',
                  'FOLLOW_READ', 'TRACE', 'PICK_HANZI')), -- ItemType
    itemId    TEXT NOT NULL,
    "order"   INTEGER NOT NULL CHECK ("order" >= 0), -- LessonItem.order
    UNIQUE (lessonId, itemType, itemId)
);
CREATE INDEX IF NOT EXISTS idx_lesson_item_lesson_order ON lesson_item(lessonId, "order");
CREATE INDEX IF NOT EXISTS idx_lesson_item_item ON lesson_item(itemId);

-- 学习者掌握状态：按 itemId 主键，errorTags 以 JSON 字符串数组存储
CREATE TABLE IF NOT EXISTS learner_state (
    itemId          TEXT PRIMARY KEY,
    mastery         INTEGER NOT NULL DEFAULT 0 CHECK (mastery BETWEEN 0 AND 5),
    easeFactor      REAL NOT NULL DEFAULT 2.5 CHECK (easeFactor >= 1.3),
    intervalDays    INTEGER NOT NULL DEFAULT 0 CHECK (intervalDays >= 0),
    nextReviewAt    INTEGER NOT NULL DEFAULT 0,      -- epoch millis (LearnerState.nextReviewAt: Long)
    lastToneScore   REAL NOT NULL DEFAULT 0,         -- LearnerState.lastToneScore: Float
    lastPhoneScore  REAL NOT NULL DEFAULT 0,         -- LearnerState.lastPhoneScore: Float
    errorTagsJson   TEXT NOT NULL DEFAULT '[]',      -- LearnerState.errorTags: List<String>
    attemptCount    INTEGER NOT NULL DEFAULT 0 CHECK (attemptCount >= 0),
    avgLatencyMs    INTEGER NOT NULL DEFAULT 0 CHECK (avgLatencyMs >= 0)
);
CREATE INDEX IF NOT EXISTS idx_learner_state_next_review ON learner_state(nextReviewAt);
CREATE INDEX IF NOT EXISTS idx_learner_state_mastery ON learner_state(mastery);

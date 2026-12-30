package com.pinyinstar.data

import android.content.Context
import com.pinyinstar.core.Hanzi
import com.pinyinstar.core.ItemType
import com.pinyinstar.core.Lesson
import com.pinyinstar.core.LessonItem
import com.pinyinstar.core.Phoneme
import com.pinyinstar.core.PhonemeType
import com.pinyinstar.core.Syllable
import com.pinyinstar.core.Word
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets

/** 与 assets/cmn_index.json、pinyin_seed.json 的 audio_assets 对齐的音频元数据。 */
data class AudioAsset(
    val id: String,
    val relativePath: String,
    val durationMs: Int,
    val license: String,
    val text: String = "",
    val kind: String = ""
)

/**
 * 本地种子数据仓储：仅使用 Android 内置 org.json 解析 assets 下的 JSON 文件。
 * 懒加载 + 双重检查锁保证线程安全；所有返回值均为不可变快照。
 */
class PinyinRepository(context: Context) {

    private val appContext = context.applicationContext

    @Volatile
    private var cached: SeedData? = null

    private val loadLock = Any()

    /** 解析后的只读数据快照与索引。 */
    private class SeedData(
        val phonemes: List<Phoneme>,
        val syllables: List<Syllable>,
        val hanzi: List<Hanzi>,
        val words: List<Word>,
        val lessons: List<Lesson>,
        val lessonItems: List<LessonItem>,
        val audioAssets: List<AudioAsset>,
        val phonemeById: Map<String, Phoneme>,
        val syllableById: Map<String, Syllable>,
        val hanziById: Map<String, Hanzi>,
        val wordById: Map<String, Word>,
        val lessonById: Map<String, Lesson>,
        val audioById: Map<String, AudioAsset>,
        val groups: Map<String, List<Phoneme>>
    )

    /** 首次访问时解析 assets/pinyin_seed.json，之后直接返回缓存。 */
    private fun data(): SeedData {
        cached?.let { return it }
        return synchronized(loadLock) {
            cached ?: loadSeed().also { cached = it }
        }
    }

    fun phonemes(): List<Phoneme> = data().phonemes
    fun syllables(): List<Syllable> = data().syllables
    fun hanzi(): List<Hanzi> = data().hanzi
    fun words(): List<Word> = data().words
    fun lessons(): List<Lesson> = data().lessons
    fun lessonItems(): List<LessonItem> = data().lessonItems
    fun audioAssets(): List<AudioAsset> = data().audioAssets

    fun getPhoneme(id: String): Phoneme? = data().phonemeById[id]
    fun getSyllable(id: String): Syllable? = data().syllableById[id]
    fun getHanzi(id: String): Hanzi? = data().hanziById[id]
    fun getWord(id: String): Word? = data().wordById[id]
    fun getLesson(id: String): Lesson? = data().lessonById[id]
    fun getAudioAsset(id: String): AudioAsset? = data().audioById[id]

    /** 按易混组 id（如 grp_bp、grp_z_zh）返回该组全部音素。 */
    fun getConfusableGroup(groupId: String): List<Phoneme> =
        data().groups[groupId].orEmpty()

    /** 返回某关卡下的全部题目项，按 order 升序。 */
    fun lessonItemsFor(lessonId: String): List<LessonItem> =
        data().lessonItems.filter { it.lessonId == lessonId }.sortedBy { it.order }

    /** 读取 tone_templates.json 的四声 F0 归一化曲线（key 为 "1".."4"）。 */
    fun toneTemplates(): JSONObject = JSONObject(readAsset("tone_templates.json"))

    /** 读取 cmn_index.json 中某 audioId 的索引条目，不存在返回 null。 */
    fun cmnIndexEntry(audioId: String): JSONObject? {
        val index = JSONObject(readAsset("cmn_index.json"))
        return index.optJSONObject(audioId)
    }

    private fun readAsset(fileName: String): String {
        return try {
            appContext.assets.open(fileName).use { stream ->
                String(stream.readBytes(), StandardCharsets.UTF_8)
            }
        } catch (e: IOException) {
            throw IllegalStateException("无法读取 assets/$fileName", e)
        }
    }

    private fun loadSeed(): SeedData {
        val root = JSONObject(readAsset("pinyin_seed.json"))

        val audioAssets = parseArray(root, "audio_assets") { o ->
            AudioAsset(
                id = o.getString("id"),
                relativePath = o.getString("relativePath"),
                durationMs = o.getInt("durationMs"),
                license = o.optString("license", "CC BY-SA"),
                text = o.optString("text", ""),
                kind = o.optString("kind", "")
            )
        }
        val phonemes = parseArray(root, "phonemes") { o ->
            Phoneme(
                id = o.getString("id"),
                type = PhonemeType.valueOf(o.getString("type")),
                code = o.getString("code"),
                display = o.getString("display"),
                calloutHanzi = o.getString("calloutHanzi"),
                groupId = o.getString("groupId"),
                mouthAsset = o.getString("mouthAsset"),
                mnemonic = o.getString("mnemonic"),
                audioId = o.getString("audioId")
            )
        }
        val syllables = parseArray(root, "syllables") { o ->
            Syllable(
                id = o.getString("id"),
                plain = o.getString("plain"),
                toneMark = o.getString("toneMark"),
                tone = o.getInt("tone"),
                initialId = o.getString("initialId"),
                finalId = o.getString("finalId"),
                splitPattern = o.getInt("splitPattern"),
                isCommon = o.optBoolean("isCommon", true),
                exampleHanziId = o.getString("exampleHanziId"),
                audioId = o.getString("audioId")
            )
        }
        val hanzi = parseArray(root, "hanzi") { o ->
            Hanzi(
                id = o.getString("id"),
                char = o.getString("char"),
                syllableId = o.getString("syllableId"),
                level = o.getInt("level"),
                strokes = o.getInt("strokes"),
                strokeOrderJson = o.getString("strokeOrderJson"),
                imageAsset = o.getString("imageAsset")
            )
        }
        val words = parseArray(root, "words") { o ->
            Word(
                id = o.getString("id"),
                text = o.getString("text"),
                pinyinJson = o.getString("pinyinJson"),
                hanziIdsJson = o.getString("hanziIdsJson"),
                audioText = o.getString("audioText"),
                audioId = o.getString("audioId")
            )
        }
        val lessons = parseArray(root, "lessons") { o ->
            Lesson(
                id = o.getString("id"),
                unit = o.getInt("unit"),
                title = o.getString("title"),
                prerequisiteIds = o.getStringList("prerequisiteIds"),
                modes = o.getStringList("modes").map { ItemType.valueOf(it) },
                starThresholds = o.getIntList("starThresholds")
            )
        }
        val lessonItems = parseArray(root, "lesson_items") { o ->
            LessonItem(
                id = o.getString("id"),
                lessonId = o.getString("lessonId"),
                itemType = ItemType.valueOf(o.getString("itemType")),
                itemId = o.getString("itemId"),
                order = o.getInt("order")
            )
        }

        return SeedData(
            phonemes = phonemes,
            syllables = syllables,
            hanzi = hanzi,
            words = words,
            lessons = lessons,
            lessonItems = lessonItems,
            audioAssets = audioAssets,
            phonemeById = phonemes.associateBy { it.id },
            syllableById = syllables.associateBy { it.id },
            hanziById = hanzi.associateBy { it.id },
            wordById = words.associateBy { it.id },
            lessonById = lessons.associateBy { it.id },
            audioById = audioAssets.associateBy { it.id },
            groups = phonemes.groupBy { it.groupId }.mapValues { it.value.toList() }
        )
    }

    private inline fun <T> parseArray(root: JSONObject, key: String, transform: (JSONObject) -> T): List<T> {
        val arr = root.optJSONArray(key)
            ?: throw IllegalStateException("pinyin_seed.json 缺少数组字段: $key")
        val result = ArrayList<T>(arr.length())
        for (i in 0 until arr.length()) {
            result.add(transform(arr.getJSONObject(i)))
        }
        return result.toList()
    }

    private fun JSONObject.getStringList(key: String): List<String> {
        val arr = optJSONArray(key) ?: return emptyList()
        val result = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) result.add(arr.getString(i))
        return result.toList()
    }

    private fun JSONObject.getIntList(key: String): List<Int> {
        val arr = optJSONArray(key) ?: return emptyList()
        val result = ArrayList<Int>(arr.length())
        for (i in 0 until arr.length()) result.add(arr.getInt(i))
        return result.toList()
    }

}

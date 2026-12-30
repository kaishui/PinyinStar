package com.pinyinstar

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import com.pinyinstar.audio.AudioRouter
import com.pinyinstar.audio.CmnAudioPlayer
import com.pinyinstar.audio.KokoroTts
import com.pinyinstar.audio.ModelDownloader
import com.pinyinstar.core.LearnerState
import com.pinyinstar.data.PinyinRepository
import com.pinyinstar.engine.AdaptiveEngine
import com.pinyinstar.engine.JniLlmBackend
import com.pinyinstar.engine.LlmQuestionEnhancer
import com.pinyinstar.engine.NoopLlmBackend
import com.pinyinstar.engine.PinyinRules
import com.pinyinstar.engine.SM2Scheduler
import com.pinyinstar.judge.AsrJudge
import com.pinyinstar.judge.JudgePipeline
import com.pinyinstar.judge.StrokeDtw
import com.pinyinstar.judge.ToneScorer
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/** 设备内存分档：仅 HIGH（>=6GB）启用端侧 LLM，MID 保留 Kokoro，LOW 仅用真人音节包 + 系统 TTS。 */
enum class DeviceTier { LOW, MID, HIGH }

/**
 * 应用入口：首次启动必须先展示隐私同意，用户同意后才创建 [AppContainer]，
 * 从而初始化 ModelDownloader / AudioRouter 等联网与音频组件。
 */
class PinyinStarApp : Application() {

    @Volatile
    var container: AppContainer? = null
        private set

    override fun onCreate() {
        super.onCreate()
        // 已在此前同意过隐私说明的设备可直接初始化；首次启动保持 container == null
        if (LearnerStore.hasConsent(this)) {
            initialize()
        }
    }

    @Synchronized
    fun initialize(): AppContainer {
        container?.let { return it }
        val created = AppContainer(this)
        created.initializeAfterConsent()
        container = created
        return created
    }
}

/**
 * 全局单例容器：集中持有仓储、规则、音频、判题、自适应引擎、下载器与本地持久化存储。
 * 构造时只做轻量对象装配；联网配置与音频预热在 [initializeAfterConsent] 中执行。
 */
class AppContainer(context: Context) {

    val deviceTier: DeviceTier = detectDeviceTier(context)
    val enableOnDeviceLlm: Boolean = deviceTier == DeviceTier.HIGH

    val repository: PinyinRepository = PinyinRepository(context)
    val rules: PinyinRules = PinyinRules
    val learnerStore: LearnerStore = LearnerStore(context)
    val modelDownloader: ModelDownloader = ModelDownloader(context)

    val toneScorer: ToneScorer = try {
        ToneScorer.fromJson(readAsset(context, "tone_templates.json"))
    } catch (_: Exception) {
        ToneScorer()
    }
    val asrJudge: AsrJudge = AsrJudge(AsrJudge.defaultBackend(), rules, toneScorer)
    val strokeJudge: StrokeDtw = StrokeDtw()

    val cmnPlayer: CmnAudioPlayer = CmnAudioPlayer(context, repository)
    val kokoroTts: KokoroTts = KokoroTts(context)
    val audioRouter: AudioRouter = AudioRouter(context, repository, kokoroTts, cmnPlayer)

    val adaptiveEngine: AdaptiveEngine = AdaptiveEngine(
        repository,
        rules,
        SM2Scheduler(),
        if (enableOnDeviceLlm) {
            // 高端机启用 Qwen3-0.6B JNI 桥接；未编译 native 库时 LlmQuestionEnhancer 自动静默降级
            LlmQuestionEnhancer(JniLlmBackend())
        } else {
            LlmQuestionEnhancer(NoopLlmBackend())
        }
    )
    val judgePipeline: JudgePipeline = JudgePipeline

    /** 隐私同意后调用：加载下载清单，并按内存分档预热已下载的 Kokoro 模型。 */
    fun initializeAfterConsent() {
        modelDownloader.loadBundledConfig()
        val kokoroReady = modelDownloader.isDownloaded("kokoro_gpu") ||
            modelDownloader.isDownloaded("kokoro_cpu")
        if (deviceTier != DeviceTier.LOW && kokoroReady) {
            audioRouter.preloadModel()
        }
    }

    companion object {
        private fun detectDeviceTier(context: Context): DeviceTier {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val info = ActivityManager.MemoryInfo()
            manager?.getMemoryInfo(info)
            val totalMemGb = info.totalMem / (1024.0 * 1024.0 * 1024.0)
            return when {
                totalMemGb >= 6.0 -> DeviceTier.HIGH
                totalMemGb >= 4.0 -> DeviceTier.MID
                else -> DeviceTier.LOW
            }
        }

        private fun readAsset(context: Context, fileName: String): String =
            context.applicationContext.assets.open(fileName).use { stream ->
                String(stream.readBytes(), StandardCharsets.UTF_8)
            }
    }
}

/**
 * 本地学习状态持久化（SharedPreferences + org.json，不上传、不依赖外部数据库）。
 * 保存 learner_state（SM-2 掌握度 / 错音标签）、关卡最高分、语速音量与隐私同意标记。
 */
class LearnerStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadLearnerStates(): Map<String, LearnerState> {
        val raw = prefs.getString(KEY_STATES, "{}") ?: "{}"
        return try {
            val root = JSONObject(raw)
            val result = LinkedHashMap<String, LearnerState>(root.length())
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val o = root.optJSONObject(key) ?: continue
                result[key] = LearnerState(
                    itemId = o.optString("itemId", key),
                    mastery = o.optInt("mastery", 0),
                    easeFactor = o.optDouble("easeFactor", 2.5),
                    intervalDays = o.optInt("intervalDays", 0),
                    nextReviewAt = o.optLong("nextReviewAt", 0L),
                    lastToneScore = o.optDouble("lastToneScore", 0.0).toFloat(),
                    lastPhoneScore = o.optDouble("lastPhoneScore", 0.0).toFloat(),
                    errorTags = stringList(o.optJSONArray("errorTags")),
                    attemptCount = o.optInt("attemptCount", 0),
                    avgLatencyMs = o.optLong("avgLatencyMs", 0L)
                )
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun saveLearnerState(state: LearnerState) {
        val current = loadLearnerStates().toMutableMap()
        current[state.itemId] = state
        saveLearnerStates(current)
    }

    fun saveLearnerStates(states: Map<String, LearnerState>) {
        val root = JSONObject()
        for ((key, state) in states) {
            val o = JSONObject().apply {
                put("itemId", state.itemId)
                put("mastery", state.mastery)
                put("easeFactor", state.easeFactor)
                put("intervalDays", state.intervalDays)
                put("nextReviewAt", state.nextReviewAt)
                put("lastToneScore", state.lastToneScore.toDouble())
                put("lastPhoneScore", state.lastPhoneScore.toDouble())
                put("errorTags", JSONArray(state.errorTags))
                put("attemptCount", state.attemptCount)
                put("avgLatencyMs", state.avgLatencyMs)
            }
            root.put(key, o)
        }
        prefs.edit().putString(KEY_STATES, root.toString()).apply()
    }

    fun loadLessonBestScores(): Map<String, Int> {
        val raw = prefs.getString(KEY_LESSON_SCORES, "{}") ?: "{}"
        return try {
            val root = JSONObject(raw)
            val result = HashMap<String, Int>(root.length())
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                result[key] = root.optInt(key, 0)
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun saveLessonBestScores(scores: Map<String, Int>) {
        val root = JSONObject()
        for ((lessonId, score) in scores) root.put(lessonId, score)
        prefs.edit().putString(KEY_LESSON_SCORES, root.toString()).apply()
    }

    fun loadVolume(): Float = prefs.getFloat(KEY_VOLUME, 1f).coerceIn(0f, 1f)
    fun saveVolume(value: Float) {
        prefs.edit().putFloat(KEY_VOLUME, value.coerceIn(0f, 1f)).apply()
    }

    fun loadSpeed(): Float = prefs.getFloat(KEY_SPEED, 1f).coerceIn(0.5f, 2f)
    fun saveSpeed(value: Float) {
        prefs.edit().putFloat(KEY_SPEED, value.coerceIn(0.5f, 2f)).apply()
    }

    fun isDailyChallengeDone(): Boolean = prefs.getBoolean(KEY_DAILY_DONE, false)
    fun setDailyChallengeDone(done: Boolean) {
        prefs.edit().putBoolean(KEY_DAILY_DONE, done).apply()
    }

    fun isPrivacyAccepted(): Boolean = prefs.getBoolean(KEY_CONSENT, false)
    fun setPrivacyAccepted(accepted: Boolean) {
        prefs.edit().putBoolean(KEY_CONSENT, accepted).apply()
    }

    /** 仅清除学习进度，保留隐私同意与音量/语速设置。 */
    fun clearProgress() {
        prefs.edit()
            .remove(KEY_STATES)
            .remove(KEY_LESSON_SCORES)
            .remove(KEY_DAILY_DONE)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "pinyinstar_learner_prefs"
        private const val KEY_STATES = "learner_states"
        private const val KEY_LESSON_SCORES = "lesson_best_scores"
        private const val KEY_VOLUME = "audio_volume"
        private const val KEY_SPEED = "audio_speed"
        private const val KEY_DAILY_DONE = "daily_challenge_done"
        private const val KEY_CONSENT = "privacy_consent_accepted"

        fun hasConsent(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_CONSENT, false)

        private fun stringList(array: JSONArray?): List<String> {
            if (array == null) return emptyList()
            val result = ArrayList<String>(array.length())
            for (i in 0 until array.length()) result.add(array.optString(i))
            return result
        }
    }
}

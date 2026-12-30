package com.pinyinstar.audio

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * MediaPipe Text-to-Speech Task（Kokoro-82M）离线合成封装。
 *
 * 模型：单文件 `kokoro_int8_gpu_fp16.litertlm`（约 295MB，Apache-2.0，54 音色，中文音色 zf_xiaoxiao）。
 * 优先以 Delegate.GPU 加载；GPU 不可用或初始化失败时自动降级到
 * `kokoro_int8_fp16.litertlm` + Delegate.CPU。模型缺失或 MediaPipe AAR 缺失时优雅返回 null / false，
 * 不向调用方抛出异常。
 *
 * 依赖隔离：本文件不直接 import 任何 com.google.mediapipe.* 类型，改为反射探测与调用，
 * 因此在未引入 `com.google.mediapipe:tasks-audio` AAR 时依然可以独立编译；
 * 运行时若探测到该 AAR，则通过 [MediaPipeKokoroEngine] 正常调用 MediaPipe Task，
 * 否则使用 [FallbackKokoroTts] 空实现。
 */
class KokoroTts(private val context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pinyinstar-kokoro").apply { isDaemon = true }
    }
    private val stateLock = Any()
    private val cacheLock = Any()
    private val cache = LruCache<String, ByteArray>(MAX_CACHE_BYTES)

    @Volatile
    private var engine: KokoroEngine? = null
    @Volatile
    private var activeTrack: AudioTrack? = null
    @Volatile
    private var activeModelName: String? = null
    @Volatile
    private var activeDelegate: String? = null

    /** 内部合成后端契约：真实 MediaPipe 引擎与无依赖空实现均实现它。 */
    internal interface KokoroEngine {
        fun initialize(modelPath: String, delegateName: String, voiceId: String, cacheDir: String): Boolean
        fun synthesize(text: String, voiceId: String): FloatArray?
        fun cancel()
        fun close()
    }

    /** 无 MediaPipe AAR / 无模型文件时的空实现，保证所有调用安全降级。 */
    class FallbackKokoroTts : KokoroEngine {
        override fun initialize(modelPath: String, delegateName: String, voiceId: String, cacheDir: String): Boolean = false
        override fun synthesize(text: String, voiceId: String): FloatArray? = null
        override fun cancel() = Unit
        override fun close() = Unit
    }

    /** 通过反射调用 com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech。 */
    internal class MediaPipeKokoroEngine : KokoroEngine {
        private var tts: Any? = null
        private var synthesizeWithOptions: java.lang.reflect.Method? = null
        private var synthesizePlain: java.lang.reflect.Method? = null
        private var cancelMethod: java.lang.reflect.Method? = null

        override fun initialize(modelPath: String, delegateName: String, voiceId: String, cacheDir: String): Boolean {
            return try {
                val baseOptionsClass = Class.forName("com.google.mediapipe.tasks.core.BaseOptions")
                val delegateClass = Class.forName("com.google.mediapipe.tasks.core.Delegate")
                @Suppress("UNCHECKED_CAST")
                val delegate = java.lang.Enum.valueOf(
                    delegateClass as Class<out Enum<*>>,
                    delegateName.uppercase()
                )
                val builder = baseOptionsClass.getMethod("builder").invoke(null)
                    ?: return false
                builder.javaClass.getMethod("setModelAssetPath", String::class.java)
                    .invoke(builder, modelPath)
                builder.javaClass.getMethod("setDelegate", delegateClass)
                    .invoke(builder, delegate)
                val baseOptions = builder.javaClass.getMethod("build").invoke(builder) ?: return false

                val optionsClass = Class.forName("com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions")
                val options = buildOptions(optionsClass, baseOptions, voiceId, cacheDir) ?: return false

                val ttsClass = Class.forName("com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech")
                val instance = ttsClass.getMethod("create", optionsClass).invoke(null, options)
                    ?: return false
                tts = instance
                synthesizePlain = safeMethod(ttsClass, "synthesize", String::class.java)
                synthesizeWithOptions = findSynthesizeWithVoice(ttsClass)
                cancelMethod = safeMethod(ttsClass, "cancel")
                true
            } catch (_: Throwable) {
                close()
                false
            }
        }

        override fun synthesize(text: String, voiceId: String): FloatArray? {
            val instance = tts ?: return null
            return try {
                val result = synthesizeWithOptions?.let { method ->
                    val soClass = method.parameterTypes[1]
                    val so = buildSynthesisOptions(soClass, voiceId)
                    if (so != null) method.invoke(instance, text, so) else null
                } ?: synthesizePlain?.invoke(instance, text) ?: return null

                val samples = extractSamples(result) ?: return null
                val sampleRate = extractSampleRate(result)
                if (sampleRate > 0 && sampleRate != SAMPLE_RATE) resample(samples, sampleRate, SAMPLE_RATE)
                else samples
            } catch (_: Throwable) {
                null
            }
        }

        override fun cancel() {
            try {
                cancelMethod?.invoke(tts)
            } catch (_: Throwable) {
                // 忽略取消异常
            }
        }

        override fun close() {
            val instance = tts
            tts = null
            synthesizePlain = null
            synthesizeWithOptions = null
            cancelMethod = null
            if (instance != null) {
                try {
                    instance.javaClass.getMethod("close").invoke(instance)
                } catch (_: Throwable) {
                    // 忽略释放异常
                }
            }
        }

        private fun buildOptions(
            optionsClass: Class<*>,
            baseOptions: Any,
            voiceId: String,
            cacheDir: String
        ): Any? {
            val fullCtor = try {
                optionsClass.getConstructor(
                    baseOptions.javaClass,
                    String::class.java,
                    String::class.java,
                    Float::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    String::class.java
                )
            } catch (_: NoSuchMethodException) {
                null
            }
            if (fullCtor != null) {
                return fullCtor.newInstance(baseOptions, voiceId, null, 1.0f, 64, cacheDir)
            }
            val shortCtor = try {
                optionsClass.getConstructor(baseOptions.javaClass, String::class.java)
            } catch (_: NoSuchMethodException) {
                null
            }
            if (shortCtor != null) return shortCtor.newInstance(baseOptions, voiceId)
            return optionsClass.getConstructor(baseOptions.javaClass).newInstance(baseOptions)
        }

        private fun findSynthesizeWithVoice(ttsClass: Class<*>): java.lang.reflect.Method? {
            return try {
                val soClass = Class.forName("com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions")
                safeMethod(ttsClass, "synthesize", String::class.java, soClass)
            } catch (_: Throwable) {
                null
            }
        }

        private fun buildSynthesisOptions(soClass: Class<*>, voiceId: String): Any? {
            return try {
                soClass.getConstructor(String::class.java, String::class.java)
                    .newInstance(voiceId, null)
            } catch (_: NoSuchMethodException) {
                try {
                    soClass.getConstructor(String::class.java).newInstance(voiceId)
                } catch (_: Throwable) {
                    null
                }
            } catch (_: Throwable) {
                null
            }
        }

        private fun extractSamples(result: Any): FloatArray? {
            val method = safeMethod(result.javaClass, "getSamples") ?: return null
            return when (val value = method.invoke(result)) {
                is FloatArray -> value
                is java.nio.FloatBuffer -> FloatArray(value.remaining()).also { value.get(it) }
                is Array<*> -> FloatArray(value.size) { (value[it] as? Number)?.toFloat() ?: 0f }
                else -> null
            }
        }

        private fun extractSampleRate(result: Any): Int {
            val method = safeMethod(result.javaClass, "getSampleRateHz")
                ?: safeMethod(result.javaClass, "sampleRateHz")
                ?: return SAMPLE_RATE
            return (method.invoke(result) as? Number)?.toInt() ?: SAMPLE_RATE
        }
    }

    companion object {
        const val DEFAULT_VOICE = "zf_xiaoxiao"
        const val SAMPLE_RATE = 24000
        const val MODEL_GPU = "kokoro_int8_gpu_fp16.litertlm"
        const val MODEL_CPU = "kokoro_int8_fp16.litertlm"
        const val MODEL_LICENSE = "Apache-2.0"
        private const val MAX_CACHE_BYTES = 8 * 1024 * 1024
        private const val MEDIAPIPE_TTS_CLASS = "com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech"

        internal fun safeMethod(clazz: Class<*>, name: String, vararg params: Class<*>): java.lang.reflect.Method? {
            return try {
                clazz.getMethod(name, *params)
            } catch (_: NoSuchMethodException) {
                null
            } catch (_: Throwable) {
                null
            }
        }

        internal fun resample(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
            if (fromRate == toRate || input.isEmpty()) return input
            val ratio = fromRate.toDouble() / toRate.toDouble()
            val outSize = max(1, (input.size / ratio).roundToInt())
            return FloatArray(outSize) { i ->
                val pos = i * ratio
                val left = pos.toInt().coerceIn(0, input.size - 1)
                val right = (left + 1).coerceIn(0, input.size - 1)
                val frac = (pos - left).toFloat()
                input[left] * (1f - frac) + input[right] * frac
            }
        }
    }

    /** 是否已成功加载 Kokoro 模型（不会触发阻塞式加载）。 */
    fun isReady(): Boolean = engine != null

    fun activeDelegate(): String? = activeDelegate
    fun activeModel(): String? = activeModelName

    /** 在后台线程预热模型，可在 Wi-Fi 下载完成后调用；主线程调用不会阻塞。 */
    fun preload() {
        ioExecutor.execute { ensureLoaded() }
    }

    /**
     * 合成短文本，返回 24kHz 单声道 PCM float32（小端字节序 ByteArray）。
     * 模型缺失或合成失败时返回 null。带 LruCache 结果缓存。
     * 注意：合成是阻塞操作，请尽量从后台线程调用或使用 [synthesizeAsync]。
     */
    fun synthesize(text: String, voiceId: String = DEFAULT_VOICE): ByteArray? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val key = "$voiceId|$clean"
        synchronized(cacheLock) {
            cache.get(key)?.let { return it }
        }
        if (!ensureLoaded()) return null
        val active = engine ?: return null
        return try {
            val samples = active.synthesize(clean, voiceId) ?: return null
            if (samples.isEmpty()) return null
            val bytes = floatArrayToLittleEndianBytes(samples)
            synchronized(cacheLock) { cache.put(key, bytes) }
            bytes
        } catch (_: Throwable) {
            null
        }
    }

    /** 异步合成，回调切回主线程，适合 UI 线程直接调用。 */
    fun synthesizeAsync(text: String, voiceId: String = DEFAULT_VOICE, callback: (ByteArray?) -> Unit) {
        ioExecutor.execute {
            val result = synthesize(text, voiceId)
            mainHandler.post { callback(result) }
        }
    }

    /** 合成并返回 16-bit PCM（便于 AudioTrack / ToneScorer 使用）。 */
    fun synthesizePcm16(text: String, voiceId: String = DEFAULT_VOICE): ShortArray? {
        val bytes = synthesize(text, voiceId) ?: return null
        return float32BytesToPcm16(bytes)
    }

    /**
     * 离线合成并通过 AudioTrack 播放。失败返回 false（调用方可回退系统 TTS）。
     * 应在后台线程调用，或改用 [speakAsync]。
     */
    fun speak(text: String, voiceId: String = DEFAULT_VOICE): Boolean {
        val pcm = try {
            synthesizePcm16(text, voiceId)
        } catch (_: Throwable) {
            null
        }
        if (pcm == null || pcm.isEmpty()) return false
        return playPcm16(pcm)
    }

    /** 异步离线合成并播放，结果回调到主线程。 */
    fun speakAsync(text: String, voiceId: String = DEFAULT_VOICE, callback: ((Boolean) -> Unit)? = null) {
        ioExecutor.execute {
            val ok = speak(text, voiceId)
            if (callback != null) mainHandler.post { callback(ok) }
        }
    }

    /** 停止当前播放并取消进行中的合成。 */
    fun stop() {
        engine?.cancel()
        stopTrack()
    }

    /** 释放引擎、缓存与后台线程。 */
    fun release() {
        stop()
        synchronized(stateLock) {
            try {
                engine?.close()
            } catch (_: Throwable) {
                // 忽略释放异常
            }
            engine = null
            activeModelName = null
            activeDelegate = null
        }
        synchronized(cacheLock) { cache.evictAll() }
        ioExecutor.shutdownNow()
    }

    // ---------- 内部实现 ----------

    /**
     * [MEDIAPIPE-INTEGRATION] 真实 MediaPipe 依赖接入点：
     * 引入 `implementation("com.google.mediapipe:tasks-audio:<version>")` 后，
     * 可将下面这一行替换为直接构造 `MediaPipeKokoroEngine()`（或改由静态类型调用 TextToSpeech.create）。
     * 反射探测保证未接入 AAR 时本文件仍可编译且运行期安全降级到 FallbackKokoroTts。
     */
    private fun createEngine(): KokoroEngine {
        val available = try {
            Class.forName(MEDIAPIPE_TTS_CLASS, false, javaClass.classLoader) != null
        } catch (_: Throwable) {
            false
        }
        return if (available) MediaPipeKokoroEngine() else FallbackKokoroTts()
    }

    /** 双重检查加载：GPU 版优先，失败自动降级 CPU 版。 */
    private fun ensureLoaded(): Boolean {
        if (engine != null) return true
        return synchronized(stateLock) {
            engine?.let { return@synchronized true }
            val candidates = listOf(
                MODEL_GPU to "GPU",
                MODEL_CPU to "CPU"
            )
            for ((fileName, delegate) in candidates) {
                val modelFile = findModelFile(fileName) ?: continue
                val candidate = createEngine()
                val ok = try {
                    candidate.initialize(
                        modelFile.absolutePath,
                        delegate,
                        DEFAULT_VOICE,
                        File(appContext.cacheDir, "kokoro_tts_cache").apply { mkdirs() }.absolutePath
                    )
                } catch (_: Throwable) {
                    false
                }
                if (ok) {
                    engine = candidate
                    activeModelName = fileName
                    activeDelegate = delegate
                    return@synchronized true
                }
                try {
                    candidate.close()
                } catch (_: Throwable) {
                    // 忽略
                }
            }
            false
        }
    }

    private fun findModelFile(fileName: String): File? {
        return try {
            val base = appContext.filesDir ?: return null
            listOf(
                File(base, "models/$fileName"),
                File(base, fileName),
                File(base, "audio/$fileName")
            ).firstOrNull { it.isFile && it.length() > 1024L }
        } catch (_: Throwable) {
            null
        }
    }

    private fun stopTrack() {
        val track = activeTrack
        activeTrack = null
        if (track != null) {
            try {
                if (track.state == AudioTrack.STATE_INITIALIZED) track.stop()
            } catch (_: Exception) {
                // 忽略
            }
            try {
                track.release()
            } catch (_: Exception) {
                // 忽略
            }
        }
    }

    private fun playPcm16(pcm: ShortArray): Boolean {
        stopTrack()
        return try {
            val minBuffer = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) return false
            val track = AudioTrack(
                AudioManager.STREAM_MUSIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBuffer, pcm.size * 2),
                AudioTrack.MODE_STREAM
            )
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                return false
            }
            activeTrack = track
            track.play()
            var offset = 0
            while (offset < pcm.size) {
                val written = track.write(pcm, offset, pcm.size - offset)
                if (written <= 0) return false
                offset += written
            }
            true
        } catch (_: Throwable) {
            stopTrack()
            false
        }
    }

    private fun floatArrayToLittleEndianBytes(samples: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) buffer.putFloat(s.coerceIn(-1f, 1f))
        return buffer.array()
    }

    private fun float32BytesToPcm16(bytes: ByteArray): ShortArray {
        val floatCount = bytes.size / 4
        val buffer = ByteBuffer.wrap(bytes, 0, floatCount * 4).order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(floatCount) { i ->
            (buffer.float * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }
}

package com.pinyinstar.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.pinyinstar.core.AudioPlayerPort
import com.pinyinstar.data.PinyinRepository
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * PinyinStar 全离线音频路由（[AudioPlayerPort] 实现）。
 *
 * 链路优先级：
 *   playAudio(audioId, speed)
 *     1) audio-cmn 真人音节包（assets/audio/cmn 或 filesDir/audio/cmn，支持 0.5x/1x/2x）
 *     2) 失败回退 KokoroTts 离线合成该 audioId 对应的代理汉字/拼音
 *     3) 再失败回退 Android 系统中文 TextToSpeech
 *   speakText(text, voiceId)
 *     1) KokoroTts 离线合成播放
 *     2) 失败回退 Android 系统中文 TextToSpeech
 *
 * 主线程安全：所有公开方法可从任意线程调用；播放决策串行化在单线程执行器上，
 * 音频状态由 token 单调递增保护，任何新的播放/停止都会令旧回调失效，避免多段叠播；
 * 音频焦点按 AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK 申请并在停止/播完/焦点丢失时释放。
 */
class AudioRouter(
    context: Context,
    repository: PinyinRepository? = null,
    private val kokoro: KokoroTts = KokoroTts(context),
    private val cmnPlayer: CmnAudioPlayer = CmnAudioPlayer(context, repository ?: PinyinRepository(context))
) : AudioPlayerPort {

    private val appContext = context.applicationContext
    private val repo: PinyinRepository = repository ?: PinyinRepository(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val workExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pinyinstar-audio-router").apply { isDaemon = true }
    }
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val playbackToken = AtomicInteger(0)

    @Volatile
    private var focusGranted = false
    @Volatile
    private var systemTts: TextToSpeech? = null
    @Volatile
    private var released = false

    private var focusRequest: AudioFocusRequest? = null
    private val focusLock = Any()
    private val ttsLock = Any()
    private var pendingSystemSpeech: String? = null

    /** 当音频焦点被其他应用永久夺走或暂时打断时，立即停止本地播放，避免叠播。 */
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                playbackToken.incrementAndGet()
                stopPlaybackOnly()
                if (change == AudioManager.AUDIOFOCUS_LOSS) abandonFocus()
            }
            else -> Unit // AUDIOFOCUS_GAIN: 不自动续播，由用户重新触发
        }
    }

    /** 预热 Kokoro 模型（后台执行，主线程无阻塞）。 */
    fun preloadModel() {
        if (!released) kokoro.preload()
    }

    override fun playAudio(audioId: String, speed: Float) {
        if (released || audioId.isBlank()) return
        val token = playbackToken.incrementAndGet()
        workExecutor.execute {
            if (token != playbackToken.get() || released) return@execute
            stopPlaybackOnly()
            if (!acquireFocus()) return@execute
            val clamped = speed.coerceIn(0.5f, 2.0f)
            cmnPlayer.play(audioId, clamped) { success ->
                if (token != playbackToken.get() || released) return@play
                if (success) {
                    // 整段真人音节播放完毕，释放焦点以便下次请求。
                    abandonFocus()
                } else {
                    val fallbackText = fallbackTextFor(audioId)
                    workExecutor.execute {
                        if (token != playbackToken.get() || released) return@execute
                        if (!acquireFocus()) return@execute
                        if (!kokoro.speak(fallbackText, KokoroTts.DEFAULT_VOICE)) {
                            speakWithSystemTts(fallbackText, token)
                        }
                    }
                }
            }
        }
    }

    override fun speakText(text: String, voiceId: String) {
        if (released || text.isBlank()) return
        val token = playbackToken.incrementAndGet()
        workExecutor.execute {
            if (token != playbackToken.get() || released) return@execute
            stopPlaybackOnly()
            if (!acquireFocus()) return@execute
            val ok = try {
                kokoro.speak(text.trim(), voiceId.ifBlank { KokoroTts.DEFAULT_VOICE })
            } catch (_: Throwable) {
                false
            }
            if (token != playbackToken.get() || released) return@execute
            if (!ok) speakWithSystemTts(text.trim(), token)
        }
    }

    /** 立即停止所有播放并释放音频焦点；可从主线程安全调用。 */
    override fun stop() {
        playbackToken.incrementAndGet()
        stopPlaybackOnly()
        abandonFocus()
    }

    /** 是否具备离线音频能力：Kokoro 模型已加载，或 audio-cmn 音节包可用。 */
    override fun isModelReady(): Boolean {
        if (released) return false
        return kokoro.isReady() || cmnPlayer.hasAnyAsset()
    }

    /** 释放全部音频资源；release 后本实例不可继续使用。 */
    fun release() {
        if (released) return
        released = true
        stop()
        kokoro.release()
        cmnPlayer.release()
        workExecutor.shutdownNow()
        synchronized(ttsLock) {
            pendingSystemSpeech = null
            val tts = systemTts
            systemTts = null
            try {
                tts?.shutdown()
            } catch (_: Exception) {
                // 忽略释放异常
            }
        }
    }

    // ---------- 内部实现 ----------

    private fun stopPlaybackOnly() {
        try {
            cmnPlayer.stop()
        } catch (_: Exception) {
            // 忽略
        }
        try {
            kokoro.stop()
        } catch (_: Throwable) {
            // 忽略
        }
        synchronized(ttsLock) {
            pendingSystemSpeech = null
            try {
                systemTts?.stop()
            } catch (_: Exception) {
                // 忽略
            }
        }
    }

    /** 按 audioId 找出可用于 TTS 回退的中文文本（代理字 / 词 / 拼音）。 */
    private fun fallbackTextFor(audioId: String): String {
        val asset = try {
            repo.getAudioAsset(audioId)
        } catch (_: Exception) {
            null
        }
        if (asset != null && asset.text.isNotBlank()) return asset.text
        val entry = try {
            repo.cmnIndexEntry(audioId)
        } catch (_: Exception) {
            null
        }
        return entry?.optString("text", "")?.takeIf { it.isNotBlank() }
            ?: audioId.substringAfterLast('_').removeSuffix("1").removeSuffix("2").removeSuffix("3").removeSuffix("4")
    }

    private fun acquireFocus(): Boolean {
        val am = audioManager ?: return false
        return synchronized(focusLock) {
            if (focusGranted) return@synchronized true
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setAcceptsDelayedFocusGain(false)
                        .setOnAudioFocusChangeListener(focusListener)
                        .build()
                    focusRequest = request
                    focusGranted = am.requestAudioFocus(request) ==
                        AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                } else {
                    @Suppress("DEPRECATION")
                    focusGranted = am.requestAudioFocus(
                        focusListener,
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                    ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                }
            } catch (_: Exception) {
                focusGranted = false
            }
            focusGranted
        }
    }

    private fun abandonFocus() {
        val am = audioManager ?: return
        synchronized(focusLock) {
            if (!focusGranted) return@synchronized
            focusGranted = false
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    focusRequest?.let { am.abandonAudioFocusRequest(it) }
                    focusRequest = null
                } else {
                    @Suppress("DEPRECATION")
                    am.abandonAudioFocus(focusListener)
                }
            } catch (_: Exception) {
                // 忽略
            }
        }
    }

    /** 系统中文 TTS 兜底：初始化完成后再朗读，播完自动释放音频焦点。 */
    private fun speakWithSystemTts(text: String, token: Int) {
        if (text.isBlank()) {
            abandonFocus()
            return
        }
        val utteranceId = "pinyinstar-$token"
        try {
            val tts = synchronized(ttsLock) {
                systemTts ?: TextToSpeech(appContext, TextToSpeech.OnInitListener { status ->
                    if (status != TextToSpeech.SUCCESS) {
                        abandonFocus()
                        return@OnInitListener
                    }
                    val engine = systemTts ?: return@OnInitListener
                    try {
                        engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
                    } catch (_: Exception) {
                        try {
                            engine.setLanguage(Locale.CHINESE)
                        } catch (_: Exception) {
                            // 设备无中文语音包时放弃朗读
                            abandonFocus()
                            return@OnInitListener
                        }
                    }
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit
                        override fun onDone(utteranceId: String?) {
                            if (token == playbackToken.get()) abandonFocus()
                        }
                        override fun onError(utteranceId: String?) {
                            if (token == playbackToken.get()) abandonFocus()
                        }
                    })
                    synchronized(ttsLock) {
                        pendingSystemSpeech?.let { queued ->
                            pendingSystemSpeech = null
                            engine.speak(queued, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                        }
                    }
                }).also { systemTts = it }
            }
            // 首次创建时引擎初始化是异步的：先登记待播文本，OnInitListener 会补播。
            synchronized(ttsLock) { pendingSystemSpeech = text }
            val result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (result == TextToSpeech.SUCCESS) {
                synchronized(ttsLock) { pendingSystemSpeech = null }
            }
            if (result != TextToSpeech.SUCCESS) {
                // 初始化失败时 OnInitListener 不会回调；兜底释放焦点，避免长期占用。
                mainHandler.postDelayed({
                    if (token == playbackToken.get()) {
                        val pending = synchronized(ttsLock) {
                            val p = pendingSystemSpeech
                            pendingSystemSpeech = null
                            p
                        }
                        if (pending != null && !tts.isSpeaking) abandonFocus()
                    }
                }, 1500L)
            }
        } catch (_: Exception) {
            abandonFocus()
        }
    }
}

package com.pinyinstar.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.pinyinstar.data.PinyinRepository
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.sqrt

/**
 * audio-cmn 真人普通话音节包播放器 + 16kHz 单声道录音/VAD 裁剪器。
 *
 * 资源来源优先级：
 *   1. filesDir/audio/cmn/<file>（ModelDownloader 按需下载的增量包，覆盖内置资源）
 *   2. assets/audio/cmn/<file>（APK 内置音节；若被 aapt 压缩则首次播放时按需解压到 cacheDir）
 *
 * 所有 MediaPlayer 操作均序列化在持有 Looper 的专用音频线程上（Android MediaPlayer 异步回调要求），
 * 对外回调统一切回主线程；stop() 同步等待音频线程释放完毕，保证不会多段叠播。
 */
class CmnAudioPlayer(
    context: Context,
    private val repository: PinyinRepository? = null
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioThread = HandlerThread("pinyinstar-cmn-player").apply { start() }
    private val audioHandler = Handler(audioThread.looper)

    @Volatile
    private var mediaPlayer: MediaPlayer? = null

    private var fallbackIndex: JSONObject? = null
    private var cachedAssetNames: Set<String>? = null

    /** 播放结束回调：success=true 表示整段正常播完，false 表示文件缺失或解码/播放失败（应由上层回退 TTS）。 */
    fun interface PlaybackCallback {
        fun onFinished(success: Boolean)
    }

    /** cmn_index.json 中登记的 audioId 总数。 */
    fun audioIdCount(): Int = cmnIndex().length()

    /** 是否存在给定 audioId 的本地（filesDir 或 assets）音频文件。 */
    fun isAvailable(audioId: String): Boolean {
        val rel = relativePath(audioId) ?: return false
        val downloaded = downloadedFile(rel)
        if (downloaded.isFile && downloaded.length() > 0L) return true
        return assetNames().contains(rel.substringAfterLast('/'))
    }

    /** 是否存在任意可用的真人音节资源。 */
    fun hasAnyAsset(): Boolean {
        val dir = File(appContext.filesDir, "audio/cmn")
        if (dir.isDirectory && dir.listFiles()?.any { it.isFile && it.length() > 0L } == true) {
            return true
        }
        return assetNames().isNotEmpty()
    }

    /** 返回 audioId 对应的本地绝对路径（若来自 assets 会按需解压到 cacheDir）；不存在返回 null。 */
    fun resolveLocalFile(audioId: String): File? {
        val rel = relativePath(audioId) ?: return null
        val downloaded = downloadedFile(rel)
        if (downloaded.isFile && downloaded.length() > 0L) return downloaded
        if (!assetNames().contains(rel.substringAfterLast('/'))) return null
        return synchronized(this) {
            val cached = File(appContext.cacheDir, "audio/cmn/${rel.substringAfterLast('/')}")
            if (cached.isFile && cached.length() > 0L) {
                cached
            } else {
                try {
                    cached.parentFile?.mkdirs()
                    appContext.assets.open(rel).use { input ->
                        FileOutputStream(cached).use { output -> input.copyTo(output) }
                    }
                    cached
                } catch (_: IOException) {
                    null
                }
            }
        }
    }

    /**
     * 播放一个 audioId，speed 限定在 [0.5, 2.0]。
     * 可在任意线程调用；回调始终在主线程执行。
     */
    fun play(audioId: String, speed: Float = 1.0f, callback: PlaybackCallback? = null) {
        val clampedSpeed = speed.coerceIn(0.5f, 2.0f)
        audioHandler.post {
            releasePlayerLocked()
            val file = try {
                resolveLocalFile(audioId)
            } catch (_: Exception) {
                null
            }
            if (file == null || !file.isFile) {
                callback?.dispatch(false)
                return@post
            }
            val mp = MediaPlayer()
            mediaPlayer = mp
            try {
                mp.setDataSource(file.absolutePath)
                mp.setOnPreparedListener { player ->
                    applySpeed(player, clampedSpeed)
                    try {
                        player.start()
                    } catch (_: Exception) {
                        releasePlayerLocked()
                        callback?.dispatch(false)
                    }
                }
                mp.setOnCompletionListener {
                    releasePlayerLocked()
                    callback?.dispatch(true)
                }
                mp.setOnErrorListener { _, _, _ ->
                    releasePlayerLocked()
                    callback?.dispatch(false)
                    true
                }
                mp.prepareAsync()
            } catch (_: Exception) {
                releasePlayerLocked()
                callback?.dispatch(false)
            }
        }
    }

    /** 立即停止当前播放并释放 MediaPlayer；可从主线程同步调用。 */
    fun stop() {
        val latch = CountDownLatch(1)
        audioHandler.post {
            try {
                releasePlayerLocked()
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(1, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /** 释放音频线程与播放器；release 后不可再使用本实例。 */
    fun release() {
        stop()
        audioThread.quitSafely()
    }

    /**
     * 录制 16kHz 单声道 16-bit PCM 并做简单能量 VAD 端点裁剪，供 Agent D 的声调/声韵判题使用。
     *
     * 应在后台线程调用（录音为阻塞操作）；RECORD_AUDIO 权限由上层申请，
     * 未授权或无可用录音硬件时返回空 ShortArray，绝不抛出异常。
     *
     * @param durationMs 最大录音时长（自动裁剪到 300..10000ms）
     * @param onLevel 每 20ms 帧回调归一化音量（0..1），用于 UI 声波/音量提示；可为空
     * @return 裁剪掉首尾静音后的 16kHz PCM 样本；未检测到有效语音时返回空数组
     */
    fun recordPcm(durationMs: Int = 2500, onLevel: ((Float) -> Unit)? = null): ShortArray {
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            appContext.checkCallingOrSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        }
        if (!granted) return ShortArray(0)

        val sampleRate = 16000
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat.ENCODING_PCM_16BIT
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        if (minBuffer <= 0) return ShortArray(0)

        val frameSamples = 320 // 20ms @ 16kHz
        val buffer = ShortArray(max(frameSamples, minBuffer / 2).coerceAtMost(4096))
        val totalSamples = sampleRate * durationMs.coerceIn(300, 10000) / 1000
        val collected = ArrayList<Short>(totalSamples)
        val deadline = SystemClock.elapsedRealtime() + durationMs.coerceIn(300, 10000).toLong()

        var recorder: AudioRecord? = null
        try {
            recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                channelConfig,
                audioFormat,
                minBuffer * 2
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) return ShortArray(0)
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) return ShortArray(0)

            var carry = ShortArray(frameSamples)
            var carryCount = 0
            while (collected.size < totalSamples && SystemClock.elapsedRealtime() < deadline) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read <= 0) {
                    if (read < 0) break
                    continue
                }
                var offset = 0
                // 把任意长度的 read 块拆成 20ms 帧，逐帧上报能量。
                while (offset < read) {
                    val need = frameSamples - carryCount
                    val take = minOf(need, read - offset)
                    System.arraycopy(buffer, offset, carry, carryCount, take)
                    carryCount += take
                    offset += take
                    if (carryCount == frameSamples) {
                        val rms = frameRms(carry)
                        onLevel?.invoke((rms / 12000f).coerceIn(0f, 1f))
                        for (s in carry) collected.add(s)
                        carryCount = 0
                    }
                }
            }
            if (carryCount > 0) {
                for (i in 0 until carryCount) collected.add(carry[i])
            }
        } catch (_: Exception) {
            return ShortArray(0)
        } finally {
            try {
                if (recorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop()
                }
            } catch (_: Exception) {
                // 忽略释放阶段异常
            }
            try {
                recorder?.release()
            } catch (_: Exception) {
                // 忽略释放阶段异常
            }
        }
        return trimSilence(collected, frameSamples)
    }

    // ---------- 内部实现 ----------

    private fun PlaybackCallback.dispatch(success: Boolean) {
        mainHandler.post { onFinished(success) }
    }

    private fun releasePlayerLocked() {
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            try {
                if (mp.isPlaying) mp.stop()
            } catch (_: Exception) {
                // 忽略状态异常
            }
            try {
                mp.reset()
            } catch (_: Exception) {
                // 忽略状态异常
            }
            try {
                mp.release()
            } catch (_: Exception) {
                // 忽略释放异常
            }
        }
    }

    private fun applySpeed(player: MediaPlayer, speed: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            val params = player.playbackParams
                ?: android.media.PlaybackParams().setSpeed(1.0f)
            player.playbackParams = params.setSpeed(speed)
        } catch (_: Exception) {
            // 设备不支持变速时以 1x 播放
        }
    }

    private fun cmnIndex(): JSONObject {
        return synchronized(this) {
            fallbackIndex ?: readCmnIndex().also { fallbackIndex = it }
        }
    }

    private fun readCmnIndex(): JSONObject {
        return try {
            appContext.assets.open("cmn_index.json").use { stream ->
                JSONObject(String(stream.readBytes(), StandardCharsets.UTF_8))
            }
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun relativePath(audioId: String): String? {
        if (audioId.isBlank()) return null
        val entry = repository?.cmnIndexEntry(audioId) ?: cmnIndex().optJSONObject(audioId)
        val rel = entry?.optString("file", "") ?: ""
        // 防路径穿越，仅允许 audio/cmn/ 下的直接文件名。
        val name = rel.removePrefix("audio/cmn/")
        if (!rel.startsWith("audio/cmn/") || name.isEmpty() ||
            name.contains('/') || name.contains('\\') || name.contains("..")
        ) return null
        return rel
    }

    private fun downloadedFile(rel: String): File {
        return File(appContext.filesDir, rel)
    }

    private fun assetNames(): Set<String> {
        cachedAssetNames?.let { return it }
        return synchronized(this) {
            cachedAssetNames ?: run {
                val names = try {
                    appContext.assets.list("audio/cmn")?.toSet().orEmpty()
                } catch (_: IOException) {
                    emptySet()
                }
                names.also { cachedAssetNames = it }
            }
        }
    }

    private fun frameRms(frame: ShortArray): Float {
        var sum = 0.0
        for (s in frame) {
            val v = s.toDouble()
            sum += v * v
        }
        return sqrt(sum / frame.size).toFloat()
    }

    /** 简单能量端点检测：按 20ms 帧定位首尾有效语音，并保留 40ms 前导 / 60ms 尾随余量。 */
    private fun trimSilence(raw: ArrayList<Short>, frameSamples: Int): ShortArray {
        if (raw.size < frameSamples * 2) return ShortArray(0)
        val frameCount = raw.size / frameSamples
        val energies = FloatArray(frameCount) { i ->
            var sum = 0.0
            val base = i * frameSamples
            for (j in 0 until frameSamples) {
                val v = raw[base + j].toDouble()
                sum += v * v
            }
            sqrt(sum / frameSamples).toFloat()
        }
        val peak = energies.maxOrNull() ?: 0f
        if (peak < 180f) return ShortArray(0)
        val sorted = energies.sorted()
        val noiseFloor = sorted[sorted.size / 5]
        val threshold = maxOf(noiseFloor * 3.0f, peak * 0.06f, 180f)

        var first = -1
        var last = -1
        for (i in energies.indices) {
            if (energies[i] >= threshold) {
                if (first < 0) first = i
                last = i
            }
        }
        if (first < 0 || last <= first) return ShortArray(0)
        val start = maxOf(0, (first - 2) * frameSamples)
        val end = minOf(raw.size, (last + 4) * frameSamples)
        return raw.toShortArray().copyOfRange(start, end)
    }
}

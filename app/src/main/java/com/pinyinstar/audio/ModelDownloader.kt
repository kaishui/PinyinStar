package com.pinyinstar.audio

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream
import kotlin.math.abs

/**
 * 模型与资源按需下载管理器（纯 HttpURLConnection，无 OkHttp / WorkManager 重型依赖）。
 *
 * 默认清单：
 *  - kokoro_gpu: kokoro_int8_gpu_fp16.litertlm (~295MB, Apache-2.0, URL 可配置)
 *  - kokoro_cpu: kokoro_int8_fp16.litertlm (~295MB, GPU 失败降级用)
 *  - qwen3_0_6b: Qwen3-0.6B-Q4_K_M.gguf (~380MB)
 *  - sherpa_onnx_asr_zh_int8: sherpa-onnx 中文 ASR INT8 模型包 (~80MB, ZIP)
 *  - audio_cmn_pack: audio-cmn 真人音节包 (ZIP, CC BY-SA 4.0)
 *
 * 特性：仅 Wi-Fi 下载、.part 断点续传（HTTP Range）、SHA-256 校验、进度回调、
 * 失败自动重试、删除清理、总占用统计；所有下载任务在后台线程执行，回调切回主线程。
 * URL 可通过 tools/download_urls.json（[applyConfig]）或 [setUrls] 覆盖。
 */
class ModelDownloader(
    context: Context,
    private val allowMobileData: Boolean = false,
    private val maxRetries: Int = 2
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pinyinstar-downloader").apply { isDaemon = true }
    }

    @Volatile
    private var specs: Map<String, DownloadSpec> = DEFAULT_SPECS.associateBy { it.id }

    @Volatile
    private var cmnFiles: Map<String, CmnFileEntry> = emptyMap()

    @Volatile
    private var cmnBaseUrl: String = ""

    enum class ArchiveType { NONE, ZIP }

    data class DownloadSpec(
        val id: String,
        val displayName: String,
        val urls: List<String>,
        val relativePath: String,
        val expectedBytes: Long = 0L,
        val sha256: String = "",
        val license: String = "Apache-2.0",
        val archiveType: ArchiveType = ArchiveType.NONE,
        val extractTo: String = ""
    )

    data class CmnFileEntry(
        val id: String,
        val relativePath: String,
        val url: String,
        val durationMs: Int = 0
    )

    fun interface ProgressCallback {
        fun onProgress(id: String, downloadedBytes: Long, totalBytes: Long, percent: Int)
    }

    interface StatusCallback {
        fun onComplete(id: String, localPath: File?)
        fun onError(id: String, reason: String)
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 200L

        val DEFAULT_SPECS: List<DownloadSpec> = listOf(
            DownloadSpec(
                id = "kokoro_gpu",
                displayName = "Kokoro-82M GPU (.litertlm)",
                urls = listOf(
                    "https://huggingface.co/litert-community/Kokoro-82M/resolve/main/" +
                        "kokoro_int8_gpu_fp16.litertlm"
                ),
                relativePath = "models/kokoro_int8_gpu_fp16.litertlm",
                expectedBytes = 295L * 1024 * 1024,
                license = "Apache-2.0"
            ),
            DownloadSpec(
                id = "kokoro_cpu",
                displayName = "Kokoro-82M CPU 降级 (.litertlm)",
                urls = listOf(
                    "https://huggingface.co/litert-community/Kokoro-82M/resolve/main/" +
                        "kokoro_int8_fp16.litertlm"
                ),
                relativePath = "models/kokoro_int8_fp16.litertlm",
                expectedBytes = 295L * 1024 * 1024,
                license = "Apache-2.0"
            ),
            DownloadSpec(
                id = "qwen3_0_6b",
                displayName = "Qwen3-0.6B-Q4_K_M 端侧出题模型",
                urls = listOf(
                    "https://huggingface.co/Qwen/Qwen3-0.6B-GGUF/resolve/main/" +
                        "Qwen3-0.6B-Q4_K_M.gguf"
                ),
                relativePath = "models/Qwen3-0.6B-Q4_K_M.gguf",
                expectedBytes = 380L * 1024 * 1024,
                license = "Apache-2.0"
            ),
            DownloadSpec(
                id = "sherpa_onnx_asr_zh_int8",
                displayName = "sherpa-onnx 中文 ASR INT8 模型包",
                urls = listOf(
                    "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
                        "sherpa-onnx-paraformer-zh-int8.zip"
                ),
                relativePath = "models/sherpa-onnx-paraformer-zh-int8.zip",
                expectedBytes = 80L * 1024 * 1024,
                license = "Apache-2.0",
                archiveType = ArchiveType.ZIP,
                extractTo = "models/sherpa-onnx-asr-zh-int8"
            ),
            DownloadSpec(
                id = "audio_cmn_pack",
                displayName = "audio-cmn 真人普通话音节包",
                urls = listOf(
                    "https://huggingface.co/datasets/PinyinStar/audio-cmn/resolve/main/audio-cmn.zip"
                ),
                relativePath = "audio/cmn/audio-cmn.zip",
                expectedBytes = 0L,
                license = "CC BY-SA 4.0",
                archiveType = ArchiveType.ZIP,
                extractTo = "audio/cmn"
            )
        )
    }

    fun allSpecs(): List<DownloadSpec> = specs.values.toList()

    fun getSpec(id: String): DownloadSpec? = specs[id]

    /** 覆盖某个条目的下载 URL 列表（镜像容错）。 */
    fun setUrls(id: String, urls: List<String>) {
        val current = specs[id] ?: return
        if (urls.isNotEmpty()) specs = specs + (id to current.copy(urls = urls.filter { it.isNotBlank() }))
    }

    /** 解析 tools/download_urls.json 内容，覆盖模型 URL、校验和与 audio-cmn 文件清单。 */
    fun applyConfig(jsonText: String) {
        try {
            val root = JSONObject(jsonText)
            val arr = root.optJSONArray("models") ?: return
            val updated = specs.toMutableMap()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                val current = updated[id] ?: continue
                val urlArr = o.optJSONArray("urls")
                val urls = if (urlArr != null && urlArr.length() > 0) {
                    (0 until urlArr.length()).map { urlArr.getString(it) }
                } else current.urls
                updated[id] = current.copy(
                    displayName = o.optString("displayName", current.displayName),
                    urls = urls,
                    expectedBytes = o.optLong("expectedBytes", current.expectedBytes),
                    sha256 = o.optString("sha256", current.sha256),
                    license = o.optString("license", current.license),
                    archiveType = if (o.optString("archiveType", "NONE").equals("ZIP", true))
                        ArchiveType.ZIP else ArchiveType.NONE,
                    extractTo = o.optString("extractTo", current.extractTo)
                )
            }
            specs = updated

            val cmn = root.optJSONObject("audio_cmn")
            if (cmn != null) {
                cmnBaseUrl = cmn.optString("baseUrl", "")
                val files = cmn.optJSONArray("files")
                val entries = mutableMapOf<String, CmnFileEntry>()
                if (files != null) {
                    for (i in 0 until files.length()) {
                        val o = files.getJSONObject(i)
                        val rel = o.optString("file")
                        val url = o.optString("url").ifBlank {
                            cmnBaseUrl.trimEnd('/') + "/" + rel.substringAfterLast('/')
                        }
                        if (rel.startsWith("audio/cmn/") && url.isNotBlank()) {
                            entries[o.optString("id")] = CmnFileEntry(
                                id = o.optString("id"),
                                relativePath = rel,
                                url = url,
                                durationMs = o.optInt("durationMs")
                            )
                        }
                    }
                }
                cmnFiles = entries
            }
        } catch (_: Exception) {
            // 配置格式异常时保留内置默认清单
        }
    }

    /** 尝试读取 assets/download_urls.json；不存在则沿用内置 URL。 */
    fun loadBundledConfig(): Boolean {
        return try {
            val text = appContext.assets.open("download_urls.json").use { stream ->
                String(stream.readBytes(), StandardCharsets.UTF_8)
            }
            applyConfig(text)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isWifiConnected(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            if (allowMobileData) return true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val network = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(network) ?: return false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            } else {
                @Suppress("DEPRECATION")
                cm.activeNetworkInfo?.let { info ->
                    info.isConnected && info.type == ConnectivityManager.TYPE_WIFI
                } ?: false
            }
        } catch (_: SecurityException) {
            // 缺少 ACCESS_NETWORK_STATE 或系统策略限制时按「非 Wi-Fi」处理，避免崩溃
            false
        } catch (_: Exception) {
            false
        }
    }

    fun isDownloaded(id: String): Boolean {
        val spec = specs[id] ?: return false
        val target = targetFile(spec.relativePath)
        if (!target.isFile) return false
        if (spec.expectedBytes > 0 &&
            abs(target.length() - spec.expectedBytes) > maxOf(1024L * 1024, spec.expectedBytes / 10)
        ) return false
        if (spec.archiveType == ArchiveType.ZIP) {
            val dir = targetFile(spec.extractTo)
            if (!dir.isDirectory || dir.listFiles()?.isEmpty() != false) return false
        }
        return true
    }

    fun downloadedIds(): Set<String> = specs.keys.filter { isDownloaded(it) }.toSet()

    fun getLocalPath(id: String): File? {
        val spec = specs[id] ?: return null
        return targetFile(spec.relativePath).takeIf { it.isFile }
    }

    /** 统计已下载模型与音频包占用的磁盘字节数（包含 .part 临时文件与解压目录）。 */
    fun totalBytesUsed(): Long {
        var total = 0L
        val roots = listOf(File(appContext.filesDir, "models"), File(appContext.filesDir, "audio/cmn"))
        for (root in roots) {
            if (!root.isDirectory) continue
            root.walkTopDown().forEach { file ->
                if (file.isFile) total += file.length()
            }
        }
        return total
    }

    /** 删除指定条目的最终文件、.part 临时文件及 ZIP 解压目录。 */
    fun delete(id: String): Boolean {
        val spec = specs[id] ?: return false
        val target = targetFile(spec.relativePath)
        val part = partFile(spec.relativePath)
        var ok = true
        if (target.isFile) ok = target.delete() && ok
        if (part.isFile) ok = part.delete() && ok
        if (spec.extractTo.isNotBlank() && spec.archiveType == ArchiveType.ZIP) {
            val dir = targetFile(spec.extractTo)
            if (dir.isDirectory) ok = deleteRecursively(dir) && ok
        }
        return ok
    }

    fun deleteAll(): Boolean {
        var ok = true
        for (id in specs.keys) ok = delete(id) && ok
        return ok
    }

    /** 异步下载单个条目；重复调用已下载条目会直接回调成功。 */
    fun download(
        id: String,
        progress: ProgressCallback? = null,
        status: StatusCallback? = null
    ) {
        val spec = specs[id]
        if (spec == null) {
            dispatchError(id, "未知下载条目: $id", status)
            return
        }
        executor.execute {
            if (isDownloaded(id)) {
                dispatchComplete(id, targetFile(spec.relativePath), status)
                return@execute
            }
            if (!isWifiConnected()) {
                dispatchError(id, "当前非 Wi-Fi 网络，已暂停下载", status)
                return@execute
            }
            var lastError = "未知下载错误"
            for (attempt in 0..maxRetries.coerceAtLeast(0)) {
                if (!isWifiConnected()) {
                    dispatchError(id, "Wi-Fi 已断开，下载中断", status)
                    return@execute
                }
                for (url in spec.urls) {
                    try {
                        val path = downloadFromUrl(spec, url, progress)
                        dispatchComplete(id, path, status)
                        return@execute
                    } catch (e: Exception) {
                        lastError = "${e.javaClass.simpleName}: ${e.message ?: "下载失败"}"
                    } catch (e: Throwable) {
                        lastError = "严重错误: ${e.message ?: "下载失败"}"
                    }
                }
                if (attempt < maxRetries) {
                    try {
                        Thread.sleep(500L * (attempt + 1))
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
            }
            dispatchError(id, lastError, status)
        }
    }

    /** 批量异步下载多个条目（串行执行，避免同时拉起多个大文件）。 */
    fun downloadAll(
        ids: List<String> = specs.keys.toList(),
        progress: ProgressCallback? = null,
        status: StatusCallback? = null
    ) {
        for (id in ids) download(id, progress, status)
    }

    /** 按 audio_cmn 清单按需下载单个音节文件至 filesDir/audio/cmn/（Wi-Fi 限定、断点续传）。 */
    fun downloadCmnFile(
        audioId: String,
        progress: ProgressCallback? = null,
        status: StatusCallback? = null
    ) {
        val entry = cmnFiles[audioId]
        if (entry == null) {
            dispatchError(audioId, "audio_cmn 清单中无此 audioId", status)
            return
        }
        val file = targetFile(entry.relativePath)
        if (file.isFile && file.length() > 0L) {
            dispatchComplete(audioId, file, status)
            return
        }
        executor.execute {
            if (!isWifiConnected()) {
                dispatchError(audioId, "当前非 Wi-Fi 网络，已暂停音节包下载", status)
                return@execute
            }
            val spec = DownloadSpec(
                id = entry.id,
                displayName = "audio-cmn ${entry.id}",
                urls = listOf(entry.url),
                relativePath = entry.relativePath,
                expectedBytes = 0L,
                license = "CC BY-SA 4.0"
            )
            try {
                val path = downloadFromUrl(spec, entry.url, progress)
                dispatchComplete(audioId, path, status)
            } catch (e: Throwable) {
                dispatchError(audioId, e.message ?: "音节下载失败", status)
            }
        }
    }

    /** 释放后台线程（不会删除已下载文件）。 */
    fun release() {
        executor.shutdownNow()
    }

    // ---------- 内部实现 ----------

    private fun downloadFromUrl(
        spec: DownloadSpec,
        url: String,
        progress: ProgressCallback?
    ): File {
        val target = targetFile(spec.relativePath)
        val part = partFile(spec.relativePath)
        part.parentFile?.mkdirs()

        var existing = if (part.isFile) part.length() else 0L
        if (spec.expectedBytes > 0 && existing > spec.expectedBytes + 1024L) {
            part.delete()
            existing = 0L
        }
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "PinyinStar/1.0 (offline-learning)")
        if (existing > 0L) connection.setRequestProperty("Range", "bytes=$existing-")

        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw IOException("HTTP $code: $url")
            }
            val serverTotal = parseContentRangeTotal(connection.getHeaderField("Content-Range"))
                ?: connection.contentLength.toLong()
            val append = code == HttpURLConnection.HTTP_PARTIAL && existing > 0L
            val startBytes = if (append) existing else 0L
            if (!append && part.isFile) part.delete()

            if (serverTotal > 0L) {
                dispatchProgress(spec.id, startBytes, serverTotal, progress)
            }
            var lastNotify = System.currentTimeMillis()
            RandomAccessFile(part, "rw").use { raf ->
                raf.seek(startBytes)
                connection.inputStream.use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var downloaded = startBytes
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        raf.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (serverTotal > 0L && (now - lastNotify >= PROGRESS_INTERVAL_MS ||
                                    downloaded >= serverTotal)
                        ) {
                            lastNotify = now
                            dispatchProgress(spec.id, downloaded, serverTotal, progress)
                        }
                    }
                }
            }

            val length = part.length()
            if (length <= 0L) {
                part.delete()
                throw IOException("下载内容为空")
            }
            if (spec.expectedBytes > 0 &&
                abs(length - spec.expectedBytes) > maxOf(1024L * 1024, spec.expectedBytes / 10)
            ) {
                part.delete()
                throw IOException("文件大小不符: 期望 ${spec.expectedBytes}, 实际 $length")
            }
            if (spec.sha256.isNotBlank()) {
                val actual = sha256Of(part)
                if (!actual.equals(spec.sha256.trim(), ignoreCase = true)) {
                    part.delete()
                    throw IOException("SHA-256 校验失败")
                }
            }
            if (spec.archiveType == ArchiveType.ZIP && spec.extractTo.isNotBlank()) {
                extractZip(part, targetFile(spec.extractTo))
            }
            if (part.isFile && !target.isFile) {
                if (!part.renameTo(target)) {
                    FileOutputStream(target).use { out -> FileInputStream(part).use { it.copyTo(out) } }
                    part.delete()
                }
            }
            return target
        } finally {
            try {
                connection.disconnect()
            } catch (_: Exception) {
                // 忽略
            }
        }
    }

    private fun extractZip(zip: File, dest: File) {
        val root = dest.canonicalPath
        dest.mkdirs()
        ZipInputStream(FileInputStream(zip)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val out = File(dest, entry.name)
                val canonical = out.canonicalPath
                if (canonical != root && !canonical.startsWith(root + File.separator)) {
                    throw IOException("ZIP 包含非法路径: ${entry.name}")
                }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { fos -> zis.copyTo(fos) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun parseContentRangeTotal(header: String?): Long? {
        if (header == null) return null
        val slash = header.lastIndexOf('/')
        if (slash < 0) return null
        return header.substring(slash + 1).trim().toLongOrNull()
    }

    private fun targetFile(relativePath: String): File {
        val clean = relativePath.trimStart('/')
        require(!clean.contains("..")) { "非法相对路径: $relativePath" }
        return File(appContext.filesDir, clean)
    }

    private fun partFile(relativePath: String): File {
        val target = targetFile(relativePath)
        return File(target.parentFile, target.name + ".part")
    }

    private fun deleteRecursively(file: File): Boolean {
        if (file.isDirectory) {
            file.listFiles()?.forEach { child -> deleteRecursively(child) }
        }
        return !file.exists() || file.delete()
    }

    private fun dispatchProgress(id: String, downloaded: Long, total: Long, cb: ProgressCallback?) {
        if (cb == null) return
        val percent = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
        mainHandler.post { cb.onProgress(id, downloaded, total, percent) }
    }

    private fun dispatchComplete(id: String, path: File?, cb: StatusCallback?) {
        if (cb == null) return
        mainHandler.post { cb.onComplete(id, path) }
    }

    private fun dispatchError(id: String, reason: String, cb: StatusCallback?) {
        if (cb == null) return
        mainHandler.post { cb.onError(id, reason) }
    }
}

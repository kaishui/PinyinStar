package com.pinyinstar.ui.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pinyinstar.audio.ModelDownloader
import com.pinyinstar.core.AudioPlayerPort
import com.pinyinstar.core.ErrorTags
import com.pinyinstar.core.LearnerState
import com.pinyinstar.engine.HabitData
import com.pinyinstar.engine.HabitTracker
import com.pinyinstar.engine.LearnerProfile
import com.pinyinstar.engine.HabitTracker.WeakTag
import com.pinyinstar.engine.HabitTracker.WeeklyReportInput
import com.pinyinstar.ui.components.CandyButton
import com.pinyinstar.ui.components.MascotMood
import com.pinyinstar.ui.components.MascotSprite
import com.pinyinstar.ui.components.ProgressStarBar
import com.pinyinstar.ui.components.StarIcon
import com.pinyinstar.ui.theme.CandyNebulaBackground
import com.pinyinstar.ui.theme.PinyinStarColors
import com.pinyinstar.ui.theme.PinyinStarShapes
import com.pinyinstar.ui.theme.PinyinStarTypography
import com.pinyinstar.ui.theme.drawFourPointStar

/**
 * 家长中心：学习报告、本周学习小结与每日时长提醒、模型下载管理、音量/语速设置与隐私/许可证说明。
 * [downloader] 注入 ModelDownloader 后可真实展示进度、Wi-Fi 状态并执行下载/删除。
 * [habit] / [parentLimitMin] / [onParentLimitChange] 为 V3 学习节奏数据（habit.js 口径：连胜、本周小结、时长限制）。
 */
@Composable
fun ParentScreen(
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    downloader: ModelDownloader? = null,
    states: Map<String, LearnerState> = emptyMap(),
    lessonStars: Map<String, Int> = emptyMap(),
    audioPlayer: AudioPlayerPort? = null,
    volume: Float = 1f,
    speed: Float = 1f,
    onVolumeChange: (Float) -> Unit = {},
    onSpeedChange: (Float) -> Unit = {},
    habit: HabitData = HabitData(),
    parentLimitMin: Int = HabitTracker.DEFAULT_LIMIT,
    onParentLimitChange: (Int) -> Unit = {},
    now: Long = System.currentTimeMillis()
) {
    var showPrivacy by remember { mutableStateOf(false) }
    var showLicenses by remember { mutableStateOf(false) }

    val specs = remember(downloader) {
        downloader?.allSpecs() ?: ModelDownloader.DEFAULT_SPECS
    }
    var downloadedIds by remember(downloader) {
        mutableStateOf(downloader?.downloadedIds() ?: emptySet())
    }
    var wifiConnected by remember(downloader) {
        mutableStateOf(downloader?.isWifiConnected() ?: false)
    }
    var totalUsed by remember(downloader) {
        mutableStateOf(downloader?.totalBytesUsed() ?: 0L)
    }
    val progressById = remember { mutableStateMapOf<String, Int>() }
    val errorById = remember { mutableStateMapOf<String, String>() }

    LaunchedEffect(downloader) {
        downloadedIds = downloader?.downloadedIds() ?: emptySet()
        wifiConnected = downloader?.isWifiConnected() ?: false
        totalUsed = downloader?.totalBytesUsed() ?: 0L
    }

    fun refreshDownloadState() {
        downloadedIds = downloader?.downloadedIds() ?: emptySet()
        wifiConnected = downloader?.isWifiConnected() ?: false
        totalUsed = downloader?.totalBytesUsed() ?: 0L
    }

    CandyNebulaBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 顶部栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .shadow(4.dp, CircleShape, ambientColor = PinyinStarColors.SoftShadow)
                        .clip(CircleShape)
                        .background(PinyinStarColors.White)
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(26.dp)) {
                        drawLine(
                            color = PinyinStarColors.CaramelBrown,
                            start = Offset(size.width * 0.72f, size.height * 0.22f),
                            end = Offset(size.width * 0.28f, size.height * 0.5f),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = PinyinStarColors.CaramelBrown,
                            start = Offset(size.width * 0.28f, size.height * 0.5f),
                            end = Offset(size.width * 0.72f, size.height * 0.78f),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("家长中心", style = PinyinStarTypography.displayMedium, fontSize = 30.sp)
                    Text("学习报告 · 离线模型 · 隐私与设置", style = PinyinStarTypography.labelMedium)
                }
                MascotSprite(mood = MascotMood.Idle, size = 64.dp, animate = false)
            }

            Spacer(Modifier.height(16.dp))
            ReportSection(states = states, lessonStars = lessonStars)
            Spacer(Modifier.height(16.dp))
            WeeklySummarySection(
                habit = habit,
                states = states,
                parentLimitMin = parentLimitMin,
                onParentLimitChange = onParentLimitChange,
                now = now
            )
            Spacer(Modifier.height(16.dp))
            DownloadSection(
                specs = specs,
                downloader = downloader,
                downloadedIds = downloadedIds,
                progressById = progressById,
                errorById = errorById,
                wifiConnected = wifiConnected,
                totalUsed = totalUsed,
                onStartDownload = { spec ->
                    errorById.remove(spec.id)
                    progressById[spec.id] = 0
                    downloader?.download(
                        spec.id,
                        progress = ModelDownloader.ProgressCallback { id, _, _, percent ->
                            progressById[id] = percent
                        },
                        status = object : ModelDownloader.StatusCallback {
                            override fun onComplete(id: String, localPath: java.io.File?) {
                                progressById[id] = 100
                                refreshDownloadState()
                            }

                            override fun onError(id: String, reason: String) {
                                errorById[id] = reason
                                refreshDownloadState()
                            }
                        }
                    )
                },
                onDelete = { spec ->
                    downloader?.delete(spec.id)
                    progressById.remove(spec.id)
                    errorById.remove(spec.id)
                    refreshDownloadState()
                }
            )
            Spacer(Modifier.height(16.dp))
            SettingsSection(
                volume = volume,
                speed = speed,
                onVolumeChange = onVolumeChange,
                onSpeedChange = onSpeedChange,
                onTestSound = {
                    audioPlayer?.speakText("音量刚刚好，我们一起甜甜地学拼音吧～")
                }
            )
            Spacer(Modifier.height(16.dp))
            SectionCard(title = "隐私与许可证") {
                CandyButton(
                    text = "隐私说明",
                    onClick = { showPrivacy = true },
                    containerColor = PinyinStarColors.MintGreen,
                    fontSize = 17,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                CandyButton(
                    text = "开源许可证致谢",
                    onClick = { showLicenses = true },
                    containerColor = PinyinStarColors.TaroPurple,
                    fontSize = 17,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(Modifier.height(28.dp))
        }
    }

    if (showPrivacy) {
        AlertDialog(
            onDismissRequest = { showPrivacy = false },
            title = { Text("隐私说明", style = PinyinStarTypography.headlineMedium) },
            text = {
                Column {
                    Text(
                        "· 全部学习记录、掌握度与错题标签仅保存在本机数据库，不上传任何服务器。\n" +
                            "· 麦克风仅用于跟读评测：录音在设备端即时转为 16kHz PCM 计算声调与声韵分数，不落盘、不上传。\n" +
                            "· 离线模型与真人音节包仅在连接 Wi-Fi 时按需下载，可在下方随时删除。\n" +
                            "· 应用不含广告与第三方行为追踪。"
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showPrivacy = false }) { Text("知道啦") }
            },
            containerColor = PinyinStarColors.CreamWhite
        )
    }
    if (showLicenses) {
        AlertDialog(
            onDismissRequest = { showLicenses = false },
            title = { Text("许可证致谢", style = PinyinStarTypography.headlineMedium) },
            text = {
                Text(
                    "· Kokoro-82M 离线语音合成模型 — Apache-2.0\n" +
                        "· Qwen3-0.6B 端侧题干增强模型 — Apache-2.0\n" +
                        "· sherpa-onnx 中文 ASR 模型 — Apache-2.0\n" +
                        "· audio-cmn 真人普通话音节包 — CC BY-SA 4.0\n" +
                        "· Android Jetpack Compose / Material3 — Apache-2.0\n\n" +
                        "感谢所有开源社区贡献者让离线儿童拼音学习成为可能。"
                )
            },
            confirmButton = {
                TextButton(onClick = { showLicenses = false }) { Text("谢谢你们") }
            },
            containerColor = PinyinStarColors.CreamWhite
        )
    }
}

// ---------------- 学习报告 ----------------

@Composable
private fun ReportSection(
    states: Map<String, LearnerState>,
    lessonStars: Map<String, Int>
) {
    val values = states.values.toList()
    val masteryPercent = if (values.isEmpty()) 0 else
        (values.map { it.mastery }.average() * 20.0).toInt().coerceIn(0, 100)
    val practiceCount = values.sumOf { it.attemptCount }
    val latencySamples = values.filter { it.avgLatencyMs > 0L }.map { it.avgLatencyMs }
    val avgLatency = if (latencySamples.isEmpty()) 0L else latencySamples.average().toLong()
    val weakTags = values.flatMap { it.errorTags }
        .groupingBy { it }.eachCount()
        .entries.sortedByDescending { it.value }.take(6)
    val totalStars = lessonStars.values.sum()

    SectionCard(title = "学习报告") {
        Row(modifier = Modifier.fillMaxWidth()) {
            StatTile(
                label = "平均掌握度",
                value = "$masteryPercent%",
                tint = PinyinStarColors.MintSoft,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            StatTile(
                label = "累计练习",
                value = "$practiceCount 次",
                tint = PinyinStarColors.BlushPink,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            StatTile(
                label = "平均作答延迟",
                value = if (avgLatency <= 0L) "暂无" else "${avgLatency / 1000}.${(avgLatency % 1000) / 100} 秒",
                tint = PinyinStarColors.PeachOrange.copy(alpha = 0.6f),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            StatTile(
                label = "收集星星",
                value = "$totalStars 颗",
                tint = PinyinStarColors.TaroSoft,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(12.dp))
        Text("薄弱音标签", style = PinyinStarTypography.titleMedium, fontSize = 17.sp)
        Spacer(Modifier.height(6.dp))
        if (weakTags.isEmpty()) {
            Text(
                text = "还没有需要特别加强的音，继续开心地练习吧～",
                style = PinyinStarTypography.labelMedium
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for ((tag, count) in weakTags) {
                    Text(
                        text = "${parentTagLabel(tag)} ×$count",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = PinyinStarColors.CaramelBrown,
                        modifier = Modifier
                            .clip(PinyinStarShapes.Chip)
                            .background(PinyinStarColors.PeachOrange.copy(alpha = 0.7f))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
        if (lessonStars.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            ProgressStarBar(
                current = minOf(totalStars, 24),
                total = 24,
                label = "闯关星星进度（满分 24 颗）"
            )
        }
    }
}

// ---------------- V3：本周学习小结 + 每日时长提醒 ----------------

@Composable
private fun WeeklySummarySection(
    habit: HabitData,
    states: Map<String, LearnerState>,
    parentLimitMin: Int,
    onParentLimitChange: (Int) -> Unit,
    now: Long
) {
    val values = states.values.toList()
    val masteryPct = if (values.isEmpty()) null else (values.map { it.mastery }.average() * 20.0).coerceIn(0.0, 100.0)
    val weakTags = values.flatMap { it.errorTags }
        .groupingBy { it }.eachCount()
        .entries.sortedByDescending { it.value }
        .map { WeakTag(it.key, it.value) }
    val report = WeeklyReportInput(
        weakTags = weakTags,
        practiced = values.sumOf { it.attemptCount },
        masteryPct = masteryPct
    )
    val profile = LearnerProfile(states = states, habit = habit)
    val weekly = HabitTracker.weeklySummary(profile, report, now)
    val limitNow = HabitTracker.getLimit(parentLimitMin)

    SectionCard(title = "本周学习小结") {
        Row(modifier = Modifier.fillMaxWidth()) {
            StatTile(
                label = "本周学习天数",
                value = "${weekly.activeDays} 天",
                tint = PinyinStarColors.MintSoft,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            StatTile(
                label = "本周练习",
                value = "${weekly.attempts} 题",
                tint = PinyinStarColors.BlushPink,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            StatTile(
                label = "本周新学会",
                value = "${weekly.learnedCount} 个",
                tint = PinyinStarColors.TaroSoft,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            StatTile(
                label = "连续学习",
                value = "${HabitTracker.streak(profile, now)} 天",
                tint = PinyinStarColors.PeachOrange.copy(alpha = 0.6f),
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(12.dp))
        for (line in weekly.lines) {
            Text(
                text = "· $line",
                style = PinyinStarTypography.bodyMedium,
                fontSize = 15.sp,
                color = PinyinStarColors.CaramelBrown
            )
            Spacer(Modifier.height(4.dp))
        }

        Spacer(Modifier.height(12.dp))
        Text("每日时长提醒", style = PinyinStarTypography.titleMedium, fontSize = 17.sp)
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            for (option in HabitTracker.parentLimitOptions()) {
                val selected = option.minutes == limitNow
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(PinyinStarShapes.Chip)
                        .background(if (selected) PinyinStarColors.SakuraPink else PinyinStarColors.BlushPink)
                        .border(
                            width = if (selected) 2.dp else 1.dp,
                            color = if (selected) PinyinStarColors.SakuraDeep else PinyinStarColors.SakuraSoft,
                            shape = PinyinStarShapes.Chip
                        )
                        .clickable { onParentLimitChange(option.minutes) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = option.label,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = PinyinStarColors.CaramelBrown,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (limitNow <= 0) {
                "当前：不限制时长，随时可以休息一下哦～"
            } else {
                "当前：连续学习 $limitNow 分钟后会提醒宝贝看看远处、休息一下眼睛～"
            },
            style = PinyinStarTypography.labelMedium
        )
    }
}

@Composable
private fun StatTile(
    label: String,
    value: String,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .heightIn(min = 92.dp)
            .clip(PinyinStarShapes.Card)
            .background(tint)
            .padding(12.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(value, style = PinyinStarTypography.headlineMedium, fontSize = 24.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(2.dp))
        Text(label, style = PinyinStarTypography.labelMedium, textAlign = TextAlign.Center)
    }
}

private fun parentTagLabel(tag: String): String = when (tag) {
    ErrorTags.TONE_ERROR -> "声调"
    ErrorTags.INITIAL_CONFUSION -> "声母混淆"
    ErrorTags.FINAL_CONFUSION -> "韵母混淆"
    ErrorTags.RETROFLEX -> "平翘舌"
    ErrorTags.FRONT_BACK_NASAL -> "前后鼻音"
    ErrorTags.U_VS_U -> "u / ü"
    ErrorTags.STROKE_ORDER -> "笔顺"
    ErrorTags.LOW_CONFIDENCE -> "音量偏小"
    else -> tag
}

// ---------------- 模型下载管理 ----------------

@Composable
private fun DownloadSection(
    specs: List<ModelDownloader.DownloadSpec>,
    downloader: ModelDownloader?,
    downloadedIds: Set<String>,
    progressById: Map<String, Int>,
    errorById: Map<String, String>,
    wifiConnected: Boolean,
    totalUsed: Long,
    onStartDownload: (ModelDownloader.DownloadSpec) -> Unit,
    onDelete: (ModelDownloader.DownloadSpec) -> Unit
) {
    SectionCard(title = "模型下载管理") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(PinyinStarShapes.Chip)
                .background(if (wifiConnected) PinyinStarColors.MintSoft else PinyinStarColors.PeachOrange.copy(alpha = 0.6f))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Canvas(modifier = Modifier.size(20.dp)) {
                drawFourPointStar(center, size.minDimension * 0.46f, PinyinStarColors.TaroDeep)
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (wifiConnected) "Wi-Fi 已连接 · 可按需下载" else "当前非 Wi-Fi · 已暂停大文件下载",
                style = PinyinStarTypography.labelMedium,
                color = PinyinStarColors.CaramelBrown,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "已用 ${formatMb(totalUsed)} MB",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = PinyinStarColors.CaramelBrown
            )
        }
        if (downloader == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "下载管理器未连接，以下仅展示资源清单。",
                style = PinyinStarTypography.labelMedium
            )
        }
        Spacer(Modifier.height(10.dp))
        for (spec in specs) {
            val isDownloaded = spec.id in downloadedIds
            val percent = progressById[spec.id] ?: 0
            val error = errorById[spec.id]
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp)
                    .clip(PinyinStarShapes.Card)
                    .background(PinyinStarColors.White)
                    .padding(12.dp)
            ) {
                Text(spec.displayName, style = PinyinStarTypography.titleMedium, fontSize = 16.sp)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${if (spec.expectedBytes > 0L) formatMb(spec.expectedBytes) + " MB" else "按需增量下载"} · 许可证 ${spec.license}",
                    style = PinyinStarTypography.labelMedium
                )
                if (percent > 0 && !isDownloaded) {
                    Spacer(Modifier.height(8.dp))
                    SoftProgressBar(fraction = percent / 100f)
                    Spacer(Modifier.height(2.dp))
                    Text("下载中 $percent%", fontSize = 13.sp, color = PinyinStarColors.TaroDeep)
                }
                if (!error.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(error, fontSize = 13.sp, color = PinyinStarColors.SakuraDeep)
                }
                Spacer(Modifier.height(8.dp))
                Row {
                    CandyButton(
                        text = if (isDownloaded) "已下载 ✓" else if (percent > 0) "继续下载 $percent%" else "下载",
                        onClick = { onStartDownload(spec) },
                        enabled = downloader != null && !isDownloaded,
                        containerColor = PinyinStarColors.MintGreen,
                        fontSize = 15,
                        modifier = Modifier.weight(1f)
                    )
                    if (isDownloaded) {
                        Spacer(Modifier.width(8.dp))
                        CandyButton(
                            text = "删除",
                            onClick = { onDelete(spec) },
                            enabled = downloader != null,
                            containerColor = PinyinStarColors.BlushPink,
                            fontSize = 15,
                            modifier = Modifier.weight(0.6f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SoftProgressBar(fraction: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(12.dp)
            .clip(PinyinStarShapes.Chip)
            .background(PinyinStarColors.BlushPink)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(12.dp)
                .clip(PinyinStarShapes.Chip)
                .background(
                    Brush.horizontalGradient(
                        listOf(PinyinStarColors.SakuraPink, PinyinStarColors.TaroPurple)
                    )
                )
        )
    }
}

private fun formatMb(bytes: Long): String = "%.1f".format(bytes / (1024.0 * 1024.0))

// ---------------- 音量与语速 ----------------

@Composable
private fun SettingsSection(
    volume: Float,
    speed: Float,
    onVolumeChange: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onTestSound: () -> Unit
) {
    SectionCard(title = "音量与语速") {
        Text(
            text = "音量 ${(volume * 100).toInt()}%",
            style = PinyinStarTypography.titleMedium,
            fontSize = 17.sp
        )
        Slider(
            value = volume.coerceIn(0f, 1f),
            onValueChange = onVolumeChange,
            valueRange = 0f..1f
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "朗读语速 ${"%.1f".format(speed)}x",
            style = PinyinStarTypography.titleMedium,
            fontSize = 17.sp
        )
        Slider(
            value = speed.coerceIn(0.5f, 2.0f),
            onValueChange = onSpeedChange,
            valueRange = 0.5f..2.0f,
            steps = 5
        )
        Spacer(Modifier.height(10.dp))
        CandyButton(
            text = "试听一下声音",
            onClick = onTestSound,
            containerColor = PinyinStarColors.PeachOrange,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** 统一的少女风分组卡片。 */
@Composable
private fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .shadow(6.dp, PinyinStarShapes.Panel, ambientColor = PinyinStarColors.SoftShadow)
            .clip(PinyinStarShapes.Panel)
            .background(PinyinStarColors.White.copy(alpha = 0.92f))
            .border(2.dp, PinyinStarColors.SakuraSoft, PinyinStarShapes.Panel)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StarIcon(filled = true, size = 24.dp, color = PinyinStarColors.TaroPurple)
            Spacer(Modifier.width(8.dp))
            Text(title, style = PinyinStarTypography.headlineMedium, fontSize = 21.sp)
        }
        Spacer(Modifier.height(12.dp))
        content()
    }
}

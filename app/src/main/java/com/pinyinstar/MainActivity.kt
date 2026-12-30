package com.pinyinstar

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pinyinstar.core.Judgement
import com.pinyinstar.core.LearnerState
import com.pinyinstar.core.LessonQuestion
import com.pinyinstar.ui.components.CandyButton
import com.pinyinstar.ui.screen.HomeScreen
import com.pinyinstar.ui.screen.LessonScreen
import com.pinyinstar.ui.screen.ParentScreen
import com.pinyinstar.ui.theme.CandyNebulaBackground
import com.pinyinstar.ui.theme.PinyinStarColors
import com.pinyinstar.ui.theme.PinyinStarTypography
import com.pinyinstar.ui.theme.PinyinStarTheme
import kotlinx.coroutines.delay

private enum class MainTab { HOME, LESSON, PARENT }

/** Compose 入口：首次启动先展示隐私同意，同意后装配 AppContainer 并串联自适应学习闭环。 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as PinyinStarApp
        setContent {
            PinyinStarTheme {
                var container by remember { mutableStateOf(app.container) }
                PinyinStarRoot(
                    container = container,
                    onConsent = { _ ->
                        val created = app.initialize()
                        created.learnerStore.setPrivacyAccepted(true)
                        container = created
                    }
                )
            }
        }
    }
}

@Composable
private fun PinyinStarRoot(
    container: AppContainer?,
    onConsent: (Boolean) -> Unit
) {
    val context = LocalContext.current
    var micGranted by remember {
        mutableStateOf(
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> micGranted = granted }

    if (container == null) {
        ConsentDialog(
            onAgree = { withMic ->
                onConsent(withMic)
                if (withMic) micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        )
    } else {
        LearningShell(
            container = container,
            micGranted = micGranted,
            onRequestMic = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
        )
    }
}

/** 首次启动隐私同意弹窗：说明麦克风权限与本地存储，明确不上传儿童数据。 */
@Composable
private fun ConsentDialog(onAgree: (Boolean) -> Unit) {
    CandyNebulaBackground {
        Box(Modifier.fillMaxSize())
    }
    AlertDialog(
        onDismissRequest = { /* 必须做出选择后才能进入应用 */ },
        title = {
            Text(
                text = "欢迎来到拼音星球",
                style = PinyinStarTypography.headlineMedium,
                textAlign = TextAlign.Center
            )
        },
        text = {
            Column {
                Text(
                    text = "开始之前，想先和爸爸妈妈说明一下隐私：\n\n" +
                        "· 麦克风仅用于跟读评测：录音在设备端转为 16kHz PCM 即时打分，不落盘、不上传。\n" +
                        "· 学习记录、掌握度与错音标签仅保存在本机 SharedPreferences，无账号、无云端同步。\n" +
                        "· 离线模型与真人音节包仅在 Wi-Fi 下按需下载，可在家长中心随时删除。\n" +
                        "· 不上传任何儿童数据，不含广告与第三方行为追踪。\n\n" +
                        "拒绝麦克风权限仍可正常游玩点读、拼读、听音选卡、描红等全部非录音题型。",
                    style = PinyinStarTypography.bodyMedium
                )
            }
        },
        confirmButton = {
            CandyButton(
                text = "同意并允许麦克风",
                onClick = { onAgree(true) },
                containerColor = PinyinStarColors.MintGreen,
                fontSize = 15,
                modifier = Modifier.fillMaxWidth()
            )
        },
        dismissButton = {
            CandyButton(
                text = "同意，暂不开麦克风",
                onClick = { onAgree(false) },
                containerColor = PinyinStarColors.BlushPink,
                fontSize = 15,
                modifier = Modifier.fillMaxWidth()
            )
        },
        containerColor = PinyinStarColors.CreamWhite
    )
}

/** 主壳层：导航 + 状态持久化 + 自适应闭环串联。 */
@Composable
private fun LearningShell(
    container: AppContainer,
    micGranted: Boolean,
    onRequestMic: () -> Unit
) {
    val store = container.learnerStore
    var tab by remember { mutableStateOf(MainTab.HOME) }
    var activeLessonId by remember { mutableStateOf<String?>(null) }
    var learnerStates by remember(container) { mutableStateOf(store.loadLearnerStates()) }
    var lessonBestScores by remember(container) { mutableStateOf(store.loadLessonBestScores()) }
    var volume by remember(container) { mutableStateOf(store.loadVolume()) }
    var speed by remember(container) { mutableStateOf(store.loadSpeed()) }
    var dailyChallengeDone by remember(container) { mutableStateOf(store.isDailyChallengeDone()) }
    var sessionStars by remember(container) { mutableStateOf(0) }
    var solvedCount by remember(container) { mutableStateOf(0) }
    var questionStartedAt by remember(container) { mutableStateOf(System.currentTimeMillis()) }
    var question by remember(container) {
        mutableStateOf<LessonQuestion>(
            container.adaptiveEngine.nextQuestion(store.loadLearnerStates(), null)
        )
    }
    var feedback by remember(container) { mutableStateOf<Judgement?>(null) }

    val lessons = remember(container) { container.repository.lessons().take(8) }
    val lessonStars = remember(lessonBestScores, lessons) {
        lessons.associate { lesson ->
            lesson.id to starsForScore(lessonBestScores[lesson.id] ?: 0, lesson.starThresholds)
        }
    }
    val lockedLessonIds = remember(lessons, lessonStars) {
        lessons.filter { lesson ->
            lesson.prerequisiteIds.any { (lessonStars[it] ?: 0) == 0 }
        }.map { it.id }.toSet()
    }
    val progressTotal = activeLessonId
        ?.let { container.repository.lessonItemsFor(it).size.coerceAtLeast(1) }
        ?: 10

    fun openLesson(lessonId: String?) {
        activeLessonId = lessonId
        feedback = null
        solvedCount = 0
        sessionStars = 0
        questionStartedAt = System.currentTimeMillis()
        question = container.adaptiveEngine.nextQuestion(learnerStates, lessonId)
        tab = MainTab.LESSON
    }

    fun submitJudgement(judgement: Judgement) {
        val latencyMs = (System.currentTimeMillis() - questionStartedAt).coerceAtLeast(0L)
        val previous = learnerStates[judgement.itemId] ?: LearnerState(itemId = judgement.itemId)
        val updated = container.adaptiveEngine.recordResult(previous, judgement, latencyMs)
        learnerStates = learnerStates + (judgement.itemId to updated)
        store.saveLearnerState(updated)

        val lessonId = question.item.lessonId
        val thresholds = container.repository.getLesson(lessonId)?.starThresholds.orEmpty()
        if (lessonId.isNotBlank() && judgement.passed) {
            val oldBest = lessonBestScores[lessonId] ?: 0
            val newBest = maxOf(oldBest, judgement.score)
            if (newBest != oldBest) {
                lessonBestScores = lessonBestScores + (lessonId to newBest)
                store.saveLessonBestScores(lessonBestScores)
            }
            val gained = starsForScore(newBest, thresholds) - starsForScore(oldBest, thresholds)
            if (gained > 0) sessionStars += gained
        }
        if (activeLessonId == null && judgement.passed && !dailyChallengeDone) {
            dailyChallengeDone = true
            store.setDailyChallengeDone(true)
        }
        if (judgement.passed) solvedCount += 1
        feedback = judgement
    }

    fun runJudge(
        pcm: ShortArray? = null,
        userStrokes: List<List<Pair<Float, Float>>>? = null,
        exactAnswer: String? = null
    ) {
        if (feedback != null) return
        val result = container.judgePipeline.judge(
            item = question.item,
            question = question,
            pcm = pcm,
            userStrokes = userStrokes,
            exactAnswer = exactAnswer,
            rules = container.rules,
            toneScorer = container.toneScorer,
            asrJudge = container.asrJudge,
            strokeJudge = container.strokeJudge
        )
        submitJudgement(result)
    }

    fun advanceQuestion() {
        if (feedback == null) return
        feedback = null
        questionStartedAt = System.currentTimeMillis()
        question = container.adaptiveEngine.nextQuestion(learnerStates, activeLessonId)
    }

    // 展示判题反馈后自动进入下一题；也可点击反馈卡上的「下一题」提前推进
    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(1800L)
            advanceQuestion()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            when (tab) {
                MainTab.HOME -> HomeScreen(
                    onLessonClick = { lessonId ->
                        if (lessonId !in lockedLessonIds) openLesson(lessonId)
                    },
                    onDailyChallenge = { openLesson(null) },
                    onParentCenter = { tab = MainTab.PARENT },
                    lessons = lessons,
                    lessonStars = lessonStars,
                    lockedLessonIds = lockedLessonIds,
                    audioPlayer = container.audioRouter,
                    welcomeMessage = stringResource(R.string.home_welcome),
                    dailyChallengeDone = dailyChallengeDone
                )

                MainTab.LESSON -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (!micGranted) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(PinyinStarColors.PeachOrange.copy(alpha = 0.75f))
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "未授权麦克风，仍可玩点读 / 拼读 / 选卡 / 描红哦～",
                                    style = PinyinStarTypography.labelMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(4.dp))
                                TextButton(onClick = onRequestMic) {
                                    Text(
                                        text = "允许",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        color = PinyinStarColors.CaramelBrown
                                    )
                                }
                            }
                        }
                        LessonScreen(
                            question = question,
                            onAnswer = { answer -> runJudge(exactAnswer = answer) },
                            onFollowRead = { pcm -> runJudge(pcm = pcm) },
                            onTrace = { strokes -> runJudge(userStrokes = strokes) },
                            judgement = feedback,
                            onNext = { advanceQuestion() },
                            onBack = { tab = MainTab.HOME },
                            audioPlayer = container.audioRouter,
                            recorder = container.cmnPlayer,
                            toneScorer = container.toneScorer,
                            strokeJudge = container.strokeJudge,
                            speed = speed,
                            progressCurrent = (solvedCount + 1).coerceAtMost(progressTotal),
                            progressTotal = progressTotal,
                            starCount = sessionStars,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                MainTab.PARENT -> ParentScreen(
                    onBack = { tab = MainTab.HOME },
                    downloader = container.modelDownloader,
                    states = learnerStates,
                    lessonStars = lessonStars,
                    audioPlayer = container.audioRouter,
                    volume = volume,
                    speed = speed,
                    onVolumeChange = { newValue ->
                        volume = newValue
                        store.saveVolume(newValue)
                    },
                    onSpeedChange = { newValue ->
                        speed = newValue
                        store.saveSpeed(newValue)
                    }
                )
            }
        }

        // 底部导航：首页 / 练习 / 家长
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(PinyinStarColors.CreamWhite)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CandyButton(
                text = "首页",
                onClick = { tab = MainTab.HOME },
                containerColor = if (tab == MainTab.HOME) PinyinStarColors.SakuraPink else PinyinStarColors.BlushPink,
                fontSize = 16,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(32.dp))
            )
            CandyButton(
                text = "练习",
                onClick = {
                    if (tab != MainTab.LESSON) openLesson(activeLessonId)
                },
                containerColor = if (tab == MainTab.LESSON) PinyinStarColors.MintGreen else PinyinStarColors.BlushPink,
                fontSize = 16,
                modifier = Modifier.weight(1f)
            )
            CandyButton(
                text = "家长",
                onClick = { tab = MainTab.PARENT },
                containerColor = if (tab == MainTab.PARENT) PinyinStarColors.TaroPurple else PinyinStarColors.BlushPink,
                fontSize = 16,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

private fun starsForScore(score: Int, thresholds: List<Int>): Int = when {
    score >= (thresholds.getOrNull(2) ?: 95) -> 3
    score >= (thresholds.getOrNull(1) ?: 80) -> 2
    score >= (thresholds.getOrNull(0) ?: 60) -> 1
    else -> 0
}

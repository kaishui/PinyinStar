package com.pinyinstar.ui.screen

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.pinyinstar.audio.CmnAudioPlayer
import com.pinyinstar.core.AudioPlayerPort
import com.pinyinstar.core.ErrorTags
import com.pinyinstar.core.ItemType
import com.pinyinstar.core.Judgement
import com.pinyinstar.core.LessonQuestion
import com.pinyinstar.core.StrokeJudgePort
import com.pinyinstar.core.ToneScorerPort
import com.pinyinstar.engine.AdaptiveEngine
import com.pinyinstar.engine.EngineMarkers
import com.pinyinstar.engine.PinyinRules
import com.pinyinstar.ui.components.CandyButton
import com.pinyinstar.ui.components.ConfettiOverlay
import com.pinyinstar.ui.components.MascotMood
import com.pinyinstar.ui.components.MascotSprite
import com.pinyinstar.ui.components.MouthDiagram
import com.pinyinstar.ui.components.PinyinCard
import com.pinyinstar.ui.components.ProgressStarBar
import com.pinyinstar.ui.components.SpeakerIcon
import com.pinyinstar.ui.components.StarBurst
import com.pinyinstar.ui.components.StarIcon
import com.pinyinstar.ui.components.ToneCurve
import com.pinyinstar.ui.components.TraceCanvas
import com.pinyinstar.ui.theme.CandyNebulaBackground
import com.pinyinstar.ui.theme.PinyinStarColors
import com.pinyinstar.ui.theme.PinyinStarShapes
import com.pinyinstar.ui.theme.PinyinStarTypography
import com.pinyinstar.ui.theme.drawFivePointStar
import com.pinyinstar.ui.theme.drawFourPointStar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 核心互动练习屏。
 *
 * 按 [ItemType] 渲染 7 种题型；客观题通过 [onAnswer] 回传选项文本，
 * 跟读题录制 16kHz PCM 后通过 [onFollowRead] 回传，描红题通过 [onTrace] 回传归一化笔迹。
 * [audioPlayer] 注入 AudioRouter，[recorder] 注入 CmnAudioPlayer；
 * [toneScorer] / [strokeJudge] 可选注入用于跟读调型与笔顺的即时星级预览。
 */
@Composable
fun LessonScreen(
    question: LessonQuestion,
    onAnswer: (String?) -> Unit = {},
    onFollowRead: (ShortArray) -> Unit = {},
    onTrace: (List<List<Pair<Float, Float>>>) -> Unit = {},
    modifier: Modifier = Modifier,
    judgement: Judgement? = null,
    onNext: () -> Unit = {},
    onBack: () -> Unit = {},
    audioPlayer: AudioPlayerPort? = null,
    recorder: CmnAudioPlayer? = null,
    toneScorer: ToneScorerPort? = null,
    strokeJudge: StrokeJudgePort? = null,
    speed: Float = 1f,
    progressCurrent: Int = 1,
    progressTotal: Int = 10,
    starCount: Int = 0
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val ownedRecorder = remember(context) { CmnAudioPlayer(context) }
    DisposableEffect(recorder) {
        onDispose { if (recorder == null) ownedRecorder.release() }
    }
    val activeRecorder = recorder ?: ownedRecorder

    var micGranted by remember {
        mutableStateOf(
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> micGranted = granted }

    var showBurst by remember { mutableStateOf(false) }
    var showConfetti by remember { mutableStateOf(false) }
    LaunchedEffect(judgement) {
        val passed = judgement?.passed == true
        showBurst = passed
        showConfetti = passed
    }

    fun playTarget(atSpeed: Float = speed) {
        val audioId = question.targetAudioId
        if (!audioId.isNullOrBlank()) {
            audioPlayer?.playAudio(audioId, atSpeed)
        } else {
            audioPlayer?.speakText(question.targetText)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        CandyNebulaBackground {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 14.dp),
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
                        Text(
                            text = typeTitle(question.item.itemType),
                            style = PinyinStarTypography.headlineMedium,
                            fontSize = 24.sp
                        )
                        Text(
                            text = "第 $progressCurrent / $progressTotal 题 · 已收集 $starCount 颗星",
                            style = PinyinStarTypography.labelMedium
                        )
                    }
                    MascotSprite(
                        mood = when {
                            judgement == null -> MascotMood.Idle
                            judgement.passed -> MascotMood.Happy
                            else -> MascotMood.Encourage
                        },
                        size = 70.dp
                    )
                }

                Spacer(Modifier.height(8.dp))
                ProgressStarBar(
                    current = progressCurrent,
                    total = progressTotal,
                    modifier = Modifier.fillMaxWidth(),
                    label = null
                )
                Spacer(Modifier.height(12.dp))

                // 题干气泡
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(4.dp, PinyinStarShapes.Card, ambientColor = PinyinStarColors.SoftShadow)
                        .clip(PinyinStarShapes.Card)
                        .background(PinyinStarColors.PeachOrange.copy(alpha = 0.72f))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StarIcon(filled = true, size = 26.dp, color = PinyinStarColors.White)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = question.promptText,
                        style = PinyinStarTypography.titleMedium,
                        fontSize = 18.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(16.dp))

                // 题型主体
                when (question.item.itemType) {
                    ItemType.READ_CARD -> ReadCardBody(
                        question = question,
                        audioPlayer = audioPlayer,
                        speed = speed,
                        onAnswer = onAnswer
                    )
                    ItemType.TONE_DRILL -> ToneDrillBody(
                        question = question,
                        onAnswer = onAnswer,
                        onReplay = { playTarget() }
                    )
                    ItemType.BLEND -> BlendBody(
                        question = question,
                        onAnswer = onAnswer,
                        onReplay = { playTarget() }
                    )
                    ItemType.LISTEN_PICK -> ListenPickBody(
                        question = question,
                        audioPlayer = audioPlayer,
                        speed = speed,
                        onAnswer = onAnswer,
                        onReplay = { playTarget() }
                    )
                    ItemType.FOLLOW_READ -> FollowReadBody(
                        question = question,
                        audioPlayer = audioPlayer,
                        recorder = activeRecorder,
                        toneScorer = toneScorer,
                        speed = speed,
                        micGranted = micGranted,
                        onRequestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        mainHandler = mainHandler,
                        onRecorded = onFollowRead,
                        onReplay = { playTarget() }
                    )
                    ItemType.TRACE -> TraceBody(
                        question = question,
                        strokeJudge = strokeJudge,
                        onTrace = onTrace,
                        onReplay = { playTarget() }
                    )
                    ItemType.PICK_HANZI -> PickHanziBody(
                        question = question,
                        audioPlayer = audioPlayer,
                        speed = speed,
                        onAnswer = onAnswer,
                        onReplay = { playTarget() }
                    )
                }

                if (judgement != null) {
                    Spacer(Modifier.height(16.dp))
                    FeedbackCard(
                        question = question,
                        judgement = judgement,
                        onReplay = { playTarget(0.8f) },
                        onNext = onNext
                    )
                }
                Spacer(Modifier.height(28.dp))
            }
        }

        StarBurst(
            visible = showBurst,
            modifier = Modifier
                .align(Alignment.Center)
                .size(240.dp)
                .alpha(0.9f),
            onFinished = { showBurst = false }
        )
        ConfettiOverlay(
            visible = showConfetti,
            modifier = Modifier.fillMaxSize(),
            onFinished = { showConfetti = false }
        )
    }
}

/** CmnAudioPlayer.recordPcm 固定 16kHz 单声道采样率。 */
private const val PCM_SAMPLE_RATE = 16000

private fun typeTitle(type: ItemType): String = when (type) {
    ItemType.READ_CARD -> "点读小卡片"
    ItemType.TONE_DRILL -> "四声小火车"
    ItemType.BLEND -> "拼读积木屋"
    ItemType.LISTEN_PICK -> "听听找一找"
    ItemType.FOLLOW_READ -> "跟着读一读"
    ItemType.TRACE -> "描红小画家"
    ItemType.PICK_HANZI -> "看图选汉字"
}

// ---------------- 1. 点读卡 ----------------

@Composable
private fun ReadCardBody(
    question: LessonQuestion,
    audioPlayer: AudioPlayerPort?,
    speed: Float,
    onAnswer: (String?) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        PinyinCard(
            text = question.targetText,
            subtitle = "点一点小喇叭，跟着小嘴巴读",
            audioId = question.targetAudioId,
            audioPlayer = audioPlayer,
            speed = speed,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(PinyinStarShapes.Card)
                .background(PinyinStarColors.White)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MouthDiagram(open = true, rounded = question.targetText.length <= 2)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "口型小提示",
                    style = PinyinStarTypography.titleMedium,
                    fontSize = 17.sp
                )
                Text(
                    text = "看着小嘴巴，慢慢把音发饱满，不着急哦～",
                    style = PinyinStarTypography.labelMedium
                )
            }
        }
        if (question.options.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text("读一读，找到小精灵读的音：", style = PinyinStarTypography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            OptionGrid(options = question.options, onSelect = onAnswer)
        }
        Spacer(Modifier.height(12.dp))
        CandyButton(
            text = "我会读啦，下一关～",
            onClick = { onAnswer(question.targetText) },
            containerColor = PinyinStarColors.MintGreen,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

// ---------------- 2. 四声训练 ----------------

@Composable
private fun ToneDrillBody(
    question: LessonQuestion,
    onAnswer: (String?) -> Unit,
    onReplay: () -> Unit
) {
    val tones = if (question.options.size >= 2) {
        question.options.take(4)
    } else {
        val plain = PinyinRules.stripToneMarks(question.targetPlain ?: question.targetText)
        (1..4).map { PinyinRules.markTone(plain, it) }
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(PinyinStarShapes.Card)
                .background(PinyinStarColors.White)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CandyButton(
                text = "听示范",
                onClick = onReplay,
                containerColor = PinyinStarColors.PeachOrange,
                fontSize = 17,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(12.dp))
            ToneCurve(
                tone = question.targetTone ?: 1,
                animate = true,
                showLabel = false,
                highlight = true,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(14.dp))
        Text("它是第几声呀？点一点正确的音节：", style = PinyinStarTypography.titleMedium)
        Spacer(Modifier.height(10.dp))
        for (row in tones.chunked(2)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                row.forEach { option ->
                    val tone = toneOf(option)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp, vertical = 6.dp)
                            .heightIn(min = 110.dp)
                            .shadow(5.dp, PinyinStarShapes.Card, ambientColor = PinyinStarColors.SoftShadow)
                            .clip(PinyinStarShapes.Card)
                            .background(PinyinStarColors.BlushPink)
                            .border(2.dp, PinyinStarColors.SakuraPink, PinyinStarShapes.Card)
                            .clickable { onAnswer(option) }
                            .padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = option,
                            style = PinyinStarTypography.headlineMedium,
                            fontSize = 28.sp
                        )
                        ToneCurve(tone = tone, animate = false, showLabel = false)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

private fun toneOf(text: String): Int = when {
    text.any { it in "āēīōūǖ" } -> 1
    text.any { it in "áéíóúǘ" } -> 2
    text.any { it in "ǎěǐǒǔǚ" } -> 3
    text.any { it in "àèìòùǜ" } -> 4
    else -> 1
}

// ---------------- 3. 拼读积木 ----------------

@Composable
private fun BlendBody(
    question: LessonQuestion,
    onAnswer: (String?) -> Unit,
    onReplay: () -> Unit
) {
    val plain = PinyinRules.stripToneMarks(question.targetPlain ?: question.targetText)
    val split = PinyinRules.splitSyllable(plain)
    val targetInitial = split.first.orEmpty()
    val targetFinal = split.second

    val optionSplits = question.options.map { option ->
        PinyinRules.splitSyllable(PinyinRules.stripToneMarks(option))
    }
    val initials = ((optionSplits.mapNotNull { it.first } + listOf(targetInitial))
        .filter { it.isNotBlank() }.distinct()).take(4)
    val finals = ((optionSplits.map { it.second } + listOf(targetFinal))
        .filter { it.isNotBlank() }.distinct()).take(4)

    var chosenInitial by remember(question.item.id) { mutableStateOf<String?>(null) }
    var chosenFinal by remember(question.item.id) { mutableStateOf<String?>(null) }
    val composed = if (chosenInitial != null && chosenFinal != null) {
        chosenInitial!! + PinyinRules.applyURule(chosenInitial!!, chosenFinal!!)
    } else null

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 拼读结果槽
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp)
                .clip(PinyinStarShapes.Card)
                .background(PinyinStarColors.White)
                .border(2.dp, PinyinStarColors.MintGreen, PinyinStarShapes.Card),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = composed ?: "把声母和韵母拖上来，拼一拼吧～",
                style = if (composed == null) PinyinStarTypography.bodyLarge else PinyinStarTypography.displayMedium,
                fontSize = if (composed == null) 17.sp else 38.sp,
                color = if (composed == null) PinyinStarColors.MutedBrown else PinyinStarColors.CaramelBrown
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("声母积木", style = PinyinStarTypography.titleMedium, fontSize = 16.sp)
            Spacer(Modifier.width(8.dp))
            Text("+", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = PinyinStarColors.SakuraDeep)
            Spacer(Modifier.width(8.dp))
            Text("韵母积木", style = PinyinStarTypography.titleMedium, fontSize = 16.sp)
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                for (ini in initials) {
                    BlendBlock(
                        text = ini,
                        tint = PinyinStarColors.SakuraPink,
                        selected = chosenInitial == ini,
                        onPick = { chosenInitial = ini },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                for (fin in finals) {
                    BlendBlock(
                        text = fin,
                        tint = PinyinStarColors.TaroPurple,
                        selected = chosenFinal == fin,
                        onPick = { chosenFinal = fin },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        CandyButton(
            text = "拼好啦，读一读",
            onClick = {
                if (composed != null) onAnswer(composed)
            },
            enabled = composed != null,
            containerColor = PinyinStarColors.MintGreen,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        CandyButton(
            text = "听一听正确读音",
            onClick = onReplay,
            containerColor = PinyinStarColors.PeachOrange,
            fontSize = 17,
            modifier = Modifier.fillMaxWidth()
        )
        if (question.options.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text("也可以直接点选答案：", style = PinyinStarTypography.labelMedium)
            Spacer(Modifier.height(6.dp))
            OptionGrid(options = question.options, onSelect = onAnswer)
        }
    }
}

/** 支持「点选」与「向上拖入拼读槽」两种手势的拼音积木。 */
@Composable
private fun BlendBlock(
    text: String,
    tint: Color,
    selected: Boolean,
    onPick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var lifted by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .heightIn(min = 68.dp)
            .offset { IntOffset(dragOffset.x.roundToInt(), dragOffset.y.roundToInt()) }
            .shadow(5.dp, PinyinStarShapes.Card, ambientColor = PinyinStarColors.SoftShadow)
            .clip(PinyinStarShapes.Card)
            .background(if (selected) PinyinStarColors.MintSoft else tint.copy(alpha = 0.45f))
            .border(
                2.dp,
                if (selected || lifted) PinyinStarColors.MintDeep else tint,
                PinyinStarShapes.Card
            )
            .clickable(onClick = onPick)
            .pointerInput(text) {
                detectDragGestures(
                    onDragStart = { dragOffset = Offset.Zero; lifted = false },
                    onDrag = { change, amount ->
                        change.consume()
                        dragOffset += amount
                        if (dragOffset.y < -36f) lifted = true
                    },
                    onDragEnd = {
                        if (lifted) onPick()
                        lifted = false
                        dragOffset = Offset.Zero
                    },
                    onDragCancel = {
                        lifted = false
                        dragOffset = Offset.Zero
                    }
                )
            }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = PinyinStarTypography.headlineMedium,
            fontSize = 28.sp,
            color = PinyinStarColors.CaramelBrown
        )
    }
}

// ---------------- 4. 听音选卡 ----------------

@Composable
private fun ListenPickBody(
    question: LessonQuestion,
    audioPlayer: AudioPlayerPort?,
    speed: Float,
    onAnswer: (String?) -> Unit,
    onReplay: () -> Unit
) {
    var slowMode by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(120.dp)
                .shadow(8.dp, CircleShape, ambientColor = PinyinStarColors.SoftShadow)
                .clip(CircleShape)
                .background(PinyinStarColors.SakuraPink)
                .clickable {
                    if (!question.targetAudioId.isNullOrBlank()) {
                        audioPlayer?.playAudio(question.targetAudioId, if (slowMode) 0.7f else speed)
                    } else {
                        audioPlayer?.speakText(question.targetText)
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                SpeakerIcon(color = PinyinStarColors.CaramelBrown, sounding = true)
                Text(
                    text = "点我播放",
                    color = PinyinStarColors.CaramelBrown,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row {
            CandyButton(
                text = "再听一遍",
                onClick = onReplay,
                containerColor = PinyinStarColors.PeachOrange,
                fontSize = 16,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            CandyButton(
                text = if (slowMode) "慢速中 ✓" else "慢一点听",
                onClick = {
                    slowMode = !slowMode
                    if (!question.targetAudioId.isNullOrBlank()) {
                        audioPlayer?.playAudio(question.targetAudioId, if (slowMode) 0.7f else speed)
                    } else {
                        audioPlayer?.speakText(question.targetText)
                    }
                },
                containerColor = PinyinStarColors.TaroPurple,
                fontSize = 16,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(14.dp))
        Text("听一听，点出正确的卡片：", style = PinyinStarTypography.titleMedium)
        Spacer(Modifier.height(8.dp))
        OptionGrid(
            options = question.options.ifEmpty { listOf(question.targetText) },
            onSelect = onAnswer,
            fontSize = 30
        )
    }
}

// ---------------- 5. 跟读评测 ----------------

@Composable
private fun FollowReadBody(
    question: LessonQuestion,
    audioPlayer: AudioPlayerPort?,
    recorder: CmnAudioPlayer,
    toneScorer: ToneScorerPort?,
    speed: Float,
    micGranted: Boolean,
    onRequestPermission: () -> Unit,
    mainHandler: Handler,
    onRecorded: (ShortArray) -> Unit,
    onReplay: () -> Unit
) {
    var isRecording by remember { mutableStateOf(false) }
    var level by remember { mutableStateOf(0f) }
    var hint by remember { mutableStateOf<String?>(null) }
    var recordJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        onDispose { recordJob?.cancel() }
    }

    fun startRecording() {
        if (!micGranted) {
            onRequestPermission()
            hint = "先允许使用麦克风，小精灵才能听到你哦～"
            return
        }
        if (isRecording) return
        isRecording = true
        level = 0f
        hint = "正在认真听你读，读完松开手指吧～"
        recordJob = scope.launch(Dispatchers.IO) {
            val pcm = recorder.recordPcm(2200) { newLevel ->
                mainHandler.post { level = newLevel }
            }
            withContext(Dispatchers.Main) {
                isRecording = false
                level = 0f
                if (pcm.isEmpty()) {
                    hint = "声音有点小哦，靠近话筒再读一次吧～"
                } else {
                    hint = "录好啦，小精灵正在给你打星星～"
                    onRecorded(pcm)
                    val targetTone = question.targetTone
                    if (toneScorer != null && targetTone != null && targetTone in 1..4) {
                        // 仅在注入评分端口时给出轻量调型预览，最终判分以 JudgePipeline 为准
                        val preview = toneScorer.score(pcm, PCM_SAMPLE_RATE, targetTone)
                        if (preview > 0f) {
                            hint = "调型预览 ${preview.toInt()} 分，看看老师的星级反馈吧～"
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        PinyinCard(
            text = question.targetText,
            subtitle = "先听示范，再按住话筒读一读",
            audioId = question.targetAudioId,
            audioPlayer = audioPlayer,
            speed = speed,
            modifier = Modifier.fillMaxWidth(),
            showSpeaker = false,
            minHeight = 120.dp
        )
        Spacer(Modifier.height(10.dp))
        CandyButton(
            text = "听一听示范读音",
            onClick = onReplay,
            containerColor = PinyinStarColors.PeachOrange,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(18.dp))
        // 按住录音按钮 + 声波
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .shadow(8.dp, CircleShape, ambientColor = PinyinStarColors.SoftShadow)
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                if (isRecording) PinyinStarColors.MintGreen else PinyinStarColors.SakuraPink,
                                if (isRecording) PinyinStarColors.MintDeep else PinyinStarColors.SakuraDeep
                            )
                        )
                    )
                    // key 绑定 micGranted：授权状态变化后重建手势协程，避免旧闭包读到未授权的旧值
                    .pointerInput(micGranted) {
                        detectTapGestures(
                            onPress = {
                                startRecording()
                                tryAwaitRelease()
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    MicIcon(color = PinyinStarColors.CaramelBrown)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (isRecording) "录音中…" else "按住说话",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = PinyinStarColors.CaramelBrown
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Canvas(modifier = Modifier.size(width = 180.dp, height = 34.dp)) {
                val c = PinyinStarColors
                for (i in 0 until 12) {
                    val barHeight = if (isRecording) {
                        6f + level * 26f * (0.55f + 0.45f * kotlin.math.sin(i * 1.3f + level * 8f))
                    } else 6f
                    val x = size.width * (i + 0.5f) / 12f
                    drawLine(
                        color = c.TaroPurple.copy(alpha = if (isRecording) 0.9f else 0.4f),
                        start = Offset(x, size.height / 2f - barHeight / 2f),
                        end = Offset(x, size.height / 2f + barHeight / 2f),
                        strokeWidth = 6.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
            if (!hint.isNullOrBlank()) {
                Text(
                    text = hint!!,
                    style = PinyinStarTypography.labelMedium,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/** 麦克风自绘图标。 */
@Composable
private fun MicIcon(color: Color) {
    Canvas(modifier = Modifier.size(38.dp)) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.34f, h * 0.10f),
            size = Size(w * 0.32f, h * 0.52f),
            cornerRadius = CornerRadius(w * 0.16f)
        )
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.20f, h * 0.38f),
            size = Size(w * 0.60f, h * 0.42f),
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        )
        drawLine(
            color = color,
            start = Offset(w * 0.50f, h * 0.80f),
            end = Offset(w * 0.50f, h * 0.94f),
            strokeWidth = 3.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

// ---------------- 6. 描红手写 ----------------

@Composable
private fun TraceBody(
    question: LessonQuestion,
    strokeJudge: StrokeJudgePort?,
    onTrace: (List<List<Pair<Float, Float>>>) -> Unit,
    onReplay: () -> Unit
) {
    val template = AdaptiveEngine.strokeTemplateOf(question)
    var previewScore by remember(question.item.id) { mutableStateOf<Float?>(null) }
    val scope = rememberCoroutineScope()

    Column(modifier = Modifier.fillMaxWidth()) {
        TraceCanvas(
            guideText = question.targetText,
            templateJson = template,
            modifier = Modifier.fillMaxWidth(),
            onSubmit = { strokes ->
                onTrace(strokes)
                if (strokeJudge != null && template != null) {
                    scope.launch(Dispatchers.Default) {
                        previewScore = strokeJudge.score(strokes, template)
                    }
                }
            }
        )
        if (previewScore != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "笔顺小预览：${previewScore!!.toInt()} 分 · 一笔一笔慢慢写最棒啦～",
                style = PinyinStarTypography.labelMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(10.dp))
        CandyButton(
            text = "再听一遍读音",
            onClick = onReplay,
            containerColor = PinyinStarColors.PeachOrange,
            fontSize = 17,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

// ---------------- 7. 看图选字 ----------------

@Composable
private fun PickHanziBody(
    question: LessonQuestion,
    audioPlayer: AudioPlayerPort?,
    speed: Float,
    onAnswer: (String?) -> Unit,
    onReplay: () -> Unit
) {
    val emoji = emojiForHanzi(question.targetText)
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 168.dp)
                .clip(PinyinStarShapes.Card)
                .background(PinyinStarColors.MintSoft)
                .border(3.dp, PinyinStarColors.MintGreen, PinyinStarShapes.Card)
                .clickable {
                    if (!question.targetAudioId.isNullOrBlank()) {
                        audioPlayer?.playAudio(question.targetAudioId, speed)
                    } else {
                        audioPlayer?.speakText(question.targetText)
                    }
                }
                .padding(12.dp),
            contentAlignment = Alignment.Center
        ) {
            if (emoji != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(text = emoji, fontSize = 72.sp)
                    Text(
                        text = "看一看，这幅小画读什么？点一下还能听读音哦",
                        style = PinyinStarTypography.labelMedium
                    )
                }
            } else {
                PicturePlaceholder(onReplay = onReplay)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("选出对应的汉字：", style = PinyinStarTypography.titleMedium)
        Spacer(Modifier.height(8.dp))
        OptionGrid(
            options = question.options.ifEmpty { listOf(question.targetText) },
            onSelect = onAnswer,
            fontSize = 34
        )
    }
}

@Composable
private fun PicturePlaceholder(onReplay: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(modifier = Modifier.size(120.dp)) {
            val c = PinyinStarColors
            drawCircle(c.PeachOrange, radius = size.minDimension * 0.20f, center = Offset(size.width * 0.76f, size.height * 0.24f))
            drawOval(
                color = c.MintGreen,
                topLeft = Offset(-size.width * 0.2f, size.height * 0.58f),
                size = Size(size.width * 0.9f, size.height * 0.6f)
            )
            drawOval(
                color = c.MintDeep.copy(alpha = 0.65f),
                topLeft = Offset(size.width * 0.38f, size.height * 0.62f),
                size = Size(size.width * 0.85f, size.height * 0.55f)
            )
            drawFourPointStar(Offset(size.width * 0.30f, size.height * 0.36f), 12f, c.SakuraPink)
            drawFivePointStar(Offset(size.width * 0.56f, size.height * 0.44f), 9f, c.TaroPurple)
        }
        Text(
            text = "小精灵画了一幅画，点卡片听一听～",
            style = PinyinStarTypography.labelMedium
        )
    }
}

private fun emojiForHanzi(char: String): String? = when (char.trim()) {
    "一" -> "1️⃣"; "二" -> "2️⃣"; "三" -> "3️⃣"; "四" -> "4️⃣"; "五" -> "5️⃣"
    "八" -> "✌️"; "人" -> "🧍"; "大" -> "🐘"; "小" -> "🐣"; "上" -> "⬆️"; "下" -> "⬇️"
    "口" -> "👄"; "手" -> "✋"; "目" -> "👀"; "耳" -> "👂"; "日" -> "☀️"; "月" -> "🌙"
    "水" -> "💧"; "火" -> "🔥"; "山" -> "⛰️"; "木" -> "🌳"; "花" -> "🌸"; "草" -> "🌿"
    "云" -> "☁️"; "雨" -> "🌧️"; "风" -> "🍃"; "鸟" -> "🐦"; "鱼" -> "🐟"; "猫" -> "🐱"
    "狗" -> "🐶"; "天" -> "🌤️"; "中" -> "🎯"; "门" -> "🚪"; "米" -> "🍚"; "马" -> "🐴"
    "牛" -> "🐮"; "羊" -> "🐑"; "虫" -> "🐛"; "星" -> "⭐"; "心" -> "❤️"; "家" -> "🏠"
    else -> null
}

// ---------------- 通用选项网格 ----------------

@Composable
private fun OptionGrid(
    options: List<String>,
    onSelect: (String) -> Unit,
    fontSize: Int = 26
) {
    for (row in options.chunked(2)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            for (option in row) {
                CandyButton(
                    text = option,
                    onClick = { onSelect(option) },
                    containerColor = PinyinStarColors.BlushPink,
                    fontSize = fontSize,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 72.dp)
                )
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

// ---------------- 判题反馈卡 ----------------

@Composable
private fun FeedbackCard(
    question: LessonQuestion,
    judgement: Judgement,
    onReplay: () -> Unit,
    onNext: () -> Unit
) {
    val passed = judgement.passed
    val stars = when {
        judgement.score >= 95 -> 3
        judgement.score >= 80 -> 2
        judgement.score >= 60 -> 1
        else -> 0
    }
    val explanation = judgement.nextHint ?: displayExplanation(question.explanation)
    val cardBg = if (passed) PinyinStarColors.MintSoft else PinyinStarColors.PeachOrange.copy(alpha = 0.65f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(8.dp, PinyinStarShapes.Panel, ambientColor = PinyinStarColors.SoftShadow)
            .clip(PinyinStarShapes.Panel)
            .background(cardBg)
            .border(2.dp, if (passed) PinyinStarColors.MintDeep else PinyinStarColors.PeachDeep, PinyinStarShapes.Panel)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        MascotSprite(
            mood = if (passed) MascotMood.Happy else MascotMood.Encourage,
            size = 84.dp
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (passed) "太棒啦，小精灵为你鼓掌！" else "没关系，再练一次就更棒啦～",
            style = PinyinStarTypography.headlineMedium,
            fontSize = 22.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.Center) {
            for (i in 1..3) {
                StarIcon(filled = i <= stars, size = 34.dp, color = PinyinStarColors.PeachDeep)
                if (i < 3) Spacer(Modifier.width(6.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "得分 ${judgement.score}",
            style = PinyinStarTypography.titleMedium
        )
        if (judgement.toneScore != null || judgement.phoneScore != null) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                judgement.toneScore?.let {
                    ScoreStars(label = "调型", score = it)
                }
                judgement.phoneScore?.let {
                    ScoreStars(label = "声韵", score = it)
                }
            }
        }
        if (judgement.errorTags.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                for (tag in judgement.errorTags.take(3)) {
                    Text(
                        text = tagLabel(tag),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = PinyinStarColors.CaramelBrown,
                        modifier = Modifier
                            .padding(horizontal = 5.dp)
                            .clip(PinyinStarShapes.Chip)
                            .background(PinyinStarColors.White)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }
        if (!explanation.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = explanation,
                style = PinyinStarTypography.bodyMedium,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            CandyButton(
                text = "示范重听",
                onClick = onReplay,
                containerColor = PinyinStarColors.PeachOrange,
                fontSize = 17,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            CandyButton(
                text = "下一题 →",
                onClick = onNext,
                containerColor = PinyinStarColors.MintGreen,
                fontSize = 17,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ScoreStars(label: String, score: Float) {
    val count = when {
        score >= 90f -> 5
        score >= 80f -> 4
        score >= 70f -> 3
        score >= 55f -> 2
        score > 0f -> 1
        else -> 0
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = "$label ${score.toInt()} 分", style = PinyinStarTypography.labelMedium)
        Spacer(Modifier.height(2.dp))
        Row {
            for (i in 1..5) {
                StarIcon(filled = i <= count, size = 18.dp)
            }
        }
    }
}

private fun displayExplanation(text: String?): String? {
    if (text.isNullOrBlank()) return null
    if (text.startsWith(EngineMarkers.STROKE_TEMPLATE_PREFIX)) {
        return "沿着淡紫色的小路径，一笔一笔慢慢描哦～"
    }
    return text
}

private fun tagLabel(tag: String): String = when (tag) {
    ErrorTags.TONE_ERROR -> "声调再练练"
    ErrorTags.INITIAL_CONFUSION -> "声母要分清"
    ErrorTags.FINAL_CONFUSION -> "韵母要分清"
    ErrorTags.RETROFLEX -> "翘舌音"
    ErrorTags.FRONT_BACK_NASAL -> "前后鼻音"
    ErrorTags.U_VS_U -> "u 和 ü"
    ErrorTags.STROKE_ORDER -> "笔顺"
    ErrorTags.LOW_CONFIDENCE -> "声音再大一点"
    else -> "再试一次"
}

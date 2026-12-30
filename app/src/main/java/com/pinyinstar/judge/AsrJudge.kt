package com.pinyinstar.judge

import com.pinyinstar.core.AsrJudgePort
import com.pinyinstar.core.ErrorTags
import com.pinyinstar.core.Thresholds
import com.pinyinstar.core.ToneScorerPort
import com.pinyinstar.engine.PinyinRules

/** 离线 ASR 识别结果。confidence 为 0..1，未知时默认 1f。 */
data class AsrResult(val text: String, val confidence: Float = 1f)

/** 可注入的离线 ASR 后端。无模型时返回 null，由上层降级处理。 */
interface AsrBackend {
    fun recognize(pcm: ShortArray, sampleRate: Int): AsrResult?
}

/** 空后端：无 sherpa-onnx AAR / 模型时的优雅降级实现。 */
class NoopBackend : AsrBackend {
    override fun recognize(pcm: ShortArray, sampleRate: Int): AsrResult? = null
}

/**
 * 通过反射封装 sherpa-onnx 中文离线 ASR（Paraformer / Zipformer INT8）。
 * 无 AAR 或无模型文件时 [recognize] 返回 null，绝不抛异常。
 */
class SherpaOnnxBackend(
    private val modelDir: String = "",
    private val tokensPath: String = "",
    private val numThreads: Int = 2
) : AsrBackend {

    private val recognizer: Any? by lazy { createRecognizer() }

    fun isAvailable(): Boolean = recognizer != null

    override fun recognize(pcm: ShortArray, sampleRate: Int): AsrResult? {
        val rec = recognizer ?: return null
        return try {
            val createStream = rec.javaClass.getMethod("createStream")
            val stream = createStream.invoke(rec) ?: return null
            val streamClass = stream.javaClass
            val floatPcm = FloatArray(pcm.size) { pcm[it] / 32768f }
            val accepted = invokeAcceptWaveform(stream, sampleRate, floatPcm, pcm)
            if (!accepted) return null

            rec.javaClass.getMethod("decode", streamClass).invoke(rec, stream)
            val result = rec.javaClass.getMethod("getResult", streamClass).invoke(rec, stream) ?: return null
            val text = readString(result, "text")
            if (text.isNullOrBlank()) return null
            val confidence = readFloat(result, "confidence") ?: 1f
            AsrResult(text.trim(), confidence.coerceIn(0f, 1f))
        } catch (t: Throwable) {
            null
        }
    }

    private fun invokeAcceptWaveform(
        stream: Any,
        sampleRate: Int,
        floatPcm: FloatArray,
        shortPcm: ShortArray
    ): Boolean {
        val candidates = listOf(
            { call(stream.javaClass.getMethod("acceptWaveform", Int::class.javaPrimitiveType, FloatArray::class.java),
                stream, sampleRate, floatPcm) },
            { call(stream.javaClass.getMethod("acceptWaveform", Int::class.javaPrimitiveType, ShortArray::class.java),
                stream, sampleRate, shortPcm) },
            { call(stream.javaClass.getMethod("acceptWaveform", FloatArray::class.java), stream, floatPcm) },
            { call(stream.javaClass.getMethod("acceptWaveform", ShortArray::class.java), stream, shortPcm) }
        )
        for (candidate in candidates) {
            try {
                candidate()
                return true
            } catch (_: Throwable) {
                // 尝试下一种签名
            }
        }
        return false
    }

    private fun call(method: java.lang.reflect.Method, receiver: Any, vararg args: Any?) {
        method.invoke(receiver, *args)
    }

    private fun createRecognizer(): Any? = try {
        val configClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizerConfig")
        val config = buildConfig(configClass)
        if (config != null) {
            val recClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
            try {
                recClass.getConstructor(configClass).newInstance(config)
            } catch (_: Throwable) {
                recClass.getMethod("create", configClass).invoke(null, config)
            }
        } else {
            null
        }
    } catch (_: Throwable) {
        try {
            val legacy = Class.forName("com.k2fsa.sherpa.onnx.SherpaOnnxOfflineRecognizer")
            legacy.getConstructor(String::class.java, String::class.java, Int::class.java)
                .newInstance(modelDir, tokensPath, numThreads)
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildConfig(configClass: Class<*>): Any? {
        // 优先 Builder 模式（sherpa-onnx Android 常见形态）
        try {
            val builder = try {
                configClass.getMethod("builder").invoke(null)
            } catch (_: Throwable) {
                Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizerConfig\$Builder")
                    .getConstructor().newInstance()
            }
            setStringIfPresent(builder, "setParaformerEncoderModel", "$modelDir/paraformer-encoder.int8.onnx")
            setStringIfPresent(builder, "setParaformerDecoderModel", "$modelDir/paraformer-decoder.int8.onnx")
            setStringIfPresent(builder, "setZipformer2EncoderModel", "$modelDir/zipformer2-encoder.int8.onnx")
            setStringIfPresent(builder, "setZipformer2DecoderModel", "$modelDir/zipformer2-decoder.int8.onnx")
            setStringIfPresent(builder, "setTokens", tokensPath.ifBlank { "$modelDir/tokens.txt" })
            setStringIfPresent(builder, "setModelDir", modelDir)
            setIntIfPresent(builder, "setNumThreads", numThreads)
            setIntIfPresent(builder, "setSampleRate", 16000)
            return builder.javaClass.getMethod("build").invoke(builder)
        } catch (_: Throwable) {
            // 退回直接构造
        }
        return try {
            configClass.getConstructor(String::class.java, String::class.java, Int::class.java)
                .newInstance(modelDir, tokensPath, numThreads)
        } catch (_: Throwable) {
            try {
                configClass.getConstructor().newInstance()
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun setStringIfPresent(target: Any, methodName: String, value: String) {
        try {
            target.javaClass.getMethod(methodName, String::class.java).invoke(target, value)
        } catch (_: Throwable) {
            // 该版本无此 setter
        }
    }

    private fun setIntIfPresent(target: Any, methodName: String, value: Int) {
        try {
            target.javaClass.getMethod(methodName, Int::class.javaPrimitiveType).invoke(target, value)
        } catch (_: Throwable) {
            // 该版本无此 setter
        }
    }

    private fun readString(obj: Any, fieldName: String): String? {
        try {
            val value = obj.javaClass.getMethod("get" + fieldName.replaceFirstChar { it.uppercaseChar() }).invoke(obj)
            if (value is String) return value
        } catch (_: Throwable) {
            // 尝试字段
        }
        return try {
            obj.javaClass.getDeclaredField(fieldName).apply { isAccessible = true }.get(obj) as? String
        } catch (_: Throwable) {
            null
        }
    }

    private fun readFloat(obj: Any, fieldName: String): Float? {
        try {
            val value = obj.javaClass.getMethod("get" + fieldName.replaceFirstChar { it.uppercaseChar() }).invoke(obj)
            if (value is Number) return value.toFloat()
        } catch (_: Throwable) {
            // 尝试字段
        }
        return try {
            (obj.javaClass.getDeclaredField(fieldName).apply { isAccessible = true }.get(obj) as? Number)?.toFloat()
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * 声韵判分端口实现：ASR 文本经 PinyinRules 归一化后与目标 targetPlain 比对，
 * 完全一致高分，局部声母/韵母差异按 errorTagFor 归类并给部分分；声调由 ToneScorer 补充。
 *
 * 置信度 < 0.6 或音频过短（< 180ms）或后端未就绪时返回 Pair(0f, [LOW_CONFIDENCE])，
 * 保证上层不误判错。
 */
class AsrJudge(
    private val backend: AsrBackend = defaultBackend(),
    private val rules: PinyinRules = PinyinRules,
    private val toneScorer: ToneScorerPort? = null,
    private val targetTone: Int = 0,
    private val hanziPinyin: Map<String, List<String>> = DEFAULT_HANZI_PINYIN
) : AsrJudgePort {

    override fun score(pcm: ShortArray, sampleRate: Int, targetPlain: String): Pair<Float, List<String>> {
        val target = normalize(targetPlain)
        if (sampleRate <= 0 || pcm.size < sampleRate * MIN_AUDIO_SECONDS || target.isEmpty()) {
            return 0f to listOf(ErrorTags.LOW_CONFIDENCE)
        }
        val result = try {
            backend.recognize(pcm, sampleRate)
        } catch (_: Throwable) {
            null
        }
        if (result == null || result.text.isBlank() || result.confidence < CONFIDENCE_GATE) {
            return 0f to listOf(ErrorTags.LOW_CONFIDENCE)
        }

        val candidates = toPinyinCandidates(result.text)
        if (candidates.isEmpty()) return 0f to listOf(ErrorTags.LOW_CONFIDENCE)

        var bestScore = -1f
        var bestTag = ""
        for (candidate in candidates) {
            val current = candidateScore(target, candidate)
            if (current.first > bestScore) {
                bestScore = current.first
                bestTag = current.second
            }
        }
        if (bestScore < 0f) return 0f to listOf(ErrorTags.LOW_CONFIDENCE)

        val tags = ArrayList<String>()
        if (bestTag.isNotBlank() && bestTag != ErrorTags.LOW_CONFIDENCE) tags.add(bestTag)

        if (toneScorer != null && targetTone in 1..4) {
            val tone = try {
                toneScorer.score(pcm, sampleRate, targetTone)
            } catch (_: Throwable) {
                0f
            }
            if (tone <= 0f) return 0f to listOf(ErrorTags.LOW_CONFIDENCE)
            if (tone < Thresholds.TONE_FAIL) tags.add(ErrorTags.TONE_ERROR)
        }
        return bestScore.coerceIn(0f, 100f) to tags.distinct()
    }

    /** 单音节差异的部分分与错误标签。 */
    private fun candidateScore(target: String, candidate: String): Pair<Float, String> {
        if (target == candidate) return 100f to ""
        val tag = rules.errorTagFor(target, candidate)
        if (tag == ErrorTags.LOW_CONFIDENCE) return -1f to tag
        val score = when (tag) {
            ErrorTags.TONE_ERROR -> 65f
            ErrorTags.RETROFLEX, ErrorTags.FRONT_BACK_NASAL, ErrorTags.U_VS_U -> 45f
            ErrorTags.INITIAL_CONFUSION, ErrorTags.FINAL_CONFUSION -> 55f
            else -> 20f
        }
        return score to tag
    }

    /** ASR 文本（汉字或拼音）→ 候选无声调拼音列表。 */
    private fun toPinyinCandidates(text: String): List<String> {
        val cleaned = text.trim()
        val hasLatin = cleaned.any { it.isAsciiLetter() }
        if (hasLatin) {
            return cleaned.lowercase()
                .split(Regex("[^a-züv]+"))
                .map { normalize(it) }
                .filter { it.length in 1..8 }
                .distinct()
        }
        val readings = ArrayList<List<String>>()
        for (ch in cleaned) {
            val mapped = hanziPinyin[ch.toString()]
            if (!mapped.isNullOrEmpty()) readings.add(mapped.map { normalize(it) })
        }
        if (readings.isEmpty()) return emptyList()
        // 多音字最多展开前 4 个候选，避免组合爆炸
        var combos = listOf("")
        for (group in readings.take(4)) {
            combos = combos.flatMap { prefix -> group.map { prefix + it } }
        }
        return combos.distinct()
    }

    private fun normalize(value: String): String =
        rules.stripToneMarks(value.trim().lowercase()).replace('v', 'ü')

    private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

    companion object {
        const val CONFIDENCE_GATE = 0.6f
        const val MIN_AUDIO_SECONDS = 0.18f

        /** 有 sherpa-onnx AAR/模型时启用反射后端，否则自动降级为空后端。 */
        fun defaultBackend(): AsrBackend = try {
            val backend = SherpaOnnxBackend()
            if (backend.isAvailable()) backend else NoopBackend()
        } catch (_: Throwable) {
            NoopBackend()
        }

        /** 由 pinyin_seed.json hanzi[] 与 syllables[] 导出的离线字→拼音表。 */
        val DEFAULT_HANZI_PINYIN: Map<String, List<String>> by lazy { parseHanziTable(HANZI_TABLE_DATA) }

        private fun parseHanziTable(data: String): Map<String, List<String>> {
            val map = HashMap<String, List<String>>()
            for (entry in data.split(';')) {
                val parts = entry.split('=')
                if (parts.size == 2 && parts[0].isNotEmpty()) {
                    map[parts[0]] = parts[1].split(',')
                }
            }
            return map
        }

        private const val HANZI_TABLE_DATA =
            "八=ba;拔=ba;把=ba;爸=ba;播=bo;伯=bo;跛=bo;薄=bo;掰=bai;白=bai;百=bai;拜=bai;杯=bei;被=bei;包=bao;雹=bao;保=bao;抱=bao;班=ban;板=ban;办=ban;奔=ben;笨=ben;帮=bang;绑=bang;棒=bang;崩=beng;蹦=beng;逼=bi;鼻=bi;笔=bi;币=bi;憋=bie;别=bie;标=biao;表=biao;边=bian;扁=bian;变=bian;宾=bin;兵=bing;丙=bing;病=bing;补=bu;布=bu;趴=pa;爬=pa;怕=pa;坡=po;婆=po;破=po;拍=pai;排=pai;摆=pai;派=pai;陪=pei;配=pei;抛=pao;刨=pao;跑=pao;泡=pao;攀=pan;盘=pan;判=pan;喷=pen;盆=pen;旁=pang;胖=pang;" +
            "朋=peng;碰=peng;批=pi;皮=pi;匹=pi;屁=pi;飘=piao;漂=piao;票=piao;篇=pian;便=pian;片=pian;拼=pin;贫=pin;品=pin;平=ping;凭=ping;聘=ping;铺=pu;葡=pu;普=pu;瀑=pu;妈=ma;麻=ma;马=ma;骂=ma;摸=mo;摩=mo;抹=mo;磨=mo;埋=mai;买=mai;卖=mai;没=mei;美=mei;妹=mei;猫=mao;毛=mao;卯=mao;帽=mao;蛮=man;满=man;慢=man;闷=men;门=men;忙=mang;蒙=meng;梦=meng;迷=mi;米=mi;密=mi;咩=mie;灭=mie;苗=miao;秒=miao;妙=miao;棉=mian;免=mian;面=mian;民=min;敏=min;明=ming;命=ming;谬=miu;母=mu;木=mu;" +
            "发=fa;罚=fa;法=fa;佛=fo;夫=fu;扶=fu;府=fu;父=fu;翻=fan;烦=fan;反=fan;饭=fan;分=fen;坟=fen;粉=fen;份=fen;方=fang;房=fang;访=fang;放=fang;风=feng;逢=feng;讽=feng;凤=feng;否=fou;搭=da;答=da;打=da;大=da;得=de;呆=dai;歹=dai;代=dai;刀=dao;倒=dao;到=dao;都=dou;抖=dou;豆=dou;单=dan;胆=dan;蛋=dan;当=dang;挡=dang;荡=dang;灯=deng;等=deng;凳=deng;低=di;敌=di;底=di;弟=di;跌=die;蝶=die;雕=diao;吊=diao;丢=diu;颠=dian;点=dian;电=dian;丁=ding;顶=ding;定=ding;东=dong;懂=dong;动=dong;" +
            "督=du;独=du;赌=du;度=du;端=duan;短=duan;断=duan;堆=dui;对=dui;墩=dun;顿=dun;多=duo;夺=duo;躲=duo;舵=duo;他=ta;塔=ta;踏=ta;特=te;台=tai;太=tai;掏=tao;逃=tao;讨=tao;套=tao;偷=tou;头=tou;透=tou;摊=tan;坛=tan;毯=tan;叹=tan;汤=tang;糖=tang;躺=tang;烫=tang;疼=teng;藤=teng;踢=ti;题=ti;体=ti;替=ti;贴=tie;铁=tie;挑=tiao;条=tiao;跳=tiao;天=tian;田=tian;舔=tian;听=ting;停=ting;挺=ting;艇=ting;通=tong;同=tong;桶=tong;痛=tong;突=tu;图=tu;土=tu;兔=tu;团=tuan;推=tui;腿=tui;" +
            "退=tui;吞=tun;屯=tun;托=tuo;驼=tuo;妥=tuo;拓=tuo;拿=na;哪=na;那=na;讷=ne;奶=nai;耐=nai;挠=nao;脑=nao;闹=nao;南=nan;囊=nang;能=neng;尼=ni;你=ni;腻=ni;捏=nie;涅=nie;鸟=niao;尿=niao;妞=niu;牛=niu;扭=niu;拗=niu;年=nian;碾=nian;念=nian;您=nin;娘=niang;酿=niang;宁=ning;拧=ning;泞=ning;农=nong;弄=nong;奴=nu;努=nu;怒=nu;女=nü;虐=nüe;暖=nuan;挪=nuo;诺=nuo;拉=la;喇=la;辣=la;乐=le;来=lai;赖=lai;劳=lao;老=lao;涝=lao;搂=lou;楼=lou;篓=lou;漏=lou;蓝=lan;揽=lan;烂=lan;狼=lang;" +
            "朗=lang;浪=lang;冷=leng;愣=leng;离=li;里=li;力=li;俩=lia;烈=lie;聊=liao;了=liao;料=liao;溜=liu;流=liu;柳=liu;六=liu;连=lian;脸=lian;练=lian;林=lin;凛=lin;临=lin;良=liang;两=liang;亮=liang;零=ling;领=ling;令=ling;龙=long;拢=long;垄=long;卢=lu;鲁=lu;路=lu;驴=lü;旅=lü;绿=lü;卵=luan;乱=luan;轮=lun;论=lun;罗=luo;裸=luo;落=luo;略=lüe;嘎=ga;哥=ge;格=ge;葛=ge;个=ge;该=gai;改=gai;盖=gai;高=gao;搞=gao;告=gao;勾=gou;狗=gou;够=gou;干=gan;杆=gan;根=gen;刚=gang;岗=gang;杠=gang;" +
            "更=geng;耿=geng;埂=geng;工=gong;巩=gong;共=gong;姑=gu;骨=gu;故=gu;瓜=gua;寡=gua;挂=gua;锅=guo;国=guo;果=guo;过=guo;乖=guai;拐=guai;怪=guai;归=gui;鬼=gui;贵=gui;关=guan;管=guan;惯=guan;滚=gun;棍=gun;光=guang;广=guang;逛=guang;咖=ka;卡=ka;科=ke;壳=ke;可=ke;课=ke;开=kai;凯=kai;慨=kai;考=kao;靠=kao;抠=kou;口=kou;扣=kou;刊=kan;砍=kan;看=kan;肯=ken;垦=ken;康=kang;扛=kang;抗=kang;坑=keng;空=kong;恐=kong;控=kong;哭=ku;苦=ku;裤=ku;夸=kua;垮=kua;跨=kua;阔=kuo;快=kuai;" +
            "亏=kui;葵=kui;愧=kui;宽=kuan;款=kuan;昆=kun;捆=kun;困=kun;筐=kuang;框=kuang;哈=ha;喝=he;和=he;贺=he;嗨=hai;孩=hai;海=hai;害=hai;豪=hao;好=hao;号=hao;猴=hou;吼=hou;后=hou;寒=han;韩=han;喊=han;汗=han;痕=hen;很=hen;恨=hen;航=hang;恒=heng;横=heng;红=hong;宏=hong;哄=hong;呼=hu;胡=hu;虎=hu;户=hu;花=hua;华=hua;画=hua;火=huo;货=huo;怀=huai;坏=huai;灰=hui;回=hui;悔=hui;会=hui;欢=huan;环=huan;缓=huan;换=huan;昏=hun;魂=hun;混=hun;黄=huang;谎=huang;晃=huang;鸡=ji;急=ji;" +
            "几=ji;记=ji;家=jia;夹=jia;假=jia;架=jia;街=jie;节=jie;姐=jie;借=jie;交=jiao;脚=jiao;叫=jiao;究=jiu;九=jiu;就=jiu;尖=jian;间=jian;简=jian;见=jian;今=jin;紧=jin;进=jin;江=jiang;讲=jiang;酱=jiang;京=jing;井=jing;静=jing;窘=jiong;居=ju;局=ju;举=ju;句=ju;觉=jue;倔=jue;捐=juan;卷=juan;眷=juan;军=jun;俊=jun;七=qi;齐=qi;起=qi;气=qi;掐=qia;恰=qia;切=qie;且=qie;窃=qie;敲=qiao;桥=qiao;巧=qiao;俏=qiao;秋=qiu;求=qiu;千=qian;钱=qian;浅=qian;欠=qian;亲=qin;琴=qin;寝=qin;枪=qiang;" +
            "强=qiang;抢=qiang;青=qing;情=qing;请=qing;庆=qing;穷=qiong;区=qu;曲=qu;去=qu;缺=que;却=que;圈=quan;全=quan;犬=quan;劝=quan;群=qun;西=xi;习=xi;洗=xi;戏=xi;虾=xia;霞=xia;下=xia;些=xie;鞋=xie;写=xie;谢=xie;消=xiao;小=xiao;笑=xiao;休=xiu;朽=xiu;秀=xiu;先=xian;闲=xian;显=xian;现=xian;心=xin;信=xin;香=xiang;想=xiang;向=xiang;星=xing;行=xing;醒=xing;性=xing;兄=xiong;熊=xiong;须=xu;徐=xu;许=xu;序=xu;靴=xue;学=xue;雪=xue;血=xue;宣=xuan;悬=xuan;选=xuan;寻=xun;旬=xun;" +
            "训=xun;知=zhi;直=zhi;只=zhi;治=zhi;扎=zha;眨=zha;炸=zha;遮=zhe;折=zhe;者=zhe;这=zhe;摘=zhai;宅=zhai;窄=zhai;债=zhai;招=zhao;找=zhao;照=zhao;周=zhou;轴=zhou;肘=zhou;皱=zhou;沾=zhan;斩=zhan;站=zhan;真=zhen;诊=zhen;阵=zhen;张=zhang;掌=zhang;丈=zhang;争=zheng;整=zheng;正=zheng;中=zhong;种=zhong;重=zhong;猪=zhu;竹=zhu;主=zhu;住=zhu;抓=zhua;爪=zhua;桌=zhuo;捉=zhuo;追=zhui;坠=zhui;专=zhuan;转=zhuan;赚=zhuan;准=zhun;装=zhuang;壮=zhuang;吃=chi;池=chi;尺=chi;" +
            "赤=chi;插=cha;茶=cha;察=cha;差=cha;车=che;扯=che;撤=che;拆=chai;柴=chai;超=chao;朝=chao;吵=chao;炒=chao;抽=chou;仇=chou;丑=chou;臭=chou;搀=chan;馋=chan;铲=chan;颤=chan;沉=chen;陈=chen;衬=chen;尝=chang;厂=chang;唱=chang;称=cheng;成=cheng;逞=cheng;城=cheng;冲=chong;虫=chong;宠=chong;出=chu;除=chu;楚=chu;处=chu;戳=chuo;吹=chui;垂=chui;传=chuan;串=chuan;春=chun;纯=chun;蠢=chun;窗=chuang;床=chuang;闯=chuang;创=chuang;诗=shi;时=shi;使=shi;是=shi;沙=sha;啥=sha;" +
            "傻=sha;煞=sha;奢=she;蛇=she;舍=she;社=she;筛=shai;晒=shai;烧=shao;勺=shao;少=shao;绍=shao;收=shou;熟=shou,shu;手=shou;受=shou;山=shan;闪=shan;扇=shan;深=shen;身=shen;审=shen;甚=shen;商=shang;赏=shang;上=shang;生=sheng;升=sheng;省=sheng;胜=sheng;书=shu;数=shu;树=shu;刷=shua;说=shuo;硕=shuo;摔=shuai;帅=shuai;谁=shui;水=shui;睡=shui;拴=shuan;涮=shuan;顺=shun;双=shuang;爽=shuang;日=ri;热=re;饶=rao;扰=rao;绕=rao;柔=rou;肉=rou;然=ran;染=ran;人=ren;忍=ren;认=ren;" +
            "让=rang;扔=reng;仍=reng;荣=rong;融=rong;如=ru;乳=ru;入=ru;若=ruo;蕊=rui;锐=rui;软=ruan;润=run;资=zi;子=zi;字=zi;杂=za;责=ze;仄=ze;栽=zai;宰=zai;再=zai;遭=zao;糟=zao;早=zao;造=zao;走=zou;奏=zou;咱=zan;攒=zan;赞=zan;怎=zen;赃=zang;脏=zang;增=zeng;赠=zeng;宗=zong;总=zong;纵=zong;租=zu;足=zu;组=zu;祖=zu;昨=zuo;左=zuo;作=zuo;嘴=zui;最=zui;钻=zuan;攥=zuan;尊=zun;疵=ci;词=ci;此=ci;次=ci;擦=ca;册=ce;才=cai;彩=cai;菜=cai;操=cao;槽=cao;草=cao;凑=cou;餐=can;残=can;惨=can;" +
            "灿=can;岑=cen;仓=cang;藏=cang;层=ceng;蹭=ceng;聪=cong;从=cong;粗=cu;醋=cu;搓=cuo;错=cuo;催=cui;脆=cui;篡=cuan;村=cun;存=cun;寸=cun;思=si;死=si;四=si;撒=sa;洒=sa;萨=sa;色=se;赛=sai;骚=sao;扫=sao;搜=sou;叟=sou;嗽=sou;三=san;伞=san;散=san;森=sen;桑=sang;嗓=sang;丧=sang;僧=seng;松=song;耸=song;送=song;苏=su;俗=su;素=su;缩=suo;琐=suo;锁=suo;虽=sui;随=sui;髓=sui;岁=sui;酸=suan;算=suan;孙=sun;损=sun;衣=yi;移=yi;以=yi;意=yi;压=ya;牙=ya;哑=ya;亚=ya;耶=ye;爷=ye;也=ye;业=ye;" +
            "腰=yao;摇=yao;咬=yao;药=yao;优=you;由=you;有=you;又=you;烟=yan;言=yan;眼=yan;燕=yan;因=yin;银=yin;引=yin;印=yin;羊=yang;阳=yang;养=yang;样=yang;英=ying;迎=ying;影=ying;硬=ying;拥=yong;永=yong;用=yong;淤=yu;鱼=yu;雨=yu;玉=yu;约=yue;月=yue;冤=yuan;元=yuan;远=yuan;愿=yuan;晕=yun;云=yun;允=yun;运=yun;乌=wu;无=wu;五=wu;雾=wu;挖=wa;娃=wa;瓦=wa;袜=wa;窝=wo;我=wo;握=wo;歪=wai;外=wai;威=wei;围=wei;伟=wei;为=wei;弯=wan;完=wan;晚=wan;万=wan;温=wen;文=wen;稳=wen;问=wen;汪=wang;" +
            "王=wang;网=wang;望=wang;翁=weng;瓮=weng;们=men;冬=dong;前=qian;北=bei;友=you;右=you;地=di;声=sheng;夏=xia;师=shi;读=du;音=yin"
    }
}

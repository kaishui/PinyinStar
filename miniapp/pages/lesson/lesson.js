// 互动练习页：自适应组卷 → 逐题作答/录音/描红 → 反馈 → 自动出下一题 → 结算星级
const ds = require('../../utils/dataset.js');
const store = require('../../utils/store.js');
const audio = require('../../utils/audio.js');
const rules = require('../../utils/pinyin.js');
const traceUtil = require('../../utils/trace.js');
const pronEngine = require('../../utils/pron/pron-engine.js');
const tutorPlan = require('../../utils/pron/pron-tutor.js');
const habit = require('../../utils/habit.js');

const SESSION_SIZE = 8;
const TRACE_PASS = 60;

const TAG_BY_TYPE = {
  LISTEN_PICK: 'CONFUSION',
  TONE_DRILL: 'TONE',
  BLEND: 'BLEND',
  PICK_HANZI: 'HANZI',
  TRACE: 'STROKE',
};

function clamp01(v) {
  return Math.max(0, Math.min(1, v));
}

/** 端侧评分提示文案（与 Web 版一致）。 */
function pronTipText(key) {
  switch (key) {
    case 'tone': return '声调和示范不太一样哦，再听一遍示范，注意声音的高低变化～';
    case 'phone': return '发音和示范有点不一样，再听一遍，注意嘴巴的形状～';
    case 'tone-soft': return '读对啦！声调再像一点就更棒了～';
    case 'phone-soft': return '读对啦！发音再清楚一点就更棒了～';
    case 'again': return '小星没太听清，靠近话筒、大声一点再读一遍吧～';
    default: return '读得真好，和示范音很像～';
  }
}

/** 把模型 verdict 转成评分卡渲染数据（WXML 不支持函数调用，宽度/配色都在这里算好）。 */
function pronViewOf(res, tries) {
  const tone = res.toneScore || 0;
  const phone = res.phoneScore || 0;
  const score = res.score || 0;
  return {
    score,
    toneScore: tone,
    phoneScore: phone,
    toneW: Math.max(6, Math.min(100, tone)),
    phoneW: Math.max(6, Math.min(100, phone)),
    scoreCls: score >= 75 ? 'high' : (score >= 60 ? 'mid' : 'low'),
    toneCls: tone >= 80 ? 'good' : (tone >= 60 ? 'mid' : 'low'),
    phoneCls: phone >= 80 ? 'good' : (phone >= 60 ? 'mid' : 'low'),
    pass: !!res.pass,
    needReview: !!res.needReview,
    tag: res.tag || '',
    tipKey: res.tipKey || '',
    stars: res.stars || 1,
    tipText: pronTipText(res.tipKey),
    canSelf: (tries || 0) >= 2,
  };
}

/** 跟读题的目标声调与音节数（词语按拼音个数计）。 */
function followMeta(q) {
  const syl = ds.syllableById[q.itemKey];
  if (syl) return { expectedTone: syl.tone, syllables: 1 };
  const w = ds.wordById[q.itemKey];
  let n = 2;
  if (w) {
    try {
      const list = JSON.parse(w.pinyinJson || '[]');
      if (list && list.length) n = list.length;
    } catch (e) {
      // ignore
    }
  }
  return { expectedTone: null, syllables: n };
}

/** 从与目标同类型/同组的音素里抽取干扰项。 */
function phonemeDistractors(target, count) {
  const sameGroup = ds.phonemes.filter(
    (p) => p.id !== target.id && p.type === target.type && p.groupId === target.groupId
  );
  const sameType = ds.phonemes.filter(
    (p) => p.id !== target.id && p.type === target.type && p.groupId !== target.groupId
  );
  return rules.shuffle(sameGroup).concat(rules.shuffle(sameType)).slice(0, count);
}

/** 从同音调、不同声母/韵母的音节里抽取干扰项，保证选项文字不重复。 */
function syllableDistractors(target, count) {
  const used = {};
  used[target.toneMark] = true;
  const pools = [
    ds.syllables.filter((s) => s.id !== target.id && s.finalId === target.finalId && s.tone === target.tone),
    ds.syllables.filter((s) => s.id !== target.id && s.initialId === target.initialId && s.tone === target.tone),
    ds.syllables.filter((s) => s.id !== target.id && s.tone === target.tone),
  ];
  const out = [];
  for (let pi = 0; pi < pools.length && out.length < count; pi++) {
    const arr = rules.shuffle(pools[pi]);
    for (let i = 0; i < arr.length && out.length < count; i++) {
      const s = arr[i];
      if (used[s.toneMark]) continue;
      used[s.toneMark] = true;
      out.push(s);
    }
  }
  return out;
}

Page({
  data: {
    lessonTitle: '',
    mode: 'lesson',
    qIndex: 0,
    qTotal: 0,
    progressPct: 0,
    question: null,
    feedback: null,
    selectedKey: '',
    finished: false,
    summary: null,
    // 跟读
    recording: false,
    recorded: false,
    recordBlocked: false,
    recordPath: '',
    recordTip: '',
    answered: false,
    pronStatus: '',      // '' | 'analyzing' | 'done' | 'error'
    pronView: null,      // 端侧小模型评分卡（未通过/没听清时展示）
    pronTries: 0,        // 本题已读次数（用于低置信多次后允许自评）
    // 描红
    traceScore: null,
    traceStrokeCount: 0,
    traceReady: false,
    tracePassLine: TRACE_PASS,
  },

  onLoad(options) {
    const opts = options || {};
    this.mode = opts.mode === 'daily' ? 'daily' : (opts.mode === 'tutor' ? 'tutor' : 'lesson');
    this.lessonId = this.mode === 'tutor' ? null : (opts.lessonId || ds.raw.lessons[0].id);
    this.profile = store.load();
    this.sessionCorrect = 0;
    this.sessionDone = 0;
    this.answered = false;
    this.questionStartAt = 0;
    this.traceStrokes = [];
    this.currentStroke = null;
    this.pronTries = 0;
    this.recordSeq = 0;
    this.plan = this.buildPlan();

    const lesson = this.lessonId ? ds.lessonById[this.lessonId] : null;
    let title = '拼音练习';
    if (this.mode === 'daily') title = '每日挑战';
    else if (this.mode === 'tutor') title = '小星出题';
    else if (lesson) title = lesson.title;
    if (title) wx.setNavigationBarTitle({ title });

    this.setData({
      lessonTitle: title,
      mode: this.mode,
      qTotal: this.plan.length,
      qIndex: 0,
      progressPct: 0,
    });
    this.gotoQuestion(0);
  },

  onHide() {
    audio.stop();
    if (this.data.recording) {
      audio.stopRecord();
      this.setData({ recording: false });
    }
  },

  onUnload() {
    audio.stop();
    if (this.data.recording) audio.stopRecord();
  },

  // ===== 组卷（自适应） =====
  buildPlan() {
    // 小星出题：端侧小模型读本机档案 → 诊断最弱声调/薄弱题项 → 生成专属 8 题（每题带理由）
    if (this.mode === 'tutor') {
      try {
        const plan = tutorPlan.plan(ds.raw.lessonItems, this.profile, { size: SESSION_SIZE });
        if (plan && plan.length) {
          return plan.map((it, i) => Object.assign({}, it, { order: i + 1 }));
        }
      } catch (e) {
        // 出题失败时退回每日挑战式抽题，不阻塞练习
      }
    }
    const pool = (this.mode === 'daily' || this.mode === 'tutor'
      ? ds.raw.lessonItems.slice()
      : ds.itemsOfLesson(this.lessonId).slice());

    // 按（题型 + 题项）去重，同一题项在一局里只出现一次
    const seen = {};
    const unique = [];
    pool.forEach((it) => {
      const k = `${it.itemType}|${it.itemId}`;
      if (seen[k]) return;
      seen[k] = true;
      unique.push(it);
    });

    const size = Math.min(SESSION_SIZE, unique.length);
    const scored = unique.map((it) => ({
      it,
      score: store.weightOf(this.profile, it.itemId) * (0.7 + Math.random() * 0.6),
    }));
    scored.sort((a, b) => b.score - a.score);
    const picked = scored.slice(0, size).map((x) => x.it);

    // 打散题型，避免连续出现同一题型
    const ordered = [];
    const rest = picked.slice();
    while (rest.length) {
      let idx = 0;
      if (ordered.length) {
        const lastType = ordered[ordered.length - 1].itemType;
        const alt = rest.findIndex((x) => x.itemType !== lastType);
        idx = alt >= 0 ? alt : 0;
      }
      ordered.push(rest.splice(idx, 1)[0]);
    }
    return ordered;
  },

  gotoQuestion(index) {
    if (index >= this.plan.length) {
      this.finishSession();
      return;
    }
    const item = this.plan[index];
    let q;
    try {
      q = this.makeQuestion(item);
    } catch (e) {
      q = null;
    }
    if (!q) {
      // 数据异常时跳过该题，保证不白屏
      this.gotoQuestion(index + 1);
      return;
    }
    this.answerKey = q.answerKey;
    this.questionTemplate = q.template || [];
    delete q.answerKey;
    delete q.template;
    if (item && item.gen && item.gen.why) {
      q.genWhy = item.gen.why;
      q.genFocus = item.gen.focus || '';
    }

    this.answered = false;
    this.pronTries = 0;
    this.recordSeq = 0;
    this.questionStartAt = Date.now();
    this.traceStrokes = [];
    this.currentStroke = null;
    this.traceCanvas = null;
    this.traceCtx = null;

    audio.stop();
    this.setData({
      qIndex: index,
      progressPct: Math.round((index / this.plan.length) * 100),
      question: q,
      feedback: null,
      selectedKey: '',
      recording: false,
      recorded: false,
      recordBlocked: false,
      recordPath: '',
      recordTip: '',
      answered: false,
      pronStatus: '',
      pronView: null,
      pronTries: 0,
      traceScore: null,
      traceStrokeCount: 0,
      traceReady: false,
      finished: false,
    });

    if (q.type === 'TRACE') {
      wx.nextTick(() => {
        this.initTrace();
      });
    } else if (q.audioKey) {
      setTimeout(() => {
        const cur = this.data.question;
        if (cur && cur.itemKey === q.itemKey && !this.answered) {
          audio.play(cur.audioKey);
        }
      }, 320);
    }
  },

  // ===== 生成单题 =====
  makeQuestion(item) {
    const type = item.itemType;
    const id = item.itemId;

    if (type === 'READ_CARD') {
      const ph = ds.phonemeById[id];
      if (!ph) return null;
      return {
        type: 'READ_CARD',
        itemKey: id,
        prompt: '点一点小卡片，听一听它的读音～',
        main: ph.display,
        sub: ph.calloutHanzi,
        mnemonic: ph.mnemonic,
        audioKey: `p_${id}`,
        actionText: '我会读啦 ✓',
        answerKey: id,
      };
    }

    if (type === 'LISTEN_PICK') {
      if (ds.phonemeById[id]) {
        const target = ds.phonemeById[id];
        const options = rules.shuffle([target].concat(phonemeDistractors(target, 3))).map((p) => ({
          key: p.id,
          label: p.display,
          sub: p.calloutHanzi,
        }));
        return {
          type: 'LISTEN_PICK',
          itemKey: id,
          prompt: '听一听，是哪一个呀？',
          audioKey: `p_${id}`,
          options,
          answerKey: target.id,
        };
      }
      const target = ds.syllableById[id];
      if (!target) return null;
      const others = syllableDistractors(target, 3);
      const options = rules.shuffle([target].concat(others)).map((s) => ({
        key: s.id,
        label: s.toneMark,
        sub: (ds.exampleHanzi(s) || {}).char || '',
      }));
      return {
        type: 'LISTEN_PICK',
        itemKey: id,
        prompt: '听一听，是哪一个音节呀？',
        audioKey: `s_${id}`,
        options,
        answerKey: target.id,
      };
    }

    if (type === 'TONE_DRILL') {
      const target = ds.syllableById[id];
      if (!target) return null;
      const fam = ds.syllablesByPlain[target.plain] || {};
      const options = [1, 2, 3, 4].map((t) => {
        const s = fam[t];
        return {
          key: String(t),
          label: s ? s.toneMark : rules.markTone(target.plain, t),
          sub: rules.toneName(t),
        };
      });
      const ex = ds.exampleHanzi(target);
      return {
        type: 'TONE_DRILL',
        itemKey: id,
        prompt: '听一听，这是第几声呀？',
        main: target.toneMark,
        sub: ex ? ex.char : '',
        audioKey: `s_${id}`,
        options,
        answerKey: String(target.tone),
      };
    }

    if (type === 'BLEND') {
      if (ds.phonemeById[id]) {
        // 复韵母 / 鼻韵母：展示拆分积木，再选正确读音
        const ph = ds.phonemeById[id];
        const tiles = rules.splitFinal(ph.code).map((part) => ({ label: part }));
        const options = rules.shuffle([ph].concat(phonemeDistractors(ph, 3))).map((p) => ({
          key: p.id,
          label: p.display,
          sub: p.calloutHanzi,
        }));
        return {
          type: 'BLEND',
          itemKey: id,
          prompt: '把它们拼在一起，读一读是哪一个？',
          tiles,
          audioKey: `p_${id}`,
          options,
          answerKey: ph.id,
        };
      }
      const target = ds.syllableById[id];
      if (!target) return null;
      const initial = ds.phonemeById[target.initialId];
      const final = ds.phonemeById[target.finalId];
      if (!initial || !final) return null;
      const tiles = [
        { label: initial.display, sub: initial.calloutHanzi },
        { label: rules.markTone(final.code, target.tone), sub: rules.toneName(target.tone) },
      ];
      const others = syllableDistractors(target, 3);
      const options = rules.shuffle([target].concat(others)).map((s) => ({
        key: s.id,
        label: s.toneMark,
        sub: (ds.exampleHanzi(s) || {}).char || '',
      }));
      return {
        type: 'BLEND',
        itemKey: id,
        prompt: '拼一拼，是哪一个音节呀？',
        tiles,
        audioKey: `s_${id}`,
        options,
        answerKey: target.id,
      };
    }

    if (type === 'PICK_HANZI') {
      const hz = ds.hanziById[id];
      if (!hz) return null;
      const syl = ds.syllableById[hz.syllableId] || {};
      const others = rules
        .shuffle(ds.hanzi.filter((h) => h.id !== hz.id && h.syllableId !== hz.syllableId))
        .slice(0, 3);
      const options = rules.shuffle([hz].concat(others)).map((h) => ({
        key: h.id,
        label: h.char,
      }));
      return {
        type: 'PICK_HANZI',
        itemKey: id,
        prompt: `听一听，哪个字是「${syl.toneMark || ''}」呀？`,
        main: syl.toneMark || hz.char,
        mainIsChar: !syl.toneMark,
        audioKey: `h_${id}`,
        options,
        answerKey: hz.id,
      };
    }

    if (type === 'FOLLOW_READ') {
      if (ds.syllableById[id]) {
        const s = ds.syllableById[id];
        const ex = ds.exampleHanzi(s);
        return {
          type: 'FOLLOW_READ',
          itemKey: id,
          prompt: '先听示范，再按住小话筒跟着读～',
          main: s.toneMark,
          sub: ex ? ex.char : '',
          audioKey: `s_${id}`,
          answerKey: id,
        };
      }
      const w = ds.wordById[id];
      if (!w) return null;
      let pinyinList = [];
      try {
        pinyinList = JSON.parse(w.pinyinJson || '[]');
      } catch (e) {
        pinyinList = [];
      }
      return {
        type: 'FOLLOW_READ',
        itemKey: id,
        prompt: '先听示范，再按住小话筒跟着读～',
        main: w.text,
        sub: pinyinList.join(' '),
        audioKey: `w_${id}`,
        answerKey: id,
      };
    }

    if (type === 'TRACE') {
      const hz = ds.hanziById[id];
      if (!hz) return null;
      const syl = ds.syllableById[hz.syllableId] || {};
      const strokes = traceUtil.parseStrokes(hz.strokeOrderJson);
      return {
        type: 'TRACE',
        itemKey: id,
        prompt: '照着虚线，用小手指描一描这个字吧～',
        main: hz.char,
        sub: syl.toneMark || '',
        template: strokes,
        answerKey: id,
      };
    }

    return null;
  },

  // ===== 作答与判定 =====
  onPlayAudio() {
    const q = this.data.question;
    if (!q || !q.audioKey) return;
    const ok = audio.play(q.audioKey);
    if (!ok) {
      wx.showToast({ title: '示范音暂时不可用，先看看口型吧', icon: 'none' });
    }
  },

  onSelectOption(e) {
    if (this.answered || !this.data.question) return;
    const key = e.currentTarget.dataset.key;
    const correct = key === this.answerKey;
    const tag = correct ? null : TAG_BY_TYPE[this.data.question.type] || 'CONFUSION';
    this.recordAnswer(correct, tag, { selectedKey: key });
  },

  onCardDone() {
    if (this.answered) return;
    this.recordAnswer(true, null, {});
  },

  recordAnswer(correct, tag, extra) {
    if (this.answered) return;
    this.answered = true;
    const q = this.data.question;
    const latency = Date.now() - (this.questionStartAt || Date.now());
    store.record(this.profile, q.itemKey, { correct, tag, latencyMs: latency });
    // 学习节奏（连胜火焰 / 今日目标 / 周报）：口径与 Web 版 PSHabit 一致，随 store.save 一起落本机
    try {
      habit.noteAnswer(this.profile, q.itemKey, correct, Date.now());
    } catch (e) { /* 节奏记录失败不影响答题流程 */ }
    // 端侧小模型评分挂在题项上：家长报告 / 小星出题据此诊断弱项
    if (extra && extra.pron) {
      const pst = this.profile.states[q.itemKey];
      if (pst) {
        pst.pron = {
          score: extra.pron.score,
          tone: extra.pron.toneScore,
          phone: extra.pron.phoneScore,
          at: Date.now(),
        };
      }
    }
    store.save(this.profile);
    this.sessionDone += 1;
    if (correct) this.sessionCorrect += 1;

    const fb = this.buildFeedback(correct, tag, extra || {});
    const patch = { feedback: fb, answered: true };
    if (extra && extra.selectedKey !== undefined) patch.selectedKey = extra.selectedKey;
    if (extra && extra.traceScore !== undefined) patch.traceScore = extra.traceScore;
    this.setData(patch);
  },

  buildFeedback(correct, tag, extra) {
    const q = this.data.question;
    if (correct) {
      const praises = ['太棒啦！', '读得真好！', '真聪明！', '好厉害呀！', '完全正确～'];
      let stars = 3;
      let tip = '';
      if (q.type === 'TRACE' && typeof extra.traceScore === 'number') {
        stars = extra.traceScore >= 90 ? 3 : extra.traceScore >= 75 ? 2 : 1;
        tip = `描得真像，得分 ${extra.traceScore} 分`;
      }
      if (q.type === 'READ_CARD') tip = '再点一次卡片多听几遍，读得更标准～';
      if (q.type === 'FOLLOW_READ') tip = '多听几遍示范音，越读越标准～';
      let okPron = null;
      if (q.type === 'FOLLOW_READ' && extra.pron) {
        okPron = extra.pron;
        stars = Math.max(1, Math.min(3, okPron.stars || 1));
        tip = pronTipText(okPron.tipKey);
      }
      return {
        ok: true,
        title: praises[Math.floor(Math.random() * praises.length)],
        tip,
        stars: [1, 2, 3].map((n) => ({ on: n <= stars, key: n })),
        canReplay: !!q.audioKey,
        showAnswer: '',
        pron: okPron ? { score: okPron.score, toneScore: okPron.toneScore, phoneScore: okPron.phoneScore } : null,
      };
    }
    const tips = {
      TONE: '声调口诀：一声平平、二声上升、三声拐弯、四声下降。',
      CONFUSION: '这两个音很像，再听一遍示范音，注意嘴型哦。',
      BLEND: '拼读时先读声母，再滑向韵母，连起来读一读。',
      HANZI: '再看看这个字的拼音，听听它是怎么读的。',
      STROKE: '描得还不太像，再看看虚线，重新描一次试试～',
    };
    let answerText = '';
    if (q.options && q.options.length) {
      const right = q.options.find((o) => o.key === this.answerKey);
      if (right) answerText = right.label;
    }
    let wrongTip = tips[tag] || '再听一遍示范音试试看。';
    let wrongPron = null;
    if (q.type === 'FOLLOW_READ' && extra.pron) {
      wrongPron = extra.pron;
      wrongTip = pronTipText(extra.pron.tipKey);
    }
    return {
      ok: false,
      title: '差一点点，没关系～',
      tip: wrongTip,
      stars: null,
      canReplay: !!q.audioKey,
      showAnswer: answerText,
      pron: wrongPron ? { score: wrongPron.score, toneScore: wrongPron.toneScore, phoneScore: wrongPron.phoneScore } : null,
    };
  },

  onNext() {
    if (!this.answered) return;
    audio.stop();
    const next = this.data.qIndex + 1;
    if (next >= this.plan.length) this.finishSession();
    else this.gotoQuestion(next);
  },

  finishSession() {
    const stars = store.commitSession(this.profile, {
      correct: this.sessionCorrect,
      total: this.sessionDone,
      mode: this.mode === 'daily' ? 'daily' : 'lesson',
      lessonId: this.mode === 'lesson' ? this.lessonId : null,
    });
    store.save(this.profile);

    let tip = '继续练习，掌握得更牢～';
    if (stars >= 3) tip = '全部答对，满星通关，太厉害了！';
    else if (stars === 2) tip = '掌握得不错，再练一次就能满星啦～';
    else if (stars === 1) tip = '已经闯关成功，错过的音会再出现哦。';
    else tip = '读错的音已经记下来啦，多听几遍再来～';

    this.setData({
      finished: true,
      progressPct: 100,
      summary: {
        title: this.mode === 'tutor' ? '小星出的题做完啦！' : (this.mode === 'daily' ? '每日挑战完成！' : (stars >= 1 ? '闯关成功！' : '继续加油！')),
        correct: this.sessionCorrect,
        total: this.sessionDone,
        stars,
        starIcons: [1, 2, 3].map((n) => ({ on: n <= stars, key: n })),
        tip,
      },
    });
  },

  againSession() {
    this.profile = store.load();
    this.sessionCorrect = 0;
    this.sessionDone = 0;
    this.answered = false;
    this.pronTries = 0;
    this.recordSeq = 0;
    this.plan = this.buildPlan();
    this.setData({
      finished: false,
      summary: null,
      qTotal: this.plan.length,
      qIndex: 0,
      progressPct: 0,
      pronStatus: '',
      pronView: null,
      pronTries: 0,
      answered: false,
    });
    this.gotoQuestion(0);
  },

  backHome() {
    audio.stop();
    wx.navigateBack({
      fail: () => wx.reLaunch({ url: '/pages/home/home' }),
    });
  },

  // ===== 跟读录音与端侧评分 =====
  onDemo() {
    audio.play(this.data.question.audioKey);
  },

  onRecordStart() {
    if (this.answered || this.data.recording || this.data.recorded) return;
    try {
      wx.authorize({
        scope: 'scope.record',
        success: () => this.beginRecord(),
        fail: () => this.handleMicFail(),
      });
    } catch (e) {
      this.handleMicFail();
    }
  },

  beginRecord() {
    audio.stop();
    const qAt = this.data.question;
    if (!qAt) return;
    const seq = ++this.recordSeq;
    this.setData({
      recording: true,
      recordTip: '正在听你读哦，读完松开～',
      pronStatus: '',
      pronView: null,
    });
    audio.startRecord({ duration: 8000 }, (res) => {
      if (seq !== this.recordSeq || this.answered) return;
      if (res && res.error) {
        this.recordUnavailable();
        return;
      }
      const duration = res.duration || 0;
      if (duration > 0 && duration < 500) {
        this.setData({
          recording: false,
          recorded: false,
          recordPath: '',
          pronStatus: '',
          pronView: null,
          recordTip: '声音太小啦，靠近话筒再大声读一遍吧～',
        });
        return;
      }
      const tries = (this.pronTries || 0) + 1;
      this.pronTries = tries;
      this.setData({
        recording: false,
        recorded: true,
        recordPath: res.tempFilePath || '',
        pronTries: tries,
        pronStatus: 'analyzing',
        pronView: null,
        recordTip: '',
      });
      // 读完直接出结果：解码 WAV → 端侧小模型评分
      audio.readRecordPcm(res.tempFilePath, (err, pcmData) => {
        if (seq !== this.recordSeq || this.answered) return;
        if (err || !pcmData) {
          this.setData({
            pronStatus: 'error',
            pronView: null,
            recordTip: '这台设备没能读出录音，可以点「再读一次」，或听完示范点「我读对啦」～',
          });
          return;
        }
        this.scoreRecording(qAt, pcmData, seq);
      });
    });
  },

  /** 让「小星正在听…」先渲染出来，再同步跑端侧评分（几十毫秒）。 */
  scoreRecording(qAt, pcmData, seq) {
    const meta = followMeta(qAt);
    setTimeout(() => {
      if (seq !== this.recordSeq || this.answered) return;
      let verdict = null;
      try {
        verdict = pronEngine.analyze({
          audioKey: qAt.audioKey,
          expectedTone: meta.expectedTone,
          syllables: meta.syllables,
          pcm: pcmData.pcm,
          sampleRate: pcmData.sampleRate,
        });
      } catch (e) {
        verdict = { ok: false, reason: 'bad_audio' };
      }
      this.applyVerdict(qAt, verdict, seq);
    }, 40);
  },

  applyVerdict(qAt, result, seq) {
    if (seq !== this.recordSeq || this.answered) return;
    const cur = this.data.question;
    if (!cur || cur.itemKey !== qAt.itemKey) return;
    if (!result || !result.ok) {
      const tip = result && result.reason === 'ref_unavailable'
        ? '示范音没加载出来，可以点「再读一次」或听完示范点「我读对啦」～'
        : '小星没听清这次录音，再读一次试试吧～';
      this.setData({ pronStatus: 'error', pronView: null, recordTip: tip });
      return;
    }
    if (result.needReview) {
      this.setData({ pronStatus: 'done', pronView: pronViewOf(result, this.pronTries), recordTip: '' });
      return;
    }
    if (result.pass) {
      // 通过：直接出反馈卡（含小星评分与星级）
      this.recordAnswer(true, null, { pron: result });
      return;
    }
    this.setData({ pronStatus: 'done', pronView: pronViewOf(result, this.pronTries), recordTip: '' });
  },

  onRecordEnd() {
    if (this.data.recording) audio.stopRecord();
  },

  onReplayRecord() {
    if (this.data.recordPath) audio.playFile(this.data.recordPath);
    else wx.showToast({ title: '还没录到声音，再读一次吧～', icon: 'none' });
  },

  onRetryRecord() {
    if (this.answered) return;
    audio.stop();
    this.recordSeq += 1;
    this.setData({ recorded: false, recordPath: '', recordTip: '', pronStatus: '', pronView: null });
  },

  /** 未通过评分卡上的「先过这题」：记为未通过并记录错因（TONE / PRON）。 */
  onSkipFollow() {
    if (this.answered) return;
    const pv = this.data.pronView;
    if (!pv || pv.pass || pv.needReview) return;
    this.recordAnswer(false, pv.tag || 'PRON', { pron: pv });
  },

  onSelfPass() {
    if (this.answered) return;
    const pv = this.data.pronView;
    const lowRetry = pv && pv.needReview && (this.pronTries || 0) >= 2;
    if (!this.data.recorded && !this.data.recordBlocked) {
      wx.showToast({ title: '先按住小话筒读一读哦', icon: 'none' });
      return;
    }
    const scored = this.data.recorded && !this.data.recordBlocked && !lowRetry;
    if (scored && this.data.pronStatus === 'error') {
      // 评分失败（解码/模型不可用）允许自评
      this.recordAnswer(true, null, {});
      return;
    }
    if (scored && this.data.pronStatus !== '') {
      wx.showToast({ title: '先听小星的评分，再按提示读一次吧～', icon: 'none' });
      return;
    }
    this.recordAnswer(true, null, {});
  },

  // 设备不支持录音 / 未授权 / 隐私接口不可用时：降级为「听示范 + 自己判断」，不阻塞闯关
  recordUnavailable() {
    this.setData({
      recording: false,
      recorded: false,
      recordBlocked: true,
      recordPath: '',
      pronStatus: '',
      pronView: null,
      recordTip: '这台设备暂时录不了音，听完示范后点「我读对啦」也可以继续～',
    });
  },

  handleMicFail() {
    // 微信隐私指引或系统权限未开启时，直接走降级，避免孩子卡在跟读题
    const self = this;
    try {
      wx.getSetting({
        success: (res) => {
          const auth = res && res.authSetting ? res.authSetting['scope.record'] : undefined;
          self.recordUnavailable();
          if (auth === false) {
            // 明确被拒绝过：额外给一个去系统设置的入口
            self.setData({ recordTip: '麦克风还没打开，仍可点「我读对啦」继续，或去设置里开启录音权限～' });
            wx.showModal({
              title: '需要麦克风',
              content: '跟读要用到话筒哦～ 可以在设置里把麦克风权限打开，也可以先听完示范自己判断。',
              confirmText: '去设置',
              cancelText: '先不读',
              success: (r) => {
                if (r.confirm) wx.openSetting({});
              },
            });
          }
        },
        fail: () => self.recordUnavailable(),
      });
    } catch (e) {
      self.recordUnavailable();
    }
  },

  // ===== 描红 =====
  initTrace() {
    const query = wx.createSelectorQuery().in(this);
    query
      .select('#traceCanvas')
      .fields({ node: true, size: true, rect: true })
      .exec((res) => {
        const info = res && res[0];
        if (!info || !info.node) return;
        const canvas = info.node;
        const ctx = canvas.getContext('2d');
        let dpr = 2;
        try {
          dpr = (wx.getWindowInfo ? wx.getWindowInfo().pixelRatio : wx.getSystemInfoSync().pixelRatio) || 2;
        } catch (e) {
          dpr = 2;
        }
        canvas.width = info.width * dpr;
        canvas.height = info.height * dpr;
        this.traceCanvas = canvas;
        this.traceCtx = ctx;
        this.traceDpr = dpr;
        this.traceW = info.width;
        this.traceH = info.height;
        this.traceLeft = info.left || 0;
        this.traceTop = info.top || 0;
        this.traceStrokes = [];
        this.currentStroke = null;
        this.redrawTrace();
      });
  },

  redrawTrace() {
    const ctx = this.traceCtx;
    if (!ctx) return;
    const w = this.traceW;
    const h = this.traceH;
    const dpr = this.traceDpr || 2;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    ctx.fillStyle = '#FFFFFF';
    ctx.fillRect(0, 0, w, h);

    // 米字格辅助线
    ctx.strokeStyle = '#FFD3DF';
    ctx.lineWidth = 1;
    ctx.setLineDash([4, 4]);
    ctx.beginPath();
    ctx.moveTo(w / 2, 0);
    ctx.lineTo(w / 2, h);
    ctx.moveTo(0, h / 2);
    ctx.lineTo(w, h / 2);
    ctx.moveTo(0, 0);
    ctx.lineTo(w, h);
    ctx.moveTo(w, 0);
    ctx.lineTo(0, h);
    ctx.stroke();
    ctx.setLineDash([]);

    // 笔顺模板（半透明引导）
    const tpl = this.questionTemplate || [];
    ctx.strokeStyle = 'rgba(107, 79, 79, 0.26)';
    ctx.fillStyle = 'rgba(107, 79, 79, 0.26)';
    ctx.lineWidth = 9;
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    for (let i = 0; i < tpl.length; i++) {
      const stroke = tpl[i];
      if (!stroke || !stroke.length) continue;
      ctx.beginPath();
      ctx.moveTo(stroke[0][0] * w, stroke[0][1] * h);
      for (let j = 1; j < stroke.length; j++) {
        ctx.lineTo(stroke[j][0] * w, stroke[j][1] * h);
      }
      ctx.stroke();
    }

    // 孩子的笔迹
    ctx.strokeStyle = '#F58FA6';
    ctx.fillStyle = '#F58FA6';
    ctx.lineWidth = 11;
    for (let i = 0; i < this.traceStrokes.length; i++) {
      const stroke = this.traceStrokes[i];
      if (!stroke || !stroke.length) continue;
      if (stroke.length === 1) {
        ctx.beginPath();
        ctx.arc(stroke[0][0] * w, stroke[0][1] * h, 5.5, 0, Math.PI * 2);
        ctx.fill();
        continue;
      }
      ctx.beginPath();
      ctx.moveTo(stroke[0][0] * w, stroke[0][1] * h);
      for (let j = 1; j < stroke.length; j++) {
        ctx.lineTo(stroke[j][0] * w, stroke[j][1] * h);
      }
      ctx.stroke();
    }
  },

  pointFromTouch(e) {
    const t = (e.touches && e.touches[0]) || (e.changedTouches && e.changedTouches[0]);
    if (!t) return null;
    let x;
    let y;
    if (typeof t.x === 'number' && typeof t.y === 'number') {
      x = t.x;
      y = t.y;
    } else {
      x = (t.clientX || 0) - (this.traceLeft || 0);
      y = (t.clientY || 0) - (this.traceTop || 0);
    }
    return [clamp01(x / (this.traceW || 1)), clamp01(y / (this.traceH || 1))];
  },

  onTraceStart(e) {
    if (this.answered) return;
    const pt = this.pointFromTouch(e);
    if (!pt) return;
    this.currentStroke = [pt];
    this.traceStrokes.push(this.currentStroke);
    this.setData({ traceStrokeCount: this.traceStrokes.length, traceReady: true });
    this.redrawTrace();
  },

  onTraceMove(e) {
    if (this.answered || !this.currentStroke) return;
    const pt = this.pointFromTouch(e);
    if (!pt) return;
    const stroke = this.currentStroke;
    const last = stroke[stroke.length - 1];
    const dx = pt[0] - last[0];
    const dy = pt[1] - last[1];
    if (dx * dx + dy * dy < 0.0001) return;
    stroke.push(pt);
    this.redrawTrace();
  },

  onTraceEnd() {
    if (!this.currentStroke) return;
    this.currentStroke = null;
    this.setData({ traceStrokeCount: this.traceStrokes.length, traceReady: this.traceStrokes.length > 0 });
  },

  onTraceClear() {
    if (this.answered) return;
    this.traceStrokes = [];
    this.currentStroke = null;
    this.setData({ traceStrokeCount: 0, traceReady: false, traceScore: null });
    this.redrawTrace();
  },

  onTraceCheck() {
    if (this.answered) return;
    if (!this.traceStrokes.length) {
      wx.showToast({ title: '先用手指描一描这个字哦', icon: 'none' });
      return;
    }
    const result = traceUtil.scoreTrace(this.traceStrokes, this.questionTemplate || []);
    const passed = result.score >= TRACE_PASS;
    this.recordAnswer(passed, passed ? null : 'STROKE', { traceScore: result.score });
  },

  /** 转发给好友 / 家长群：落地页固定是首页（不带 lessonId / mode 等参数，目标页无需解析未知 query） */
  onShareAppMessage() {
    return {
      title: '拼音星球 · 和小星一起学拼音',
      path: '/pages/home/home',
    };
  },
});

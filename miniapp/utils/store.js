// 学习进度本地存储 + 自适应权重（SM-2 简化版）
// 设计原则：无账号、无上传，全部进度只存在手机本地 Storage。

const STORAGE_KEY = 'pinyinstar.v1';

function emptyProfile() {
  return {
    states: {},
    stars: {},
    sound: true,
    dailyDate: '',
    totalAttempts: 0,
    createdAt: Date.now(),
  };
}

function load() {
  try {
    const raw = wx.getStorageSync(STORAGE_KEY);
    if (!raw || typeof raw !== 'object') return emptyProfile();
    const base = emptyProfile();
    return Object.assign(base, raw, {
      states: raw.states || {},
      stars: raw.stars || {},
    });
  } catch (e) {
    return emptyProfile();
  }
}

function save(profile) {
  try {
    wx.setStorageSync(STORAGE_KEY, profile);
    return true;
  } catch (e) {
    return false;
  }
}

function dateKey(ts) {
  const d = ts ? new Date(ts) : new Date();
  const m = d.getMonth() + 1;
  const day = d.getDate();
  return `${d.getFullYear()}-${m < 10 ? '0' + m : m}-${day < 10 ? '0' + day : day}`;
}

/**
 * 记录一次作答，更新掌握度与错因标签。
 * correct: 是否通过；tag: 错因标签（答错时记入）；latencyMs: 用时。
 */
function record(profile, key, opts) {
  const correct = !!opts.correct;
  const tag = opts.tag || '';
  const latency = typeof opts.latencyMs === 'number' ? opts.latencyMs : 0;
  let s = profile.states[key];
  if (!s) {
    s = { mastery: 0, attempts: 0, correct: 0, wrong: 0, tags: {}, streak: 0, lastAt: 0, avgLatency: 0 };
  }
  s.attempts += 1;
  s.lastAt = Date.now();
  if (latency > 0) {
    s.avgLatency = s.avgLatency ? Math.round((s.avgLatency * (s.attempts - 1) + latency) / s.attempts) : latency;
  }
  if (correct) {
    s.correct += 1;
    s.streak += 1;
    // 连续答对两次立刻 +1；否则 +0.6，掌握度上限 5
    s.mastery = Math.min(5, Math.round((s.mastery + (s.streak >= 2 ? 1 : 0.6)) * 100) / 100);
  } else {
    s.wrong += 1;
    s.streak = 0;
    s.mastery = Math.max(0, Math.round((s.mastery - 1) * 100) / 100);
    if (tag) s.tags[tag] = (s.tags[tag] || 0) + 1;
  }
  profile.states[key] = s;
  profile.totalAttempts = (profile.totalAttempts || 0) + 1;
  return s;
}

/** 出题权重：掌握度越低、错因越多、历史错率越高，越容易被抽到。 */
function weightOf(profile, key) {
  const s = profile.states[key];
  if (!s || !s.attempts) return 2.4;
  let tagCount = 0;
  Object.keys(s.tags || {}).forEach((k) => {
    tagCount += s.tags[k];
  });
  const wrongRate = s.wrong / s.attempts;
  const w = (6 - s.mastery) * (1 + 0.6 * Math.min(tagCount, 4)) * (0.8 + 0.8 * wrongRate);
  return Math.max(0.5, w);
}

/** 一局练习的星级：≥95% 三星，≥80% 二星，≥60% 一星。 */
function starsFor(correct, total) {
  if (!total) return 0;
  const rate = correct / total;
  if (rate >= 0.95) return 3;
  if (rate >= 0.8) return 2;
  if (rate >= 0.6) return 1;
  return 0;
}

/** 把一次练习的结果写回档案，返回本次获得的星级。 */
function commitSession(profile, opts) {
  const total = opts.total || 0;
  const correct = opts.correct || 0;
  const stars = starsFor(correct, total);
  if (opts.mode === 'daily') {
    profile.dailyDate = dateKey();
  } else if (opts.lessonId) {
    const prev = profile.stars[opts.lessonId] || 0;
    profile.stars[opts.lessonId] = Math.max(prev, stars);
  }
  return stars;
}

/** 关卡解锁：第一关永远解锁，后续关卡要求上一关至少 1 星。 */
function isLessonUnlocked(profile, lessons, index) {
  if (index <= 0) return true;
  const prev = lessons[index - 1];
  return (profile.stars[prev.id] || 0) >= 1;
}

function totalStars(profile) {
  return Object.keys(profile.stars).reduce((sum, k) => sum + (profile.stars[k] || 0), 0);
}

/**
 * 家长中心学习报告：
 * - masteryPct：已练题项的平均掌握度（0..100）
 * - weakTags：错因标签聚合，按次数倒序
 * - pron：端侧小模型跟读评分汇总（均分、声调/发音均分、可以多练的题项）
 */
function buildReport(profile) {
  const keys = Object.keys(profile.states);
  let masterySum = 0;
  let practiced = 0;
  const tagCount = {};
  const tagItems = {};
  let pronCount = 0;
  let pronScore = 0;
  let pronTone = 0;
  let pronPhone = 0;
  const pronItems = [];
  keys.forEach((k) => {
    const s = profile.states[k];
    if (s.attempts > 0) {
      masterySum += s.mastery;
      practiced += 1;
      Object.keys(s.tags || {}).forEach((t) => {
        tagCount[t] = (tagCount[t] || 0) + s.tags[t];
        if (!tagItems[t]) tagItems[t] = [];
        if (tagItems[t].length < 3) tagItems[t].push(k);
      });
    }
    // 跟读评分（端侧小模型给出，挂在每个题项的最近一次评分上）
    if (s.pron && typeof s.pron.score === 'number') {
      pronCount += 1;
      pronScore += s.pron.score;
      pronTone += s.pron.tone || 0;
      pronPhone += s.pron.phone || 0;
      pronItems.push({ key: k, score: s.pron.score, tone: s.pron.tone || 0, phone: s.pron.phone || 0, at: s.pron.at || 0 });
    }
  });
  pronItems.sort((a, b) => a.score - b.score);
  // 「可以多练」只列出确实需要练的：综合分偏低，或声调/发音单项偏弱
  const pronWeak = pronItems.filter((x) => x.score < 80 || x.tone < 75 || x.phone < 75);
  const weakTags = Object.keys(tagCount)
    .map((t) => ({ tag: t, count: tagCount[t], items: tagItems[t] || [] }))
    .sort((a, b) => b.count - a.count);
  return {
    practiced,
    masteryPct: practiced ? Math.round((masterySum / practiced / 5) * 100) : 0,
    totalAttempts: profile.totalAttempts || 0,
    stars: totalStars(profile),
    weakTags,
    pron: {
      count: pronCount,
      avgScore: pronCount ? Math.round(pronScore / pronCount) : 0,
      avgTone: pronCount ? Math.round(pronTone / pronCount) : 0,
      avgPhone: pronCount ? Math.round(pronPhone / pronCount) : 0,
      weakest: pronWeak.slice(0, 3),
    },
  };
}

module.exports = {
  STORAGE_KEY,
  load,
  save,
  emptyProfile,
  dateKey,
  record,
  weightOf,
  starsFor,
  commitSession,
  isLessonUnlocked,
  totalStars,
  buildReport,
};

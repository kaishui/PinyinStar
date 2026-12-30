// 拼音星球小程序 · 学习节奏（PS-Habit-mini-1.0，轻量移植自 Web 版 PinyinStarWeb/js/habit.js）
// 连胜火焰、今日目标、本周报告；纯本机计算：数据全部存在 profile.habit 里（无账号、不联网、不上传）。
//
// 数据约定（与 Web 版完全兼容，可互相拷贝）：
//   profile.habit = {
//     days:    ['YYYY-MM-DD', ...],   // 有练习的日期（唯一，升序）
//     counts:  { 'YYYY-MM-DD': n },   // 当日答题数
//     learned: { 'YYYY-MM-DD': { itemKey: true } }, // 当日答对过的不同题项
//     lastAt:  timestamp              // 最近一次作答时间
//   }
//   profile.parentLimitMin = 20       // 时长限制（分钟；0 = 不限制；默认 20）
// 小程序旧档案没有 habit 字段：首次调用会自动初始化（ensureHabit），无需改动 utils/store.js。
// 日期一律按本地时区取 'YYYY-MM-DD'；跨月 / 跨年 / 闰年全部用 Date 运算处理，不做字符串加减。

const DAILY_GOAL = 3;        // 每日目标：学会 3 个音 / 题项
const DEFAULT_LIMIT = 20;    // 默认单次学习时长（分钟）
const MAX_LIMIT = 120;       // 可设置的上限（分钟）
const MINUTE_MS = 60000;

// 错因标签中文名（与 Web 版 / 家长中心 TAG_LABEL 保持一致）
const TAG_LABEL = {
  TONE: '声调',
  CONFUSION: '易混声母 / 韵母',
  BLEND: '拼读',
  HANZI: '认字',
  STROKE: '笔顺',
  FOLLOW: '跟读',
  PRON: '发音',
};

// 本周报告不足 3 条时的鼓励语（按顺序补足）
const FILLERS = [
  '坚持每天练一小会儿，比一次练很久更有用哦～',
  '读一读、拼一拼，把今天学会的读给爸爸妈妈听吧～',
  '每天学会 3 个拼音小本领，坚持一周就能看到进步～',
];

/** 纯对象（非 null、非数组） */
function isMap(o) {
  return !!o && typeof o === 'object' && !Array.isArray(o);
}

/** 安全取数字：非有限数字一律按 0 处理 */
function num(v) {
  return (typeof v === 'number' && isFinite(v)) ? v : 0;
}

function pad2(n) {
  return n < 10 ? `0${n}` : `${n}`;
}

/** 把可选的时间参数统一成毫秒时间戳；缺省 / 非法时取当前时间 */
function resolveNow(now) {
  if (now instanceof Date) return now.getTime();
  if (typeof now === 'number' && isFinite(now)) return now;
  if (now && typeof now === 'object' && typeof now.getTime === 'function') {
    const t = now.getTime();
    if (typeof t === 'number' && isFinite(t)) return t;
  }
  return Date.now();
}

/** Date 对象 → 本地日期 key 'YYYY-MM-DD' */
function keyOfDate(d) {
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`;
}

/** 本地时区日期 key 'YYYY-MM-DD'（与 utils/store.js 的 dateKey 同一口径，这里独立实现） */
function todayDateKey(now) {
  return keyOfDate(new Date(resolveNow(now)));
}

/** 相对 now 偏移 offsetDays 天的本地日期 key（Date 归一化，自动处理跨月 / 跨年 / 闰年） */
function shiftDateKey(now, offsetDays) {
  const d = new Date(resolveNow(now));
  return keyOfDate(new Date(d.getFullYear(), d.getMonth(), d.getDate() + offsetDays));
}

/** 本周一的日期 key（周一为一周的开始；周日归属上一周） */
function weekStartKey(now) {
  const d = new Date(resolveNow(now));
  const dow = d.getDay();                 // 0 = 周日, 1 = 周一, ... 6 = 周六
  const back = dow === 0 ? 6 : dow - 1;   // 距离本周一的天数
  return keyOfDate(new Date(d.getFullYear(), d.getMonth(), d.getDate() - back));
}

/** 确保 profile.habit 存在且字段齐全（缺省补默认值），返回 habit 引用。 */
function ensureHabit(profile) {
  const p = (profile && typeof profile === 'object') ? profile : {};
  let h = p.habit;
  if (!isMap(h)) h = {};
  if (!Array.isArray(h.days)) h.days = [];
  if (!isMap(h.counts)) h.counts = {};
  if (!isMap(h.learned)) h.learned = {};
  if (typeof h.lastAt !== 'number' || !isFinite(h.lastAt)) h.lastAt = 0;
  p.habit = h;
  return h;
}

/**
 * 连续学习天数（连胜火焰）。
 * - 今天有练习：从今天往回数；
 * - 今天还没练、但昨天练过：连胜未断，从昨天往回数；
 * - 否则（昨天也没练 / 没有任何记录）：0。
 */
function streak(profile, now) {
  const h = ensureHabit(profile);
  const ts = resolveNow(now);
  const have = {};
  for (let i = 0; i < h.days.length; i++) {
    const d = h.days[i];
    if (typeof d === 'string' && d) have[d] = true;
  }
  let offset = 0;
  if (!have[todayDateKey(ts)]) {
    if (!have[shiftDateKey(ts, -1)]) return 0;
    offset = -1;
  }
  let n = 0;
  while (have[shiftDateKey(ts, offset)]) {
    n += 1;
    offset -= 1;
  }
  return n;
}

/** 今天学会的不同题项数（去重） */
function todayLearned(profile, now) {
  const h = ensureHabit(profile);
  const map = h.learned[todayDateKey(now)];
  if (!isMap(map)) return 0;
  let n = 0;
  const keys = Object.keys(map);
  for (let i = 0; i < keys.length; i++) {
    if (map[keys[i]]) n += 1;
  }
  return n;
}

/** 今天答题数 */
function todayCount(profile, now) {
  const h = ensureHabit(profile);
  const c = h.counts[todayDateKey(now)];
  return (typeof c === 'number' && isFinite(c)) ? c : 0;
}

/**
 * 记录一次作答（答题即调用）。
 * - counts[今天] += 1（无论对错）
 * - correct 时 learned[今天][key] = true（学会的题项，按天去重）
 * - 今天加入 days（去重并保持升序）
 * - lastAt = now
 * 返回 { streak, todayLearned, goal }，方便首页 / 结算页直接刷新。
 */
function noteAnswer(profile, key, correct, now) {
  const ts = resolveNow(now);
  const h = ensureHabit(profile);
  const date = todayDateKey(ts);

  const prev = h.counts[date];
  h.counts[date] = ((typeof prev === 'number' && isFinite(prev)) ? prev : 0) + 1;

  if (correct && key !== undefined && key !== null && key !== '') {
    if (!isMap(h.learned[date])) h.learned[date] = {};
    h.learned[date][String(key)] = true;
  }

  if (h.days.indexOf(date) < 0) {
    h.days.push(date);
    h.days.sort(); // 'YYYY-MM-DD' 字典序即时间先后
  }
  h.lastAt = ts;

  return {
    streak: streak(profile, ts),
    todayLearned: todayLearned(profile, ts),
    goal: DAILY_GOAL,
  };
}

/** 家长时长限制（分钟）：默认 20；0 表示不限制；非法值回退默认，超过上限按 120 处理 */
function getLimit(profile) {
  const p = (profile && typeof profile === 'object') ? profile : {};
  let v = p.parentLimitMin;
  if (typeof v !== 'number' || !isFinite(v)) return DEFAULT_LIMIT;
  v = Math.round(v);
  if (v < 0) return DEFAULT_LIMIT;
  if (v > MAX_LIMIT) return MAX_LIMIT;
  return v;
}

/** 设置时长限制：取整并夹到 0..120 后写回 profile.parentLimitMin，返回写回后的分钟数。 */
function setLimit(profile, minutes) {
  if (!profile || typeof profile !== 'object') return DEFAULT_LIMIT;
  let n = typeof minutes === 'number' ? minutes : parseFloat(minutes);
  if (typeof n !== 'number' || !isFinite(n)) return getLimit(profile);
  n = Math.round(n);
  if (n < 0) n = 0;
  if (n > MAX_LIMIT) n = MAX_LIMIT;
  profile.parentLimitMin = n;
  return n;
}

/** 是否该提醒休息：limitMin > 0 且已经学了 >= limitMin 分钟。 */
function shouldRest(startedAt, limitMin, now) {
  let limit = (typeof limitMin === 'number') ? limitMin : parseFloat(limitMin);
  if (typeof limit !== 'number' || !isFinite(limit) || limit <= 0) return false;
  const start = (typeof startedAt === 'number') ? startedAt : parseFloat(startedAt);
  if (typeof start !== 'number' || !isFinite(start) || start <= 0) return false;
  return (resolveNow(now) - start) >= limit * MINUTE_MS;
}

/** 休息提醒文案（到点后弹出的正文）。 */
function restCardText(limitMin) {
  let lim;
  if (limitMin === undefined || limitMin === null) lim = DEFAULT_LIMIT;
  else {
    lim = (typeof limitMin === 'number') ? limitMin : parseFloat(limitMin);
    if (typeof lim !== 'number' || !isFinite(lim)) lim = DEFAULT_LIMIT;
  }
  lim = Math.round(lim);
  if (lim <= 0) return '已经学了好一会儿啦，站起来看看远处、眨眨眼睛，休息一下再继续吧～';
  return `已经学了 ${lim} 分钟啦，站起来看看远处、眨眨眼睛，休息一下再继续吧～`;
}

function tagLabel(tag) {
  return TAG_LABEL[tag] || String(tag);
}

/**
 * 本周报告（周一到今天，给家长看）。两种调用方式都支持：
 *   weeklySummary(profile, now)                —— 不带 report（小程序里最常用）
 *   weeklySummary(profile, report, now)        —— report 为 store.buildReport(profile) 的结果（有则多出跟读 / 错因行）
 * @returns {{activeDays:number, attempts:number, learnedCount:number, weekStart:string, lines:string[], text:string}}
 *   lines 为 3–5 条家长可读的中文短句（缺数据时给鼓励语），text = lines.join('\n')。
 */
function weeklySummary(profile, report, now) {
  let rep = report;
  let t = now;
  // 第二个参数不是纯对象 → 视为 (profile, now) 的调用方式
  if (!isMap(rep)) {
    t = (now === undefined) ? rep : now;
    rep = {};
  }
  const ts = resolveNow(t);
  const h = ensureHabit(profile);
  const today = todayDateKey(ts);
  const weekStart = weekStartKey(ts);

  let activeDays = 0;
  let attempts = 0;
  const learnedMap = {};
  const seenDay = {};
  for (let i = 0; i < h.days.length; i++) {
    const d = h.days[i];
    // 'YYYY-MM-DD' 字典序即时间先后：落在 [本周一, 今天] 才算本周
    if (typeof d !== 'string' || d < weekStart || d > today || seenDay[d]) continue;
    seenDay[d] = true;
    activeDays += 1;
    attempts += num(h.counts[d]);
    const lm = h.learned[d];
    if (isMap(lm)) {
      const lk = Object.keys(lm);
      for (let k = 0; k < lk.length; k++) {
        if (lm[lk[k]]) learnedMap[lk[k]] = true;
      }
    }
  }
  const learnedCount = Object.keys(learnedMap).length;

  const st = streak(profile, ts);
  const tl = todayLearned(profile, ts);
  const pron = isMap(rep.pron) ? rep.pron : {};
  const weak = Array.isArray(rep.weakTags) ? rep.weakTags : [];

  let lines = [];

  // 1) 本周练习量；这周还没练则给鼓励语
  if (attempts > 0) lines.push(`本周学习 ${activeDays} 天，共练习 ${attempts} 题`);
  else if (activeDays > 0) lines.push(`本周学习 ${activeDays} 天`);
  else lines.push('这周还没开始练，周末一起读一读拼音吧～');

  // 2) 本周新学会的题项
  if (learnedCount > 0) lines.push(`新学会 ${learnedCount} 个拼音/汉字`);

  // 3) 今日目标 / 连胜火焰
  if (tl >= DAILY_GOAL) {
    lines.push(`${st >= 2 ? `已连续学习 ${st} 天，` : ''}今天的小目标已完成（${tl}/${DAILY_GOAL}），真棒！`);
  } else if (tl > 0) {
    lines.push(`${st >= 2 ? `已连续学习 ${st} 天，` : ''}今天学会 ${tl} 个，还差 ${DAILY_GOAL - tl} 个就完成小目标啦`);
  } else if (st > 0) {
    lines.push(`已连续学习 ${st} 天，今天还没学会新本领，再读一读吧～`);
  }

  // 4) 跟读评分（来自 report.pron，累计口径）
  if (num(pron.count) > 0) {
    lines.push(`跟读均分 ${Math.round(num(pron.avgScore))} 分（练了 ${Math.round(num(pron.count))} 次）`);
  }

  // 5) 最常错的类型（来自 report.weakTags，最多列两项）
  if (weak.length && weak[0] && weak[0].tag) {
    let weakLine = `最常错：${tagLabel(weak[0].tag)} ${Math.round(num(weak[0].count))} 次`;
    if (weak.length > 1 && weak[1] && weak[1].tag && num(weak[1].count) > 0) {
      weakLine += `、${tagLabel(weak[1].tag)} ${Math.round(num(weak[1].count))} 次`;
    }
    lines.push(weakLine);
  }

  // 6) 还有空位时补一条掌握度（仅在 report 给出有效 masteryPct 时）
  if (lines.length < 5 && num(rep.practiced) > 0 &&
      typeof rep.masteryPct === 'number' && isFinite(rep.masteryPct)) {
    lines.push(`平均掌握度 ${Math.round(rep.masteryPct)}%`);
  }

  if (lines.length > 5) lines = lines.slice(0, 5);

  // 不足 3 条时用鼓励语补足
  let fi = 0;
  while (lines.length < 3 && fi < FILLERS.length) {
    lines.push(FILLERS[fi]);
    fi += 1;
  }

  return {
    activeDays,
    attempts,
    learnedCount,
    weekStart,
    lines,
    text: lines.join('\n'),
  };
}

module.exports = {
  DAILY_GOAL,
  DEFAULT_LIMIT,
  MAX_LIMIT,
  TAG_LABEL,
  todayDateKey,
  shiftDateKey,
  weekStartKey,
  ensureHabit,
  streak,
  todayLearned,
  todayCount,
  noteAnswer,
  getLimit,
  setLimit,
  shouldRest,
  restCardText,
  weeklySummary,
};

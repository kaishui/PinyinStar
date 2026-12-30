// 拼音星球小程序 · 每周学习报告（周报）
// 复用 utils/habit.js 的 weeklySummary 口径（与 Web 版一致），并可把本周报告快照存到本地 Storage，
// 方便将来服务端下发（tools/weekly-report-sender）或家长一键复制。
//
//   buildWeekly(profile, now)  → { weekStart, activeDays, attempts, learnedCount, lines, text }
//   copyText(wk)               → 适合 wx.setClipboardData 的完整文案（带标题与落款）
//   saveSnapshot(profile, now) → 写入 Storage key: ps_weekly_snapshot，返回快照对象（失败返回 null）
//   loadSnapshot()             → 读取最近一次快照（没有返回 null）

const habit = require('./habit.js');
const store = require('./store.js');

const SNAPSHOT_KEY = 'ps_weekly_snapshot';

function getWx() {
  try {
    return (typeof wx !== 'undefined' && wx) ? wx : null;
  } catch (e) {
    return null;
  }
}

function resolveNow(now) {
  if (now instanceof Date) return now.getTime();
  if (typeof now === 'number' && isFinite(now)) return now;
  return Date.now();
}

/**
 * 生成本周学习报告。
 * @param profile 学习档案（store.load() 的结果；可为空档案 / null，不报错）
 * @param now     可选时间戳 / Date
 * @returns {{weekStart:string, activeDays:number, attempts:number, learnedCount:number, lines:string[], text:string}}
 *   - 口径完全来自 habit.weeklySummary(profile, report, now)：report 用 store.buildReport(profile)，
 *     这样和有错因 / 跟读评分时能多出「最常错」「跟读均分」两行；
 *   - 无论有没有数据，lines 都是 3–5 条家长可读的中文短句；text = lines.join('\n')。
 */
function buildWeekly(profile, now) {
  const ts = resolveNow(now);
  let report = {};
  try {
    report = store.buildReport(profile && typeof profile === 'object' ? profile : store.emptyProfile());
  } catch (e) {
    report = {};
  }
  const wk = habit.weeklySummary(profile, report, ts);
  return {
    weekStart: wk.weekStart,
    activeDays: wk.activeDays,
    attempts: wk.attempts,
    learnedCount: wk.learnedCount,
    lines: wk.lines,
    text: wk.text,
  };
}

/** 复制给家人看的完整文案（wx.setClipboardData 用）；wk 非法时返回 '' */
function copyText(wk) {
  if (!wk || !Array.isArray(wk.lines) || !wk.lines.length) return '';
  const head = `📅 拼音星球 · 本周学习报告（${wk.weekStart || ''} 起）`;
  const body = wk.lines.map((l) => `· ${l}`).join('\n');
  return `${head}\n${body}\n—— 来自「拼音星球」小程序`;
}

/** 把本周报告快照写入本地 Storage（key: ps_weekly_snapshot）；失败返回 null */
function saveSnapshot(profile, now) {
  const w = getWx();
  if (!w || typeof w.setStorageSync !== 'function') return null;
  try {
    const ts = resolveNow(now);
    const wk = buildWeekly(profile, ts);
    const snap = {
      weekStart: wk.weekStart,
      activeDays: wk.activeDays,
      attempts: wk.attempts,
      learnedCount: wk.learnedCount,
      lines: wk.lines,
      text: wk.text,
      savedAt: ts,
    };
    w.setStorageSync(SNAPSHOT_KEY, snap);
    return snap;
  } catch (e) {
    return null;
  }
}

/** 读取最近一次周报快照；没有 / 损坏返回 null */
function loadSnapshot() {
  const w = getWx();
  if (!w || typeof w.getStorageSync !== 'function') return null;
  try {
    const v = w.getStorageSync(SNAPSHOT_KEY);
    return (v && typeof v === 'object' && Array.isArray(v.lines)) ? v : null;
  } catch (e) {
    return null;
  }
}

module.exports = {
  SNAPSHOT_KEY,
  buildWeekly,
  copyText,
  saveSnapshot,
  loadSnapshot,
};

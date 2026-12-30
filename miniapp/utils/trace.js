// 描红评分：把用户笔迹与笔顺模板做覆盖率 + 笔数相似度计算（纯本地、无网络）

function clamp01(v) {
  return Math.max(0, Math.min(1, v));
}

/** 解析 seed 中的 strokeOrderJson：[[[x,y],...],...]，异常时返回空数组。 */
function parseStrokes(raw) {
  if (!raw) return [];
  try {
    const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw;
    if (!Array.isArray(parsed)) return [];
    return parsed
      .filter((s) => Array.isArray(s) && s.length > 0)
      .map((s) =>
        s
          .filter((p) => Array.isArray(p) && p.length >= 2)
          .map((p) => [clamp01(Number(p[0])), clamp01(Number(p[1]))])
      )
      .filter((s) => s.length > 0);
  } catch (e) {
    return [];
  }
}

/** 沿折线按固定步长加密采样，便于等密度比较。 */
function densify(points, step) {
  const out = [];
  if (!points || !points.length) return out;
  out.push([clamp01(points[0][0]), clamp01(points[0][1])]);
  const s = step || 0.02;
  for (let i = 1; i < points.length; i++) {
    const a = points[i - 1];
    const b = points[i];
    const dx = b[0] - a[0];
    const dy = b[1] - a[1];
    const len = Math.sqrt(dx * dx + dy * dy);
    if (len < 1e-6) continue;
    const n = Math.max(1, Math.ceil(len / s));
    for (let k = 1; k <= n; k++) {
      out.push([a[0] + (dx * k) / n, a[1] + (dy * k) / n]);
    }
  }
  return out;
}

function flatten(strokes) {
  const out = [];
  for (let i = 0; i < strokes.length; i++) {
    const pts = strokes[i];
    for (let j = 0; j < pts.length; j++) out.push(pts[j]);
  }
  return out;
}

/**
 * 描红评分（0..100）：
 * - 模板覆盖率 55%：模板上每一点是否被孩子的笔迹覆盖
 * - 笔迹贴合度 20%：孩子的笔迹是否落在模板附近（防乱涂）
 * - 笔数相似度 25%：写的笔画数与模板笔数是否吻合
 */
function scoreTrace(userStrokes, templateStrokes) {
  const tpl = (templateStrokes || []).map((s) => densify(s, 0.02));
  const usr = (userStrokes || []).map((s) => densify(s, 0.02));
  const tplPts = flatten(tpl);
  const usrPts = flatten(usr);
  if (!tplPts.length) return { score: 100, coverage: 1, fit: 1, strokeRatio: 1, strokeCount: usr.length };
  if (!usrPts.length) return { score: 0, coverage: 0, fit: 0, strokeRatio: 0, strokeCount: 0 };

  const thresh = 0.14;
  const threshSq = thresh * thresh;
  const fitThreshSq = (thresh * 1.2) * (thresh * 1.2);

  let covered = 0;
  for (let i = 0; i < tplPts.length; i++) {
    const p = tplPts[i];
    let min = Infinity;
    for (let j = 0; j < usrPts.length; j++) {
      const q = usrPts[j];
      const dx = p[0] - q[0];
      const dy = p[1] - q[1];
      const d = dx * dx + dy * dy;
      if (d < min) min = d;
      if (min < threshSq) break;
    }
    if (min < threshSq) covered += 1;
  }
  const coverage = covered / tplPts.length;

  let fitCount = 0;
  for (let i = 0; i < usrPts.length; i++) {
    const p = usrPts[i];
    let min = Infinity;
    for (let j = 0; j < tplPts.length; j++) {
      const q = tplPts[j];
      const dx = p[0] - q[0];
      const dy = p[1] - q[1];
      const d = dx * dx + dy * dy;
      if (d < min) min = d;
      if (min < fitThreshSq) break;
    }
    if (min < fitThreshSq) fitCount += 1;
  }
  const fit = fitCount / usrPts.length;

  const strokeRatio = usr.length && tpl.length
    ? Math.min(usr.length, tpl.length) / Math.max(usr.length, tpl.length)
    : 0;

  const score = Math.round(100 * (0.55 * coverage + 0.2 * fit + 0.25 * strokeRatio));
  return {
    score: Math.max(0, Math.min(100, score)),
    coverage: Math.round(coverage * 100) / 100,
    fit: Math.round(fit * 100) / 100,
    strokeRatio: Math.round(strokeRatio * 100) / 100,
    strokeCount: usr.length,
  };
}

module.exports = {
  parseStrokes,
  densify,
  scoreTrace,
};

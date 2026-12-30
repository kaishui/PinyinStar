/* 拼音星球 · 发音比对特征 V2（多说话人参考模板 + 跨说话人声调分类 + 干扰项相对 margin）
   纯函数：输入单条参考模板特征与录音特征 → 频谱对齐指标（DTW/余弦/分段代价）；
   声调由 pron-tone-model 的跨说话人逻辑回归从 12 点轮廓分类得到概率；
   finalize() 组合出 32 维模型输入并给出透明教师分（训练标签 / 模型缺失兜底）。 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory(require('./pron-tone-model.js'));
  } else {
    root.PSPronFeatures = factory(root.PS_TONE_MODEL);
  }
})(typeof globalThis !== 'undefined' ? globalThis : this, function (TONE_MODEL) {
  'use strict';

  var MFCC_DIM = 13;
  var CONTOUR_L = 24;
  var TONE_LEN = 12;

  var FEATURE_NAMES = [
    'specDtwRatio', 'specCos', 'specPrefixCos', 'specSuffixCos', 'preRatio', 'midRatio', 'sufRatio', 'centroidDiff', 'durLog', 'rateLog',
    'margin', 'distractorCos',
    'f0Corr', 'f0Rmse', 'f0SlopeDiff', 'f0RangeDiff', 'voicedRatio', 'toneMatchProb', 'toneMargin', 'toneP1', 'toneP2', 'toneP3', 'toneP4',
    'snrNorm', 'clipNorm', 'durNorm', 'coverage', 'energyRel', 'harmonicity', 'silenceRatio', 'isWord', 'refVoicedRatio',
  ];

  function clamp(v, lo, hi) { return v < lo ? lo : (v > hi ? hi : v); }
  function mean(arr) {
    var s = 0;
    for (var i = 0; i < arr.length; i++) s += arr[i];
    return arr.length ? s / arr.length : 0;
  }
  function dot(a, b) {
    var s = 0;
    for (var i = 0; i < a.length; i++) s += a[i] * b[i];
    return s;
  }
  function norm(a) { return Math.sqrt(dot(a, a)); }
  function cosine(a, b) {
    var na = norm(a), nb = norm(b);
    if (na < 1e-9 || nb < 1e-9) return 0;
    return dot(a, b) / (na * nb);
  }

  /** 取 F0 曲线（半音，相对自身中位），插值成等长轮廓。 */
  function contourOf(feat, L) {
    var n = feat.nFrames;
    var out = new Array(L);
    var i, k;
    if (!n) {
      for (k = 0; k < L; k++) out[k] = 0;
      return { contour: out, hasPitch: false };
    }
    var vals = new Float32Array(n);
    var first = -1, last = -1;
    for (i = 0; i < n; i++) {
      if (feat.voiced[i]) {
        vals[i] = feat.f0St[i];
        if (first < 0) first = i;
        last = i;
      } else {
        vals[i] = NaN;
      }
    }
    if (first < 0) {
      for (k = 0; k < L; k++) out[k] = 0;
      return { contour: out, hasPitch: false };
    }
    for (i = 0; i < first; i++) vals[i] = vals[first];
    for (i = last + 1; i < n; i++) vals[i] = vals[last];
    i = first;
    while (i <= last) {
      if (!isNaN(vals[i])) { i++; continue; }
      var a = i - 1, b = i;
      while (b <= last && isNaN(vals[b])) b++;
      var va = vals[a], vb = vals[b];
      for (var q = a + 1; q < b; q++) vals[q] = va + (vb - va) * (q - a) / (b - a);
      i = b;
    }
    for (k = 0; k < L; k++) {
      var pos = L > 1 ? k * (n - 1) / (L - 1) : 0;
      var i0 = Math.floor(pos);
      var i1 = Math.min(n - 1, i0 + 1);
      var f = pos - i0;
      out[k] = vals[i0] + (vals[i1] - vals[i0]) * f;
    }
    return { contour: out, hasPitch: true };
  }

  function centerContour(arr) {
    var m = mean(arr);
    var out = new Array(arr.length);
    for (var i = 0; i < arr.length; i++) out[i] = arr[i] - m;
    return out;
  }

  function slopeOf(c) {
    // 后半段均值 - 前半段均值（半音）
    var n = c.length, h = Math.floor(n / 2);
    var s1 = 0, s2 = 0;
    for (var i = 0; i < h; i++) s1 += c[i];
    for (var j = n - h; j < n; j++) s2 += c[j];
    return s2 / h - s1 / h;
  }

  /** 声调分类（跨说话人逻辑回归）：返回四声概率、预测声调与置信差。 */
  function toneClassify(feat) {
    var cc = contourOf(feat, TONE_LEN);
    var uniform = { probs: [0.25, 0.25, 0.25, 0.25], pred: 0, margin: 0, valid: false, contour: null };
    if (!cc.hasPitch) return uniform;
    var c = centerContour(cc.contour);
    var sq = 0, mx = -1e9, mn = 1e9, i;
    for (i = 0; i < TONE_LEN; i++) { sq += c[i] * c[i]; if (c[i] > mx) mx = c[i]; if (c[i] < mn) mn = c[i]; }
    var sd = Math.sqrt(sq / TONE_LEN);
    if (sd < 0.05) return Object.assign({}, uniform, { valid: true, contour: c });
    var rng = mx - mn;
    var slope = (c[10] + c[11] - c[0] - c[1]) / 2;
    var x = new Array(14);
    for (i = 0; i < TONE_LEN; i++) x[i] = c[i] / sd;
    x[TONE_LEN] = Math.min(3, rng / 2);
    x[TONE_LEN + 1] = (slope >= 0 ? 1 : -1) * Math.sqrt(Math.abs(slope));
    if (!TONE_MODEL || !TONE_MODEL.W) return Object.assign({}, uniform, { valid: true, contour: c });
    var logits = [], best = 0;
    for (var k = 0; k < 4; k++) {
      var z = TONE_MODEL.b[k];
      var row = TONE_MODEL.W[k];
      for (var j = 0; j < x.length; j++) z += row[j] * x[j];
      logits.push(z);
    }
    var lmax = Math.max.apply(null, logits);
    var exps = [], sum = 0;
    for (k = 0; k < 4; k++) { var e = Math.exp(logits[k] - lmax); exps.push(e); sum += e; }
    var probs = [];
    for (k = 0; k < 4; k++) { probs.push(exps[k] / sum); if (probs[k] > probs[best]) best = k; }
    var sorted = probs.slice().sort(function (a, b) { return b - a; });
    return { probs: probs, pred: best + 1, margin: sorted[0] - sorted[1], valid: true, contour: c, slope: slope, range: rng };
  }

  /** 逐段 CMVN：减去本段均值、除以标准差，降低音量/设备频响差异。 */
  function cmvn(feat) {
    var n = feat.nFrames;
    var out = new Float32Array(n * MFCC_DIM);
    var m = new Float32Array(MFCC_DIM);
    var sd = new Float32Array(MFCC_DIM);
    var i, c;
    for (i = 0; i < n; i++) for (c = 0; c < MFCC_DIM; c++) m[c] += feat.mfcc[i * MFCC_DIM + c];
    for (c = 0; c < MFCC_DIM; c++) m[c] /= Math.max(1, n);
    for (i = 0; i < n; i++) for (c = 0; c < MFCC_DIM; c++) { var d = feat.mfcc[i * MFCC_DIM + c] - m[c]; sd[c] += d * d; }
    for (c = 0; c < MFCC_DIM; c++) sd[c] = Math.sqrt(sd[c] / Math.max(1, n)) + 1e-4;
    for (i = 0; i < n; i++) for (c = 0; c < MFCC_DIM; c++) out[i * MFCC_DIM + c] = (feat.mfcc[i * MFCC_DIM + c] - m[c]) / sd[c];
    return out;
  }

  function frameDist(a, aOff, b, bOff) {
    var s = 0;
    for (var c = 0; c < MFCC_DIM; c++) {
      var d = a[aOff + c] - b[bOff + c];
      s += d * d;
    }
    return Math.sqrt(s / MFCC_DIM);
  }

  function internalVarRange(cmv, n, lo, hi) {
    lo = Math.max(0, lo);
    hi = Math.min(n, hi);
    if (hi - lo < 2) return 0.5;
    var s = 0, cnt = 0;
    for (var i = lo; i < hi - 1; i++) { s += frameDist(cmv, i * MFCC_DIM, cmv, (i + 1) * MFCC_DIM); cnt++; }
    return cnt ? s / cnt : 0.5;
  }

  /** DTW 对齐两段 MFCC（CMVN 后），返回累计代价与带局部代价的对齐路径。 */
  function dtw(ref, n, usr, m) {
    var INF = 1e9;
    var W = m + 1;
    var cost = new Float32Array((n + 1) * (m + 1));
    var back = new Uint8Array((n + 1) * (m + 1));
    var i, j;
    for (i = 0; i <= n; i++) for (j = 0; j <= m; j++) cost[i * W + j] = INF;
    cost[0] = 0;
    for (i = 1; i <= n; i++) {
      for (j = 1; j <= m; j++) {
        var d = frameDist(ref, (i - 1) * MFCC_DIM, usr, (j - 1) * MFCC_DIM);
        var diag = cost[(i - 1) * W + (j - 1)];
        var up = cost[(i - 1) * W + j] + 0.001;
        var left = cost[i * W + (j - 1)] + 0.001;
        var best = diag, dir = 1;
        if (up < best) { best = up; dir = 2; }
        if (left < best) { best = left; dir = 3; }
        cost[i * W + j] = d + best;
        back[i * W + j] = dir;
      }
    }
    var path = [];
    i = n;
    j = m;
    while (i > 0 && j > 0) {
      path.push([i - 1, j - 1, frameDist(ref, (i - 1) * MFCC_DIM, usr, (j - 1) * MFCC_DIM)]);
      var dir2 = back[i * W + j];
      if (dir2 === 1) { i--; j--; } else if (dir2 === 2) { i--; } else { j--; }
    }
    path.reverse();
    return { total: cost[n * W + m], path: path };
  }

  /**
   * 单参考模板比对。
   * ref / user: pron-dsp.extract() 或 pron-bank.unpackFeature() 的特征对象
   * meta: { expectedTone: 1..4 | null, syllables: 1 | 2 }
   */
  function compare(ref, user, meta) {
    meta = meta || {};
    var expectedTone = meta.expectedTone || null;
    var syllables = meta.syllables || 1;
    var isWord = syllables > 1;

    var rCmv = cmvn(ref);
    var uCmv = cmvn(user);
    var n = ref.nFrames;
    var m = user.nFrames;

    var align = dtw(rCmv, n, uCmv, m);
    var path = align.path;
    var pathLen = Math.max(1, path.length);
    var dtwAvg = align.total / pathLen;
    var refVar = internalVarRange(rCmv, n, 0, n);
    var dtwRatio = dtwAvg / (refVar + 0.05);

    var p33 = Math.max(1, Math.round(n * 0.33));
    var p62 = Math.max(p33 + 1, Math.round(n * 0.62));
    var preVar = internalVarRange(rCmv, n, 0, p33);
    var midVar = internalVarRange(rCmv, n, p33, p62);
    var sufVar = internalVarRange(rCmv, n, p62, n);
    function regionRatio(lo, hi, baseVar, fallback) {
      var s = 0, c = 0;
      for (var k = 0; k < path.length; k++) {
        if (path[k][0] >= lo && path[k][0] < hi) { s += path[k][2]; c++; }
      }
      return c ? (s / c) / (baseVar + 0.05) : fallback;
    }
    var preRatio = regionRatio(0, p33, preVar, dtwRatio);
    var midRatio = regionRatio(p33, p62, midVar, dtwRatio);
    var sufRatio = regionRatio(p62, n, sufVar, dtwRatio);

    function cosAt(pairs) {
      if (!pairs.length) return 0;
      var sum = 0;
      var a = new Array(MFCC_DIM), b = new Array(MFCC_DIM);
      for (var p = 0; p < pairs.length; p++) {
        var ri = pairs[p][0], ui = pairs[p][1];
        for (var c = 0; c < MFCC_DIM; c++) {
          a[c] = ref.mfcc[ri * MFCC_DIM + c];
          b[c] = user.mfcc[ui * MFCC_DIM + c];
        }
        sum += cosine(a, b);
      }
      return sum / pairs.length;
    }
    var specCos = cosAt(path);
    var prefixCos = cosAt(path.slice(0, Math.max(1, Math.floor(pathLen * 0.3))));
    var suffixCos = cosAt(path.slice(Math.floor(pathLen * 0.55)));

    var cRef = 0, cUsr = 0;
    for (var i = 0; i < n; i++) cRef += ref.centroid[i];
    for (var j = 0; j < m; j++) cUsr += user.centroid[j];
    cRef /= Math.max(1, n);
    cUsr /= Math.max(1, m);
    var centroidDiff = Math.abs(cUsr - cRef);

    var durRatio = user.activeDur / Math.max(0.05, ref.activeDur);
    var durLog = Math.log(Math.max(0.05, Math.min(20, durRatio)));
    var rateLog = Math.log(Math.max(0.1, m / Math.max(1, n)));

    var cRefC = centerContour(contourOf(ref, CONTOUR_L).contour);
    var cUsrC = centerContour(contourOf(user, CONTOUR_L).contour);
    var f0Corr = cosine(cRefC, cUsrC);
    var rmseSum = 0;
    for (var k2 = 0; k2 < CONTOUR_L; k2++) { var dd = cUsrC[k2] - cRefC[k2]; rmseSum += dd * dd; }
    var f0Rmse = Math.sqrt(rmseSum / CONTOUR_L);
    var slopeRef = slopeOf(cRefC), slopeUsr = slopeOf(cUsrC);
    var f0SlopeDiff = Math.abs(slopeUsr - slopeRef);
    var rangeRef = Math.max.apply(null, cRefC) - Math.min.apply(null, cRefC);
    var rangeUsr = Math.max.apply(null, cUsrC) - Math.min.apply(null, cUsrC);
    var f0RangeDiff = Math.abs(rangeUsr - rangeRef);

    // ---- 声调分类（说话人无关）----
    var tone = toneClassify(user);
    var toneMatchProb, toneMargin;
    if (expectedTone) {
      var pExp = tone.probs[expectedTone - 1];
      var pOther = 0;
      for (var t = 1; t <= 4; t++) if (t !== expectedTone && tone.probs[t - 1] > pOther) pOther = tone.probs[t - 1];
      toneMatchProb = pExp;
      toneMargin = pExp - pOther;
    } else {
      toneMatchProb = clamp(0.5 + 0.5 * f0Corr, 0, 1);
      toneMargin = 0.5;
    }

    var metrics = {
      dtwAvg: dtwAvg, refVar: refVar, dtwRatio: dtwRatio,
      preRatio: preRatio, midRatio: midRatio, sufRatio: sufRatio,
      specCos: specCos, prefixCos: prefixCos, suffixCos: suffixCos,
      centroidDiff: centroidDiff, durRatio: durRatio, durLog: durLog, rateLog: rateLog,
      f0Corr: f0Corr, f0Rmse: f0Rmse, slopeRef: slopeRef, slopeUsr: slopeUsr,
      rangeRef: rangeRef, rangeUsr: rangeUsr, f0SlopeDiff: f0SlopeDiff, f0RangeDiff: f0RangeDiff,
      toneProbs: tone.probs, tonePred: tone.pred, toneMargin: toneMargin,
      toneMatchProb: toneMatchProb, expectedTone: expectedTone,
      voicedRatio: user.voicedRatio, refVoicedRatio: ref.voicedRatio,
      snrDb: user.snrDb, clipRatio: user.clipRatio,
      activeDur: user.activeDur, refActiveDur: ref.activeDur,
      silenceRatio: clamp((user.leadSil + user.trailSil) / Math.max(0.2, user.origDur), 0, 1),
      harmonicity: user.meanHarm || 0, isWord: isWord,
      margin: 0, distractorCos: 0,
    };

    return {
      metrics: metrics,
      tone: tone,
      contour: { ref: cRefC, user: cUsrC },
    };
  }

  /** 在多个参考模板中挑出最匹配的一个：按 specCos - 0.12*dtwRatio 打分。 */
  function pickBest(refs, user, meta) {
    var best = null;
    for (var i = 0; i < refs.length; i++) {
      var r = refs[i];
      if (!r || !r.ok) continue;
      var cmp = compare(r, user, meta);
      var sc = cmp.metrics.specCos - 0.12 * Math.min(3, cmp.metrics.dtwRatio);
      if (!best || sc > best.score) best = { score: sc, ref: r, cmp: cmp };
    }
    return best;
  }

  function packVec(m) {
    var snrNorm = clamp(m.snrDb / 35, 0, 1);
    var clipNorm = clamp(m.clipRatio * 10, 0, 1);
    var durNorm = clamp(m.activeDur / 1.0, 0, 1);
    var coverage = clamp(m.durRatio, 0, 1.5);
    var energyRel = clamp(Math.log((m.peakUser + 1e-4) / (m.refPeak + 1e-4)), -1, 1);
    var x = [
      clamp(m.dtwRatio / 4, 0, 1),
      clamp(m.specCos, 0, 1),
      clamp(m.prefixCos, 0, 1),
      clamp(m.suffixCos, 0, 1),
      clamp(m.preRatio / 4, 0, 1),
      clamp(m.midRatio / 4, 0, 1),
      clamp(m.sufRatio / 4, 0, 1),
      clamp(m.centroidDiff / 1500, 0, 1),
      clamp(m.durLog / 1.2, -1, 1),
      clamp(m.rateLog, -1, 1),
      clamp((m.margin + 0.4) / 0.8, 0, 1),
      clamp(m.distractorCos, 0, 1),
      clamp((m.f0Corr + 1) / 2, 0, 1),
      clamp(m.f0Rmse / 6, 0, 1),
      clamp(m.f0SlopeDiff / 8, 0, 1),
      clamp(m.f0RangeDiff / 8, 0, 1),
      clamp(m.voicedRatio, 0, 1),
      clamp(m.toneMatchProb, 0, 1),
      clamp((m.toneMargin + 0.5), 0, 1),
      m.toneProbs[0], m.toneProbs[1], m.toneProbs[2], m.toneProbs[3],
      snrNorm, clipNorm, durNorm, coverage, energyRel,
      clamp(m.harmonicity, 0, 1), clamp(m.silenceRatio, 0, 1),
      m.isWord ? 1 : 0, clamp(m.refVoicedRatio, 0, 1),
    ];
    return x;
  }

  /**
   * 汇总为 32 维模型输入。
   * extra: { margin, distractorCos, targetCos, bestVoice, refPeak, userPeak, extraMetric... }
   */
  function finalize(cmp, extra) {
    extra = extra || {};
    var m = cmp.metrics;
    m.margin = typeof extra.margin === 'number' ? extra.margin : 0;
    m.distractorCos = typeof extra.distractorCos === 'number' ? extra.distractorCos : 0;
    m.bestVoice = extra.bestVoice || '';
    m.peakUser = typeof extra.userPeak === 'number' ? extra.userPeak : 0.1;
    m.refPeak = typeof extra.refPeak === 'number' ? extra.refPeak : 0.1;
    var x = packVec(m);
    return {
      x: x,
      featureNames: FEATURE_NAMES,
      metrics: m,
      tone: cmp.tone,
      contour: cmp.contour,
      heuristics: teacherFromMetrics(m),
    };
  }

  /**
   * 教师分数（0-100）：透明规则，把比对偏差标定为分项分。
   * 多说话人下"绝对余弦"会随音色下降，因此发音分同时看相对干扰项的 margin。
   */
  function teacherFromMetrics(m) {
    // ---- 声调 ----
    var toneQ;
    if (m.expectedTone) {
      var pE = m.toneMatchProb;
      var marginN = clamp((m.toneMargin + 0.10) / 0.60, 0, 1);
      var clfQ = 0.68 * clamp((pE - 0.30) / 0.45, 0, 1) + 0.32 * marginN;
      // 声调分类器对个别嗓音（如示范音 Tingting 的阳平）会误判，但音高曲线相关性仍很高：
      // 分类器同意 或 音高走向贴合示范，二者取高，避免"读对了却被声调分拖累"。
      var alignT = clamp((m.f0Corr + 0.35) / 1.3, 0, 1);
      var fitT = clamp(1 - m.f0Rmse / 4.2, 0, 1);
      var f0Q = alignT * (0.2 + 0.8 * fitT);
      toneQ = Math.max(clfQ, f0Q * 0.95);
    } else {
      var align = clamp((m.f0Corr + 0.35) / 1.3, 0, 1);
      var fit = clamp(1 - m.f0Rmse / 4.2, 0, 1);
      toneQ = align * (0.2 + 0.8 * fit);
    }
    // ---- 发音 ----
    var cosQ = clamp((m.specCos - 0.50) / 0.42, 0, 1);
    var dtwQ = Math.exp(-Math.max(0, m.dtwRatio - 0.35) / 1.6);
    var marginQ = clamp((m.margin + 0.22) / 0.30, 0, 1);
    var preQ = Math.exp(-Math.max(0, m.preRatio - 0.40) / 1.5);
    var sufQ = Math.exp(-Math.max(0, m.sufRatio - 0.40) / 1.8);
    var centQ = clamp(1 - m.centroidDiff / 900, 0, 1);
    var q = 0.42 * cosQ + 0.34 * marginQ + 0.10 * dtwQ + 0.07 * preQ + 0.04 * sufQ + 0.03 * centQ;
    var phoneQ = clamp((q - 0.18) / 0.72, 0, 1);

    var scoreQ = 0.42 * toneQ + 0.58 * phoneQ;
    return {
      score: scoreQ * 100,
      toneScore: toneQ * 100,
      phoneScore: phoneQ * 100,
    };
  }

  /**
   * 置信度（录音质量，规则）：太短/太轻/削波/浊音太少/信噪比低/时长比例异常 → 不判错。
   */
  function confidence(feat, metrics) {
    if (!feat || !feat.ok) return 0;
    var c = 1;
    // 只拦"确实录坏了"的情况：单音节本来就只有 0.2s 左右，低音男声的谐波跟踪也会偏低，
    // 阈值都留出余量，避免把正常跟读误判成"没听清"。
    if (feat.activeDur < 0.11) c *= 0.3;
    else if (feat.activeDur < 0.17) c *= 0.75;
    if (feat.clipRatio > 0.05) c *= 0.35;
    else if (feat.clipRatio > 0.01) c *= 0.75;
    if (feat.snrDb < 6) c *= 0.3;
    else if (feat.snrDb < 10) c *= 0.75;
    if (feat.voicedRatio < 0.1) c *= 0.3;
    else if (feat.voicedRatio < 0.2) c *= 0.75;
    if (metrics && metrics.durRatio < 0.3) c *= 0.5;
    if (metrics && metrics.durRatio > 3.5) c *= 0.75;
    if (feat.peak < 0.02) c *= 0.4;
    return clamp(c, 0, 1);
  }

  return {
    MFCC_DIM: MFCC_DIM,
    CONTOUR_L: CONTOUR_L,
    FEATURE_NAMES: FEATURE_NAMES,
    compare: compare,
    pickBest: pickBest,
    finalize: finalize,
    teacherFromMetrics: teacherFromMetrics,
    confidence: confidence,
    contourOf: contourOf,
    toneClassify: toneClassify,
    cosine: cosine,
  };
});

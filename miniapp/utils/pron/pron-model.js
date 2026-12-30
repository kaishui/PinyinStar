/* 拼音星球 · 端侧发音评分小模型 PS-Pron-2.0（推理）
   输入 pron-features.finalize() 的 32 维跨说话人比对特征 → MLP（32→40→20→3，Sigmoid 输出概率）
   三个概率分别代表：综合读对概率 / 声调对概率 / 发音（声韵）对概率；
   展示分 = 0.5 × 概率标定分 + 0.5 × 教师规则分（透明、有梯度，避免二值打分生硬）。
   阈值与判词：pass = 综合≥0.5 且 声调≥0.45 且 发音≥0.45；再结合录音质量置信度给出"没听清"。
   纯 JS，毫秒级，本机运行，不联网、不上传录音。 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory(require('./pron-weights.js'));
  else root.PSPronModel = factory(root.PS_PRON_MODEL);
})(typeof globalThis !== 'undefined' ? globalThis : this, function (MODEL) {
  'use strict';

  var PASS_SCORE = 60;
  var PASS_PROB = [0.5, 0.45, 0.45]; // 综合 / 声调 / 发音
  var TONE_GATE = 0.2; // 声调分类器给出的目标声调概率低于此值且音高相关性也低 → 直接判声调未通过
  var TONE_F0_GATE = 0.25; // 音高曲线相关性阈值（低于此值视为和示范声调走向不一致）
  var LOW_CONFIDENCE = 0.5;

  function clamp(v, lo, hi) { return v < lo ? lo : (v > hi ? hi : v); }
  function sigmoid(x) { return 1 / (1 + Math.exp(-x)); }

  function normalize(x, norm) {
    var out = new Array(x.length);
    for (var i = 0; i < x.length; i++) {
      var sd = norm.std[i] || 0;
      if (sd < 1e-4) { out[i] = 0; continue; } // 训练集里恒定的特征不参与判定
      var z = (x[i] - norm.mean[i]) / sd;
      // 标准化后裁剪，防止极端嗓音输入把隐藏层推入饱和区
      out[i] = z < -2.5 ? -2.5 : (z > 2.5 ? 2.5 : z);
    }
    return out;
  }

  function forward(net, x) {
    var cur = normalize(x, net.inputNorm);
    var layers = net.layers;
    for (var l = 0; l < layers.length; l++) {
      var L = layers[l];
      var out = new Array(L.nOut);
      var isLast = l === layers.length - 1;
      for (var o = 0; o < L.nOut; o++) {
        var s = L.b[o];
        var base = o * L.nIn;
        for (var i = 0; i < L.nIn; i++) s += L.W[base + i] * cur[i];
        out[o] = isLast ? sigmoid(s) : (s > 0 ? s : 0);
      }
      cur = out;
    }
    return cur; // [pScore, pTone, pPhone] 0..1
  }

  /** 概率 → 展示分（0..100）：0.5 恰好对应 60 分（通过线），两侧各自线性拉伸。 */
  function probScore(p) {
    p = clamp(p, 0, 1);
    return Math.round(p <= 0.5 ? (59 * p) / 0.5 : 60 + (40 * (p - 0.5)) / 0.5);
  }

  /** 模型前向：返回 0..1 的三项概率。fin 需带 x。 */
  function predict(fin, model) {
    if (!fin || !fin.x) return null;
    var m = model === undefined ? MODEL : model;
    if (!m || !m.layers) return null;
    var y = forward(m, fin.x);
    return { probs: [clamp(y[0], 0, 1), clamp(y[1], 0, 1), clamp(y[2], 0, 1)], version: m.version || '' };
  }

  /**
   * 评分 + 判词。
   * feat: 用户录音特征（仅用于置信度）；fin: pron-features.finalize() 结果；confidence: 0..1
   */
  function score(feat, fin, confidence) {
    if (!fin) return null;
    var conf = typeof confidence === 'number' ? clamp(confidence, 0, 1) : 1;
    var p = predict(fin);
    var grade = fin.heuristics || { score: 0, toneScore: 0, phoneScore: 0 };
    var probs, decScore, decTone, decPhone, version;
    if (p) {
      probs = p.probs;
      decScore = probScore(probs[0]);
      decTone = probScore(probs[1]);
      decPhone = probScore(probs[2]);
      version = p.version;
    } else {
      // 权重缺失：退回教师规则分（透明可解释）
      probs = [grade.score / 100, grade.toneScore / 100, grade.phoneScore / 100];
      decScore = Math.round(grade.score);
      decTone = Math.round(grade.toneScore);
      decPhone = Math.round(grade.phoneScore);
      version = 'teacher-fallback';
    }
    var scoreV = Math.round(0.5 * decScore + 0.5 * grade.score);
    var toneV = Math.round(0.5 * decTone + 0.5 * grade.toneScore);
    var phoneV = Math.round(0.5 * decPhone + 0.5 * grade.phoneScore);

    var needReview = conf < LOW_CONFIDENCE;
    // 声调硬门槛：说话人无关声调分类器已明显判成别的声调（目标声调概率 < 0.20）时，
    // 即使 MLP 对没见过的嗓音过度自信，也不放行——避免"读错声调还被判通过"。
    var toneGateBad = false;
    if (fin.metrics && fin.metrics.expectedTone && typeof fin.metrics.toneMatchProb === 'number') {
      var f0c = typeof fin.metrics.f0Corr === 'number' ? fin.metrics.f0Corr : 0;
      // 分类器明显判成别的声调，且音高曲线本身也和示范反着走（f0Corr 低）→ 判声调错。
      // 只靠分类器不够：个别说话人（如 Tingting 的阳平）曲线会被误判成三声，但 f0Corr 仍很高。
      toneGateBad = fin.metrics.toneMatchProb < TONE_GATE && f0c < TONE_F0_GATE;
    }
    var pass = !needReview && !toneGateBad && probs[0] >= PASS_PROB[0] && probs[1] >= PASS_PROB[1] && probs[2] >= PASS_PROB[2];

    var stars = 0;
    if (!needReview) {
      if (pass && scoreV >= 90) stars = 3;
      else if (pass && scoreV >= 76) stars = 2;
      else if (pass) stars = 1;
    }

    var tag = '';
    var tipKey = 'ok';
    if (needReview) {
      tipKey = 'again';
    } else if (!pass) {
      var toneBad = probs[1] < PASS_PROB[1] || toneGateBad;
      var phoneBad = probs[2] < PASS_PROB[2];
      if (toneGateBad || (toneBad && (!phoneBad || probs[1] <= probs[2] - 0.12))) {
        tag = 'TONE';
        tipKey = 'tone';
      } else if (phoneBad && (!toneBad || probs[2] < probs[1] - 0.12)) {
        tag = 'PRON';
        tipKey = 'phone';
      } else if (toneBad) {
        tag = 'TONE';
        tipKey = 'tone';
      } else if (phoneBad) {
        tag = 'PRON';
        tipKey = 'phone';
      } else {
        tag = probs[1] <= probs[2] ? 'TONE' : 'PRON';
        tipKey = tag === 'TONE' ? 'tone' : 'phone';
      }
      // 未通过时：短板分项压到不及格区间、总分封顶在通过线以下，分数与判词一致
      if (toneBad) toneV = Math.min(toneV, 40);
      if (phoneBad) phoneV = Math.min(phoneV, 45);
      scoreV = Math.min(scoreV, PASS_SCORE - 1);
    } else if (toneV < 78) {
      tipKey = 'tone-soft';
    } else if (phoneV < 78) {
      tipKey = 'phone-soft';
    }

    return {
      score: scoreV,
      toneScore: toneV,
      phoneScore: phoneV,
      stars: stars,
      pass: pass,
      needReview: needReview,
      confidence: Math.round(conf * 100) / 100,
      tag: tag,
      tipKey: tipKey,
      version: version,
      probs: probs,
    };
  }

  /** 在步测阈值上扫描通过率（仅测试脚本使用）。 */
  function sweep(fins, rule) { return fins.filter(rule).length / Math.max(1, fins.length); }

  return {
    PASS_SCORE: PASS_SCORE,
    PASS_PROB: PASS_PROB,
    LOW_CONFIDENCE: LOW_CONFIDENCE,
    VERSION: (MODEL && MODEL.version) || 'PS-Pron-2.0',
    predict: predict,
    score: score,
    forward: forward,
    normalize: normalize,
    probScore: probScore,
    sweep: sweep,
  };
});

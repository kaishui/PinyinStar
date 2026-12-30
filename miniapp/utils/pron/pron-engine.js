/* 拼音星球 · 小程序端侧跟读评分编排（PS-Pron-2.0，CJS 版）
   流程与 Web 端 js/pron.js 一致：录音 PCM → PSPronDSP.extract 提特征
     → refs-data 里的多声部模板（Tingting+flo+sandy+eddy+reed）pickBest 选最佳声部
     → 同声调/词语干扰项库逐项比对求 margin = bestCos - distractorCos
     → finalize 生成 32 维特征 → PSPronModel 概率 + 规则置信度 → verdict
   全部在本机完成：录音不上传，模板库随小程序包离线携带（只打包 FOLLOW_READ 用到的 35 项）。 */
'use strict';

var dsp = require('./pron-dsp.js');
var feats = require('./pron-features.js');
var model = require('./pron-model.js');
var bank = require('./pron-bank.js');
var refData = require('./refs-data.js');

var tplCache = {}; // refKey -> features[]
var distCache = {}; // 't1'..'t4' | 'words' -> features[]
var lastVerdict = null;

function unpackAll(packed) {
  var out = [];
  for (var i = 0; i < (packed || []).length; i++) {
    var p = packed[i];
    if (!p || !p.ok) continue;
    var f = bank.unpackFeature(p);
    if (f && f.ok) out.push(f);
  }
  return out;
}

function loadRefs(refKey) {
  if (tplCache[refKey]) return tplCache[refKey];
  var packed = refData.refs[refKey];
  if (!packed || !packed.length) return null;
  var arr = unpackAll(packed);
  if (!arr.length) return null;
  tplCache[refKey] = arr;
  return arr;
}

function loadDistractors(meta) {
  var name = meta && meta.syllables > 1 ? 'words' : ('t' + (meta && meta.expectedTone ? meta.expectedTone : 1));
  if (distCache[name]) return distCache[name];
  var packed = refData.banks[name];
  var arr = unpackAll(packed || []);
  distCache[name] = arr;
  return arr;
}

function hasRef(refKey) {
  return !!(refData.refs && refData.refs[refKey] && refData.refs[refKey].length);
}

function available() {
  return !!(dsp && feats && model && bank && refData);
}

/**
 * 评分一次跟读（同步返回，页面用 setTimeout 让出渲染线程后再调用）。
 * opts: { audioKey, expectedTone: 1..4|null, syllables: 1|2, pcm: Float32Array, sampleRate: number }
 * 返回 verdict（同 Web 端）或 { ok:false, reason }
 */
function analyze(opts) {
  opts = opts || {};
  if (!available()) return { ok: false, reason: 'model_unavailable' };
  if (!opts.pcm || !opts.pcm.length || !opts.sampleRate) return { ok: false, reason: 'no_audio' };
  var userFeat;
  try {
    userFeat = dsp.extract(opts.pcm, opts.sampleRate);
  } catch (e) {
    return { ok: false, reason: 'bad_audio' };
  }
  if (!userFeat || !userFeat.ok) {
    return { ok: false, reason: 'bad_audio', detail: userFeat && userFeat.reason };
  }
  var refs = loadRefs(opts.audioKey);
  if (!refs) return { ok: false, reason: 'ref_unavailable' };
  var meta = { expectedTone: opts.expectedTone || null, syllables: opts.syllables || 1 };

  var best = feats.pickBest(refs, userFeat, meta);
  if (!best) return { ok: false, reason: 'ref_unavailable' };

  var distractorCos = 0;
  var distractorKey = '';
  var distractors = loadDistractors(meta);
  for (var i = 0; i < distractors.length; i++) {
    var d = distractors[i];
    if (d.packedKey === opts.audioKey) continue;
    var c = feats.compare(d, userFeat, meta);
    if (c.metrics.specCos > distractorCos) {
      distractorCos = c.metrics.specCos;
      distractorKey = d.packedKey;
    }
  }
  var margin = distractors.length ? (best.cmp.metrics.specCos - distractorCos) : 0;

  var fin = feats.finalize(best.cmp, {
    margin: margin,
    distractorCos: distractors.length ? distractorCos : 0,
    bestVoice: (best.ref && best.ref.tag) || '',
    userPeak: userFeat.peak,
    refPeak: best.ref.peak,
  });
  var conf = feats.confidence(userFeat, fin.metrics);
  var verdict = model.score(userFeat, fin, conf);
  if (!verdict) return { ok: false, reason: 'model_unavailable' };
  verdict.ok = true;
  var m = fin.metrics;
  verdict.detail = {
    bestVoice: (best.ref && best.ref.tag) || '',
    specCos: Math.round(m.specCos * 1000) / 1000,
    margin: Math.round(margin * 1000) / 1000,
    distractorKey: distractorKey,
    dtwRatio: Math.round(m.dtwRatio * 100) / 100,
    f0Corr: Math.round(m.f0Corr * 100) / 100,
    f0Rmse: Math.round(m.f0Rmse * 100) / 100,
    toneProbs: fin.tone && fin.tone.probs,
    toneMatchProb: Math.round(m.toneMatchProb * 100) / 100,
    snrDb: Math.round(m.snrDb * 10) / 10,
    activeDur: Math.round(m.activeDur * 1000) / 1000,
    expectedTone: meta.expectedTone,
    templates: refs.length,
    distractors: distractors.length,
  };
  lastVerdict = verdict;
  return verdict;
}

function getLast() {
  return lastVerdict;
}

module.exports = {
  available: available,
  hasRef: hasRef,
  analyze: analyze,
  getLast: getLast,
  version: (model && model.VERSION) || 'PS-Pron-2.0',
};

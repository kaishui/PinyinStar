/* 拼音星球 · 端侧"小星出题"（PS-Tutor-1.0）
   纯本机运行：读取本机的跟读评分记录（profile.states[k].pron）与错因标签，
   先诊断弱项（哪个声调最不稳、发音弱还是声调弱），再据此生成一局 8 道专属题：
     · 重点题：围绕最弱声调，挑跟读 / 听调 / 听辨 / 拼读（题型尽量不重复）
     · 巩固题：历史上跟读分低或掌握度低的题项
     · 复习题：没练过的 / 随机保持新鲜感
   每道题带一句"为什么出这题"的理由（gen.why），由小星在题目上方说出来。
   不联网、不上传；是与端侧评分模型配套的出题小模型。 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.PSPronTutor = factory();
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  var TONE_CN = ['一', '二', '三', '四'];
  var SESSION_TYPES = ['FOLLOW_READ', 'TONE_DRILL', 'LISTEN_PICK', 'BLEND', 'PICK_HANZI'];

  function toneOfItem(itemId) {
    var m = String(itemId || '').match(/^syl_[a-z]+([1-4])$/);
    return m ? +m[1] : 0;
  }

  /** 诊断：从本机档案里读出弱项。 */
  function diagnose(profile) {
    var states = (profile && profile.states) || {};
    var tones = [1, 2, 3, 4].map(function (t) { return { tone: t, n: 0, score: 0, toneScore: 0, phoneScore: 0 }; });
    var pronCount = 0, pronScore = 0;
    var tagTone = 0, tagPhone = 0;
    var weakMap = {}; // itemKey -> need
    Object.keys(states).forEach(function (k) {
      var s = states[k];
      if (!s) return;
      if (s.pron && typeof s.pron.score === 'number') {
        pronCount += 1;
        pronScore += s.pron.score;
        var t = toneOfItem(k);
        if (t) {
          var b = tones[t - 1];
          b.n += 1;
          b.score += s.pron.score;
          b.toneScore += s.pron.tone || 0;
          b.phoneScore += s.pron.phone || 0;
        }
        var need = (80 - s.pron.score) + 0.6 * Math.max(0, 75 - (s.pron.tone || 0)) + 0.6 * Math.max(0, 75 - (s.pron.phone || 0));
        if (need > 0) weakMap[k] = Math.max(weakMap[k] || 0, need);
      }
      if (s.tags) { tagTone += s.tags.TONE || 0; tagPhone += s.tags.PRON || 0; }
      // 没做过跟读的题项：按掌握度判断薄弱
      if (!s.pron && s.attempts && (s.mastery || 0) < 2.5) {
        var n2 = 18 * (2.5 - s.mastery) * (1 + 0.5 * (s.wrong || 0) / Math.max(1, s.attempts));
        weakMap[k] = Math.max(weakMap[k] || 0, n2);
      }
    });
    var toneList = tones.filter(function (b) { return b.n > 0; }).map(function (b) {
      return { tone: b.tone, n: b.n, avg: Math.round(b.score / b.n), avgTone: Math.round(b.toneScore / b.n), avgPhone: Math.round(b.phoneScore / b.n) };
    });
    // 声调维度：优先看"声调分"，同时参考声调类错因标签
    var focusTone = 0;
    var worstToneAvg = null;
    if (toneList.length) {
      toneList.forEach(function (x) { if (!worstToneAvg || x.avgTone < worstToneAvg.avgTone) worstToneAvg = x; });
      var allToneAvg = toneList.reduce(function (s, x) { return s + x.avgTone; }, 0) / toneList.length;
      var allPhoneAvg = toneList.reduce(function (s, x) { return s + x.avgPhone; }, 0) / toneList.length;
      if (worstToneAvg && worstToneAvg.avgTone < 84 && (worstToneAvg.avgTone <= allToneAvg - 4 || (toneList.length === 1 && worstToneAvg.avgTone < 78))) {
        focusTone = worstToneAvg.tone;
      } else if (tagTone >= tagPhone + 2 && worstToneAvg && worstToneAvg.avgTone < 90) {
        focusTone = worstToneAvg.tone;
      }
      // 发音比声调整体更弱时，不锁声调，改按"发音弱项"出题
      if (allPhoneAvg < allToneAvg - 8 && worstToneAvg && worstToneAvg.avgPhone >= worstToneAvg.avgTone) focusTone = 0;
    }
    var avgScore = pronCount ? Math.round(pronScore / pronCount) : 0;
    return {
      pronCount: pronCount,
      avgScore: avgScore,
      tones: toneList,
      focusTone: focusTone,
      tagTone: tagTone,
      tagPhone: tagPhone,
      weakMap: weakMap,
    };
  }

  /** 首页 / 题目上的出题说明（一句话）。 */
  function summary(profile) {
    var d = diagnose(profile);
    if (!d.pronCount) return '小星边出题边认识你：读几句就知道哪里要多练啦～';
    if (d.focusTone) return '最近「' + TONE_CN[d.focusTone - 1] + '声」最容易读偏，小星给你出了 8 道专属题～';
    if (d.avgScore >= 85) return '最近跟读 ' + d.avgScore + ' 分，状态不错！小星挑了些容易混淆的来巩固～';
    return '小星看了你最近的跟读（均分 ' + d.avgScore + '），挑出了最该练的 8 道题～';
  }

  function makeRng(seed) {
    var s = (seed >>> 0) || 1;
    return function () { s = (s * 1664525 + 1013904223) >>> 0; return s / 4294967296; };
  }
  function shuffle(arr, rng) {
    var a = arr.slice();
    for (var i = a.length - 1; i > 0; i--) {
      var j = Math.floor(rng() * (i + 1));
      var t = a[i]; a[i] = a[j]; a[j] = t;
    }
    return a;
  }

  /**
   * 生成一局题：returns [{...lessonItem, gen: {why, focus}}]
   * pool: ds.raw.lessonItems（或指定范围的题项）
   */
  function plan(pool, profile, opts) {
    opts = opts || {};
    var size = opts.size || 8;
    var rng = opts.rng || makeRng(opts.seed || ((Date.now() & 0x7fffffff) ^ Math.floor(Math.random() * 1e9)));
    var d = diagnose(profile);
    var states = (profile && profile.states) || {};

    // 去重
    var seen = {};
    var uniq = [];
    (pool || []).forEach(function (it) {
      var k = it.itemType + '|' + it.itemId;
      if (seen[k]) return;
      seen[k] = true;
      uniq.push(it);
    });

    var picked = [];
    var usedKey = {};
    function take(it, why, focus) {
      if (!it) return null;
      var id = it.itemType + '|' + it.itemId;
      if (usedKey[id]) return null;
      usedKey[id] = true;
      var clone = Object.assign({}, it, { gen: { why: why, focus: focus } });
      picked.push(clone);
      return clone;
    }

    // ---- 1) 重点题：最弱声调 ----
    if (d.focusTone) {
      var wanted = ['FOLLOW_READ', 'TONE_DRILL', 'LISTEN_PICK', 'BLEND'];
      var tp = uniq.filter(function (it) {
        return toneOfItem(it.itemId) === d.focusTone && wanted.indexOf(it.itemType) >= 0;
      });
      shuffle(tp, rng);
      // 同题型优先取让分低的，再取没练过的
      tp.sort(function (a, b) {
        var ma = states[a.itemId] ? states[a.itemId].mastery || 0 : -1;
        var mb = states[b.itemId] ? states[b.itemId].mastery || 0 : -1;
        return ma - mb;
      });
      var usedTypes = {};
      var tried = 0;
      while (tried < tp.length && picked.length < Math.min(3, size)) {
        var it = tp[tried++];
        if (usedTypes[it.itemType]) continue;
        var c = take(it, '「' + TONE_CN[d.focusTone - 1] + '声」是最近最容易读偏的，小星专门挑它来练～', 'tone');
        if (c) usedTypes[c.itemType] = true;
        if (Object.keys(usedTypes).length >= 3) break;
      }
      // 重点题不足 3 道时放宽题型限制补足
      tried = 0;
      while (tried < tp.length && picked.length < Math.min(3, size)) {
        var it2 = tp[tried++];
        take(it2, '「' + TONE_CN[d.focusTone - 1] + '声」是最近最容易读偏的，小星专门挑它来练～', 'tone');
      }
    }

    // ---- 2) 巩固题：历史薄弱项 ----
    var weakKeys = Object.keys(d.weakMap).sort(function (a, b) { return d.weakMap[b] - d.weakMap[a]; });
    var weakPicked = 0;
    for (var wi = 0; wi < weakKeys.length && weakPicked < 3 && picked.length < size; wi++) {
      var key = weakKeys[wi];
      var cand = uniq.filter(function (it) { return it.itemId === key; });
      shuffle(cand, rng);
      for (var ci = 0; ci < cand.length && weakPicked < 3 && picked.length < size; ci++) {
        var w = take(cand[ci], d.pronCount ? '上次这题没读准，再来一次就记住啦～' : '这题还没完全掌握，先来热热身～', 'weak');
        if (w) weakPicked++;
      }
    }

    // ---- 3) 复习题：补齐数量，优先没练过 / 掌握度低 / 题型不重复 ----
    var rest = uniq.filter(function (it) {
      return SESSION_TYPES.indexOf(it.itemType) >= 0 && !usedKey[it.itemType + '|' + it.itemId];
    });
    shuffle(rest, rng);
    rest.sort(function (a, b) {
      var sa = states[a.itemId], sb = states[b.itemId];
      var ma = sa && sa.attempts ? sa.mastery || 0 : -1;
      var mb = sb && sb.attempts ? sb.mastery || 0 : -1;
      return ma - mb;
    });
    var reviewWhy = d.pronCount ? '小星帮你换个花样复习，把学过的记得更牢～' : '第一次见面，先来听听、读读看～';
    for (var ri = 0; ri < rest.length && picked.length < size; ri++) {
      take(rest[ri], reviewWhy, 'review');
    }

    // 保证至少有 1 道跟读题（端侧模型才好继续了解你的发音）
    var hasFollow = picked.some(function (it) { return it.itemType === 'FOLLOW_READ'; });
    if (!hasFollow) {
      var fpool = shuffle(uniq.filter(function (it) { return it.itemType === 'FOLLOW_READ'; }), rng);
      for (var fi = 0; fi < fpool.length && fi < 1; fi++) {
        if (picked.length >= size) picked[size - 1] = Object.assign({}, fpool[fi], { gen: { why: '读一读，让小星听听你的发音～', focus: 'review' } });
        else picked.push(Object.assign({}, fpool[fi], { gen: { why: '读一读，让小星听听你的发音～', focus: 'review' } }));
      }
    }

    // ---- 4) 打散：相邻题型尽量不同，重点题放前面 ----
    var ordered = [];
    var rest2 = picked.slice();
    while (rest2.length) {
      var lastType = ordered.length ? ordered[ordered.length - 1].itemType : '';
      // 每次优先取「不是上一题题型、且剩余数量最多」的题，避免最后两道同题型撞在一起
      var counts = {};
      var i;
      for (i = 0; i < rest2.length; i++) counts[rest2[i].itemType] = (counts[rest2[i].itemType] || 0) + 1;
      var idx = -1;
      var bestCount = -1;
      for (i = 0; i < rest2.length; i++) {
        var t = rest2[i].itemType;
        if (t === lastType) continue;
        if (counts[t] > bestCount) { bestCount = counts[t]; idx = i; }
      }
      if (idx < 0) idx = 0;
      ordered.push(rest2.splice(idx, 1)[0]);
    }
    return ordered;
  }

  return {
    VERSION: 'PS-Tutor-1.0',
    toneOfItem: toneOfItem,
    diagnose: diagnose,
    summary: summary,
    plan: plan,
  };
});

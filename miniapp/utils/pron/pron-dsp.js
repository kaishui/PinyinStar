/* 拼音星球 · 端侧声学前端（纯 JS，无依赖，浏览器 / Node 通用）
   输入任意采样率的单声道 PCM → 16k 重采样 → 去静音 → 幅度归一
   → 帧级特征：MFCC(13) + 谱质心 + YIN 基频/声调曲线 + 谐波度
   输出特征序列对象，供 pron-features.js 做参考音比对、pron-model.js 做小模型评分。
   全部在本机计算，音频不出设备。 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.PSPronDSP = factory();
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  var SR = 16000;
  var FRAME = 400;       // 25ms @16k
  var HOP = 160;         // 10ms @16k
  var FFT_N = 512;
  var N_BINS = FFT_N / 2 + 1;
  var N_MELS = 26;
  var N_MFCC = 13;       // 取 c1..c13（c0 用能量代替，不参与）
  var F0_SR = 8000;
  var F0_FRAME = 320;    // 40ms @8k
  var F0_HOP = 80;       // 10ms @8k（与 MFCC 帧同步）
  var F0_MIN_LAG = 16;   // 500 Hz
  var F0_MAX_LAG = 107;  // ~74.8 Hz
  var TARGET_RMS = 0.1;

  // ===== 重采样（加窗 sinc 低通，高质量；44.1k/48k 麦克风录音与 16k 示范音保持一致） =====
  function resample(pcm, srcRate, dstRate) {
    dstRate = dstRate || SR;
    if (srcRate === dstRate) {
      return pcm instanceof Float32Array ? pcm : Float32Array.from(pcm);
    }
    var ratio = srcRate / dstRate; // >1 降采样，<1 升采样
    var outLen = Math.max(1, Math.round(pcm.length / ratio));
    var out = new Float32Array(outLen);
    var i, j;
    if (ratio > 1) {
      // 降采样：截止频率取目标奈奎斯特（0.5/ratio cycles/sample），Hann 窗 sinc，约 8 个过零
      var half = Math.ceil(8 * ratio);
      var fc = 0.5 / ratio;
      var norm = 2 * fc;
      for (i = 0; i < outLen; i++) {
        var center = i * ratio;
        var lo = Math.max(0, Math.floor(center - half));
        var hi = Math.min(pcm.length - 1, Math.ceil(center + half));
        var sum = 0;
        var wsum = 0;
        for (j = lo; j <= hi; j++) {
          var x = j - center;
          var u = x / half;
          if (u <= -1 || u >= 1) continue;
          var win = 0.5 + 0.5 * Math.cos(Math.PI * u);
          var t = Math.PI * norm * x;
          var sinc = Math.abs(t) < 1e-8 ? 1 : Math.sin(t) / t;
          var w = norm * sinc * win;
          sum += pcm[j] * w;
          wsum += w;
        }
        out[i] = wsum > 1e-6 ? sum / wsum : 0;
      }
    } else {
      // 升采样：Hann 窗 sinc 插值
      var halfU = 8;
      for (i = 0; i < outLen; i++) {
        var pos = i * ratio;
        var i0 = Math.floor(pos);
        var sumU = 0;
        var wsumU = 0;
        for (j = i0 - halfU + 1; j <= i0 + halfU; j++) {
          if (j < 0 || j >= pcm.length) continue;
          var xu = pos - j;
          if (Math.abs(xu) >= halfU) continue;
          var winU = 0.5 + 0.5 * Math.cos(Math.PI * xu / halfU);
          var tu = Math.PI * xu;
          var sincU = Math.abs(tu) < 1e-8 ? 1 : Math.sin(tu) / tu;
          var wu = sincU * winU;
          sumU += pcm[j] * wu;
          wsumU += wu;
        }
        out[i] = wsumU > 1e-6 ? sumU / wsumU : 0;
      }
    }
    return out;
  }

  // ===== 能量分析与静音裁切 =====
  function frameRms(x, start, win) {
    var end = Math.min(x.length, start + win);
    var s = 0;
    var n = 0;
    for (var i = start; i < end; i++) { s += x[i] * x[i]; n++; }
    return n ? Math.sqrt(s / n) : 0;
  }

  function analyzeTrim(x, sr) {
    var win = Math.round(sr * 0.01);
    var n = Math.max(1, Math.floor(x.length / win));
    var rms = new Float32Array(n);
    var peak = 0;
    for (var i = 0; i < x.length; i++) {
      var a = x[i] < 0 ? -x[i] : x[i];
      if (a > peak) peak = a;
    }
    for (var f = 0; f < n; f++) rms[f] = frameRms(x, f * win, win);
    var sorted = Array.prototype.slice.call(rms).sort(function (a, b) { return a - b; });
    var noiseFloor = sorted[Math.floor(sorted.length * 0.1)] || 0;
    var peakRms = sorted[sorted.length - 1] || 0;
    var thr = Math.max(peakRms * 0.08, 0.003);
    var first = -1;
    var last = -1;
    for (var k = 0; k < n; k++) {
      if (rms[k] >= thr) {
        if (first < 0) first = k;
        last = k;
      }
    }
    if (first < 0) {
      return { ok: false, noiseFloor: noiseFloor + 1e-6, peakRms: peakRms + 1e-6, peak: peak };
    }
    // 1ms 精细定界：定位起音点/收尾点。模板与用户录音的帧网格都对齐到"能量越过阈值"的起音点，
    // 这样设备采集延迟（几十毫秒）不会造成声母段帧错位。
    var fineStep = Math.max(1, Math.round(sr * 0.001));
    var winFine = Math.max(fineStep, Math.round(sr * 0.010));
    function fineLevel(idx) {
      var s2 = 0, c2 = 0;
      for (var q = idx; q < idx + winFine && q < x.length; q++) { s2 += x[q] * x[q]; c2++; }
      return c2 ? Math.sqrt(s2 / c2) : 0;
    }
    var fineStart = first * win;
    var fsScan = Math.max(0, first * win - win);
    var fsEnd = Math.min(x.length - 1, first * win + win);
    for (var fsIdx = fsScan; fsIdx <= fsEnd; fsIdx += fineStep) {
      if (fineLevel(fsIdx) >= thr) { fineStart = fsIdx; break; }
    }
    var fineEnd = Math.min(x.length, (last + 1) * win);
    var feScan = Math.min(x.length - 1, (last + 2) * win);
    var feStop = Math.max(0, last * win);
    for (var feIdx = feScan; feIdx >= feStop; feIdx -= fineStep) {
      if (fineLevel(Math.max(0, feIdx - winFine)) >= thr) { fineEnd = Math.min(x.length, feIdx); break; }
    }
    if (fineEnd - fineStart < win) fineEnd = Math.min(x.length, fineStart + win);
    var pad = 3; // 能量域静音统计仍按 10ms 帧
    return {
      ok: true,
      start: Math.max(0, (first - pad) * win),
      end: Math.min(x.length, (last + 1 + pad) * win),
      fineStart: fineStart,
      fineEnd: fineEnd,
      leadingSilence: first * 0.01,
      trailingSilence: Math.max(0, (n - 1 - last) * 0.01),
      activeRatio: (last - first + 1) / n,
      noiseFloor: noiseFloor + 1e-6,
      peakRms: peakRms + 1e-6,
      peak: peak,
    };
  }

  // ===== FFT（基 2，原地） =====
  function fft(re, im) {
    var n = re.length;
    var i, j, len, k;
    for (i = 1, j = 0; i < n; i++) {
      var bit = n >> 1;
      for (; j & bit; bit >>= 1) j ^= bit;
      j ^= bit;
      if (i < j) {
        var tr = re[i]; re[i] = re[j]; re[j] = tr;
        var ti = im[i]; im[i] = im[j]; im[j] = ti;
      }
    }
    for (len = 2; len <= n; len <<= 1) {
      var ang = -2 * Math.PI / len;
      var wr = Math.cos(ang);
      var wi = Math.sin(ang);
      for (i = 0; i < n; i += len) {
        var cr = 1;
        var ci = 0;
        for (k = 0; k < len / 2; k++) {
          var u = i + k;
          var v = u + len / 2;
          var xr = re[v] * cr - im[v] * ci;
          var xi = re[v] * ci + im[v] * cr;
          re[v] = re[u] - xr;
          im[v] = im[u] - xi;
          re[u] += xr;
          im[u] += xi;
          var ncr = cr * wr - ci * wi;
          ci = cr * wi + ci * wr;
          cr = ncr;
        }
      }
    }
  }

  // ===== Mel 滤波器组（16k） =====
  function hzToMel(h) { return 2595 * Math.log(1 + h / 700) / Math.LN10; }
  function melToHz(m) { return 700 * (Math.pow(10, m / 2595) - 1); }

  var MEL_FB = (function buildMelFb() {
    var lowMel = hzToMel(80);
    var highMel = hzToMel(7600);
    var centers = [];
    var m;
    for (m = 0; m < N_MELS + 2; m++) {
      var hz = melToHz(lowMel + (highMel - lowMel) * m / (N_MELS + 1));
      centers.push(Math.round(hz * FFT_N / SR));
    }
    var fb = [];
    for (m = 1; m <= N_MELS; m++) {
      var lo = centers[m - 1];
      var mid = centers[m];
      var hi = centers[m + 1];
      var weights = [];
      for (var k = lo; k <= hi && k < N_BINS; k++) {
        var w;
        if (k <= mid) w = mid > lo ? (k - lo) / (mid - lo) : 0;
        else w = hi > mid ? (hi - k) / (hi - mid) : 0;
        if (w > 0) weights.push(k, w);
      }
      fb.push(weights);
    }
    return fb;
  })();

  var DCT_MAT = (function buildDct() {
    var mat = [];
    for (var i = 1; i <= N_MFCC; i++) {
      var row = new Float32Array(N_MELS);
      for (var m = 0; m < N_MELS; m++) {
        row[m] = Math.cos(Math.PI * i * (m + 0.5) / N_MELS) * Math.sqrt(2 / N_MELS);
      }
      mat.push(row);
    }
    return mat;
  })();

  var HANN = (function buildHann() {
    var w = new Float32Array(FRAME);
    for (var i = 0; i < FRAME; i++) w[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (FRAME - 1));
    return w;
  })();

  // ===== YIN 基频估计（8k，逐帧） =====
  function medianOf(arr) {
    var a = Array.prototype.slice.call(arr).sort(function (x, y) { return x - y; });
    return a.length ? a[Math.floor(a.length / 2)] : 0;
  }

  function trackF0(seg, nFrames) {
    // seg: 归一化后的 16k 片段
    var n8 = Math.floor(seg.length / 2);
    var x = new Float32Array(n8);
    for (var t = 0; t < n8; t++) x[t] = 0.5 * (seg[2 * t] + seg[2 * t + 1]);
    var W = F0_FRAME - F0_MAX_LAG;
    var diff = new Float32Array(F0_MAX_LAG + 1);
    var cmnd = new Float32Array(F0_MAX_LAG + 1);
    var f0 = new Float32Array(nFrames);
    var harm = new Float32Array(nFrames);
    var voiced = new Uint8Array(nFrames);
    var frameRmsArr = new Float32Array(nFrames);
    var sr = F0_SR;

    for (var i = 0; i < nFrames; i++) {
      var off = i * F0_HOP;
      if (off + F0_FRAME > n8) break;
      // 帧能量门限
      var es = 0;
      for (var q = 0; q < F0_FRAME; q++) es += x[off + q] * x[off + q];
      var fr = Math.sqrt(es / F0_FRAME);
      frameRmsArr[i] = fr;
      if (fr < 0.02) continue; // 低于 -34dBFS 视为静音，不估基频

      var tau, j;
      for (tau = 1; tau <= F0_MAX_LAG; tau++) {
        var d = 0;
        var base = off + tau;
        for (j = 0; j < W; j++) {
          var delta = x[off + j] - x[base + j];
          d += delta * delta;
        }
        diff[tau] = d;
      }
      cmnd[0] = 1;
      var running = 0;
      for (tau = 1; tau <= F0_MAX_LAG; tau++) {
        running += diff[tau];
        cmnd[tau] = running > 0 ? diff[tau] * tau / running : 1;
      }
      // 第一个低谷
      var bestTau = -1;
      var bestVal = 1;
      for (tau = F0_MIN_LAG; tau <= F0_MAX_LAG; tau++) {
        if (cmnd[tau] < 0.15 && cmnd[tau] <= cmnd[tau - 1] && (tau === F0_MAX_LAG || cmnd[tau] <= cmnd[tau + 1])) {
          bestTau = tau;
          bestVal = cmnd[tau];
          break;
        }
      }
      if (bestTau < 0) {
        // 退化：取全局最小值，阈值放宽到 0.35
        for (tau = F0_MIN_LAG; tau <= F0_MAX_LAG; tau++) {
          if (cmnd[tau] < bestVal) { bestVal = cmnd[tau]; bestTau = tau; }
        }
        if (bestVal > 0.35) { bestTau = -1; }
      }
      if (bestTau < 0) continue;

      // 抛物线插值细化周期
      var refined = bestTau;
      if (bestTau > F0_MIN_LAG && bestTau < F0_MAX_LAG) {
        var y0 = cmnd[bestTau - 1];
        var y1 = cmnd[bestTau];
        var y2 = cmnd[bestTau + 1];
        var denom = y0 - 2 * y1 + y2;
        if (Math.abs(denom) > 1e-9) {
          var shift = 0.5 * (y0 - y2) / denom;
          if (shift > -1 && shift < 1) refined = bestTau + shift;
        }
      }
      var freq = sr / refined;
      if (freq < 70 || freq > 550) continue;
      f0[i] = freq;
      harm[i] = Math.max(0, Math.min(1, 1 - bestVal));
      voiced[i] = 1;
    }

    // 5 帧中值滤波，去掉孤立跳点
    var f0s = new Float32Array(f0);
    for (var m = 0; m < nFrames; m++) {
      if (!voiced[m]) continue;
      var winVals = [];
      for (var d2 = -2; d2 <= 2; d2++) {
        var idx = m + d2;
        if (idx >= 0 && idx < nFrames && voiced[idx]) winVals.push(f0[idx]);
      }
      if (winVals.length >= 3) f0s[m] = medianOf(winVals);
    }
    // 转半音（相对本段浊音中位基频），去掉说话人绝对音高差异
    var all = [];
    for (var a = 0; a < nFrames; a++) if (voiced[a] && f0s[a] > 0) all.push(f0s[a]);
    var med = medianOf(all);
    var f0St = new Float32Array(nFrames);
    if (med > 0) {
      for (var b = 0; b < nFrames; b++) {
        if (voiced[b] && f0s[b] > 0) {
          var st = 12 * Math.log(f0s[b] / med) / Math.LN2;
          f0St[b] = Math.max(-18, Math.min(18, st));
        }
      }
    }
    return { f0: f0s, f0St: f0St, voiced: voiced, harm: harm, frameRms: frameRmsArr, medianF0: med };
  }

  // ===== 主入口：PCM → 特征序列 =====
  function extract(pcm, srcRate) {
    var x = resample(pcm, srcRate || SR, SR);
    var n = x.length;
    // 去直流
    var mean = 0;
    var i;
    for (i = 0; i < n; i++) mean += x[i];
    mean = n ? mean / n : 0;
    var clipCount = 0;
    for (i = 0; i < n; i++) {
      x[i] -= mean;
      if (x[i] >= 0.985 || x[i] <= -0.985) clipCount++;
    }
    var origDur = n / SR;
    var trim = analyzeTrim(x, SR);
    var base = {
      ok: false,
      sr: SR,
      hop: HOP / SR,
      origDur: origDur,
      clipRatio: n ? clipCount / n : 0,
      peak: trim.peak || 0,
      leadSil: 0,
      trailSil: 0,
      activeDur: 0,
      activeRatio: 0,
      snrDb: 0,
      nFrames: 0,
      mfcc: new Float32Array(0),
      centroid: new Float32Array(0),
      f0St: new Float32Array(0),
      voiced: new Uint8Array(0),
      harm: new Float32Array(0),
      voicedRatio: 0,
      medianF0: 0,
      reason: '',
    };
    var onsetDur = trim.ok ? (trim.fineEnd - trim.fineStart) / SR : 0;
    if (!trim.ok || onsetDur < 0.08) {
      base.reason = 'too_quiet_or_short';
      base.activeDur = onsetDur;
      return base;
    }

    // 以起音点对齐的对称留白：模板（起音可能在第 0 个采样）与用户录音（有采集延迟）都在起音前留 PAD，
    // 越界部分按 0 填充 —— 两者帧网格一致，DTW/余弦不再被设备延迟干扰。
    var PAD = Math.round(SR * 0.010);
    var segStart = trim.fineStart - PAD;
    var segEnd = Math.min(n, trim.fineEnd + PAD);
    var segLen = Math.max(1, segEnd - segStart);
    var seg = new Float32Array(segLen);
    var segSq = 0;
    for (i = 0; i < segLen; i++) {
      var idxS = segStart + i;
      var v = (idxS >= 0 && idxS < n) ? x[idxS] : 0;
      seg[i] = v;
      segSq += v * v;
    }
    var segRms = Math.sqrt(segSq / segLen) || 1e-6;

    // 幅度归一到固定 RMS，消除远近/音量差异
    var gain = TARGET_RMS / segRms;
    for (i = 0; i < segLen; i++) seg[i] = Math.max(-1, Math.min(1, seg[i] * gain));

    // 预加重（MFCC 用）
    var pre = new Float32Array(segLen);
    pre[0] = seg[0];
    for (i = 1; i < segLen; i++) pre[i] = seg[i] - 0.97 * seg[i - 1];

    // 分帧
    var paddedLen = Math.max(segLen, FRAME);
    var nFrames = Math.max(1, Math.floor((paddedLen - FRAME) / HOP) + 1);
    var mfcc = new Float32Array(nFrames * N_MFCC);
    var centroid = new Float32Array(nFrames);
    var re = new Float32Array(FFT_N);
    var im = new Float32Array(FFT_N);
    var power = new Float32Array(N_BINS);
    var logMel = new Float32Array(N_MELS);
    var fi;
    var spSum = 0;
    var spFrames = new Float32Array(nFrames);
    var nzFrames = new Float32Array(nFrames);
    var specLo = Math.ceil(300 * FFT_N / SR);   // ~300Hz 语音下限
    var specHi = Math.floor(3400 * FFT_N / SR);
    var noiseLo = Math.ceil(5200 * FFT_N / SR); // 高频噪声带
    var noiseHi = Math.floor(7600 * FFT_N / SR);

    for (fi = 0; fi < nFrames; fi++) {
      var off = fi * HOP;
      for (i = 0; i < FFT_N; i++) {
        var s = off + i < segLen && i < FRAME ? pre[off + i] * HANN[i] : 0;
        re[i] = s;
        im[i] = 0;
      }
      fft(re, im);
      for (var k = 0; k < N_BINS; k++) power[k] = re[k] * re[k] + im[k] * im[k];
      // 频带能量：语音带(300~3400Hz) 与 高频带(5.2~7.6kHz)。高频带取逐帧能量的低分位作为噪声底，
      // 这样擦音（s/sh/x/q/j 等）只在少数帧出现高频能量时不会被误判成噪声。
      var spFrame = 0;
      var nzFrame = 0;
      for (var kb = specLo; kb <= specHi && kb < N_BINS; kb++) spFrame += power[kb];
      for (var kn = noiseLo; kn <= noiseHi && kn < N_BINS; kn++) nzFrame += power[kn];
      spFrames[fi] = spFrame;
      nzFrames[fi] = nzFrame;
      spSum += spFrame;

      // Mel 能量
      for (var m = 0; m < N_MELS; m++) {
        var weights = MEL_FB[m];
        var e = 0;
        for (var w = 0; w < weights.length; w += 2) e += power[weights[w]] * weights[w + 1];
        logMel[m] = Math.log(e + 1e-10);
      }
      // DCT → c1..c13
      for (var c = 0; c < N_MFCC; c++) {
        var row = DCT_MAT[c];
        var sum = 0;
        for (var mm = 0; mm < N_MELS; mm++) sum += logMel[mm] * row[mm];
        mfcc[fi * N_MFCC + c] = sum;
      }
      // 谱质心
      var num = 0;
      var den = 0;
      for (var kk = 1; kk < N_BINS; kk++) {
        num += power[kk] * kk;
        den += power[kk];
      }
      centroid[fi] = den > 1e-12 ? (num / den) * (SR / FFT_N) : 0;
    }

    // 基频 / 声调曲线（与 MFCC 帧一一对应，多出来的截断）
    var f0res = trackF0(seg, nFrames);
    var voicedCount = 0;
    var harmSum = 0;
    for (i = 0; i < nFrames; i++) {
      if (f0res.voiced[i]) {
        voicedCount++;
        harmSum += f0res.harm[i];
      }
    }
    var nzSorted = Array.prototype.slice.call(nzFrames).sort(function (a, b) { return a - b; });
    var nzFloor = nzSorted[Math.floor(nzSorted.length * 0.15)] || 0;
    var snrDb = nFrames
      ? 10 * Math.log10(((spSum / nFrames) + 1e-12) / (nzFloor + 1e-12))
      : 0;
    if (!isFinite(snrDb)) snrDb = 0;
    snrDb = Math.max(0, Math.min(50, snrDb));

    return {
      ok: true,
      sr: SR,
      hop: HOP / SR,
      origDur: origDur,
      clipRatio: n ? clipCount / n : 0,
      peak: trim.peak || 0,
      leadSil: trim.leadingSilence,
      trailSil: trim.trailingSilence,
      activeDur: segLen / SR,
      activeRatio: origDur > 0 ? (segLen / SR) / origDur : 0,
      snrDb: snrDb,
      nFrames: nFrames,
      mfcc: mfcc,
      centroid: centroid,
      f0St: f0res.f0St,
      voiced: f0res.voiced,
      harm: f0res.harm,
      voicedRatio: nFrames ? voicedCount / nFrames : 0,
      meanHarm: voicedCount ? harmSum / voicedCount : 0,
      medianF0: f0res.medianF0,
      reason: '',
    };
  }

  return {
    SR: SR,
    FRAME: FRAME,
    HOP: HOP,
    N_MFCC: N_MFCC,
    resample: resample,
    analyzeTrim: analyzeTrim,
    extract: extract,
    fft: fft,
  };
});

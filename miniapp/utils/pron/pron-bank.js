/* 拼音星球 · 端侧参考音模板打包/解包
   模板即 pron-dsp.extract 的轻量版特征（MFCC 13 维 int16×100、谱质心 uint16 Hz、
   F0 半音 int8×10、谐波度 uint8、浊音位图）→ base64，一个模板约 1–1.5KB。
   训练工程生成 refs/*.json 用 packFeature；浏览器评分时 unpackFeature 还原成特征对象。 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.PSPronBank = factory();
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  var B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  var B64_REV = null;
  function initRev() {
    if (B64_REV) return B64_REV;
    B64_REV = {};
    for (var i = 0; i < B64.length; i++) B64_REV[B64.charAt(i)] = i;
    return B64_REV;
  }

  // 不依赖 atob/btoa/Buffer（小程序与旧 WebView 可能都没有），纯 JS 实现
  function bytesToB64(u8) {
    if (typeof Buffer !== 'undefined' && Buffer.from) {
      return Buffer.from(u8.buffer, u8.byteOffset, u8.byteLength).toString('base64');
    }
    var s = '';
    var n = u8.length;
    var i = 0;
    while (i < n) {
      var a = u8[i++];
      var b = i < n ? u8[i++] : -1;
      var c = i < n ? u8[i++] : -1;
      s += B64[a >> 2];
      s += B64[((a & 3) << 4) | ((b < 0 ? 0 : b) >> 4)];
      s += b < 0 ? '=' : B64[((b & 15) << 2) | ((c < 0 ? 0 : c) >> 6)];
      s += c < 0 ? '=' : B64[c & 63];
    }
    return s;
  }

  function b64ToBytes(str) {
    if (typeof Buffer !== 'undefined' && Buffer.from) {
      var b = Buffer.from(str, 'base64');
      return new Uint8Array(b.buffer, b.byteOffset, b.byteLength);
    }
    var rev = initRev();
    var len = str.length;
    var out = new Uint8Array(Math.ceil((len * 3) / 4));
    var p = 0;
    var buf = 0;
    var bits = 0;
    for (var i = 0; i < len; i++) {
      var ch = str.charAt(i);
      if (ch === '=') break;
      var v = rev[ch];
      if (v === undefined) continue;
      buf = (buf << 6) | v;
      bits += 6;
      if (bits >= 8) {
        bits -= 8;
        out[p++] = (buf >> bits) & 0xFF;
      }
    }
    return out.subarray(0, p);
  }

  function clampInt(v, lo, hi) { return v < lo ? lo : (v > hi ? hi : v); }

  /**
   * 把 pron-dsp.extract 的输出压成紧凑模板。
   * tag: 说话人标识（如 'flo' / 'tingting'）；key 仅用于整库条目。
   */
  function packFeature(f, tag, key) {
    var n = f.nFrames || 0;
    var arr = new Uint8Array(n * 30 + Math.ceil(n / 8));
    var dv = new DataView(arr.buffer);
    var off = 0;
    var i, c;
    for (i = 0; i < n; i++) {
      for (c = 0; c < 13; c++) {
        var m = f.mfcc[i * 13 + c];
        dv.setInt16(off, clampInt(Math.round(m * 100), -32768, 32767), true);
        off += 2;
      }
      dv.setUint16(off, clampInt(Math.round(f.centroid[i] || 0), 0, 65535), true);
      off += 2;
      dv.setInt8(off, clampInt(Math.round((f.f0St[i] || 0) * 10), -127, 127));
      off += 1;
      dv.setUint8(off, clampInt(Math.round((f.harm[i] || 0) * 255), 0, 255));
      off += 1;
    }
    var bitsOff = off;
    for (i = 0; i < n; i++) {
      if (f.voiced && f.voiced[i]) arr[bitsOff + (i >> 3)] |= (1 << (i & 7));
    }
    var out = {
      tag: tag || '',
      ok: !!f.ok,
      n: n,
      sr: f.sr || 16000,
      hop: f.hop || 0.01,
      dur: round3(f.activeDur),
      pk: round4(f.peak),
      vr: round3(f.voicedRatio),
      mh: round3(f.meanHarm),
      f0: Math.round(f.medianF0 || 0),
      snr: round2(f.snrDb),
      clip: round4(f.clipRatio),
      ls: round3(f.leadSil),
      ts: round3(f.trailSil),
      od: round3(f.origDur),
      ar: round3(f.activeRatio),
      d: bytesToB64(arr),
    };
    if (key) out.k = key;
    return out;
  }

  function round2(v) { return Math.round((v || 0) * 100) / 100; }
  function round3(v) { return Math.round((v || 0) * 1000) / 1000; }
  function round4(v) { return Math.round((v || 0) * 10000) / 10000; }

  /** 还原成与 pron-dsp.extract 相同结构的特征对象。 */
  function unpackFeature(p) {
    var n = p.n || 0;
    var bytes = b64ToBytes(p.d || '');
    var dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    var mfcc = new Float32Array(n * 13);
    var centroid = new Float32Array(n);
    var f0St = new Float32Array(n);
    var harm = new Float32Array(n);
    var voiced = new Uint8Array(n);
    var off = 0;
    var i, c;
    for (i = 0; i < n; i++) {
      for (c = 0; c < 13; c++) {
        mfcc[i * 13 + c] = dv.getInt16(off, true) / 100;
        off += 2;
      }
      centroid[i] = dv.getUint16(off, true);
      off += 2;
      f0St[i] = dv.getInt8(off) / 10;
      off += 1;
      harm[i] = dv.getUint8(off) / 255;
      off += 1;
    }
    var bitsOff = off;
    for (i = 0; i < n; i++) voiced[i] = (bytes[bitsOff + (i >> 3)] >> (i & 7)) & 1;
    return {
      ok: !!p.ok,
      sr: p.sr || 16000,
      hop: p.hop || 0.01,
      origDur: p.od || 0,
      clipRatio: p.clip || 0,
      peak: p.pk || 0,
      leadSil: p.ls || 0,
      trailSil: p.ts || 0,
      activeDur: p.dur || 0,
      activeRatio: p.ar || 0,
      snrDb: p.snr || 0,
      nFrames: n,
      mfcc: mfcc,
      centroid: centroid,
      f0St: f0St,
      voiced: voiced,
      harm: harm,
      voicedRatio: p.vr || 0,
      meanHarm: p.mh || 0,
      medianF0: p.f0 || 0,
      reason: '',
      tag: p.tag || '',
      packedKey: p.k || '',
    };
  }

  return {
    packFeature: packFeature,
    unpackFeature: unpackFeature,
    bytesToB64: bytesToB64,
    b64ToBytes: b64ToBytes,
  };
});

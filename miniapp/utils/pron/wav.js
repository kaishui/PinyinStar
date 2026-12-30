/* 拼音星球 · 小程序录音解码
   微信 RecorderManager 以 format:'wav' / sampleRate:16000 录制的文件是标准 RIFF WAVE（16-bit PCM）。
   这里只做 RIFF 解析 → 单声道 Float32（多声道时取第一声道），采样率按文件头返回，
   交给 pron-dsp.extract 重采样到 16k。无法识别（mp3/aac/webm 等）时返回 null，由页面降级为自评。 */
'use strict';

function fourcc(u8, off) {
  return String.fromCharCode(u8[off], u8[off + 1], u8[off + 2], u8[off + 3]);
}

/**
 * 解码 WAV → { pcm: Float32Array, sampleRate, channels, bits, durationMs }
 * 失败返回 null。
 */
function decodeWav(buf) {
  if (!buf || !buf.byteLength || buf.byteLength < 44) return null;
  var u8 = new Uint8Array(buf);
  if (fourcc(u8, 0) !== 'RIFF' || fourcc(u8, 8) !== 'WAVE') return null;
  var dv = new DataView(buf);
  var pos = 12;
  var fmt = null;
  var dataOff = -1;
  var dataLen = 0;
  while (pos + 8 <= u8.length) {
    var id = fourcc(u8, pos);
    var size = dv.getUint32(pos + 4, true);
    var body = pos + 8;
    if (id === 'fmt ') {
      fmt = {
        format: dv.getUint16(body, true),
        channels: dv.getUint16(body + 2, true) || 1,
        sampleRate: dv.getUint32(body + 4, true) || 16000,
        bits: dv.getUint16(body + 14, true) || 16,
      };
    } else if (id === 'data') {
      dataOff = body;
      dataLen = Math.min(size, u8.length - body);
      break;
    }
    pos = body + size + (size & 1);
  }
  if (!fmt || dataOff < 0 || dataLen <= 0) return null;
  // 1 = PCM，0xFFFE = WAVE_FORMAT_EXTENSIBLE（PCM 子格式）
  if (fmt.format !== 1 && fmt.format !== 0xFFFE) return null;
  var ch = fmt.channels;
  var bits = fmt.bits;
  if (bits !== 8 && bits !== 16 && bits !== 24 && bits !== 32) return null;
  var bytesPer = bits / 8;
  var frameSize = bytesPer * ch;
  var n = Math.floor(dataLen / frameSize);
  if (n < 16) return null;
  var out = new Float32Array(n);
  var off = dataOff;
  for (var i = 0; i < n; i++) {
    var v;
    if (bits === 16) {
      v = dv.getInt16(off, true) / 32768;
    } else if (bits === 8) {
      v = (u8[off] - 128) / 128;
    } else if (bits === 24) {
      var x = u8[off] | (u8[off + 1] << 8) | (u8[off + 2] << 16);
      if (x & 0x800000) x -= 0x1000000;
      v = x / 8388608;
    } else {
      v = dv.getInt32(off, true) / 2147483648;
    }
    out[i] = v;
    off += frameSize;
  }
  return {
    pcm: out,
    sampleRate: fmt.sampleRate,
    channels: ch,
    bits: bits,
    durationMs: Math.round((n / fmt.sampleRate) * 1000),
  };
}

module.exports = { decodeWav: decodeWav };

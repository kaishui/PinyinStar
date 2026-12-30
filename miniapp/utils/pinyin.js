// 拼音规则工具（与 Android 版 PinyinRules 的标调规则保持一致）

const TONE_TABLE = {
  a: ['ā', 'á', 'ǎ', 'à'],
  o: ['ō', 'ó', 'ǒ', 'ò'],
  e: ['ē', 'é', 'ě', 'è'],
  i: ['ī', 'í', 'ǐ', 'ì'],
  u: ['ū', 'ú', 'ǔ', 'ù'],
  ü: ['ǖ', 'ǘ', 'ǚ', 'ǜ'],
};

/**
 * 给无调拼音标上声调：a > o > e > (i/u/ü 取最后一个)，轻声(0)不标。
 */
function markTone(plain, tone) {
  if (!plain) return '';
  if (!tone) return plain;
  let idx = -1;
  for (let i = 0; i < plain.length; i++) {
    const ch = plain[i];
    if (ch === 'a' || ch === 'o' || ch === 'e') {
      idx = i;
      break;
    }
  }
  if (idx < 0) {
    for (let i = plain.length - 1; i >= 0; i--) {
      if (TONE_TABLE[plain[i]]) {
        idx = i;
        break;
      }
    }
  }
  if (idx < 0) return plain;
  const isV = plain[idx] === 'v' ? 'ü' : plain[idx];
  const marked = TONE_TABLE[isV] && TONE_TABLE[isV][tone - 1];
  if (!marked) return plain;
  return plain.slice(0, idx) + marked + plain.slice(idx + 1);
}

/** 拆分复韵母/鼻韵母为声韵拼读积木，如 ai → ['a','i']、ang → ['a','ng']。 */
function splitFinal(code) {
  if (!code) return [];
  if (code.length <= 1) return [code];
  if (code.slice(-2) === 'ng') {
    return [code.slice(0, code.length - 2), 'ng'];
  }
  return code.split('');
}

/** 把 1..4 的数字声调转成中文字样。 */
function toneName(tone) {
  return ['轻声', '一声', '二声', '三声', '四声'][tone] || '';
}

function shuffle(list) {
  const arr = list.slice();
  for (let i = arr.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    const t = arr[i];
    arr[i] = arr[j];
    arr[j] = t;
  }
  return arr;
}

module.exports = {
  markTone,
  splitFinal,
  toneName,
  shuffle,
};

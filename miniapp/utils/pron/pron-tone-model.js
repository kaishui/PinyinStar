/* 拼音星球 · 跨说话人声调分类器权重（由 pron-training/train_tone.js 生成，勿手改） */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.PS_TONE_MODEL = factory();
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  return {"version":"PS-ToneClf-1.0","framework":"softmax-14-4","desc":"12 点零均值半音轮廓经标准差归一 + 音域 + 符号斜率 → 四声概率；训练说话人：tingting/flo/sandy/eddy/shelley/reed/grandma","voices":["tingting","flo","sandy","eddy","shelley","reed","grandma","grandpa"],"W":[[-0.43152,-0.30647,-0.30259,-0.10175,0.02553,0.11665,0.24419,0.0859,0.4194,-0.38562,0.53289,0.1208,-3.09967,-1.4131],[0.46622,-0.60429,-0.54784,-0.03377,-0.10328,-0.27225,0.05765,0.78488,0.14514,-0.29996,0.63538,-0.2106,1.59798,0.46307],[0.18126,0.40696,0.73785,0.01759,-0.20577,-0.10851,-0.91142,-0.67899,0.09437,0.58057,-0.14313,0.05426,0.23247,0.44368],[-0.20907,0.51727,0.10492,0.1345,0.28323,0.27401,0.60638,-0.1903,-0.64819,0.1181,-1.00934,0.04232,1.28919,0.50633]],"b":[4.20884,-2.29744,-0.31427,-1.59714]};
});

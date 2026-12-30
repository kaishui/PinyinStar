// 音频播放：优先播放内置离线示范音（/audio/<key>.mp3），支持静音开关与录音回放

const ds = require('./dataset.js');
const store = require('./store.js');

let innerCtx = null;
let recorder = null;
let recorderStopHandler = null;

function shouldPlay() {
  try {
    return store.load().sound !== false;
  } catch (e) {
    return true;
  }
}

function getCtx() {
  if (!innerCtx) {
    innerCtx = wx.createInnerAudioContext();
    innerCtx.obeyMuteSwitch = false;
    innerCtx.onError(() => {
      // 资源缺失或设备异常时不打断游戏流程
    });
  }
  return innerCtx;
}

/** 播放内置示范音，返回是否实际播放。 */
function play(key) {
  if (!key || !ds.hasAudio(key)) return false;
  if (!shouldPlay()) return false;
  try {
    const ctx = getCtx();
    if (ctx.src) ctx.stop();
    ctx.src = `/audio/${key}.mp3`;
    ctx.play();
    return true;
  } catch (e) {
    return false;
  }
}

/** 播放任意本地/临时音频文件（录制回放用）。 */
function playFile(path) {
  if (!path) return false;
  try {
    const ctx = getCtx();
    if (ctx.src) ctx.stop();
    ctx.src = path;
    ctx.play();
    return true;
  } catch (e) {
    return false;
  }
}

function stop() {
  try {
    if (innerCtx) innerCtx.stop();
  } catch (e) {
    // ignore
  }
}

function getRecorder() {
  if (!recorder) {
    recorder = wx.getRecorderManager();
    recorder.onStop((res) => {
      if (recorderStopHandler) {
        const h = recorderStopHandler;
        recorderStopHandler = null;
        h(res || {});
      }
    });
    recorder.onError((err) => {
      if (recorderStopHandler) {
        const h = recorderStopHandler;
        recorderStopHandler = null;
        h({ error: err || true });
      }
    });
  }
  return recorder;
}

/** 开始录音（16k 单声道 mp3），结束或出错时回调。 */
function startRecord(options, onStop) {
  const opts = options || {};
  recorderStopHandler = onStop;
  try {
    const r = getRecorder();
    r.start({
      duration: opts.duration || 8000,
      sampleRate: 16000,
      numberOfChannels: 1,
      encodeBitRate: 48000,
      format: 'mp3',
    });
  } catch (e) {
    // 隐私接口未声明 / 基础库不支持时不让页面崩溃
    const h = recorderStopHandler;
    recorderStopHandler = null;
    if (h) h({ error: (e && e.message) || true });
  }
}

function stopRecord() {
  try {
    if (recorder) recorder.stop();
  } catch (e) {
    // ignore
  }
}

function destroy() {
  stop();
  try {
    if (innerCtx) {
      innerCtx.destroy();
      innerCtx = null;
    }
  } catch (e) {
    // ignore
  }
}

module.exports = {
  play,
  playFile,
  stop,
  startRecord,
  stopRecord,
  destroy,
};

// 音频播放：优先播放内置离线示范音（/audio/<key>.mp3），支持静音开关与录音回放

const ds = require('./dataset.js');
const store = require('./store.js');
const wav = require('./pron/wav.js');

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

/** 开始录音（16k 单声道 wav，端侧评分需要原始 PCM），结束或出错时回调。 */
function startRecord(options, onStop) {
  const opts = options || {};
  recorderStopHandler = onStop;
  try {
    const r = getRecorder();
    r.start({
      duration: opts.duration || 8000,
      sampleRate: 16000,
      numberOfChannels: 1,
      format: 'wav',
    });
  } catch (e) {
    // 隐私接口未声明 / 基础库不支持时不让页面崩溃
    const h = recorderStopHandler;
    recorderStopHandler = null;
    if (h) h({ error: (e && e.message) || true });
  }
}

/**
 * 读取录音文件并解码成 WAV PCM，回调 cb(err, { pcm: Float32Array, sampleRate, durationMs })。
 * 解码失败（非 WAV / 文件读不到）时 cb(err)，页面据此降级为「听示范 + 自评」。
 */
function readRecordPcm(filePath, cb) {
  let done = false;
  function finish(err, data) {
    if (done) return;
    done = true;
    cb(err, data);
  }
  if (!filePath) {
    finish({ error: 'no_file' });
    return;
  }
  try {
    wx.getFileSystemManager().readFile({
      filePath: filePath,
      success: (res) => {
        try {
          const decoded = wav.decodeWav(res.data);
          if (!decoded) {
            finish({ error: 'decode' });
            return;
          }
          finish(null, decoded);
        } catch (e) {
          finish({ error: 'decode' });
        }
      },
      fail: () => finish({ error: 'read' }),
    });
  } catch (e) {
    finish({ error: 'read' });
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
  readRecordPcm,
  destroy,
};

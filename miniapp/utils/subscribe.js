// 拼音星球小程序 · 微信订阅消息（每周学习报告提醒）
// 依赖 ../config.js 的 WEEKLY_TEMPLATE_ID / SUBSCRIBE_ENABLED。
//
// 设计原则：绝不假装已上线、绝不抛异常。
//   · 未配置模板（默认状态）或当前微信版本不支持 requestSubscribeMessage：
//     requestWeekly() 直接 resolve({ ok:false, status:'unconfigured', message:'…中文提示…' })，不写订阅记录；
//   · 真正调用 wx.requestSubscribeMessage 后，按模板结果返回 accepted / rejected / banned / error；
//   · 只有 accepted 才把订阅时间写入本地存储（key: ps_weekly_sub_at）。
//
// 注意：微信「一次性订阅消息」每同意一次只能发一条；所以本地订阅记录 8 天后视为过期，
// 家长收到周报后需要在家长中心再点一次「🔔 订阅每周提醒」。

const config = require('../config.js');

const SUB_AT_KEY = 'ps_weekly_sub_at';
const SUB_MAX_AGE_MS = 8 * 24 * 60 * 60 * 1000; // 订阅记录有效期：8 天
const CLOCK_SKEW_MS = 5 * 60 * 1000;            // 容忍设备时钟小幅回拨

const MSG = {
  ACCEPTED: '订阅成功！每周日晚上微信提醒你来看周报～',
  REJECTED: '没关系，想订阅时随时可以再点「订阅每周提醒」～',
  BANNED: '订阅消息被限制了，请稍后再试，或在微信设置里打开订阅消息～',
  UNCONFIGURED: '订阅周报还没开通：需要先在小程序后台配置订阅消息模板',
  UNSUPPORTED: '当前微信版本不支持订阅消息，升级微信后再试试吧～',
  ERROR: '订阅没有成功，请稍后再试～',
};

function getWx() {
  try {
    return (typeof wx !== 'undefined' && wx) ? wx : null;
  } catch (e) {
    return null;
  }
}

function templateId() {
  return (config && typeof config.WEEKLY_TEMPLATE_ID === 'string') ? config.WEEKLY_TEMPLATE_ID.trim() : '';
}

/** 是否已在 config.js 里填好开关和模板 ID（不看运行环境） */
function isConfigured() {
  return !!(config && config.SUBSCRIBE_ENABLED === true && templateId());
}

/** 当前微信基础库是否提供 requestSubscribeMessage */
function hasApi() {
  const w = getWx();
  if (!w || typeof w.requestSubscribeMessage !== 'function') return false;
  try {
    if (typeof w.canIUse === 'function') return !!w.canIUse('requestSubscribeMessage');
  } catch (e) {
    return false;
  }
  return true;
}

/** 是否可以真正发起订阅：配置齐全 + 运行环境支持 */
function isEnabled() {
  return isConfigured() && hasApi();
}

/** 开通指引（未配置时给家长 / 管理员看） */
function setupGuide() {
  return '开通方法（需要小程序管理员）：\n' +
    '1. 登录 mp.weixin.qq.com → 功能 → 订阅消息；\n' +
    '2. 从公共模板库选一个「学习报告 / 周报」类一次性模板；\n' +
    '3. 把模板 ID 填到小程序 config.js 的 WEEKLY_TEMPLATE_ID，并把 SUBSCRIBE_ENABLED 改为 true。\n' +
    '（当前为未开通状态，订阅不会生效，也不会保存任何订阅记录。）';
}

/** 读取本地订阅时间戳；没有 / 非法返回 0 */
function subscribedAt() {
  const w = getWx();
  if (!w || typeof w.getStorageSync !== 'function') return 0;
  try {
    const v = w.getStorageSync(SUB_AT_KEY);
    return (typeof v === 'number' && isFinite(v) && v > 0) ? v : 0;
  } catch (e) {
    return 0;
  }
}

/** 当前是否处于「已订阅」状态（8 天内） */
function isSubscribed(now) {
  const at = subscribedAt();
  if (!at) return false;
  const t = (typeof now === 'number' && isFinite(now)) ? now : ((now instanceof Date) ? now.getTime() : Date.now());
  const age = t - at;
  return age >= -CLOCK_SKEW_MS && age <= SUB_MAX_AGE_MS;
}

function pad2(n) {
  return n < 10 ? `0${n}` : `${n}`;
}

function formatDate(ts) {
  const d = new Date(ts);
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`;
}

/** 家长中心里显示的订阅状态文案 */
function statusText(now) {
  if (!isConfigured()) return '未开通：需要在小程序后台配置订阅消息模板（见 config.js 说明）';
  if (isSubscribed(now)) {
    const at = subscribedAt();
    return `已订阅（${formatDate(at)}）：每周日晚上微信提醒你；每条订阅提醒一次，收到后可再点一次订阅`;
  }
  if (!hasApi()) return '当前微信版本不支持订阅消息，升级微信后再试试～';
  return '还没订阅：点「🔔 订阅每周提醒」，在微信弹窗里选「允许」';
}

/** 结构化状态，方便页面 setData */
function status(now) {
  return {
    configured: isConfigured(),
    enabled: isEnabled(),
    subscribed: isSubscribed(now),
    subscribedAt: subscribedAt(),
    text: statusText(now),
  };
}

/**
 * 发起「订阅每周提醒」。始终返回 Promise，永不 reject、不抛异常：
 *   { ok:true,  status:'accepted', message, subscribedAt }
 *   { ok:false, status:'rejected' | 'banned' | 'unconfigured' | 'error', message, errMsg? }
 * status === 'unconfigured' 包含两种情况：模板未配置（config.js）或当前微信版本不支持 requestSubscribeMessage。
 */
function requestWeekly() {
  return new Promise((resolve) => {
    let settled = false;
    const done = (r) => {
      if (settled) return;
      settled = true;
      resolve(r);
    };

    if (!isConfigured()) {
      done({ ok: false, status: 'unconfigured', message: MSG.UNCONFIGURED });
      return;
    }
    if (!hasApi()) {
      done({ ok: false, status: 'unconfigured', message: MSG.UNSUPPORTED });
      return;
    }

    const tid = templateId();
    try {
      wx.requestSubscribeMessage({
        tmplIds: [tid],
        success(res) {
          const r = res ? res[tid] : '';
          if (r === 'accept') {
            const at = Date.now();
            try {
              wx.setStorageSync(SUB_AT_KEY, at);
            } catch (e) { /* 存储失败不影响微信侧已同意的事实，但下次会显示未订阅 */ }
            done({ ok: true, status: 'accepted', message: MSG.ACCEPTED, subscribedAt: at });
          } else if (r === 'reject') {
            done({ ok: false, status: 'rejected', message: MSG.REJECTED });
          } else if (r === 'ban') {
            done({ ok: false, status: 'banned', message: MSG.BANNED });
          } else {
            done({ ok: false, status: 'error', message: MSG.ERROR, errCode: r || '' });
          }
        },
        fail(err) {
          const em = (err && err.errMsg) ? String(err.errMsg) : '';
          if (em.indexOf('ban') >= 0) {
            done({ ok: false, status: 'banned', message: MSG.BANNED, errMsg: em });
            return;
          }
          done({ ok: false, status: 'error', message: MSG.ERROR, errMsg: em });
        },
      });
    } catch (e) {
      done({ ok: false, status: 'error', message: MSG.ERROR, errMsg: String(e && e.message ? e.message : e) });
    }
  });
}

module.exports = {
  SUB_AT_KEY,
  SUB_MAX_AGE_MS,
  MSG,
  templateId,
  isConfigured,
  hasApi,
  isEnabled,
  isSubscribed,
  subscribedAt,
  statusText,
  status,
  requestWeekly,
  setupGuide,
};

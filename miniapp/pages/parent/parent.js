const ds = require('../../utils/dataset.js');
const store = require('../../utils/store.js');
const weekly = require('../../utils/weekly.js');
const subscribe = require('../../utils/subscribe.js');

const TAG_LABEL = {
  TONE: '声调',
  CONFUSION: '易混声母 / 韵母',
  BLEND: '拼读',
  HANZI: '认字',
  STROKE: '笔顺',
  FOLLOW: '跟读',
};

Page({
  data: {
    masteredPct: 0,
    practiced: 0,
    itemTotal: 0,
    totalAttempts: 0,
    totalStars: 0,
    maxStars: 24,
    avgLatency: '—',
    weakTags: [],
    pron: { count: 0, avgScore: 0, avgTone: 0, avgPhone: 0, weakText: '' },
    sound: true,
    hasProgress: false,
    // 每周学习报告（📅）
    weeklyTitle: '本周学习报告',
    weeklyStats: '',
    weeklyLines: [],
    // 微信订阅周报（🔔）：未配置模板时 subEnabled=false，按钮仍可点，会弹出「未开通」说明
    subText: '',
    subEnabled: false,
    subscribed: false,
  },

  onShow() {
    this.refresh();
  },

  /** 转发给好友 / 家长群（按钮 open-type="share" 触发）：落地页固定首页，不带 query */
  onShareAppMessage() {
    return {
      title: '拼音星球 · 每周听写卡和学习报告，家长一看就懂',
      path: '/pages/home/home',
    };
  },

  /** 分享到朋友圈：query 留空，落地页同样是首页 */
  onShareTimeline() {
    return {
      title: '拼音星球 · 每周听写卡和学习报告，家长一看就懂',
      query: '',
    };
  },

  refresh() {
    const profile = store.load();
    const report = store.buildReport(profile);

    let latSum = 0;
    let latN = 0;
    Object.keys(profile.states).forEach((k) => {
      const s = profile.states[k];
      if (s.avgLatency > 0) {
        latSum += s.avgLatency;
        latN += 1;
      }
    });

    const weakTags = report.weakTags.map((w) => ({
      tag: w.tag,
      label: TAG_LABEL[w.tag] || w.tag,
      count: w.count,
      sample: (w.items || []).map((id) => this.labelFor(id)).filter(Boolean).slice(0, 3).join('、'),
    }));

    const pronRep = report.pron || { count: 0, avgScore: 0, avgTone: 0, avgPhone: 0, weakest: [] };
    const pronWeakText = (pronRep.weakest || []).map((it) => this.labelFor(it.key)).filter(Boolean).slice(0, 3).join('、');

    // 每周学习报告：口径同 Web 版 PSHabit.weeklySummary（3–5 条短句），并顺手把本周快照存到本机
    const now = Date.now();
    let wk = null;
    try {
      wk = weekly.buildWeekly(profile, now);
    } catch (e) {
      wk = null;
    }
    this.weekly = wk;
    if (wk) {
      try {
        weekly.saveSnapshot(profile, now);
      } catch (e) { /* 快照写失败不影响页面 */ }
    }
    const sub = subscribe.status(now);

    this.setData({
      pron: {
        count: pronRep.count,
        avgScore: pronRep.avgScore,
        avgTone: pronRep.avgTone,
        avgPhone: pronRep.avgPhone,
        weakText: pronWeakText,
      },
      masteredPct: report.masteryPct,
      practiced: report.practiced,
      itemTotal: ds.raw.lessonItems.length,
      totalAttempts: report.totalAttempts,
      totalStars: report.stars,
      maxStars: ds.raw.lessons.length * 3,
      avgLatency: latN ? `${Math.round(latSum / latN / 100) / 10} 秒` : '—',
      weakTags,
      sound: profile.sound !== false,
      hasProgress: Object.keys(profile.states).length > 0,
      weeklyTitle: wk ? `本周学习报告 · ${wk.weekStart} 起` : '本周学习报告',
      weeklyStats: wk
        ? `学习 ${wk.activeDays} 天 · 练习 ${wk.attempts} 题 · 新学会 ${wk.learnedCount} 个`
        : '',
      weeklyLines: wk ? wk.lines : [],
      subText: sub.text,
      subEnabled: sub.enabled,
      subscribed: sub.subscribed,
    });
  },

  /** 只刷新订阅状态（点完订阅按钮后调用） */
  refreshSub() {
    const sub = subscribe.status();
    this.setData({
      subText: sub.text,
      subEnabled: sub.enabled,
      subscribed: sub.subscribed,
    });
  },

  /** 📋 复制周报：把本周小结复制到剪贴板，家长可以粘贴发给家人 */
  copyWeekly() {
    let wk = this.weekly;
    if (!wk) {
      try { wk = weekly.buildWeekly(store.load(), Date.now()); } catch (e) { wk = null; }
    }
    const text = weekly.copyText(wk);
    if (!text) {
      wx.showToast({ title: '周报还没生成好，稍后再试～', icon: 'none' });
      return;
    }
    wx.setClipboardData({
      data: text,
      success: () => {
        wx.showToast({ title: '周报已复制，可以粘贴发给家人啦～', icon: 'none' });
      },
      fail: () => {
        wx.showToast({ title: '复制没成功，请再点一次试试', icon: 'none' });
      },
    });
  },

  /** 🔔 订阅每周提醒：按 subscribe.requestWeekly 的 status 给出提示；未配置时弹窗说明怎么开通 */
  subscribeWeekly() {
    if (this.subBusy) return;
    this.subBusy = true;
    subscribe.requestWeekly().then((res) => {
      this.subBusy = false;
      this.refreshSub();
      const status = res && res.status;
      if (status === 'accepted') {
        wx.showToast({ title: '订阅成功！周日晚上见～', icon: 'none' });
        return;
      }
      if (status === 'unconfigured') {
        wx.showModal({
          title: '订阅周报还没开通',
          content: `${res.message}\n\n${subscribe.setupGuide()}`,
          showCancel: false,
          confirmText: '知道啦',
        });
        return;
      }
      if (status === 'rejected') {
        wx.showToast({ title: '没关系，想订阅时随时再来～', icon: 'none' });
        return;
      }
      wx.showToast({ title: (res && res.message) || '订阅没有成功，请稍后再试～', icon: 'none' });
    });
  },

  labelFor(id) {
    if (!id) return '';
    if (id.indexOf('ini_') === 0 || id.indexOf('fin_') === 0 || id.indexOf('whl_') === 0) {
      const p = ds.phonemeById[id];
      return p ? p.display : '';
    }
    if (id.indexOf('syl_') === 0) {
      const s = ds.syllableById[id];
      return s ? s.toneMark : '';
    }
    if (id.indexOf('hz_') === 0) {
      const h = ds.hanziById[id];
      return h ? h.char : '';
    }
    if (id.indexOf('wrd_') === 0) {
      const w = ds.wordById[id];
      return w ? w.text : '';
    }
    return '';
  },

  toggleSound(e) {
    const profile = store.load();
    profile.sound = !!e.detail.value;
    store.save(profile);
    this.setData({ sound: profile.sound });
    wx.showToast({ title: profile.sound ? '示范音已打开' : '示范音已静音', icon: 'none' });
  },

  resetProgress() {
    wx.showModal({
      title: '清空学习进度',
      content: '会清掉关卡星星、掌握度和错音本，清空后无法恢复。确定要清空吗？',
      confirmText: '确认清空',
      confirmColor: '#E4738F',
      cancelText: '先不清',
      success: (res) => {
        if (!res.confirm) return;
        const keepSound = this.data.sound;
        const profile = store.emptyProfile();
        profile.sound = keepSound;
        store.save(profile);
        this.refresh();
        wx.showToast({ title: '已经清空啦', icon: 'none' });
      },
    });
  },

  aboutApp() {
    wx.showModal({
      title: '关于拼音星球',
      content: '给 5–7 岁小朋友的学拼音认字互动小程序。无需注册、无广告，全部学习记录只存在本机，不会上传。示范音为本机合成的离线语音。跟读由端侧小模型（多声部模板比对 + 说话人无关声调分类器 + 约 2200 参数的小网络）在本机评分；「小星出题」会按最近最弱的声调和题项自动组卷。',
      showCancel: false,
      confirmText: '知道啦',
    });
  },

  aboutLicenses() {
    wx.showModal({
      title: '素材与许可说明',
      content: '拼音规则参考公开拼音方案；示例汉字为常用字表内容。小程序内所有示范音由本机离线合成，仅用于教学演示。',
      showCancel: false,
      confirmText: '好的',
    });
  },
});

const ds = require('../../utils/dataset.js');
const store = require('../../utils/store.js');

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
  },

  onShow() {
    this.refresh();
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

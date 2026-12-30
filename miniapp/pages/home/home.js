const ds = require('../../utils/dataset.js');
const store = require('../../utils/store.js');
const tutorPlan = require('../../utils/pron/pron-tutor.js');

const GREETINGS = [
  '今天也来和拼音小精灵玩吧～',
  '读一读、拼一拼，你真棒！',
  '慢慢来，读错了也没关系哦。',
  '每天练一点点，拼音越来越熟～',
];

Page({
  data: {
    greeting: GREETINGS[0],
    totalStars: 0,
    maxStars: 24,
    masteredCount: 0,
    unlockedCount: 1,
    totalLessons: 8,
    dailyDone: false,
    dailyTip: '8 道综合小题，检测今天的掌握情况',
    tutorTip: '小星边出题边认识你：读几句就知道哪里要多练啦～',
    lessons: [],
    sound: true,
  },

  onShow() {
    this.refresh();
  },

  refresh() {
    const profile = store.load();
    const lessonsRaw = ds.raw.lessons;
    const lessons = lessonsRaw.map((l, index) => {
      const stars = profile.stars[l.id] || 0;
      const unlocked = store.isLessonUnlocked(profile, lessonsRaw, index);
      const parts = String(l.title).split('：');
      const starIcons = [1, 2, 3].map((n) => ({ on: n <= stars, key: n }));
      const modes = (l.modes || []).map((m) => modeName(m)).join(' · ');
      return {
        id: l.id,
        index: index + 1,
        title: parts[0] || l.title,
        subtitle: parts[1] || '',
        modes,
        stars,
        starIcons,
        unlocked,
        passed: stars >= 1,
      };
    });

    let masteredCount = 0;
    Object.keys(profile.states).forEach((k) => {
      if ((profile.states[k].mastery || 0) >= 4) masteredCount += 1;
    });

    const report = store.buildReport(profile);
    const dailyDone = profile.dailyDate === store.dateKey();
    const dayIndex = new Date().getDate() % GREETINGS.length;

    this.setData({
      lessons,
      totalStars: report.stars,
      maxStars: lessonsRaw.length * 3,
      masteredCount,
      unlockedCount: lessons.filter((l) => l.unlocked).length,
      totalLessons: lessonsRaw.length,
      dailyDone,
      tutorTip: tutorPlan.summary(profile),
      greeting: GREETINGS[dayIndex],
      sound: profile.sound !== false,
    });
  },

  startLesson(e) {
    const id = e.currentTarget.dataset.id;
    const unlocked = e.currentTarget.dataset.unlocked;
    if (!unlocked) {
      wx.showToast({ title: '先完成上一关就能解锁啦', icon: 'none' });
      return;
    }
    wx.navigateTo({ url: `/pages/lesson/lesson?lessonId=${id}` });
  },

  startDaily() {
    wx.navigateTo({ url: '/pages/lesson/lesson?mode=daily' });
  },

  startTutor() {
    wx.navigateTo({ url: '/pages/lesson/lesson?mode=tutor' });
  },

  goParent() {
    wx.navigateTo({ url: '/pages/parent/parent' });
  },
});

function modeName(mode) {
  const map = {
    READ_CARD: '点读',
    LISTEN_PICK: '听辨',
    TONE_DRILL: '声调',
    BLEND: '拼读',
    PICK_HANZI: '识字',
    FOLLOW_READ: '跟读',
    TRACE: '描红',
  };
  return map[mode] || mode;
}

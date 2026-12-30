const ds = require('../../utils/dataset.js');
const store = require('../../utils/store.js');
const tutorPlan = require('../../utils/pron/pron-tutor.js');
const habit = require('../../utils/habit.js');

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
    // 学习节奏（与 Web 版 PSHabit 同口径）：没有练习数据时 showHabit=false，整条不显示
    showHabit: false,
    streak: 0,
    goalText: '',
    goalPct: 0,
    goalDone: false,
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

    // 学习节奏：连胜火焰 / 今日目标进度（x/3）。口径来自 utils/habit.js，与 Web 版一致。
    const now = Date.now();
    let streak = 0;
    let todayLearned = 0;
    let todayCount = 0;
    try {
      streak = habit.streak(profile, now);
      todayLearned = habit.todayLearned(profile, now);
      todayCount = habit.todayCount(profile, now);
    } catch (e) {
      streak = 0;
      todayLearned = 0;
      todayCount = 0;
    }
    const goal = habit.DAILY_GOAL || 3;
    // 没有任何练习数据（没连胜、今天也没练过）时整条不显示；有连胜或今天练过才出现
    const showHabit = streak > 0 || todayCount > 0;
    const goalDone = showHabit && todayLearned >= goal;
    const goalPct = showHabit ? Math.min(100, Math.round((todayLearned / goal) * 100)) : 0;
    const goalText = !showHabit
      ? ''
      : (goalDone
        ? '今日目标已完成 ✓'
        : `今日目标：学会 ${goal} 个新拼音（${todayLearned}/${goal}）`);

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
      showHabit,
      streak,
      goalText,
      goalPct,
      goalDone,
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

  /** 转发给好友 / 家长群：落地页固定是首页（不带任何 query，目标页无需解析参数） */
  onShareAppMessage() {
    return {
      title: shareTitle(),
      path: '/pages/home/home',
    };
  },

  /** 分享到朋友圈：query 留空，落地页同样是首页 */
  onShareTimeline() {
    return {
      title: shareTitle(),
      query: '',
    };
  },
});

/** 分享标题：有已掌握（mastery >= 4）的拼音时带上数量，否则用通用标题；任何异常都回退通用标题 */
function shareTitle() {
  var fallback = '拼音星球 · 和小星一起学拼音';
  try {
    var profile = store.load();
    var states = (profile && profile.states) || {};
    var mastered = 0;
    Object.keys(states).forEach(function (k) {
      if (states[k] && (states[k].mastery || 0) >= 4) mastered += 1;
    });
    if (mastered > 0) return '在拼音星球练了 ' + mastered + ' 个拼音，和我一起玩吧～';
    return fallback;
  } catch (e) {
    return fallback;
  }
}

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

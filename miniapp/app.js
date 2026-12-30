try {
  require('@tencent-ai/workbuddy-analytics').init({ applicationId: '__WORKBUDDY_APPLICATION_ID__' });
} catch (_) {}

App({
  globalData: {
    appName: '拼音星球 PinyinStar',
    version: '1.0.0',
  },
  onLaunch() {
    // 仅本地存储，无账号、无上传；首次启动无需任何网络请求。
  },
});

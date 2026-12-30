// 拼音星球小程序 · 订阅消息 / 周报提醒配置
//
// 当前状态：小程序还没有绑定真实的 AppID / AppSecret，也没有在微信后台配置订阅消息模板，
// 因此下面保持 SUBSCRIBE_ENABLED = false、WEEKLY_TEMPLATE_ID = ''。
// 此时家长中心的「🔔 订阅每周提醒」按钮仍然可以点，但只会弹出「还没开通」的说明（优雅降级），
// 不会假装订阅成功，也不会记录订阅时间。
//
// 开通步骤（需要小程序管理员在微信公众平台操作）：
//   1. 登录 https://mp.weixin.qq.com → 功能 → 订阅消息 → 公共模板库；
//   2. 搜索并选用一个「学习报告 / 周报 / 学习提醒」类的一次性订阅模板
//      （推荐字段：thing1 报告名称 / thing2 统计周期 / number3 学习天数 / number4 练习次数 / number5 新学会个数 / thing6 备注，
//       以你实际选到的模板字段为准，不一致时改 tools/weekly-report-sender/send.js 里的 TEMPLATE_FIELDS）；
//   3. 把模板 ID 填到下面的 WEEKLY_TEMPLATE_ID，并把 SUBSCRIBE_ENABLED 改为 true；
//   4. 服务端下发见 PinyinStar/tools/weekly-report-sender/README.md（需要 WX_APPID / WX_SECRET）。
//
// 说明：微信「一次性订阅消息」每同意一次只能发一条；家长收到周报后需要再点一次订阅。
module.exports = {
  // 微信公众平台 → 订阅消息 → 我的模板 里的模板 ID（形如 'xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx'）
  WEEKLY_TEMPLATE_ID: '',

  // 总开关：只有模板 ID 已填且这里为 true 时，才会真正调用 wx.requestSubscribeMessage
  SUBSCRIBE_ENABLED: false,

  // 点击订阅消息卡片时打开的小程序页面（必须是 app.json 里注册过的页面）
  WEEKLY_PAGE: 'pages/parent/parent',

  // 周报提醒时间（小时，24 小时制）：仅用于文案与文档说明「每周日晚上 20 点后提醒」
  WEEKLY_SEND_HOUR: 20,
};

# 微信订阅消息 · 每周学习周报下发（模板）

小程序端已经在小程序「家长中心 → 📅 每周学习报告」里提供了「订阅每周提醒」入口（`PinyinStarMiniapp/utils/subscribe.js`，模板 ID 在 `PinyinStarMiniapp/config.js` 的 `WEEKLY_TEMPLATE_ID`）。

> 说明：小程序目前没有绑定真实 AppID / AppSecret，也没有在微信后台选模板，因此**订阅消息还没有真正上线**：未配置时点「订阅每周提醒」会提示「先在小程序后台开通」并降级为不提醒，不影响周报查看和复制。以下步骤是上线时要做的事。

## 上线步骤

1. **绑定真实小程序**：小程序发布后，在 [mp.weixin.qq.com](https://mp.weixin.qq.com/) 记下 AppID；「开发管理 → 开发设置」生成 AppSecret（只放服务端环境变量，**不要**写进前端）。
2. **选模板**：公众平台 → 功能 → 订阅消息 → 公共模板库里选一个「学习周报 / 学习提醒」类模板，记下模板 ID 与字段（如 `thing1`、`number2`…），同时开启「一次性订阅」。
3. **填配置**：把模板 ID 填到 `PinyinStarMiniapp/config.js` 的 `WEEKLY_TEMPLATE_ID`，并把 `SUBSCRIBE_ENABLED` 改为 `true`；重新上传小程序代码。
4. **改字段映射**：打开 `send.js` 的 `buildData()`，按第 2 步选到的模板字段名替换示例里的 `thing1 / phrase2 / number3 / number4 / thing5`（微信对 `thing` 类字段有字数限制，如 ≤20 字，超长会被拒）。
5. **准备 reports.json**：每条 `{ "openid": "...", "weekly": { weekStart, activeDays, attempts, learnedCount, pronAvg, childName } }`。`openid` 来自用户在小程序里的登录/授权记录；「一次性订阅」只有用户点过订阅的那一次可以发一条，发完需要用户再次订阅。示例见 `reports.sample.json`。
6. **定时下发**：每周日 20:00 跑一次（cron 或云函数定时触发器）：
   ```bash
   WX_APPID=wx... WX_SECRET=... WX_TEMPLATE_ID=... node send.js --file reports.json
   node send.js --dry-run   # 先看请求体，不联网
   ```
   返回 `errcode=0` 为成功；`43101` 表示用户未订阅/已消耗，`47003` 多为字段超长或空，`40003` 为 openid 无效。

## 脚本说明

- 零依赖（Node 18+ 内置 `fetch`），先取 `access_token`（有效期 2 小时，脚本内现取现用；批量大时建议加缓存）。
- `--dry-run` 读取 `reports.sample.json` 打印请求体，不联网、不需要任何密钥。
- 周报内容由小程序端 `utils/weekly.js` 的 `buildWeekly()` 生成（口径与 Web 的 `habit.weeklySummary` 一致：本周练习天数 / 答题数 / 学会数）；Web 家长中心目前是「复制周报发家人 + 微信订阅说明卡」，不直接发微信消息。

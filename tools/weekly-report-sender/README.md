# 微信订阅消息 · 每周学习周报下发

小程序端已经在小程序「家长中心 → 📅 每周学习报告」里提供了「订阅每周提醒」入口（`PinyinStarMiniapp/utils/subscribe.js`，模板 ID 在 `PinyinStarMiniapp/config.js` 的 `WEEKLY_TEMPLATE_ID`）。

> 说明：小程序目前没有绑定真实 AppID / AppSecret，也没有在微信后台选模板，因此**订阅消息还没有真正上线**：未配置时点「订阅每周提醒」会提示「先在小程序后台开通」并降级为不提醒，不影响周报查看和复制。以下步骤是上线时要做的事。

目录内容：

| 文件 | 说明 |
| --- | --- |
| `send.js` | 下发脚本（零依赖，Node 18+ 内置 `fetch`）；纯函数已 `module.exports` 导出，`require.main === module` 时才执行 CLI |
| `send.test.js` | 单元测试（Node 内置 `assert`，46 项） |
| `reports.sample.json` | 2 条示例周报数据 |
| `config.sample.json` | 配置示例（复制为 `config.json` 后填写；**含 secret，不要提交**） |

## 一、上线步骤（开通订阅消息）

1. **绑定真实小程序**：小程序发布后，在 [mp.weixin.qq.com](https://mp.weixin.qq.com/) 记下 AppID；「开发管理 → 开发设置」生成 AppSecret（只放服务端环境变量 / 本机 `config.json`，**不要**写进前端或提交到仓库）。
2. **选模板**：公众平台 → 功能 → 订阅消息 → 公共模板库里选一个「学习周报 / 学习提醒」类模板，记下模板 ID 与各字段名（如 `thing1`、`number3`…），同时选用「一次性订阅」。
3. **填小程序配置**：把模板 ID 填到 `PinyinStarMiniapp/config.js` 的 `WEEKLY_TEMPLATE_ID`，并把 `SUBSCRIBE_ENABLED` 改为 `true`；重新上传小程序代码。
4. **填下发配置**：复制 `config.sample.json` 为 `config.json`（或任意路径用 `--config` 指定），填 `appid / secret / templateId`，并按下文「字段映射」把 `fieldMap` 改成第 2 步所选模板的真实字段名。
5. **准备 reports.json**：每条 `{ "openid": "...", "weekly": { weekStart, activeDays, attempts, learnedCount, pronAvg, childName } }`（也支持顶层 `{ "reports": [...] }`）。`openid` 来自用户在小程序里的登录/授权记录；「一次性订阅」只有用户点过订阅的那一次可以发一条，发完需要用户再次订阅。示例见 `reports.sample.json`。
6. **先 dry-run 再真实下发**（见下）。

## 二、用法

```bash
# 1) 离线预览：完整走模板组装 + 字段校验/截断，打印 payload 与汇总，不联网、不需要任何密钥
node send.js --dry-run
node send.js --dry-run --reports reports.sample.json --config config.json

# 2) 真实发送（三选一提供配置）
node send.js --config config.json --reports reports.json
WX_APPID=wx... WX_SECRET=... WX_TEMPLATE_ID=... node send.js --reports reports.json
node send.js --config config.json --appid wx... --secret ... --template-id ...

# 3) 单测
node send.test.js        # 或 node tools/weekly-report-sender/send.test.js
```

### 配置优先级（高 → 低）

**命令行参数 > 环境变量 > `--config` 配置文件 > 内置默认值**

| 配置项 | 命令行 | 环境变量 | config.json | 默认值 |
| --- | --- | --- | --- | --- |
| AppID | `--appid` | `WX_APPID` | `appid` | 空（真实发送必填） |
| AppSecret | `--secret` | `WX_SECRET` | `secret` | 空（真实发送必填） |
| 模板 ID | `--template-id` | `WX_TEMPLATE_ID` | `templateId` | 空（dry-run 显示 `<WX_TEMPLATE_ID>`） |
| 跳转页面 | `--page` | `WX_PAGE` | `page` | `pages/parent/parent` |
| 小程序版本 | `--state` | `WX_MINIPROGRAM_STATE` | `miniprogramState` | `formal`（`developer` / `trial` / `formal`） |
| 语言 | `--lang` | `WX_LANG` | `lang` | `zh_CN` |
| 字段映射 | `--field-map '<json>'` | `WX_FIELD_MAP` | `fieldMap` | 见下 `DEFAULT_FIELD_MAP` |
| 并发上限 | `--concurrency` | `WX_CONCURRENCY` | `concurrency` | `4`（最大 16） |
| 数据文件 | `--reports` / `--file` | `WX_REPORTS` | `reports` | 脚本同目录 `reports.json` |
| 配置文件路径 | `--config` | `WX_CONFIG` | — | 脚本同目录 `config.json`（可选，不存在则忽略） |
| dry-run | `--dry-run` | `WX_DRY_RUN=1` | `dryRun: true` | 否 |

说明：`--config` / `WX_CONFIG` 显式指定但文件不存在/不是合法 JSON 会直接报错（exit 1）；未指定时才会尝试脚本同目录的可选 `config.json`。

### 定时下发（CRON）

每周日 20:00 跑一次（与小程序 `config.js` 的 `WEEKLY_SEND_HOUR: 20` 文案一致）：

```cron
# 每周日 20:00 下发周报（日志追加到 weekly-report.log）
0 20 * * 0 cd /path/to/PinyinStar/tools/weekly-report-sender && /usr/local/bin/node send.js --config config.json --reports reports.json >> weekly-report.log 2>&1
```

云函数定时触发器同理：把 `send.js` + 依赖放入函数，配置 cron `0 20 * * 0`，用环境变量提供 `WX_APPID / WX_SECRET / WX_TEMPLATE_ID`。`reports.json` 由你的业务侧（例如用户订阅/学习记录库）每周导出覆盖。

## 三、字段映射（fieldMap）注意点

默认映射（对应示例模板 `thing1 / phrase2 / number3 / number4 / thing5`，`DEFAULT_FIELD_MAP`，也导出为 `TEMPLATE_FIELDS`）：

| 模板字段 | 取值 | 示例值 |
| --- | --- | --- |
| `thing1` | `weekly.childName`（缺省「宝贝」） | `宝贝` |
| `phrase2` | 固定文案「学习周报」 | `学习周报` |
| `number3` | `weekly.activeDays`（缺省 0） | `4` |
| `number4` | `weekly.attempts`（缺省 0） | `42` |
| `thing5` | `weekly.learnedCount` + ` 个新学内容，继续加油` | `6 个新学内容，继续加油` |

- **换模板就换 fieldMap**：微信后台所选模板的字段名/类型（`thing` / `phrase` / `number` / `date` / `name` / `character_string`…）必须与 `fieldMap` 的键一致，否则会报 `47003`。`fieldMap` 一旦提供就是**整体替换**默认映射（不是合并），请把该模板的全部字段都列出来；写成空对象 `{}` 或省略则回落默认。
- **取值写法**：值可以是字符串（`"childName"` → 取 `weekly.childName`），也可以是对象：
  - `{ "from": "learnedCount", "prefix": "", "suffix": " 个新学内容，继续加油", "default": 0 }`：取 `weekly.from`，为空时用 `default`，再拼前后缀；
  - `{ "const": "学习周报" }`（或 `{ "value": "..." }`）：固定文案。
- **字段规则（组装时统一校验/截断，避免 47003）**：
  - `thing*`：≤20 字，超长截断为 19 字 + `…`；为空报错；
  - `phrase*`：≤5 字，超长截断到 5 字（不加省略号——微信 `phrase` 不允许标点）；为空报错；
  - `number*`：必须是有限数字（数字或纯数字字符串，如 `42`、`"42"`、`"3.5"`），`"abc"` / 空 / `NaN` / 过大数字校验失败；
  - 其它类型（`name` / `date` / `character_string` 等）：按 `thing` 规则处理（≤20 字截断）。
- **`phrase` 放日期会被截断**：例如把 `phrase2` 映射到 `weekStart`（`2026-12-28`）会得到 `2026-`。日期请放到 `thing` / `date` 类字段，或像默认映射那样把 `phrase` 留给 5 字以内的短语。
- 每条记录逐一校验：校验失败的记为 `failed`（错误 `stage: "validate"`，不发起请求），空/缺失 `openid` 的记为 `skipped`，都不会中断其他记录。

## 四、批量发送行为

- **并发上限 4**（`--concurrency` / `WX_CONCURRENCY` / `config.concurrency`，最大 16）。
- **失败重试 1 次**：仅对网络错误（`fetch` 抛错）、HTTP 5xx、微信系统繁忙 `errcode=-1` 重试一次；业务错误（`43101` 未订阅、`47003` 字段错误、`40003` openid 无效、`40013` AppID 无效等）不重试。
- **跳过无 openid** 的记录；全部记录都被跳过/校验失败时不取 `access_token`、不发请求。
- **汇总**：`{ total, sent, failed, skipped, errors }`，`errors` 每条含 `{ index, openid, status, stage, reason, errcode?, attempts }`；dry-run 的汇总额外带 `wouldSend`（可发送条数）。
- 退出码：`0` 全部成功（或 dry-run 无失败）；`2` 有记录失败（发送失败或校验失败）；`1` 参数/配置/数据文件错误或取 `access_token` 失败。
- 常见错误码：`43101` 用户未订阅/已消耗（一次性订阅发完需用户再次订阅）；`47003` 多为字段超长、为空或字段类型不符；`40003` openid 无效；`40001`/`40013` AppSecret/AppID 错误。

## 五、dry-run 输出示例

```text
$ node send.js --dry-run --reports reports.sample.json
{"touser":"oXXXXXXXXXXXXXXXXXXXXXXXX","template_id":"<WX_TEMPLATE_ID>","page":"pages/parent/parent","miniprogram_state":"formal","lang":"zh_CN","data":{"thing1":{"value":"宝贝"},"phrase2":{"value":"学习周报"},"number3":{"value":"4"},"number4":{"value":"42"},"thing5":{"value":"6 个新学内容，继续加油"}}}
{"touser":"oYYYYYYYYYYYYYYYYYYYYYYYY","template_id":"<WX_TEMPLATE_ID>","page":"pages/parent/parent","miniprogram_state":"formal","lang":"zh_CN","data":{"thing1":{"value":"小葡萄"},"phrase2":{"value":"学习周报"},"number3":{"value":"6"},"number4":{"value":"105"},"thing5":{"value":"12 个新学内容，继续加油"}}}
汇总：{"total":2,"sent":0,"failed":0,"skipped":0,"errors":[],"wouldSend":2}
[dry-run] 以上为示例请求体，未联网。
```

- 不指定 `--reports` 时默认读脚本同目录 `reports.json`；若它不存在或损坏，dry-run 会在 stderr 提示并回退到 `reports.sample.json`（显式 `--reports` 指定的文件损坏则直接报错 exit 1，不会静默回退）。
- 有校验失败/跳过的条目会在 stderr 逐条打印 `[dry-run] #<序号> <openid> [validate|skip] 校验失败/已跳过：原因`，此时 dry-run 退出码为 `2`。

真实发送成功时逐条打印 `OK   <openid>`（重试后成功会注明第几次），失败打印 `FAIL <openid> errcode=... errmsg=...（尝试 N 次）`，最后打印 `汇总：{...}` 与 `完成：成功 X，失败 Y，跳过 Z`。

## 六、口径与相关文件

- 周报内容由小程序端 `utils/weekly.js` 的 `buildWeekly()` 生成（口径与 Web 的 `habit.weeklySummary` 一致：本周练习天数 / 答题数 / 学会数）；Web 家长中心目前是「复制周报发家人 + 微信订阅说明卡」，不直接发微信消息。
- 小程序端配置：`PinyinStarMiniapp/config.js`（`WEEKLY_TEMPLATE_ID` / `SUBSCRIBE_ENABLED` / `WEEKLY_PAGE` / `WEEKLY_SEND_HOUR`），订阅请求逻辑：`PinyinStarMiniapp/utils/subscribe.js`。
- 脚本行为测试：`node tools/weekly-report-sender/send.test.js`（46 项：payload 组装、fieldMap 覆盖、thing/phrase 截断、number 校验、空 openid 跳过、dry-run 不联网、坏 reports 文件、重试/并发/汇总、runCli 退出码）。

## 本地模拟全链路测试（不联网、无需真实 AppID）

```bash
node tools/weekly-report-sender/mock_e2e_test.js
```

会起一个本地 mock 微信接口（`/cgi-bin/token` + `/cgi-bin/message/subscribe/send`），用真实 CLI 走完「取 access_token → 组装模板 payload → 批量发送 → 跳过空 openid → 失败统计（errcode 40003）」，验证非 dry-run 的发送路径。16 项断言全过即通过。

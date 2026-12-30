#!/usr/bin/env node
/* 拼音星球 · 周报发送器 send.js 单元测试（零依赖，仅 Node 内置 assert/fs/os/path）
   运行：node tools/weekly-report-sender/send.test.js  （或 node send.test.js）
   覆盖：模板 payload 组装、fieldMap 覆盖、thing 截断、number 校验、phrase 截断、
        空 openid 跳过、dry-run 不联网、坏 reports 文件提示、重试/并发/汇总统计。 */
'use strict';
const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const sender = require('./send.js');

const SAMPLE = [
  { openid: 'oAAAA', weekly: { weekStart: '2026-12-28', activeDays: 4, attempts: 42, learnedCount: 6, pronAvg: 83, childName: '宝贝' } },
  { openid: 'oBBBB', weekly: { weekStart: '2026-12-28', activeDays: 6, attempts: 105, learnedCount: 12, pronAvg: 91, childName: '小葡萄' } },
];

const BASE_CFG = {
  appid: 'wx_test_appid', secret: 'test_secret', templateId: 'tpl_123',
  page: 'pages/parent/parent', miniprogramState: 'formal', lang: 'zh_CN',
  concurrency: 4, apiBase: 'https://api.weixin.qq.com',
};

const tmpDirs = [];
function tmpDir() {
  const d = fs.mkdtempSync(path.join(os.tmpdir(), 'ps-weekly-test-'));
  tmpDirs.push(d);
  return d;
}
function writeTmp(name, content) {
  const d = tmpDir();
  const p = path.join(d, name);
  fs.writeFileSync(p, typeof content === 'string' ? content : JSON.stringify(content, null, 2), 'utf8');
  return p;
}
function resp(body, status) { return { status: status === undefined ? 200 : status, json: async () => body }; }
function okResp() { return resp({ errcode: 0, errmsg: 'ok' }); }
function sleep0() { return Promise.resolve(); }

/** 可编程 fake fetch：handler(url, init, callIndex) → 返回 response 或抛错；记录全部调用 */
function makeFetch(handler) {
  const calls = [];
  const fn = async (url, init) => {
    const idx = calls.length;
    calls.push({ url: String(url), init: init || {}, body: init && init.body ? JSON.parse(init.body) : null });
    return handler(String(url), init || {}, idx);
  };
  fn.calls = calls;
  fn.sendCalls = () => calls.filter((c) => c.url.includes('/message/subscribe/send'));
  fn.tokenCalls = () => calls.filter((c) => c.url.includes('/cgi-bin/token'));
  return fn;
}
/** 默认 fake：token 成功；发送按 sendResults 依次返回（数组元素为 body、Error 或 {throw}） */
function makeBatchFetch(sendResults) {
  let i = 0;
  return makeFetch(async (url) => {
    if (url.includes('/cgi-bin/token')) return resp({ access_token: 'TOKEN_XYZ', expires_in: 7200 });
    const r = sendResults[Math.min(i, sendResults.length - 1)];
    i++;
    if (r instanceof Error) throw r;
    if (r && r.__throw) throw new Error(r.__throw);
    return resp(r);
  });
}
function captureCli(extra) {
  const out = []; const err = [];
  return Object.assign({
    env: {}, cwd: process.cwd(), scriptDir: __dirname, fetchImpl: makeBatchFetch([{ errcode: 0 }]),
    sleep: sleep0, retryDelayMs: 0,
    stdout: (l) => out.push(String(l)), stderr: (l) => err.push(String(l)),
    out, err,
  }, extra || {});
}

const tests = [];
function test(name, fn) { tests.push({ name, fn }); }

/* ================= 1. 模板 payload 组装 ================= */

test('buildData：默认映射输出 thing1/phrase2/number3/number4/thing5', () => {
  const data = sender.buildData(SAMPLE[0].weekly);
  assert.deepStrictEqual(Object.keys(data), ['thing1', 'phrase2', 'number3', 'number4', 'thing5']);
  assert.deepStrictEqual(data, {
    thing1: { value: '宝贝' },
    phrase2: { value: '学习周报' },
    number3: { value: '4' },
    number4: { value: '42' },
    thing5: { value: '6 个新学内容，继续加油' },
  });
});

test('buildData：默认映射读取 childName 与不同周报数据', () => {
  const data = sender.buildData(SAMPLE[1].weekly);
  assert.strictEqual(data.thing1.value, '小葡萄');
  assert.strictEqual(data.number3.value, '6');
  assert.strictEqual(data.number4.value, '105');
  assert.strictEqual(data.thing5.value, '12 个新学内容，继续加油');
});

test('buildData：weekly 为空时使用默认值不报错', () => {
  const data = sender.buildData({});
  assert.deepStrictEqual(data, {
    thing1: { value: '宝贝' },
    phrase2: { value: '学习周报' },
    number3: { value: '0' },
    number4: { value: '0' },
    thing5: { value: '0 个新学内容，继续加油' },
  });
  assert.deepStrictEqual(sender.buildData(undefined), data);
});

test('buildPayload：字段齐全且顺序为 touser/template_id/page/miniprogram_state/lang/data', () => {
  const p = sender.buildPayload(SAMPLE[0], BASE_CFG);
  assert.deepStrictEqual(Object.keys(p), ['touser', 'template_id', 'page', 'miniprogram_state', 'lang', 'data']);
  assert.strictEqual(p.touser, 'oAAAA');
  assert.strictEqual(p.template_id, 'tpl_123');
  assert.strictEqual(p.page, 'pages/parent/parent');
  assert.strictEqual(p.miniprogram_state, 'formal');
  assert.strictEqual(p.lang, 'zh_CN');
  assert.strictEqual(p.data.thing1.value, '宝贝');
  // openid 两侧空白被裁剪
  assert.strictEqual(sender.buildPayload({ openid: '  oCC  ', weekly: {} }, BASE_CFG).touser, 'oCC');
});

test('buildPayload：dry-run 允许模板 ID 占位符；真实发送缺模板 ID 抛 ConfigError', () => {
  const p = sender.buildPayload(SAMPLE[0], { page: 'p', allowPlaceholder: true });
  assert.strictEqual(p.template_id, '<WX_TEMPLATE_ID>');
  assert.strictEqual(p.miniprogram_state, 'formal');
  assert.strictEqual(p.lang, 'zh_CN');
  assert.throws(() => sender.buildPayload(SAMPLE[0], {}), (e) => e instanceof sender.ConfigError && /模板 ID/.test(e.message));
});

test('buildPayload：缺 openid 抛 ValidationError', () => {
  assert.throws(() => sender.buildPayload({ weekly: {} }, BASE_CFG), (e) => e instanceof sender.ValidationError && /openid/.test(e.message));
  assert.throws(() => sender.buildPayload({ openid: '   ', weekly: {} }, BASE_CFG), sender.ValidationError);
});

test('buildPayload：weekly 扁平传入（无 weekly 包裹）也可组装', () => {
  const p = sender.buildPayload({ openid: 'oFLAT', childName: '豆豆', activeDays: 3, attempts: 20, learnedCount: 2 }, BASE_CFG);
  assert.strictEqual(p.data.thing1.value, '豆豆');
  assert.strictEqual(p.data.number3.value, '3');
  assert.strictEqual(p.data.number4.value, '20');
  assert.strictEqual(p.data.thing5.value, '2 个新学内容，继续加油');
});

/* ================= 2. fieldMap 覆盖 ================= */

test('fieldMap 字符串形式：整体替换默认字段与取值来源', () => {
  const fieldMap = { thing1: 'childName', number2: 'activeDays', number3: 'attempts', thing4: 'weekStart' };
  const data = sender.buildData(SAMPLE[0].weekly, fieldMap);
  assert.deepStrictEqual(Object.keys(data), ['thing1', 'number2', 'number3', 'thing4']);
  assert.strictEqual(data.thing1.value, '宝贝');
  assert.strictEqual(data.number2.value, '4');
  assert.strictEqual(data.number3.value, '42');
  assert.strictEqual(data.thing4.value, '2026-12-28');
});

test('fieldMap 对象形式：from/prefix/suffix/default 生效', () => {
  const fieldMap = {
    thing1: { from: 'learnedCount', prefix: '学会 ', suffix: ' 个新内容' },
    thing2: { from: 'childName', default: '宝贝' },
    number3: { from: 'missingField', default: 7 },
    phrase4: { const: '周报' },
  };
  const data = sender.buildData({ learnedCount: 6 }, fieldMap);
  assert.deepStrictEqual(data, {
    thing1: { value: '学会 6 个新内容' },
    thing2: { value: '宝贝' },
    number3: { value: '7' },
    phrase4: { value: '周报' },
  });
});

test('fieldMap 非法（数组 / 非对象项）抛 ConfigError；空对象回落默认映射', () => {
  assert.throws(() => sender.buildData({}, ['thing1']), sender.ConfigError);
  assert.throws(() => sender.buildData({}, { thing1: 123 }), sender.ConfigError);
  const d = sender.buildData(SAMPLE[0].weekly, {});
  assert.deepStrictEqual(Object.keys(d), ['thing1', 'phrase2', 'number3', 'number4', 'thing5']);
  assert.ok(sender.TEMPLATE_FIELDS === sender.DEFAULT_FIELD_MAP);
});

/* ================= 3. thing / phrase / number 规则 ================= */

test('thing 截断：超过 20 字 → 19 字 + 「…」（总长 20）', () => {
  const long = '一二三四五六七八九十'.repeat(2) + '子丑寅卯辰'; // 10 + 10 + 5 = 25 字
  assert.strictEqual(Array.from(long).length, 25);
  const out = sender.formatThing('thing1', long);
  assert.strictEqual(Array.from(out).length, 20);
  assert.strictEqual(out, Array.from(long).slice(0, 19).join('') + '…');
  assert.ok(out.endsWith('…'));
});

test('thing 边界：恰好 20 字不截断，21 字截断；换行/多余空白被规整', () => {
  const exactly20 = '一二三四五六七八九十一二三四五六七八九十';
  assert.strictEqual(Array.from(exactly20).length, 20);
  assert.strictEqual(sender.formatThing('thing1', exactly20), exactly20);
  const out21 = sender.formatThing('thing1', exactly20 + '多');
  assert.strictEqual(out21, Array.from(exactly20).slice(0, 19).join('') + '…');
  assert.strictEqual(sender.formatThing('thing1', '  宝贝\n\t今天  很棒  '), '宝贝 今天 很棒');
});

test('thing 为空（undefined/null/空串/纯空白）抛 ValidationError 且带字段名', () => {
  for (const v of [undefined, null, '', '   ', '\n\t']) {
    assert.throws(() => sender.formatThing('thing1', v), (e) => e instanceof sender.ValidationError && e.field === 'thing1');
  }
  assert.throws(() => sender.buildData({}, { thing1: { const: '' } }), sender.ValidationError);
});

test('number 校验：非法值抛 ValidationError，合法数字规范为字符串', () => {
  for (const bad of ['abc', '12a', '', '  ', null, undefined, true, false, NaN, Infinity, '1e400', '12,3']) {
    assert.throws(() => sender.formatNumber('number3', bad), (e) => e instanceof sender.ValidationError && /number3/.test(e.message), `应拒绝 ${JSON.stringify(bad)}`);
  }
  assert.strictEqual(sender.formatNumber('number3', 42), '42');
  assert.strictEqual(sender.formatNumber('number3', ' 42 '), '42');
  assert.strictEqual(sender.formatNumber('number3', '3.50'), '3.5');
  assert.strictEqual(sender.formatNumber('number3', 0), '0');
  assert.strictEqual(sender.formatNumber('number3', -8), '-8');
  assert.throws(() => sender.formatNumber('number3', '9'.repeat(40)), sender.ValidationError);
});

test('phrase 截断：≤5 字原样，超过 5 字截断到 5 字且不加省略号', () => {
  assert.strictEqual(sender.formatPhrase('phrase2', '学习周报'), '学习周报');
  assert.strictEqual(sender.formatPhrase('phrase2', '一二三四五'), '一二三四五');
  const out = sender.formatPhrase('phrase2', '一二三四五六七');
  assert.strictEqual(out, '一二三四五');
  assert.ok(!out.includes('…'));
  assert.strictEqual(sender.formatPhrase('phrase2', ' 2026-12-28 '), '2026-');
  assert.throws(() => sender.formatPhrase('phrase2', '   '), sender.ValidationError);
});

test('fieldType / formatField：未知类型按文本（thing 规则）处理', () => {
  assert.strictEqual(sender.fieldType('thing1'), 'thing');
  assert.strictEqual(sender.fieldType('phrase2'), 'phrase');
  assert.strictEqual(sender.fieldType('number3'), 'number');
  assert.strictEqual(sender.fieldType('name4'), 'text');
  assert.strictEqual(sender.fieldType('character_string5'), 'text');
  assert.strictEqual(sender.formatField('name4', 'a'.repeat(30)).length, 20);
  assert.strictEqual(sender.formatField('number9', '12'), '12');
});

/* ================= 4. 参数 / 配置 ================= */

test('parseArgs：识别 --dry-run/--reports/--file/--config/--template-id 与 = 内联写法', () => {
  const a = sender.parseArgs(['--dry-run', '--reports', 'a.json', '--config=cfg.json', '--template-id', 'tpl1', '--concurrency', '8']);
  assert.strictEqual(a.dryRun, true);
  assert.strictEqual(a.reports, 'a.json');
  assert.strictEqual(a.config, 'cfg.json');
  assert.strictEqual(a.templateId, 'tpl1');
  assert.strictEqual(a.concurrency, '8');
  const b = sender.parseArgs(['--file', 'b.json']);
  assert.strictEqual(b.reports, 'b.json');
  assert.deepStrictEqual(sender.parseArgs([]), {});
  assert.strictEqual(sender.parseArgs(['--help']).help, true);
});

test('parseArgs：未知参数 / 缺少取值抛 UsageError', () => {
  assert.throws(() => sender.parseArgs(['--nope']), sender.UsageError);
  assert.throws(() => sender.parseArgs(['--reports']), sender.UsageError);
  assert.throws(() => sender.parseArgs(['--reports', '--dry-run']), sender.UsageError);
});

test('resolveConfig：优先级 命令行 > 环境变量 > 配置文件 > 默认值', () => {
  const cfgPath = writeTmp('config.json', {
    appid: 'wx_from_cfg', secret: 'secret_from_cfg', templateId: 'tpl_from_cfg',
    page: 'pages/from-cfg/from-cfg', miniprogramState: 'trial', lang: 'en_US', concurrency: 2,
    reports: 'from-cfg.json',
  });
  const args = sender.parseArgs(['--config', cfgPath, '--appid', 'wx_from_cli', '--page', 'pages/from-cli/cli']);
  const env = { WX_APPID: 'wx_from_env', WX_SECRET: 'secret_from_env', WX_MINIPROGRAM_STATE: 'developer', WX_REPORTS: 'from-env.json' };
  const cfg = sender.resolveConfig({ args, env, scriptDir: tmpDir(), cwd: '/tmp' });
  assert.strictEqual(cfg.appid, 'wx_from_cli');            // 命令行胜出
  assert.strictEqual(cfg.secret, 'secret_from_env');       // 环境变量 > 配置文件
  assert.strictEqual(cfg.templateId, 'tpl_from_cfg');      // 配置文件 > 默认
  assert.strictEqual(cfg.page, 'pages/from-cli/cli');      // 命令行胜出
  assert.strictEqual(cfg.miniprogramState, 'developer');   // 环境变量胜出
  assert.strictEqual(cfg.lang, 'en_US');                   // 配置文件
  assert.strictEqual(cfg.concurrency, 2);                  // 配置文件
  assert.strictEqual(cfg.reportsPath, '/tmp/from-env.json'); // --reports/环境变量 > config.reports
  assert.strictEqual(cfg.reportsExplicit, true);
  assert.strictEqual(cfg.dryRun, false);
});

test('resolveConfig：无任何配置时使用内置默认值', () => {
  const cfg = sender.resolveConfig({ args: {}, env: {}, scriptDir: tmpDir(), cwd: '/tmp' });
  assert.strictEqual(cfg.appid, '');
  assert.strictEqual(cfg.secret, '');
  assert.strictEqual(cfg.templateId, '');
  assert.strictEqual(cfg.page, 'pages/parent/parent');
  assert.strictEqual(cfg.miniprogramState, 'formal');
  assert.strictEqual(cfg.lang, 'zh_CN');
  assert.strictEqual(cfg.concurrency, 4);
  assert.strictEqual(cfg.fieldMap, sender.DEFAULT_FIELD_MAP);
  assert.strictEqual(cfg.reportsExplicit, false);
  assert.ok(cfg.reportsPath.endsWith('reports.json'));
});

test('resolveConfig：fieldMap 来源优先级 命令行 > 环境变量 > config.fieldMap > 默认', () => {
  const cfgPath = writeTmp('config.json', { fieldMap: { thing1: 'childName' } });
  const base = { scriptDir: tmpDir(), cwd: '/tmp' };
  assert.deepStrictEqual(sender.resolveConfig({ args: sender.parseArgs(['--config', cfgPath]), env: {}, ...base }).fieldMap, { thing1: 'childName' });
  assert.deepStrictEqual(
    sender.resolveConfig({ args: sender.parseArgs(['--config', cfgPath]), env: { WX_FIELD_MAP: '{"number2":"activeDays"}' }, ...base }).fieldMap,
    { number2: 'activeDays' });
  assert.deepStrictEqual(
    sender.resolveConfig({ args: sender.parseArgs(['--config', cfgPath, '--field-map', '{"thing9":"childName"}']), env: { WX_FIELD_MAP: '{"number2":"activeDays"}' }, ...base }).fieldMap,
    { thing9: 'childName' });
  assert.throws(
    () => sender.resolveConfig({ args: sender.parseArgs(['--field-map', '{bad json']), env: {}, ...base }),
    (e) => e instanceof sender.ConfigError && /不是合法 JSON/.test(e.message));
});

test('resolveConfig：非法 state / concurrency / 不存在的显式配置文件 → ConfigError', () => {
  const base = { scriptDir: tmpDir(), cwd: '/tmp' };
  assert.throws(() => sender.resolveConfig({ args: sender.parseArgs(['--state', 'prod']), env: {}, ...base }), sender.ConfigError);
  assert.throws(() => sender.resolveConfig({ args: sender.parseArgs(['--concurrency', '0']), env: {}, ...base }), sender.ConfigError);
  assert.throws(() => sender.resolveConfig({ args: sender.parseArgs(['--concurrency', 'abc']), env: {}, ...base }), sender.ConfigError);
  assert.throws(() => sender.resolveConfig({ args: sender.parseArgs(['--config', '/no/such/config.json']), env: {}, ...base }),
    (e) => e instanceof sender.ConfigError && /读取配置文件失败/.test(e.message));
  assert.throws(() => sender.resolveConfig({ args: sender.parseArgs(['--config', writeTmp('bad.json', '{oops')]), env: {}, ...base }),
    (e) => e instanceof sender.ConfigError && /不是合法 JSON/.test(e.message));
  // concurrency 上限被钳制到 16
  assert.strictEqual(sender.resolveConfig({ args: sender.parseArgs(['--concurrency', '99']), env: {}, ...base }).concurrency, 16);
});

/* ================= 5. reports 文件加载 ================= */

test('loadReports：支持数组与 {reports:[...]}；坏 JSON/缺文件/非数组/空数组给出可读提示', () => {
  const arrPath = writeTmp('reports.json', SAMPLE);
  assert.strictEqual(sender.loadReports(arrPath).length, 2);
  const objPath = writeTmp('wrapped.json', { reports: SAMPLE });
  assert.strictEqual(sender.loadReports(objPath).length, 2);
  const badJson = writeTmp('bad.json', '[{"openid": "o1",}]');
  assert.throws(() => sender.loadReports(badJson), (e) => e instanceof sender.ReportsError && /读取失败/.test(e.message) && /不是合法 JSON/.test(e.message));
  assert.throws(() => sender.loadReports('/no/such/reports.json'), (e) => e instanceof sender.ReportsError && /读取失败/.test(e.message) && /文件不存在/.test(e.message));
  assert.throws(() => sender.loadReports(writeTmp('obj.json', { a: 1 })), (e) => e instanceof sender.ReportsError && /顶层应为数组/.test(e.message));
  assert.throws(() => sender.loadReports(writeTmp('empty.json', [])), (e) => e instanceof sender.ReportsError && /没有可发送/.test(e.message));
});

/* ================= 6. dry-run / previewBatch（不联网） ================= */

test('previewBatch：完整组装与校验但不联网，汇总给出 wouldSend/failed/skipped', () => {
  const reports = [
    SAMPLE[0],
    SAMPLE[1],
    { openid: '', weekly: { childName: '无ID' } },
    { openid: 'oBAD', weekly: { attempts: '很多次', activeDays: 1, learnedCount: 1 } },
  ];
  const preview = sender.previewBatch(reports, Object.assign({}, BASE_CFG, { templateId: '', dryRun: true }));
  assert.strictEqual(preview.payloads.length, 2);
  assert.strictEqual(preview.payloads[0].touser, 'oAAAA');
  assert.strictEqual(preview.payloads[0].template_id, '<WX_TEMPLATE_ID>');
  assert.deepStrictEqual(preview.summary, {
    total: 4, sent: 0, failed: 1, skipped: 1, wouldSend: 2,
    errors: [
      { index: 2, openid: '', status: 'skipped', stage: 'skip', reason: '缺少 openid，已跳过', attempts: 0 },
      { index: 3, openid: 'oBAD', status: 'failed', stage: 'validate', reason: '字段 number4（number 类）不是数字："很多次"', errcode: null, attempts: 0 },
    ],
  });
});

test('runCli --dry-run：不调用 fetch，输出 2 条 payload JSON + 汇总 + 未联网提示，exit=0', async () => {
  const samplePath = path.join(__dirname, 'reports.sample.json');
  const fetchImpl = makeFetch(async () => { throw new Error('dry-run 不应联网'); });
  const io = captureCli({ fetchImpl });
  const code = await sender.runCli(['--dry-run', '--reports', samplePath], io);
  assert.strictEqual(code, 0);
  assert.strictEqual(fetchImpl.calls.length, 0, 'dry-run 不应发生任何网络请求');
  const jsonLines = io.out.filter((l) => l.startsWith('{')).map((l) => JSON.parse(l));
  assert.strictEqual(jsonLines.length, 2);
  assert.deepStrictEqual(jsonLines[0], {
    touser: 'oXXXXXXXXXXXXXXXXXXXXXXXX',
    template_id: '<WX_TEMPLATE_ID>',
    page: 'pages/parent/parent',
    miniprogram_state: 'formal',
    lang: 'zh_CN',
    data: {
      thing1: { value: '宝贝' },
      phrase2: { value: '学习周报' },
      number3: { value: '4' },
      number4: { value: '42' },
      thing5: { value: '6 个新学内容，继续加油' },
    },
  });
  assert.strictEqual(jsonLines[1].touser, 'oYYYYYYYYYYYYYYYYYYYYYYYY');
  assert.strictEqual(jsonLines[1].data.thing1.value, '小葡萄');
  assert.ok(io.out.some((l) => l.startsWith('汇总：') && JSON.parse(l.slice(3)).wouldSend === 2 && JSON.parse(l.slice(3)).sent === 0));
  assert.ok(io.out.some((l) => l.includes('未联网')));
});

test('runCli --dry-run：默认 reports.json 缺失时回退 reports.sample.json（提示到 stderr）', async () => {
  const dir = tmpDir();
  fs.copyFileSync(path.join(__dirname, 'reports.sample.json'), path.join(dir, 'reports.sample.json'));
  const fetchImpl = makeFetch(async () => { throw new Error('不应联网'); });
  const io = captureCli({ fetchImpl, scriptDir: dir });
  const code = await sender.runCli(['--dry-run'], io);
  assert.strictEqual(code, 0);
  assert.strictEqual(fetchImpl.calls.length, 0);
  assert.ok(io.err.some((l) => l.includes('改用示例')));
  assert.strictEqual(io.out.filter((l) => l.startsWith('{')).length, 2);
});

test('runCli --dry-run：显式传入损坏的 reports 文件 → exit=1 且 stderr 提示读取失败', async () => {
  const bad = writeTmp('reports.json', '{not json');
  const fetchImpl = makeFetch(async () => { throw new Error('不应联网'); });
  const io = captureCli({ fetchImpl });
  const code = await sender.runCli(['--dry-run', '--reports', bad], io);
  assert.strictEqual(code, 1);
  assert.strictEqual(fetchImpl.calls.length, 0);
  assert.ok(io.err.some((l) => l.includes('读取失败') && l.includes(bad)));
});

test('runCli --dry-run：记录校验失败/跳过时 exit=2 并输出条目级提示', async () => {
  const reports = writeTmp('reports.json', [SAMPLE[0], { openid: 'oBAD', weekly: { attempts: 'x' } }, { openid: '' }]);
  const fetchImpl = makeFetch(async () => { throw new Error('不应联网'); });
  const io = captureCli({ fetchImpl });
  const code = await sender.runCli(['--dry-run', '--reports', reports], io);
  assert.strictEqual(code, 2);
  assert.strictEqual(fetchImpl.calls.length, 0);
  assert.ok(io.err.some((l) => l.includes('oBAD') && l.includes('校验失败')));
  assert.ok(io.err.some((l) => l.includes('缺少 openid')));
  assert.strictEqual(io.out.filter((l) => l.startsWith('{')).length, 1);
});

/* ================= 7. sendBatch：并发 / 重试 / 跳过 / 汇总 ================= */

test('sendBatch：全部成功 → total/sent/failed/skipped 正确，token 只取一次', async () => {
  const fetchImpl = makeBatchFetch([{ errcode: 0, errmsg: 'ok' }]);
  const results = [];
  const summary = await sender.sendBatch({
    reports: SAMPLE, config: BASE_CFG, fetchImpl, sleep: sleep0, retryDelayMs: 0,
    onResult: (r) => results.push(r),
  });
  assert.deepStrictEqual(summary, { total: 2, sent: 2, failed: 0, skipped: 0, errors: [] });
  assert.strictEqual(fetchImpl.tokenCalls().length, 1);
  assert.strictEqual(fetchImpl.sendCalls().length, 2);
  assert.strictEqual(results.length, 2);
  assert.ok(results.every((r) => r.status === 'sent' && r.attempts === 1));
  // 请求体与 buildPayload 一致
  const body = fetchImpl.sendCalls()[0].body;
  assert.deepStrictEqual(body, sender.buildPayload(SAMPLE[0], BASE_CFG));
  assert.ok(fetchImpl.sendCalls()[0].url.includes('access_token=TOKEN_XYZ'));
  assert.ok(fetchImpl.tokenCalls()[0].url.includes('appid=wx_test_appid') && fetchImpl.tokenCalls()[0].url.includes('secret=test_secret'));
});

test('sendBatch：空 openid 记录被跳过且不发起发送请求', async () => {
  const reports = [
    { openid: '', weekly: { childName: 'A' } },
    { openid: '   ', weekly: {} },
    { weekly: {} },
    SAMPLE[0],
  ];
  const fetchImpl = makeBatchFetch([{ errcode: 0 }]);
  const summary = await sender.sendBatch({ reports, config: BASE_CFG, fetchImpl, sleep: sleep0, retryDelayMs: 0 });
  assert.strictEqual(summary.total, 4);
  assert.strictEqual(summary.sent, 1);
  assert.strictEqual(summary.skipped, 3);
  assert.strictEqual(summary.failed, 0);
  assert.strictEqual(fetchImpl.sendCalls().length, 1);
  assert.strictEqual(summary.errors.length, 3);
  assert.ok(summary.errors.every((e) => e.stage === 'skip' && e.reason.includes('openid')));
});

test('sendBatch：字段校验失败（number 非数字）记为 failed 且不发请求', async () => {
  const reports = [
    { openid: 'oBAD', weekly: { activeDays: '四天', attempts: 10, learnedCount: 1 } },
    SAMPLE[0],
  ];
  const fetchImpl = makeBatchFetch([{ errcode: 0 }]);
  const summary = await sender.sendBatch({ reports, config: BASE_CFG, fetchImpl, sleep: sleep0, retryDelayMs: 0 });
  assert.strictEqual(summary.total, 2);
  assert.strictEqual(summary.sent, 1);
  assert.strictEqual(summary.failed, 1);
  assert.strictEqual(fetchImpl.sendCalls().length, 1);
  const e = summary.errors[0];
  assert.strictEqual(e.stage, 'validate');
  assert.strictEqual(e.openid, 'oBAD');
  assert.ok(/number3/.test(e.reason));
});

test('sendBatch：网络错误重试 1 次后成功（attempts=2，不额外重试）', async () => {
  const fetchImpl = makeBatchFetch([new Error('ECONNRESET'), { errcode: 0 }]);
  const summary = await sender.sendBatch({ reports: [SAMPLE[0]], config: BASE_CFG, fetchImpl, sleep: sleep0, retryDelayMs: 0 });
  assert.deepStrictEqual(summary, { total: 1, sent: 1, failed: 0, skipped: 0, errors: [] });
  assert.strictEqual(fetchImpl.sendCalls().length, 2);
});

test('sendBatch：网络错误连续两次 → failed，请求总数 2（重试仅 1 次）', async () => {
  const fetchImpl = makeBatchFetch([new Error('ETIMEDOUT'), new Error('ETIMEDOUT'), { errcode: 0 }]);
  const summary = await sender.sendBatch({ reports: [SAMPLE[0]], config: BASE_CFG, fetchImpl, sleep: sleep0, retryDelayMs: 0 });
  assert.strictEqual(summary.sent, 0);
  assert.strictEqual(summary.failed, 1);
  assert.strictEqual(fetchImpl.sendCalls().length, 2);
  assert.strictEqual(summary.errors[0].attempts, 2);
  assert.ok(summary.errors[0].errmsg.includes('网络错误'));
});

test('sendBatch：业务错误（43101 用户未订阅）不重试；errmsg/errcode 记入 errors', async () => {
  const fetchImpl = makeBatchFetch([{ errcode: 43101, errmsg: 'user refuse to accept the msg' }]);
  const summary = await sender.sendBatch({ reports: [SAMPLE[0]], config: BASE_CFG, fetchImpl, sleep: sleep0, retryDelayMs: 0 });
  assert.strictEqual(summary.sent, 0);
  assert.strictEqual(summary.failed, 1);
  assert.strictEqual(fetchImpl.sendCalls().length, 1);
  assert.strictEqual(summary.errors[0].errcode, 43101);
  assert.strictEqual(summary.errors[0].attempts, 1);
  assert.ok(summary.errors[0].reason.includes('43101'));
});

test('sendBatch：系统繁忙 errcode=-1 重试 1 次后可成功', async () => {
  const fetchImpl = makeBatchFetch([{ errcode: -1, errmsg: 'system error' }, { errcode: 0, errmsg: 'ok' }]);
  const summary = await sender.sendBatch({ reports: [SAMPLE[0]], config: BASE_CFG, fetchImpl, sleep: sleep0, retryDelayMs: 0 });
  assert.strictEqual(summary.sent, 1);
  assert.strictEqual(summary.failed, 0);
  assert.strictEqual(fetchImpl.sendCalls().length, 2);
});

test('sendBatch：HTTP 5xx 视为系统错误重试 1 次；HTTP 4xx 不重试', async () => {
  let n = 0;
  const f5 = makeFetch(async (url) => {
    if (url.includes('/cgi-bin/token')) return resp({ access_token: 'T' });
    n++;
    return n === 1 ? resp({ errcode: 0 }, 503) : okResp();
  });
  const s5 = await sender.sendBatch({ reports: [SAMPLE[0]], config: BASE_CFG, fetchImpl: f5, sleep: sleep0, retryDelayMs: 0 });
  assert.strictEqual(s5.sent, 1);
  assert.strictEqual(f5.sendCalls().length, 2);

  const f4 = makeFetch(async (url) => {
    if (url.includes('/cgi-bin/token')) return resp({ access_token: 'T' });
    return resp({ errmsg: 'bad request' }, 400);
  });
  const s4 = await sender.sendBatch({ reports: [SAMPLE[0]], config: BASE_CFG, fetchImpl: f4, sleep: sleep0, retryDelayMs: 0 });
  assert.strictEqual(s4.failed, 1);
  assert.strictEqual(f4.sendCalls().length, 1);
});

test('sendBatch：并发上限 4（8 条任务同时在飞不超过 4，且确实并发）', async () => {
  const reports = Array.from({ length: 8 }, (_, i) => ({ openid: 'o' + i, weekly: Object.assign({}, SAMPLE[0].weekly, { childName: '宝贝' + i }) }));
  let inFlight = 0, maxInFlight = 0, sends = 0;
  const fetchImpl = makeFetch(async (url) => {
    if (url.includes('/cgi-bin/token')) return resp({ access_token: 'T' });
    inFlight++; sends++;
    maxInFlight = Math.max(maxInFlight, inFlight);
    await new Promise((r) => setTimeout(r, 8));
    inFlight--;
    return okResp();
  });
  const summary = await sender.sendBatch({ reports, config: BASE_CFG, fetchImpl, sleep: sleep0, retryDelayMs: 0 });
  assert.strictEqual(summary.total, 8);
  assert.strictEqual(summary.sent, 8);
  assert.strictEqual(sends, 8);
  assert.strictEqual(maxInFlight, 4, `并发峰值应为 4，实际 ${maxInFlight}`);
});

test('sendBatch：混合场景汇总 {total, sent, failed, skipped, errors}', async () => {
  const reports = [
    SAMPLE[0],                                                                  // 成功
    { openid: '', weekly: {} },                                                 // 跳过
    { openid: 'oVALIDATION', weekly: { attempts: 'oops' } },                    // 校验失败
    { openid: 'oREFUSED', weekly: SAMPLE[0].weekly },                           // 业务失败 43101
  ];
  const fetchImpl = makeFetch(async (url, init) => {
    if (url.includes('/cgi-bin/token')) return resp({ access_token: 'T' });
    const body = JSON.parse(init.body);
    if (body.touser === 'oREFUSED') return resp({ errcode: 43101, errmsg: 'user refuse to accept the msg' });
    return resp({ errcode: 0, errmsg: 'ok' });
  });
  const summary = await sender.sendBatch({ reports, config: BASE_CFG, fetchImpl, sleep: sleep0, retryDelayMs: 0 });
  assert.strictEqual(summary.total, 4);
  assert.strictEqual(summary.sent, 1);
  assert.strictEqual(summary.failed, 2);
  assert.strictEqual(summary.skipped, 1);
  assert.strictEqual(summary.errors.length, 3);
  // skip/validate 在发送前按顺序记录，send 失败随后追加
  assert.deepStrictEqual(summary.errors.map((e) => e.stage), ['skip', 'validate', 'send']);
  assert.strictEqual(fetchImpl.sendCalls().length, 2);
});

test('sendBatch：获取 access_token 失败（errcode 40013）抛错且不发送', async () => {
  const fetchImpl = makeFetch(async (url) => {
    if (url.includes('/cgi-bin/token')) return resp({ errcode: 40013, errmsg: 'invalid appid' });
    return okResp();
  });
  await assert.rejects(
    () => sender.sendBatch({ reports: SAMPLE, config: BASE_CFG, fetchImpl, sleep: sleep0, retryDelayMs: 0 }),
    (e) => /获取 access_token 失败/.test(e.message) && /40013/.test(e.message));
  assert.strictEqual(fetchImpl.sendCalls().length, 0);
});

test('sendBatch：全部记录都被跳过/校验失败时不取 token、不发请求', async () => {
  const fetchImpl = makeFetch(async () => { throw new Error('不应联网'); });
  const summary = await sender.sendBatch({
    reports: [{ openid: '' }, { openid: 'oBAD', weekly: { activeDays: 'x' } }],
    config: BASE_CFG, fetchImpl, sleep: sleep0, retryDelayMs: 0,
  });
  assert.strictEqual(summary.total, 2);
  assert.strictEqual(summary.skipped, 1);
  assert.strictEqual(summary.failed, 1);
  assert.strictEqual(summary.sent, 0);
  assert.strictEqual(fetchImpl.calls.length, 0);
});

/* ================= 8. runCli 真实发送流程（注入 fake fetch） ================= */

test('runCli 真实发送：缺 WX_APPID/WX_SECRET/WX_TEMPLATE_ID → exit=1 且不发任何请求', async () => {
  const reports = writeTmp('reports.json', SAMPLE);
  const fetchImpl = makeFetch(async () => { throw new Error('不应联网'); });
  const io = captureCli({ fetchImpl });
  const code = await sender.runCli(['--reports', reports], io);
  assert.strictEqual(code, 1);
  assert.strictEqual(fetchImpl.calls.length, 0);
  const msg = io.err.join('\n');
  assert.ok(msg.includes('缺少配置') && msg.includes('WX_APPID') && msg.includes('WX_SECRET') && msg.includes('WX_TEMPLATE_ID'));
});

test('runCli 真实发送：用 --config 配置文件 + 环境变量补 secret，成功下发并输出汇总', async () => {
  const reports = writeTmp('reports.json', SAMPLE);
  const cfgPath = writeTmp('config.json', { appid: 'wx_cfg', templateId: 'tpl_cfg', page: 'pages/parent/parent', miniprogramState: 'formal', lang: 'zh_CN' });
  const fetchImpl = makeBatchFetch([{ errcode: 0, errmsg: 'ok' }]);
  const io = captureCli({ fetchImpl, env: { WX_SECRET: 'secret_env' } });
  const code = await sender.runCli(['--config', cfgPath, '--reports', reports], io);
  assert.strictEqual(code, 0);
  assert.strictEqual(fetchImpl.tokenCalls().length, 1);
  assert.ok(fetchImpl.tokenCalls()[0].url.includes('appid=wx_cfg'));
  assert.ok(fetchImpl.tokenCalls()[0].url.includes('secret=secret_env'));
  assert.strictEqual(fetchImpl.sendCalls().length, 2);
  assert.strictEqual(fetchImpl.sendCalls()[0].body.template_id, 'tpl_cfg');
  assert.ok(io.out.filter((l) => l.startsWith('OK   ')).length === 2);
  const sumLine = io.out.find((l) => l.startsWith('汇总：'));
  assert.deepStrictEqual(JSON.parse(sumLine.slice(3)), { total: 2, sent: 2, failed: 0, skipped: 0, errors: [] });
  assert.ok(io.out.some((l) => l === '完成：成功 2，失败 0，跳过 0'));
});

test('runCli 真实发送：有失败条目时 exit=2，并逐条打印 FAIL/SKIP', async () => {
  const reports = writeTmp('reports.json', [
    SAMPLE[0],
    { openid: 'oREFUSED', weekly: SAMPLE[0].weekly },
    { openid: '', weekly: {} },
  ]);
  // 按 touser 决定返回值（并发下顺序不固定，不能用调用序号）
  const fetchImpl = makeFetch(async (url, init) => {
    if (url.includes('/cgi-bin/token')) return resp({ access_token: 'T' });
    const body = JSON.parse(init.body);
    if (body.touser === 'oREFUSED') return resp({ errcode: 43101, errmsg: 'user refuse to accept the msg' });
    return resp({ errcode: 0, errmsg: 'ok' });
  });
  const io = captureCli({ fetchImpl, env: { WX_APPID: 'wx_a', WX_SECRET: 's', WX_TEMPLATE_ID: 't' } });
  const code = await sender.runCli(['--reports', reports], io);
  assert.strictEqual(code, 2);
  assert.ok(io.out.some((l) => l.startsWith('OK   oAAAA')));
  assert.ok(io.err.some((l) => l.startsWith('FAIL oREFUSED') && l.includes('43101')));
  assert.ok(io.err.some((l) => l.startsWith('SKIP #2') && l.includes('openid')));
  assert.ok(io.out.some((l) => l === '完成：成功 1，失败 1，跳过 1'));
});

test('runCli 真实发送：reports 文件损坏 → exit=1 并提示读取失败（不联网）', async () => {
  const bad = writeTmp('reports.json', '{broken');
  const fetchImpl = makeFetch(async () => { throw new Error('不应联网'); });
  const io = captureCli({ fetchImpl, env: { WX_APPID: 'wx_a', WX_SECRET: 's', WX_TEMPLATE_ID: 't' } });
  const code = await sender.runCli(['--reports', bad], io);
  assert.strictEqual(code, 1);
  assert.strictEqual(fetchImpl.calls.length, 0);
  assert.ok(io.err.some((l) => l.includes('读取失败') && l.includes('不是合法 JSON')));
});

test('runCli：未知参数 / 非法 --state → exit=1 且 stderr 给出明确错误', async () => {
  const io1 = captureCli({});
  assert.strictEqual(await sender.runCli(['--bogus'], io1), 1);
  assert.ok(io1.err.some((l) => l.includes('参数错误') && l.includes('--bogus')));
  const io2 = captureCli({});
  assert.strictEqual(await sender.runCli(['--dry-run', '--state', 'prod'], io2), 1);
  assert.ok(io2.err.some((l) => l.includes('配置错误') && l.includes('miniprogramState')));
});

test('runCli：--help 打印用法并返回 0', async () => {
  const io = captureCli({});
  const code = await sender.runCli(['--help'], io);
  assert.strictEqual(code, 0);
  const text = io.out.join('\n');
  assert.ok(text.includes('--dry-run') && text.includes('--config') && text.includes('--reports'));
});

/* ================= 运行器 ================= */

(async () => {
  let passed = 0, failed = 0;
  const failures = [];
  for (const t of tests) {
    try {
      await t.fn();
      passed++;
      console.log(`ok ${passed + failed} - ${t.name}`);
    } catch (e) {
      failed++;
      failures.push({ name: t.name, error: e });
      console.log(`not ok ${passed + failed} - ${t.name}`);
      console.log('  ' + String(e && e.stack ? e.stack : e).split('\n').slice(0, 6).join('\n  '));
    }
  }
  for (const d of tmpDirs) { try { fs.rmSync(d, { recursive: true, force: true }); } catch (e) { /* 清理临时目录失败可忽略 */ } }
  console.log(`\nsend.test.js: passed=${passed} failed=${failed}`);
  if (failed) {
    for (const f of failures) console.error(`FAILED: ${f.name}`);
    process.exitCode = 1;
  }
})();

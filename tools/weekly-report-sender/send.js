#!/usr/bin/env node
/* 拼音星球 · 微信订阅消息「每周学习周报」下发脚本（模板，需配置真实小程序后再上线）
   用法：
     node send.js --dry-run                       # 只组装并校验请求体，打印 payload 与汇总，不联网
     node send.js --config config.json            # 读取配置后逐个下发
     node send.js --config config.json --reports reports.json
     node send.js --reports path/to/reports.json  # 指定数据文件（--file 为同义别名）
     node send.js --help
   配置优先级（高 → 低）：命令行参数 > 环境变量 > --config 配置文件 > 内置默认值。
   环境变量：
     WX_APPID / WX_SECRET     小程序 AppID / AppSecret（mp.weixin.qq.com → 开发管理 → 开发设置）
     WX_TEMPLATE_ID           订阅消息模板 ID（与小程序 config.js 的 WEEKLY_TEMPLATE_ID 一致）
     WX_MINIPROGRAM_STATE     developer | trial | formal（默认 formal）
     WX_PAGE                  点击消息跳转页面（默认 pages/parent/parent）
     WX_LANG                  语言（默认 zh_CN）
     WX_REPORTS               周报数据文件（等价 --reports）
     WX_CONFIG                配置文件路径（等价 --config）
     WX_FIELD_MAP             模板字段映射 JSON（等价 --field-map）
     WX_CONCURRENCY           批量并发上限（默认 4，最大 16）
   --config 文件（JSON）：
     { "appid": "wx...", "secret": "...", "templateId": "...", "page": "pages/parent/parent",
       "miniprogramState": "formal", "lang": "zh_CN", "concurrency": 4,
       "fieldMap": { "thing1": { "from": "childName", "default": "宝贝" }, ... } }
   reports.json：数组（或 { "reports": [...] }），每项：
     { "openid": "oXXXX", "weekly": { "weekStart": "2026-12-28", "activeDays": 4,
       "attempts": 42, "learnedCount": 6, "pronAvg": 83, "childName": "宝贝" } }
   字段映射 fieldMap（模板字段名 → 周报字段）：
     值可以是字符串（"childName" 取 weekly.childName）或对象：
       { "from": "learnedCount", "prefix": "", "suffix": " 个新学内容，继续加油", "default": 0 }
       { "const": "学习周报" }   // 固定文案
     微信模板字段规则（保存/下发前统一校验与截断）：
       thing*   ≤20 字，超长截断为 19 字 + "…"；为空报错
       phrase*  ≤5 字，超长截断到 5 字（不加省略号，微信 phrase 不允许标点）；为空报错
       number*  必须是有限数字（数字或纯数字字符串），否则校验失败
       其它类型 按 thing 规则处理（≤20 字截断）
   说明：订阅消息是「一次订阅一次下发」，用户在小程序家长中心点「订阅每周提醒」后，
        服务端才能给该 openid 发一条。本脚本零依赖（Node 18+ 内置 fetch，亦可注入 fetchImpl 单测）。 */
'use strict';
const fs = require('fs');
const path = require('path');

const API = 'https://api.weixin.qq.com';
const DEFAULT_PAGE = 'pages/parent/parent';
const DEFAULT_STATE = 'formal';
const DEFAULT_LANG = 'zh_CN';
const DEFAULT_CONCURRENCY = 4;
const MAX_CONCURRENCY = 16;
const MAX_RETRIES = 1;                 // 每个发送请求失败最多重试 1 次（仅网络/系统错误）
const RETRYABLE_ERRCODES = [-1];       // -1 = 微信系统繁忙，可重试
const VALID_STATES = ['developer', 'trial', 'formal'];
const PLACEHOLDER_TEMPLATE_ID = '<WX_TEMPLATE_ID>';

/* ---------- 模板字段映射与规则 ---------- */

// 默认映射：对应常见「学习周报」模板示例（thing1 孩子名 / phrase2 报告名 / number3 学习天数 / number4 练习次数 / thing5 新学内容）
// ⚠️ 实际字段名以微信后台所选模板为准，用 --config 的 fieldMap 覆盖即可。
const DEFAULT_FIELD_MAP = {
  thing1: { from: 'childName', default: '宝贝' },
  phrase2: { const: '学习周报' },
  number3: { from: 'activeDays', default: 0 },
  number4: { from: 'attempts', default: 0 },
  thing5: { from: 'learnedCount', default: 0, suffix: ' 个新学内容，继续加油' },
};
// 兼容小程序 config.js 注释里提到的名字
const TEMPLATE_FIELDS = DEFAULT_FIELD_MAP;

const FIELD_RULES = {
  thing: { maxLength: 20, ellipsis: '…' },
  phrase: { maxLength: 5, ellipsis: '' },
  number: { maxLength: 32 },
  text: { maxLength: 20, ellipsis: '…' },
};

class ConfigError extends Error {
  constructor(message) { super(message); this.name = 'ConfigError'; }
}
class UsageError extends Error {
  constructor(message) { super(message); this.name = 'UsageError'; }
}
class ReportsError extends Error {
  constructor(message) { super(message); this.name = 'ReportsError'; }
}
class ValidationError extends Error {
  constructor(message, field) { super(message); this.name = 'ValidationError'; this.field = field || ''; }
}

function charLength(s) { return Array.from(String(s)).length; }

function fieldType(fieldKey) {
  const m = String(fieldKey || '').match(/^([A-Za-z_]+)/);
  const t = m ? m[1].toLowerCase() : '';
  return Object.prototype.hasOwnProperty.call(FIELD_RULES, t) ? t : 'text';
}

/** 清洗文本：去掉控制字符、换行折叠为空格、去首尾空白 */
function cleanText(v) {
  if (v === undefined || v === null) return '';
  return String(v).replace(/[\r\n\t]+/g, ' ').replace(/\s+/g, ' ').trim();
}

/** thing 类：≤20 字，超长截断为 19 字 + 「…」；为空抛 ValidationError */
function formatThing(fieldKey, raw) {
  const s = cleanText(raw);
  if (!s) throw new ValidationError(`字段 ${fieldKey}（thing 类）不能为空`, fieldKey);
  const rule = FIELD_RULES.thing;
  const chars = Array.from(s);
  if (chars.length <= rule.maxLength) return s;
  return chars.slice(0, rule.maxLength - 1).join('') + rule.ellipsis;
}

/** phrase 类：≤5 字，超长截断到 5 字（微信 phrase 不允许标点，故不加省略号）；为空抛 ValidationError */
function formatPhrase(fieldKey, raw) {
  const s = cleanText(raw);
  if (!s) throw new ValidationError(`字段 ${fieldKey}（phrase 类）不能为空`, fieldKey);
  const rule = FIELD_RULES.phrase;
  const chars = Array.from(s);
  if (chars.length <= rule.maxLength) return s;
  return chars.slice(0, rule.maxLength).join('');
}

/** number 类：必须是有限数字（number 或数字字符串），返回规范字符串；非法抛 ValidationError */
function formatNumber(fieldKey, raw) {
  if (raw === undefined || raw === null) throw new ValidationError(`字段 ${fieldKey}（number 类）缺少数值`, fieldKey);
  if (typeof raw === 'boolean') throw new ValidationError(`字段 ${fieldKey}（number 类）不是数字：${raw}`, fieldKey);
  const s = String(raw).trim();
  if (!s) throw new ValidationError(`字段 ${fieldKey}（number 类）不能为空`, fieldKey);
  if (!/^[+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?$/.test(s)) {
    throw new ValidationError(`字段 ${fieldKey}（number 类）不是数字：${JSON.stringify(raw)}`, fieldKey);
  }
  const n = Number(s);
  if (!Number.isFinite(n)) throw new ValidationError(`字段 ${fieldKey}（number 类）不是有限数字：${JSON.stringify(raw)}`, fieldKey);
  const out = String(n);
  if (/[eE]/.test(out) && !/[eE]/.test(s)) {
    // 输入是普通十进制但结果成了科学计数法（如 40 个 9 → 1e+40），说明超出可精确表示范围
    throw new ValidationError(`字段 ${fieldKey}（number 类）数字过大或超出微信 number 字段范围：${JSON.stringify(raw)}`, fieldKey);
  }
  if (out.length > FIELD_RULES.number.maxLength) {
    throw new ValidationError(`字段 ${fieldKey}（number 类）数字过长（>${FIELD_RULES.number.maxLength} 位）`, fieldKey);
  }
  return out;
}

/** 按字段类型校验并格式化任意模板字段，返回微信要求的 { value } 中的字符串 */
function formatField(fieldKey, raw) {
  const t = fieldType(fieldKey);
  if (t === 'number') return formatNumber(fieldKey, raw);
  if (t === 'phrase') return formatPhrase(fieldKey, raw);
  return formatThing(fieldKey, raw);
}

/** 规整 fieldMap：空/未给用默认；给了就整体替换默认（模板字段以所选模板为准） */
function normalizeFieldMap(fieldMap) {
  if (fieldMap === undefined || fieldMap === null) return DEFAULT_FIELD_MAP;
  if (typeof fieldMap !== 'object' || Array.isArray(fieldMap)) {
    throw new ConfigError('fieldMap 必须是对象（模板字段名 → 周报字段/映射对象）');
  }
  const keys = Object.keys(fieldMap);
  if (!keys.length) return DEFAULT_FIELD_MAP;
  for (const k of keys) {
    const spec = fieldMap[k];
    if (typeof spec !== 'string' && (!spec || typeof spec !== 'object' || Array.isArray(spec))) {
      throw new ConfigError(`fieldMap.${k} 必须是字符串或对象`);
    }
  }
  return fieldMap;
}

/** 从 weekly 取出某个 fieldMap 项对应的原始值 */
function resolveRaw(spec, weekly) {
  const w = (weekly && typeof weekly === 'object') ? weekly : {};
  if (typeof spec === 'string') return w[spec];
  if (spec && typeof spec === 'object') {
    if (Object.prototype.hasOwnProperty.call(spec, 'const')) return spec.const;
    if (Object.prototype.hasOwnProperty.call(spec, 'value')) return spec.value;
    const key = spec.from || spec.key || spec.field || spec.source || '';
    let raw = key ? w[key] : undefined;
    const isBlank = raw === undefined || raw === null || raw === '';
    if (isBlank && spec.default !== undefined) raw = spec.default;
    if (isBlank && spec.default === undefined) return '';
    return String(spec.prefix || '') + String(raw) + String(spec.suffix || '');
  }
  return spec;
}

/** 组装订阅消息模板 data（含逐字段校验/截断），校验失败抛 ValidationError */
function buildData(weekly, fieldMap) {
  const map = normalizeFieldMap(fieldMap);
  const w = (weekly && typeof weekly === 'object') ? weekly : {};
  const data = {};
  for (const field of Object.keys(map)) {
    const raw = resolveRaw(map[field], w);
    data[field] = { value: formatField(field, raw) };
  }
  return data;
}

/** 组装单条订阅消息请求体：{ touser, template_id, page, miniprogram_state, lang, data } */
function buildPayload(report, opts) {
  const o = opts || {};
  const r = (report && typeof report === 'object') ? report : {};
  const weekly = (r.weekly && typeof r.weekly === 'object') ? r.weekly : r;
  const openid = (typeof r.openid === 'string') ? r.openid.trim() : '';
  if (!openid) throw new ValidationError('缺少 openid', 'openid');
  let templateId = o.templateId || '';
  if (!templateId) {
    if (o.allowPlaceholder) templateId = PLACEHOLDER_TEMPLATE_ID;
    else throw new ConfigError('缺少模板 ID（templateId / WX_TEMPLATE_ID / --template-id）');
  }
  return {
    touser: openid,
    template_id: templateId,
    page: o.page || DEFAULT_PAGE,
    miniprogram_state: o.miniprogramState || DEFAULT_STATE,
    lang: o.lang || DEFAULT_LANG,
    data: buildData(weekly, o.fieldMap),
  };
}

/* ---------- 参数 / 配置 / 数据加载 ---------- */

const VALUE_FLAGS = {
  '--config': 'config',
  '--reports': 'reports',
  '--file': 'reports',
  '--appid': 'appid',
  '--secret': 'secret',
  '--template-id': 'templateId',
  '--page': 'page',
  '--state': 'miniprogramState',
  '--miniprogram-state': 'miniprogramState',
  '--lang': 'lang',
  '--field-map': 'fieldMap',
  '--concurrency': 'concurrency',
  '--api-base': 'apiBase',
};

const HELP_TEXT = `用法：node send.js [选项]
  --dry-run                  只组装并校验请求体，打印 payload 与汇总，不联网
  --config <path>            JSON 配置文件（appid/secret/templateId/page/miniprogramState/lang/fieldMap）
  --reports <path>           周报数据文件（别名 --file），默认 ./reports.json
  --appid <id> --secret <key> --template-id <id>
  --page <path> --state <developer|trial|formal> --lang <zh_CN>
  --field-map <json>         覆盖模板字段映射，如 '{"thing1":"childName","number2":"activeDays"}'
  --concurrency <n>          批量并发上限（默认 4，最大 16）
  --help                     显示帮助
优先级：命令行参数 > 环境变量(WX_APPID/WX_SECRET/WX_TEMPLATE_ID/WX_PAGE/WX_MINIPROGRAM_STATE/WX_LANG/WX_REPORTS/WX_CONFIG/WX_FIELD_MAP/WX_CONCURRENCY) > --config 文件 > 默认值`;

/** 解析 CLI 参数（不含 node 与脚本路径），返回对象；未给出的项为 undefined */
function parseArgs(argv) {
  const list = Array.isArray(argv) ? argv.slice() : [];
  const out = {};
  for (let i = 0; i < list.length; i++) {
    let tok = list[i];
    if (typeof tok !== 'string') throw new UsageError(`非法参数：${JSON.stringify(tok)}`);
    if (tok === '--dry-run') { out.dryRun = true; continue; }
    if (tok === '--help' || tok === '-h') { out.help = true; continue; }
    let inlineVal;
    const eq = tok.indexOf('=');
    if (tok.startsWith('--') && eq > 0) { inlineVal = tok.slice(eq + 1); tok = tok.slice(0, eq); }
    if (!Object.prototype.hasOwnProperty.call(VALUE_FLAGS, tok)) {
      throw new UsageError(`未知参数：${tok}（--help 查看用法）`);
    }
    let val = inlineVal;
    if (val === undefined) {
      if (i + 1 >= list.length || String(list[i + 1]).startsWith('--')) {
        throw new UsageError(`参数 ${tok} 缺少取值`);
      }
      val = list[++i];
    }
    out[VALUE_FLAGS[tok]] = val;
  }
  return out;
}

function firstNonEmpty() {
  for (let i = 0; i < arguments.length; i++) {
    const v = arguments[i];
    if (v === undefined || v === null) continue;
    if (typeof v === 'string') { if (v.trim() !== '') return v.trim(); continue; }
    return v;
  }
  return '';
}

function parseJsonOption(text, label) {
  if (typeof text !== 'string') return text;
  try { return JSON.parse(text); } catch (e) {
    throw new ConfigError(`${label} 不是合法 JSON：${e.message}`);
  }
}

/** 合并配置：命令行 > 环境变量 > --config 文件 > 默认值 */
function resolveConfig(options) {
  const o = options || {};
  const args = o.args || {};
  const env = o.env || {};
  const scriptDir = o.scriptDir || __dirname;
  const cwd = o.cwd || process.cwd();

  // 1) 配置文件：显式指定（--config / WX_CONFIG）则必须可读；否则尝试默认 config.json（可选）
  let cfg = {};
  let cfgFile = '';
  const explicitCfg = firstNonEmpty(args.config, env.WX_CONFIG);
  if (explicitCfg) {
    cfgFile = path.resolve(cwd, explicitCfg);
    let text;
    try { text = fs.readFileSync(cfgFile, 'utf8'); }
    catch (e) { throw new ConfigError(`读取配置文件失败：${cfgFile}（${e.message}）`); }
    try { cfg = JSON.parse(text); }
    catch (e) { throw new ConfigError(`配置文件不是合法 JSON：${cfgFile}（${e.message}）`); }
    if (!cfg || typeof cfg !== 'object' || Array.isArray(cfg)) throw new ConfigError(`配置文件内容必须是 JSON 对象：${cfgFile}`);
  } else {
    const defPath = path.join(scriptDir, 'config.json');
    if (fs.existsSync(defPath)) {
      try {
        const parsed = JSON.parse(fs.readFileSync(defPath, 'utf8'));
        if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) { cfg = parsed; cfgFile = defPath; }
      } catch (e) { throw new ConfigError(`默认配置文件不是合法 JSON：${defPath}（${e.message}）`); }
    }
  }

  const appid = firstNonEmpty(args.appid, env.WX_APPID, cfg.appid);
  const secret = firstNonEmpty(args.secret, env.WX_SECRET, cfg.secret);
  const templateId = firstNonEmpty(args.templateId, env.WX_TEMPLATE_ID, cfg.templateId, cfg.template_id);
  const page = firstNonEmpty(args.page, env.WX_PAGE, cfg.page, DEFAULT_PAGE);
  const miniprogramState = firstNonEmpty(args.miniprogramState, env.WX_MINIPROGRAM_STATE, cfg.miniprogramState, cfg.miniprogram_state, DEFAULT_STATE);
  const lang = firstNonEmpty(args.lang, env.WX_LANG, cfg.lang, DEFAULT_LANG);

  if (!VALID_STATES.includes(miniprogramState)) {
    throw new ConfigError(`miniprogramState 只能是 ${VALID_STATES.join(' / ')}，当前为 ${JSON.stringify(miniprogramState)}`);
  }

  // fieldMap：命令行 JSON > 环境变量 JSON > 配置文件 > 默认（整体替换）
  let fieldMap;
  if (args.fieldMap !== undefined) fieldMap = parseJsonOption(args.fieldMap, '--field-map');
  else if (firstNonEmpty(env.WX_FIELD_MAP)) fieldMap = parseJsonOption(env.WX_FIELD_MAP, 'WX_FIELD_MAP');
  else if (cfg.fieldMap !== undefined) fieldMap = cfg.fieldMap;
  else fieldMap = DEFAULT_FIELD_MAP;
  normalizeFieldMap(fieldMap); // 提前校验

  // 并发上限：默认 4，范围 1..16
  const rawConc = firstNonEmpty(args.concurrency, env.WX_CONCURRENCY, cfg.concurrency, DEFAULT_CONCURRENCY);
  const nConc = Number(rawConc);
  if (!Number.isInteger(nConc) || nConc < 1) throw new ConfigError(`concurrency 必须是正整数，当前为 ${JSON.stringify(rawConc)}`);
  const concurrency = Math.min(nConc, MAX_CONCURRENCY);

  // 数据文件：--reports/--file > WX_REPORTS > config.reports > ./reports.json
  const explicitReports = firstNonEmpty(args.reports, env.WX_REPORTS, cfg.reports);
  const reportsPath = explicitReports ? path.resolve(cwd, explicitReports) : path.join(scriptDir, 'reports.json');

  const dryRun = args.dryRun === true || cfg.dryRun === true || env.WX_DRY_RUN === '1' || env.WX_DRY_RUN === 'true';
  const apiBase = String(firstNonEmpty(args.apiBase, env.WX_API_BASE, cfg.apiBase, API)).replace(/\/+$/, '');

  return {
    appid, secret, templateId, page, miniprogramState, lang,
    fieldMap, concurrency, reportsPath, reportsExplicit: !!explicitReports,
    dryRun, apiBase, configFile: cfgFile,
  };
}

/** 读取周报数据文件，支持数组或 { reports: [...] }；失败抛 ReportsError（带可读提示） */
function loadReports(filePath) {
  let text;
  try { text = fs.readFileSync(filePath, 'utf8'); }
  catch (e) {
    if (e && e.code === 'ENOENT') throw new ReportsError(`读取失败：${filePath}（文件不存在；可先 --dry-run 查看示例，或复制 reports.sample.json 为 reports.json）`);
    throw new ReportsError(`读取失败：${filePath}（${e.message}）`);
  }
  let data;
  try { data = JSON.parse(text); }
  catch (e) { throw new ReportsError(`读取失败：${filePath}（不是合法 JSON：${e.message}）`); }
  const list = Array.isArray(data) ? data : (data && Array.isArray(data.reports) ? data.reports : null);
  if (!list) throw new ReportsError(`读取失败：${filePath}（顶层应为数组，或 { "reports": [...] }）`);
  if (!list.length) throw new ReportsError(`读取失败：${filePath}（没有可发送的周报）`);
  return list;
}

/* ---------- 发送（并发池 + 重试） ---------- */

function defaultSleep(ms) { return new Promise((resolve) => setTimeout(resolve, ms)); }

function errMessage(e) { return (e && e.message) ? e.message : String(e); }

function isRetryableErrcode(code) { return RETRYABLE_ERRCODES.includes(Number(code)); }

/** 取 access_token（网络/5xx 错误重试 1 次；业务失败直接抛错） */
async function getAccessToken(fetchImpl, apiBase, appid, secret, opts) {
  const o = opts || {};
  const sleep = o.sleep || defaultSleep;
  const retryDelayMs = o.retryDelayMs === undefined ? 200 : o.retryDelayMs;
  const base = String(apiBase || API).replace(/\/+$/, '');
  const url = `${base}/cgi-bin/token?grant_type=client_credential&appid=${encodeURIComponent(appid)}&secret=${encodeURIComponent(secret)}`;
  let lastErr;
  for (let attempt = 0; attempt <= MAX_RETRIES; attempt++) {
    if (attempt > 0) await sleep(retryDelayMs);
    try {
      const r = await fetchImpl(url, { method: 'GET' });
      const j = await r.json();
      if (j && j.access_token) return j.access_token;
      lastErr = new Error('获取 access_token 失败: ' + JSON.stringify(j));
      if (j && (isRetryableErrcode(j.errcode) || (r.status && r.status >= 500))) continue;
      throw lastErr;
    } catch (e) {
      if (e === lastErr) throw e;
      lastErr = new Error('获取 access_token 失败（网络错误）: ' + errMessage(e));
    }
  }
  throw lastErr || new Error('获取 access_token 失败');
}

/** 发一条订阅消息（单次请求，不重试）；返回 { ok, retryable, errcode, errmsg } */
async function sendOne(fetchImpl, apiBase, token, payload) {
  const base = String(apiBase || API).replace(/\/+$/, '');
  const url = `${base}/cgi-bin/message/subscribe/send?access_token=${encodeURIComponent(token)}`;
  let r;
  try {
    r = await fetchImpl(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    });
  } catch (e) {
    return { ok: false, retryable: true, errcode: null, errmsg: '网络错误：' + errMessage(e) };
  }
  const status = (r && typeof r.status === 'number') ? r.status : 200;
  let j;
  try { j = await r.json(); }
  catch (e) {
    if (status >= 500) return { ok: false, retryable: true, errcode: null, errmsg: `HTTP ${status}` };
    return { ok: false, retryable: false, errcode: null, errmsg: '响应不是合法 JSON（HTTP ' + status + '）' };
  }
  // HTTP 5xx 一律视为系统错误（可重试），即使响应体里带了 errcode
  if (status >= 500) {
    return { ok: false, retryable: true, errcode: (j && j.errcode !== undefined) ? j.errcode : null, errmsg: `HTTP ${status}: ${(j && j.errmsg) || ''}`.trim() };
  }
  if (j && Number(j.errcode) === 0) return { ok: true, retryable: false, errcode: 0, errmsg: j.errmsg || 'ok' };
  const code = (j && j.errcode !== undefined) ? j.errcode : null;
  return { ok: false, retryable: isRetryableErrcode(code), errcode: code, errmsg: (j && j.errmsg) || ('HTTP ' + status) };
}

/** 发送单条，失败按规则重试一次（仅网络错误 / HTTP 5xx / errcode=-1 系统繁忙） */
async function sendWithRetry(fetchImpl, apiBase, token, payload, opts) {
  const o = opts || {};
  const sleep = o.sleep || defaultSleep;
  const retryDelayMs = o.retryDelayMs === undefined ? 200 : o.retryDelayMs;
  let res;
  let attempts = 0;
  while (attempts <= MAX_RETRIES) {
    attempts++;
    res = await sendOne(fetchImpl, apiBase, token, payload);
    if (res.ok || !res.retryable || attempts > MAX_RETRIES) break;
    if (retryDelayMs > 0) await sleep(retryDelayMs);
  }
  return { ok: !!res.ok, attempts, errcode: res.errcode, errmsg: res.errmsg };
}

/** 预处理批量任务：跳过无 openid 的记录、校验并组装 payload（不联网） */
function prepareTasks(reports, config) {
  const cfg = config || {};
  const list = Array.isArray(reports) ? reports : [];
  return list.map((r, index) => {
    const rec = (r && typeof r === 'object') ? r : {};
    const openid = (typeof rec.openid === 'string') ? rec.openid.trim() : '';
    if (!openid) {
      return { index, openid: '', status: 'skipped', error: { index, openid: '', status: 'skipped', stage: 'skip', reason: '缺少 openid，已跳过', attempts: 0 } };
    }
    try {
      const payload = buildPayload(rec, {
        templateId: cfg.templateId || '',
        allowPlaceholder: !!cfg.dryRun,
        page: cfg.page,
        miniprogramState: cfg.miniprogramState,
        lang: cfg.lang,
        fieldMap: cfg.fieldMap,
      });
      return { index, openid, status: 'pending', payload };
    } catch (e) {
      if (e instanceof ValidationError || e instanceof ConfigError) {
        return { index, openid, status: 'failed', error: { index, openid, status: 'failed', stage: 'validate', reason: e.message, errcode: null, attempts: 0 } };
      }
      throw e;
    }
  });
}

/** dry-run 预览：完整走模板组装与校验，返回可发送的 payload 列表与汇总（绝不联网） */
function previewBatch(reports, config) {
  const tasks = prepareTasks(reports, config);
  const summary = { total: tasks.length, sent: 0, failed: 0, skipped: 0, errors: [], wouldSend: 0 };
  const payloads = [];
  for (const t of tasks) {
    if (t.status === 'pending') { payloads.push(t.payload); summary.wouldSend++; }
    else if (t.status === 'skipped') { summary.skipped++; summary.errors.push(t.error); }
    else { summary.failed++; summary.errors.push(t.error); }
  }
  return { payloads, summary };
}

/**
 * 批量发送：并发上限 concurrency（默认 4），每个请求失败重试 1 次（仅网络/系统错误）。
 * 返回汇总 { total, sent, failed, skipped, errors }。
 * 可注入 fetchImpl / sleep / retryDelayMs / onResult / token，便于单测。
 */
async function sendBatch(options) {
  const o = options || {};
  const reports = Array.isArray(o.reports) ? o.reports : [];
  const cfg = o.config || {};
  const fetchImpl = o.fetchImpl || globalThis.fetch;
  const sleep = o.sleep || defaultSleep;
  const retryDelayMs = o.retryDelayMs === undefined ? 200 : o.retryDelayMs;
  const onResult = typeof o.onResult === 'function' ? o.onResult : () => {};
  const concurrency = Math.max(1, Math.min(Number(cfg.concurrency) || DEFAULT_CONCURRENCY, MAX_CONCURRENCY));
  const apiBase = String(cfg.apiBase || API).replace(/\/+$/, '');

  const tasks = prepareTasks(reports, cfg);
  const summary = { total: tasks.length, sent: 0, failed: 0, skipped: 0, errors: [] };

  for (const t of tasks) {
    if (t.status === 'skipped') { summary.skipped++; summary.errors.push(t.error); onResult(t.error); }
    else if (t.status === 'failed') { summary.failed++; summary.errors.push(t.error); onResult(t.error); }
  }

  const pending = tasks.filter((t) => t.status === 'pending');
  if (!pending.length) return summary;

  const token = o.token || await getAccessToken(fetchImpl, apiBase, cfg.appid, cfg.secret, { sleep, retryDelayMs });

  let cursor = 0;
  async function worker() {
    while (cursor < pending.length) {
      const task = pending[cursor++];
      let entry;
      try {
        const res = await sendWithRetry(fetchImpl, apiBase, token, task.payload, { sleep, retryDelayMs });
        if (res.ok) {
          summary.sent++;
          entry = { index: task.index, openid: task.openid, status: 'sent', attempts: res.attempts, errcode: 0, errmsg: res.errmsg || 'ok' };
        } else {
          summary.failed++;
          entry = { index: task.index, openid: task.openid, status: 'failed', stage: 'send', attempts: res.attempts, errcode: res.errcode, errmsg: res.errmsg, reason: `errcode=${res.errcode} ${res.errmsg || ''}`.trim() };
          summary.errors.push(entry);
        }
      } catch (e) {
        summary.failed++;
        entry = { index: task.index, openid: task.openid, status: 'failed', stage: 'send', attempts: 1, errcode: null, errmsg: errMessage(e), reason: errMessage(e) };
        summary.errors.push(entry);
      }
      onResult(entry);
    }
  }

  const workers = [];
  for (let i = 0; i < Math.min(concurrency, pending.length); i++) workers.push(worker());
  await Promise.all(workers);
  return summary;
}

/* ---------- CLI ---------- */

/**
 * CLI 主流程（可注入 io 便于测试）：返回退出码 0/1/2。
 * io: { env, cwd, scriptDir, fetchImpl, sleep, retryDelayMs, stdout(line), stderr(line) }
 */
async function runCli(argv, io) {
  const o = io || {};
  const env = o.env || process.env;
  const cwd = o.cwd || process.cwd();
  const scriptDir = o.scriptDir || __dirname;
  const fetchImpl = o.fetchImpl || globalThis.fetch;
  const sleep = o.sleep || defaultSleep;
  const retryDelayMs = o.retryDelayMs === undefined ? 200 : o.retryDelayMs;
  const out = o.stdout || ((line) => process.stdout.write(line + '\n'));
  const err = o.stderr || ((line) => process.stderr.write(line + '\n'));

  let args, cfg;
  try {
    args = parseArgs(argv);
    if (args.help) { out(HELP_TEXT); return 0; }
    cfg = resolveConfig({ args, env, scriptDir, cwd });
  } catch (e) {
    if (e instanceof UsageError) { err('参数错误：' + e.message); return 1; }
    if (e instanceof ConfigError) { err('配置错误：' + e.message); return 1; }
    throw e;
  }

  // 读取周报数据；dry-run 且未显式指定文件时，默认 reports.json 缺失/损坏则回退 reports.sample.json
  let reports;
  try {
    reports = loadReports(cfg.reportsPath);
  } catch (e) {
    if (!(e instanceof ReportsError)) throw e;
    if (cfg.dryRun && !cfg.reportsExplicit) {
      const sample = path.join(scriptDir, 'reports.sample.json');
      try {
        reports = loadReports(sample);
        err(`[dry-run] ${e.message}；改用示例 ${sample}`);
      } catch (e2) { err(e.message); return 1; }
    } else {
      err(e.message);
      return 1;
    }
  }
  if (!Array.isArray(reports) || !reports.length) { err('没有可发送的周报'); return 1; }

  if (cfg.dryRun) {
    let preview;
    try { preview = previewBatch(reports, cfg); }
    catch (e) { err('配置错误：' + e.message); return 1; }
    for (const p of preview.payloads) out(JSON.stringify(p));
    for (const e of preview.summary.errors) {
      const label = e.stage === 'validate' ? '校验失败' : '已跳过';
      err(`[dry-run] #${e.index} ${e.openid || '(无 openid)'} [${e.stage}] ${label}：${e.reason}`);
    }
    out(`汇总：${JSON.stringify(preview.summary)}`);
    out('[dry-run] 以上为示例请求体，未联网。');
    return preview.summary.failed ? 2 : 0;
  }

  // 真实发送：必须有 AppID / AppSecret / 模板 ID
  const missing = [];
  if (!cfg.appid) missing.push('WX_APPID/appid');
  if (!cfg.secret) missing.push('WX_SECRET/secret');
  if (!cfg.templateId) missing.push('WX_TEMPLATE_ID/templateId');
  if (missing.length) {
    err('缺少配置：' + missing.join('、') + '（可用 --config config.json、环境变量或命令行参数提供；先用 --dry-run 验证模板）');
    return 1;
  }

  let summary;
  try {
    summary = await sendBatch({
      reports,
      config: cfg,
      fetchImpl,
      sleep,
      retryDelayMs,
      onResult: (entry) => {
        if (entry.status === 'sent') out(`OK   ${entry.openid}${entry.attempts > 1 ? `（重试后成功，第 ${entry.attempts} 次）` : ''}`);
        else if (entry.status === 'skipped') err(`SKIP #${entry.index} ${entry.reason}`);
        else if (entry.stage === 'validate') err(`FAIL #${entry.index} ${entry.openid} 校验失败：${entry.reason}`);
        else err(`FAIL ${entry.openid} errcode=${entry.errcode} ${entry.errmsg}（尝试 ${entry.attempts} 次）`);
      },
    });
  } catch (e) {
    err(errMessage(e));
    return 1;
  }
  out(`汇总：${JSON.stringify(summary)}`);
  out(`完成：成功 ${summary.sent}，失败 ${summary.failed}，跳过 ${summary.skipped}`);
  return summary.failed ? 2 : 0;
}

module.exports = {
  API,
  DEFAULT_PAGE,
  DEFAULT_STATE,
  DEFAULT_LANG,
  DEFAULT_CONCURRENCY,
  MAX_CONCURRENCY,
  MAX_RETRIES,
  RETRYABLE_ERRCODES,
  DEFAULT_FIELD_MAP,
  TEMPLATE_FIELDS,
  FIELD_RULES,
  PLACEHOLDER_TEMPLATE_ID,
  ConfigError,
  UsageError,
  ReportsError,
  ValidationError,
  fieldType,
  cleanText,
  formatThing,
  formatPhrase,
  formatNumber,
  formatField,
  normalizeFieldMap,
  resolveRaw,
  buildData,
  buildPayload,
  parseArgs,
  resolveConfig,
  loadReports,
  getAccessToken,
  sendOne,
  sendWithRetry,
  prepareTasks,
  previewBatch,
  sendBatch,
  runCli,
};

if (require.main === module) {
  runCli(process.argv.slice(2)).then((code) => { process.exitCode = code; }).catch((e) => {
    console.error(e && e.stack ? e.stack : e);
    process.exitCode = 1;
  });
}

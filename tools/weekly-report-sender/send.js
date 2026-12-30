#!/usr/bin/env node
/* 拼音星球 · 微信订阅消息「每周学习周报」下发脚本（模板，需配置真实小程序后再上线）
   用法：
     node send.js --dry-run                     # 只打印将要发送的请求体，不联网
     node send.js                               # 读取 reports.json 逐个下发
     node send.js --file path/to/reports.json   # 指定数据文件
   环境变量：
     WX_APPID / WX_SECRET     小程序 AppID / AppSecret（mp.weixin.qq.com → 开发管理 → 开发设置）
     WX_TEMPLATE_ID           订阅消息模板 ID（与小程序 config.js 的 WEEKLY_TEMPLATE_ID 一致）
     WX_MINIPROGRAM_STATE     developer | trial | formal（默认 formal）
     WX_PAGE                  点击消息跳转页面（默认 pages/parent/parent）
   reports.json 每项：
     { "openid": "oXXXX", "weekly": { "weekStart": "2026-12-28", "activeDays": 4,
       "attempts": 42, "learnedCount": 6, "pronAvg": 83, "childName": "宝贝" } }
   说明：订阅消息是「一次订阅一次下发」，用户在小程序家长中心点「订阅每周提醒」后，
        服务端才能给该 openid 发一条；模板字段（thing1 / number2 …）需按你在微信后台选的模板
        替换 buildData() 里的键名与顺序。本脚本零依赖（Node 18+ 内置 fetch）。 */
'use strict';
const fs = require('fs');
const path = require('path');

const API = 'https://api.weixin.qq.com';

function arg(name) {
  const i = process.argv.indexOf(name);
  return i >= 0 ? process.argv[i + 1] : '';
}
const DRY = process.argv.includes('--dry-run');
const FILE = arg('--file') || path.join(__dirname, 'reports.json');

function buildData(w) {
  // ⚠️ 字段名（thing1 / number2 / phrase3 …）以微信后台所选模板为准，这里给的是常见「学习周报」模板示例
  return {
    thing1: { value: String(w.childName || '宝贝') },
    phrase2: { value: String(w.weekStart || '') },
    number3: { value: String(w.activeDays || 0) },
    number4: { value: String(w.attempts || 0) },
    thing5: { value: String(w.learnedCount || 0) + ' 个新学内容，继续加油' },
  };
}

async function getAccessToken(appid, secret) {
  const r = await fetch(`${API}/cgi-bin/token?grant_type=client_credential&appid=${encodeURIComponent(appid)}&secret=${encodeURIComponent(secret)}`);
  const j = await r.json();
  if (!j.access_token) throw new Error('获取 access_token 失败: ' + JSON.stringify(j));
  return j.access_token;
}

async function sendOne(token, openid, weekly) {
  const body = {
    touser: openid,
    template_id: process.env.WX_TEMPLATE_ID,
    page: process.env.WX_PAGE || 'pages/parent/parent',
    miniprogram_state: process.env.WX_MINIPROGRAM_STATE || 'formal',
    lang: 'zh_CN',
    data: buildData(weekly),
  };
  const r = await fetch(`${API}/cgi-bin/message/subscribe/send?access_token=${encodeURIComponent(token)}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  return { body, result: await r.json() };
}

async function main() {
  let reports = [];
  try { reports = JSON.parse(fs.readFileSync(FILE, 'utf8')); } catch (e) {
    if (DRY) reports = require('./reports.sample.json');
    else { console.error('读取失败：' + FILE + '（可先 --dry-run 查看示例）'); process.exit(1); }
  }
  if (!Array.isArray(reports) || !reports.length) { console.error('没有可发送的周报'); process.exit(1); }

  if (DRY) {
    reports.forEach((r) => {
      console.log(JSON.stringify({
        touser: r.openid,
        template_id: process.env.WX_TEMPLATE_ID || '<WX_TEMPLATE_ID>',
        page: process.env.WX_PAGE || 'pages/parent/parent',
        miniprogram_state: process.env.WX_MINIPROGRAM_STATE || 'formal',
        lang: 'zh_CN',
        data: buildData(r.weekly || {}),
      }));
    });
    console.log('\n[dry-run] 以上为示例请求体，未联网。');
    return;
  }

  const appid = process.env.WX_APPID, secret = process.env.WX_SECRET, tpl = process.env.WX_TEMPLATE_ID;
  if (!appid || !secret || !tpl) {
    console.error('缺少环境变量：WX_APPID / WX_SECRET / WX_TEMPLATE_ID');
    process.exit(1);
  }
  const token = await getAccessToken(appid, secret);
  let ok = 0, fail = 0;
  for (const r of reports) {
    try {
      const { result } = await sendOne(token, r.openid, r.weekly || {});
      if (result.errcode === 0) { ok++; console.log('OK   ' + r.openid); }
      else { fail++; console.log('FAIL ' + r.openid + ' errcode=' + result.errcode + ' ' + result.errmsg); }
    } catch (e) {
      fail++; console.log('ERR  ' + r.openid + ' ' + e.message);
    }
  }
  console.log(`完成：成功 ${ok}，失败 ${fail}`);
  process.exit(fail ? 2 : 0);
}

main().catch((e) => { console.error(e); process.exit(1); });

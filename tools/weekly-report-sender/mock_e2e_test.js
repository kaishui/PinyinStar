/* 周报发送器「非 dry-run」全链路本地模拟测试：
   起一个本地 mock 微信接口（/cgi-bin/token + /cgi-bin/message/subscribe/send），
   用真实 CLI 跑 send.js（--api-base 指向 mock），验证 token 获取 → 模板 payload → 批量发送 → 失败/跳过统计。
   运行：node tools/weekly-report-sender/mock_e2e_test.js */
'use strict';
const http = require('http');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { spawn } = require('child_process');

const SEND = path.join(__dirname, 'send.js');
let pass = 0, fail = 0;
function ok(c, m) { if (c) { pass++; } else { fail++; console.log('  FAIL ' + m); } }

(async function main() {
  const received = [];
  const tokenCalls = [];
  const server = http.createServer((req, res) => {
    let body = '';
    req.on('data', (c) => { body += c; });
    req.on('end', () => {
      const u = new URL(req.url, 'http://127.0.0.1');
      if (u.pathname === '/cgi-bin/token') {
        tokenCalls.push(Object.fromEntries(u.searchParams.entries()));
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ access_token: 'mock_token_' + (tokenCalls.length), expires_in: 7200 }));
        return;
      }
      if (u.pathname === '/cgi-bin/message/subscribe/send') {
        let j = {};
        try { j = JSON.parse(body || '{}'); } catch (e) { j = {}; }
        received.push({ query: Object.fromEntries(u.searchParams.entries()), body: j });
        res.writeHead(200, { 'Content-Type': 'application/json' });
        if (j.touser === 'o_bad') { res.end(JSON.stringify({ errcode: 40003, errmsg: 'invalid openid' })); return; }
        if (j.touser === 'o_500') { res.writeHead(502); res.end('bad gateway'); return; }
        res.end(JSON.stringify({ errcode: 0, errmsg: 'ok' }));
        return;
      }
      res.writeHead(404); res.end('not found');
    });
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const port = server.address().port;
  const base = 'http://127.0.0.1:' + port;

  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'ps_wx_mock_'));
  const reports = [
    { openid: 'o_1', childName: '小星', activeDays: 5, attempts: 30, learnedCount: 8, weekStart: '2026-12-28' },
    { openid: 'o_2', childName: '小月', activeDays: 3, attempts: 12, learnedCount: 4, weekStart: '2026-12-28' },
    { openid: '', childName: '无 id', activeDays: 1, attempts: 1, learnedCount: 0, weekStart: '2026-12-28' },
    { openid: 'o_bad', childName: '坏 id', activeDays: 2, attempts: 5, learnedCount: 2, weekStart: '2026-12-28' },
  ];
  const reportsPath = path.join(tmp, 'reports.json');
  fs.writeFileSync(reportsPath, JSON.stringify(reports));

  const out = await new Promise((resolve) => {
    const child = spawn(process.execPath, [SEND, '--api-base', base, '--appid', 'wx_test_appid', '--secret', 'test_secret_x',
      '--template-id', 'tmpl_test_001', '--reports', reportsPath, '--concurrency', '2'], { cwd: __dirname });
    let so = '', se = '';
    child.stdout.on('data', (d) => { so += d; });
    child.stderr.on('data', (d) => { se += d; });
    child.on('close', (code) => resolve({ code, so, se }));
  });

  ok(tokenCalls.length === 1, 'token 只取一次（实际 ' + tokenCalls.length + '）');
  ok(tokenCalls[0] && tokenCalls[0].appid === 'wx_test_appid' && tokenCalls[0].secret === 'test_secret_x' && tokenCalls[0].grant_type === 'client_credential', 'token 请求参数正确');
  ok(received.length === 3, '实际发出 3 条（空 openid 被跳过；实际 ' + received.length + '）');
  ok(received.every((r) => r.query.access_token === 'mock_token_1'), '发送请求带 access_token');
  const one = received.find((r) => r.body.touser === 'o_1');
  ok(!!one, 'o_1 已发送');
  ok(one && one.body.template_id === 'tmpl_test_001', 'template_id 正确');
  ok(one && one.body.page === 'pages/parent/parent' && one.body.miniprogram_state === 'formal' && one.body.lang === 'zh_CN', 'page/state/lang 默认值正确');
  ok(one && one.body.data && one.body.data.thing1 && typeof one.body.data.thing1.value === 'string' && one.body.data.thing1.value.indexOf('小星') >= 0, 'thing1=childName');
  ok(one && one.body.data.number3 && one.body.data.number3.value === '5', 'number3=activeDays');
  ok(one && one.body.data.number4 && one.body.data.number4.value === '30', 'number4=attempts');
  const bad = received.find((r) => r.body.touser === 'o_bad');
  ok(!!bad, 'o_bad 已请求');
  ok(/OK\s+o_1/.test(out.so), '输出含 OK o_1');
  ok(/o_bad/.test(out.so + out.se), '输出提到失败 o_bad');
  ok(/SKIP|跳过/.test(out.so + out.se), '输出提到跳过（空 openid）');
  ok(out.code === 2, '有失败条目时退出码 2（实际 ' + out.code + '）');
  ok(/"sent":2/.test(out.so + out.se) || /sent: 2|sent.*2/.test(out.so + out.se), '汇总 sent=2');

  server.close();
  fs.rmSync(tmp, { recursive: true, force: true });
  console.log('mock_e2e_test: passed=' + pass + ' failed=' + fail);
  if (fail) {
    console.log('--- stdout ---\n' + out.so + '\n--- stderr ---\n' + out.se);
    process.exit(1);
  }
})().catch((e) => { console.error(e); process.exit(1); });

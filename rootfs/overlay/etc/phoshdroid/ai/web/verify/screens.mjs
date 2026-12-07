#!/usr/bin/env node
// Screenshots of the built UI in headless Chromium, driven over the DevTools protocol, against
// the real proxy and verify/stub-engine.py. Nothing leaves 127.0.0.1.
//
//   node verify/screens.mjs [--proxy <qwen-demo-server.py>] [--out <dir>] [--browser <path>]
//
// When the proxy has no web/ route (pre-v2), a small front server serves the bundle and
// forwards /api/* to it, so the page stays same-origin either way.

import { spawn } from 'node:child_process';
import { cpSync, createReadStream, existsSync, mkdirSync, mkdtempSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { createServer, request } from 'node:http';
import { createServer as createNetServer } from 'node:net';
import { tmpdir } from 'node:os';
import { dirname, extname, join, normalize, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const webDir = resolve(here, '..');
const aiDir = resolve(webDir, '..');
const argv = process.argv.slice(2);
const opt = (name, fallback) => {
  const i = argv.indexOf(name);
  return i >= 0 && i + 1 < argv.length ? argv[i + 1] : fallback;
};
const proxySrc = resolve(opt('--proxy', join(aiDir, 'qwen-demo-server.py')));
const outDir = resolve(opt('--out', join(tmpdir(), 'omdroid-chat-ui-shots')));
const browserBin = opt('--browser', ['/usr/bin/chromium', '/usr/sbin/chromium', '/usr/bin/google-chrome-stable'].find((p) => existsSync(p)));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const children = [];
process.on('exit', () => children.forEach((c) => c.kill('SIGTERM')));
const freePort = () =>
  new Promise((res) => {
    const s = createNetServer();
    s.listen(0, '127.0.0.1', () => {
      const { port } = s.address();
      s.close(() => res(port));
    });
  });
function launch(cmd, args, env, readyRe) {
  return new Promise((res, rej) => {
    const child = spawn(cmd, args, { env: { ...process.env, ...env }, stdio: ['ignore', 'pipe', 'pipe'] });
    children.push(child);
    let log = '';
    const onData = (b) => {
      log += b.toString();
      const m = readyRe && log.match(readyRe);
      if (m) res(m);
    };
    child.stdout.on('data', onData);
    child.stderr.on('data', onData);
    child.once('exit', (code) => rej(new Error(`${cmd} exited ${code}: ${log.slice(-300)}`)));
    if (!readyRe) res(null);
  });
}
async function waitHttp(url) {
  for (let i = 0; i < 150; i += 1) {
    try {
      const r = await fetch(url);
      await r.arrayBuffer();
      return;
    } catch {
      await sleep(100);
    }
  }
  throw new Error(`no answer from ${url}`);
}

// ---- servers
const sandbox = mkdtempSync(join(tmpdir(), 'omdroid-chat-ui-shots-'));
const home = join(sandbox, 'home');
mkdirSync(join(home, 'models', 'Qwen3.5-9B-MLX-4bit'), { recursive: true });
const sandAi = join(sandbox, 'ai');
mkdirSync(join(sandAi, 'web'), { recursive: true });
cpSync(proxySrc, join(sandAi, 'qwen-demo-server.py'));
cpSync(join(aiDir, 'models.json'), join(sandAi, 'models.json'));
cpSync(join(webDir, 'index.html'), join(sandAi, 'web', 'index.html'));
cpSync(join(webDir, 'assets'), join(sandAi, 'web', 'assets'), { recursive: true });

const stubPort = Number((await launch('python3', [join(here, 'stub-engine.py'), '0'], {}, /listening on (\d+)/))[1]);
const proxyPort = await freePort();
await launch(
  'python3',
  [join(sandAi, 'qwen-demo-server.py'), '--port', String(proxyPort), '--engine', `http://127.0.0.1:${stubPort}`],
  { HOME: home, TENSORFOLD_MODELS_JSON: join(sandAi, 'models.json'), PYTHONDONTWRITEBYTECODE: '1' },
  null,
);
const API = `http://127.0.0.1:${proxyPort}`;
await waitHttp(`${API}/api/status`);

let origin = API;
const servesWeb = (await (await fetch(`${API}/`)).text()).includes('/assets/');
if (!servesWeb) {
  const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css' };
  const front = createServer((req, res) => {
    if (req.url.startsWith('/api/')) {
      const up = request(`${API}${req.url}`, { method: req.method, headers: req.headers }, (r) => {
        res.writeHead(r.statusCode, r.headers);
        r.pipe(res);
      });
      req.pipe(up);
      return;
    }
    const rel = req.url === '/' ? 'index.html' : normalize(req.url.split('?')[0]).replace(/^\/+/, '');
    const file = join(sandAi, 'web', rel);
    if (!file.startsWith(join(sandAi, 'web')) || !existsSync(file) || !statSync(file).isFile()) {
      res.writeHead(404).end();
      return;
    }
    res.writeHead(200, { 'content-type': types[extname(file)] ?? 'application/octet-stream' });
    createReadStream(file).pipe(res);
  });
  const frontPort = await freePort();
  await new Promise((r) => front.listen(frontPort, '127.0.0.1', r));
  origin = `http://127.0.0.1:${frontPort}`;
}

// Seed the sidebar, newest last: the app opens the most recent chat on load.
const post = (path, body) =>
  fetch(API + path, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });
for (const title of ['Shell debugging checklist', 'Python timestamp helper', 'Battery drain on standby']) {
  await (await post('/api/chats', { title })).arrayBuffer();
}
await (await post('/api/chat/stream', { prompt: 'How do I check free disk space?', agent: false })).text();

// ---- browser
const devtools = await launch(
  browserBin,
  [
    '--headless=new',
    '--remote-debugging-port=0',
    `--user-data-dir=${join(sandbox, 'chrome')}`,
    '--no-first-run',
    '--no-default-browser-check',
    '--disable-background-networking',
    '--disable-component-update',
    '--disable-extensions',
    '--disable-sync',
    '--hide-scrollbars',
    '--disable-gpu',
    'about:blank',
  ],
  {},
  /DevTools listening on (ws:\/\/127\.0\.0\.1:(\d+)\/\S+)/,
);
const targets = await (await fetch(`http://127.0.0.1:${devtools[2]}/json/list`)).json();
const ws = new WebSocket(targets.find((t) => t.type === 'page').webSocketDebuggerUrl);
await new Promise((res, rej) => {
  ws.onopen = res;
  ws.onerror = rej;
});
let seq = 0;
const waiting = new Map();
const requests = [];
ws.onmessage = (m) => {
  const msg = JSON.parse(m.data);
  if (msg.method === 'Network.requestWillBeSent') requests.push(msg.params.request.url);
  const w = msg.id && waiting.get(msg.id);
  if (!w) return;
  waiting.delete(msg.id);
  if (msg.error) w.rej(new Error(JSON.stringify(msg.error)));
  else w.res(msg.result);
};
const cdp = (method, params = {}) =>
  new Promise((res, rej) => {
    const id = (seq += 1);
    waiting.set(id, { res, rej });
    ws.send(JSON.stringify({ id, method, params }));
  });
const js = async (expr) => {
  const r = await cdp('Runtime.evaluate', { expression: expr, awaitPromise: true, returnByValue: true });
  if (r.exceptionDetails) throw new Error(`${expr}: ${r.exceptionDetails.text}`);
  return r.result.value;
};
async function until(expr, what, ms = 15000) {
  const t0 = Date.now();
  while (Date.now() - t0 < ms) {
    if (await js(expr)) return;
    await sleep(100);
  }
  throw new Error(`timed out waiting for ${what}`);
}
const click = (sel) => js(`(() => { const el = document.querySelector(${JSON.stringify(sel)}); if (!el) throw new Error('no ${sel}'); el.click(); return true; })()`);
// The title row keeps one overflow control; settings and export live inside its sheet.
async function openMore() {
  await click('button[aria-label="More actions"]');
  await until(`!!document.querySelector('.more-sheet')`, 'more sheet');
}
async function closeMore() {
  await click('button[aria-label="Close more"]');
  await sleep(250);
}
async function type(text) {
  await js(`document.querySelector('textarea[aria-label="Message input"]').focus()`);
  await cdp('Input.insertText', { text });
}
async function viewport(width, height, scheme) {
  await cdp('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 2, mobile: width < 900 });
  await cdp('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: scheme }] });
  await sleep(300);
}
mkdirSync(outDir, { recursive: true });
const shots = [];
async function shot(name) {
  await sleep(250);
  const { data } = await cdp('Page.captureScreenshot', { format: 'png' });
  const file = join(outDir, `${name}.png`);
  writeFileSync(file, Buffer.from(data, 'base64'));
  shots.push(file);
}

await cdp('Page.enable');
await cdp('Network.enable');
await cdp('Runtime.enable');
// A browser has no native voice bridge. Stand one in before the page loads, so the voice surface
// is driven over the documented contract rather than photographed as absent.
await cdp('Page.addScriptToEvaluateOnNewDocument', {
  source: `window.OmdroidVoice = {
    available: () => '1',
    start() { window.__voiceStarts = (window.__voiceStarts || 0) + 1; },
    stop() {},
    speak(text) { window.__spoken = (window.__spoken || []).concat(text); },
    stopSpeaking() {},
  };`,
});
await viewport(412, 892, 'dark');
// `?embed=0` keeps the page masthead while the harness's voice bridge is up, which is the
// standalone case; the embedded frame asks for `?embed=1` explicitly.
await cdp('Page.navigate', { url: `${origin}/?embed=0` });
await until(`!!document.querySelector('.msg-bubble--assistant .md-code-block')`, 'the seeded chat');
const bootTheme = await js(`document.documentElement.getAttribute('data-theme')`);
const bootBg = await js(`getComputedStyle(document.body).backgroundColor`);
if (bootTheme !== 'paper') {
  throw new Error(`theme: no stored preference rendered "${bootTheme}" under a dark system`);
}
if (bootBg !== 'rgb(242, 239, 233)') {
  throw new Error(`theme: the paper page is ${bootBg}`);
}
await js(`window.__themeSentinel = 'alive'; true`);
if (await js(`!!document.querySelector('.halftone')`)) {
  throw new Error('motion: the empty-state figure is still mounted over an open chat');
}
if (await js(`document.body.textContent.includes('[image:')`)) {
  throw new Error('markdown: a bracketed image fallback is still rendered');
}
const userParaMargin = await js(
  `getComputedStyle(document.querySelector('.msg-bubble--user > *')).marginBottom`,
);
if (userParaMargin !== '0px') {
  throw new Error(`layout: the user question still carries ${userParaMargin} of dead air`);
}
await shot('01-chat-paper');
// the unfolded tablet, chat open: one left margin for the page, and the actions stay on the
// stats line (a wrapped footer is how `copy regenerate` disappeared at this width)
await viewport(890, 613, 'dark');
const wideAlign = await js(`(() => {
  const box = (sel) => {
    const el = document.querySelector(sel);
    if (!el) return null;
    const b = el.getBoundingClientRect();
    return { left: Math.round(b.left), right: Math.round(b.right), w: Math.round(b.width) };
  };
  const acts = [...document.querySelectorAll('.msg-actions')].map((el) => {
    const b = el.getBoundingClientRect();
    return {
      w: Math.round(b.width),
      right: Math.round(b.right),
      btns: [...el.querySelectorAll('.action-btn')].map((x) => Math.round(x.getBoundingClientRect().width)),
    };
  });
  return {
    row: box('.topbar__row'),
    col: box('.thread-column'),
    composer: box('.composer-box'),
    fig: box('.figure'),
    acts,
  };
})()`);
for (const key of ['row', 'col', 'composer']) {
  if (!wideAlign[key]) throw new Error(`wide: ${key} is missing (${JSON.stringify(wideAlign)})`);
  if (Math.abs(wideAlign[key].left - wideAlign.col.left) > 1) {
    throw new Error(`wide: ${key} starts at ${wideAlign[key].left}, the thread at ${wideAlign.col.left}`);
  }
  if (Math.abs(wideAlign[key].right - wideAlign.col.right) > 1) {
    throw new Error(`wide: ${key} ends at ${wideAlign[key].right}, the thread at ${wideAlign.col.right}`);
  }
}
if (wideAlign.acts.length === 0) throw new Error('wide: no message action bar rendered');
for (const a of wideAlign.acts) {
  if (a.w === 0 || a.btns.length === 0 || a.btns.some((w) => w === 0)) {
    throw new Error(`wide: a message action bar collapsed (${JSON.stringify(a)})`);
  }
  if (a.right > wideAlign.col.right + 1) {
    throw new Error(`wide: an action bar overflows the column (${JSON.stringify(a)})`);
  }
}
await shot('01c-chat-890x613-paper');
await viewport(412, 892, 'dark');
if (!(await js(`!!document.querySelector('.topbar__mast .topbar__brand')`))) {
  throw new Error('embed: a plain tab lost the masthead');
}

// the host's chrome: ?embed=1 hides the page masthead and keeps the title row
await cdp('Page.navigate', { url: `${origin}/?embed=1` });
await until(`!!document.querySelector('.msg-bubble--assistant .md-code-block')`, 'the seeded chat (embedded)');
const embedState = await js(`(() => ({
  mast: !!document.querySelector('.topbar__mast'),
  chats: !!document.querySelector('.chats-btn'),
  more: !!document.querySelector('.more-btn'),
  status: !!document.querySelector('.topbar__status .status-dot'),
  title: (document.querySelector('.topbar__title') || {}).textContent || '',
}))()`);
if (embedState.mast) {
  throw new Error('embed: the page masthead is still printed under the host chrome');
}
if (!embedState.chats || !embedState.more || !embedState.status || !embedState.title) {
  throw new Error(`embed: the title row lost a control (${JSON.stringify(embedState)})`);
}
await shot('01b-embed-paper');
await cdp('Page.navigate', { url: `${origin}/?embed=0` });
await until(`!!document.querySelector('.msg-bubble--assistant .md-code-block')`, 'the seeded chat (standalone)');
await js(`window.__themeSentinel = 'alive'; true`);

await viewport(412, 892, 'dark');
await click('button[aria-label="Toggle conversations sidebar"]');
await sleep(400);
await shot('03-sidebar-open-paper');
await click('button[aria-label="Close sidebar"]');
await sleep(300);
await openMore();
await click('button[aria-label="Chat settings"]');
await until(`!!document.querySelector('[aria-labelledby="settings-dialog-title"]')`, 'settings sheet');
await shot('03b-settings-sheet-paper');
await click('button[aria-label="Close settings"]');
await sleep(250);
await openMore();
await shot('03c-more-sheet-paper');
await closeMore();
await sleep(300);
await click('button[aria-label="Toggle conversations sidebar"]');
await sleep(400);
await click('.sidebar__new-btn');
await sleep(400);
if (await js(`!!document.querySelector('button[aria-label="Close sidebar"]') && getComputedStyle(document.querySelector('button[aria-label="Close sidebar"]')).display !== 'none' && !!document.querySelector('.sidebar--open')`)) {
  await click('button[aria-label="Close sidebar"]');
  await sleep(300);
}

// r20: the empty state (the wordmark's home), plus the same screen at the smallest phone width the
// app targets, where the wordmark must shrink rather than wrap.
await until(`!!document.querySelector('.welcome-card')`, 'empty state');

// ---- motion, proved rather than photographed ----
// (a) reduced motion: the sphere must be bit-identical after 700ms and no transition may run.
const media = (reduced) =>
  cdp('Emulation.setEmulatedMedia', {
    features: [
      { name: 'prefers-color-scheme', value: 'dark' },
      { name: 'prefers-reduced-motion', value: reduced ? 'reduce' : 'no-preference' },
    ],
  });
await media(true);
await sleep(300);
const stillA = await js(`document.querySelector('.halftone')?.textContent ?? ''`);
const durations = await js(
  `['.sidebar', '.halftone', '.welcome-card'].map((s) => { const el = document.querySelector(s); return el ? getComputedStyle(el).transitionDuration : 'absent'; }).join(',')`,
);
await sleep(700);
const stillB = await js(`document.querySelector('.halftone')?.textContent ?? ''`);
if (!stillA) throw new Error('motion: no .halftone in the empty state');
if (stillA !== stillB) throw new Error('motion: the sphere turned under prefers-reduced-motion');
if (durations.split(',').some((d) => d !== '0s' && d !== 'absent')) {
  throw new Error(`motion: a transition still runs under reduce (${durations})`);
}
await shot('02b-empty-paper');

// (b) the live sphere at two phases, 600ms apart, with the character diff printed.
await media(false);
await sleep(250);
const phase0 = await js(`document.querySelector('.halftone')?.textContent ?? ''`);
await shot('19-sphere-t0-paper');
await sleep(600);
const phase1 = await js(`document.querySelector('.halftone')?.textContent ?? ''`);
await shot('20-sphere-t600-paper');
const padRows = (text) => text.split('\n').map((row) => row.padEnd(50, ' ')).join('\n');
const grid0 = padRows(phase0);
const grid1 = padRows(phase1);
const inkChars = [...grid0].filter((ch) => ch !== ' ' && ch !== '\n').length;
const changedChars = [...grid0].filter((ch, i) => ch !== grid1[i]).length;
console.log(
  `SPHERE ink=${inkChars} changed=${changedChars} (${((changedChars / Math.max(1, inkChars)) * 100).toFixed(1)}% in 600ms)`,
);
if (changedChars < 40) throw new Error('motion: the sphere did not turn in 600ms');

// (c) hidden page: the sphere must hold its frame, then pick up again when the page returns.
await js(
  `Object.defineProperty(document, 'hidden', { configurable: true, get: () => true }); document.dispatchEvent(new Event('visibilitychange')); true`,
);
await sleep(200);
const hiddenA = await js(`document.querySelector('.halftone')?.textContent ?? ''`);
await sleep(500);
const hiddenB = await js(`document.querySelector('.halftone')?.textContent ?? ''`);
if (hiddenA !== hiddenB) throw new Error('motion: the sphere kept turning while the page was hidden');
console.log('SPHERE hidden=static (500ms)');
await js(
  `Object.defineProperty(document, 'hidden', { configurable: true, get: () => false }); document.dispatchEvent(new Event('visibilitychange')); true`,
);
await sleep(200);

await viewport(360, 640, 'dark');
await shot('02c-empty-360x640-paper');

// The signature plate must never be switched off. Four viewports: the shipped phone, a small
// phone, his folded phone and the unfolded tablet (613 CSS px tall), each with the empty state live.
const emptyViews = [
  [411, 892, null],
  [360, 640, null],
  [384, 896, '02e-empty-384x896-paper'],
  [890, 613, '02d-empty-890x613-paper'],
];
for (const [w, h, name] of emptyViews) {
  await viewport(w, h, 'dark');
  const fig = await js(`(() => {
    const el = document.querySelector('.figure');
    const half = document.querySelector('.halftone');
    const starters = document.querySelector('.welcome-suggestions');
    const dock = document.querySelector('.composer-dock');
    if (!el) return { missing: true };
    const b = el.getBoundingClientRect();
    const hb = half ? half.getBoundingClientRect() : null;
    const sb = starters ? starters.getBoundingClientRect() : null;
    const db = dock ? dock.getBoundingClientRect() : null;
    const head = document.querySelector('.display');
    const hd = head ? head.getBoundingClientRect() : null;
    const vp = document.querySelector('.thread-viewport');
    const vb = vp ? vp.getBoundingClientRect() : null;
    return {
      display: getComputedStyle(el).display,
      headlineVisible: hd && vb ? hd.top >= vb.top - 0.5 : null,
      headTop: hd ? Math.round(hd.top) : null,
      vpTop: vb ? Math.round(vb.top) : null,
      startersBottom: sb ? Math.round(sb.bottom) : null,
      dockTop: db ? Math.round(db.top) : null,
      scrollH: vp ? vp.scrollHeight : null,
      clientH: vp ? vp.clientHeight : null,
      w: Math.round(b.width),
      h: Math.round(b.height),
      sphere: hb ? { w: Math.round(hb.width), h: Math.round(hb.height), glyphs: (half.textContent || '').length } : null,
      startersAbove: sb && db ? sb.bottom <= db.top + 0.5 : null,
    };
  })()`);
  if (fig.missing) throw new Error(`figure: the empty state has no plate at ${w}x${h}`);
  if (fig.display === 'none' || fig.h < 20) {
    throw new Error(`figure: hidden at ${w}x${h} (${JSON.stringify(fig)})`);
  }
  if (!fig.sphere || fig.sphere.h < 40 || fig.sphere.glyphs < 300) {
    throw new Error(`figure: the halftone collapsed at ${w}x${h} (${JSON.stringify(fig)})`);
  }
  if (!fig.startersAbove) {
    throw new Error(`figure: the starters fell below the fold at ${w}x${h} (${JSON.stringify(fig)})`);
  }
  if (!fig.headlineVisible) {
    throw new Error(`figure: the empty state opened scrolled at ${w}x${h} (${JSON.stringify(fig)})`);
  }
  if (name) await shot(name);
}
await viewport(412, 892, 'dark');
await viewport(412, 892, 'dark');

await type('long-stream');
await click('button[aria-label="Send message"]');
await until(`!!document.querySelector('.meta-live') && /tok\\/s/.test(document.querySelector('.meta-live').textContent)`, 'live tok/s');
await sleep(800);
await shot('04-streaming-paper');
await click('button[aria-label="Stop generation"]');
await until(`!!document.querySelector('.badge-truncated') && !!document.querySelector('button[aria-label="Send message"]')`, 'truncated badge', 8000);
await shot('05-stopped-truncated-paper');

await click('#agent-mode-toggle');
await until(`!!document.querySelector('[aria-labelledby="agent-intro-title"]')`, 'agent intro card');
await shot('06-agent-intro-paper');
await click('[aria-labelledby="agent-intro-title"] .btn--primary');
await until(`document.querySelector('#agent-mode-toggle').getAttribute('aria-checked') === 'true'`, 'agent on');
await type('Which kernel is this phone running?');
await click('button[aria-label="Send message"]');
await until(`!!document.querySelector('.tool-card[data-tool-status="pending"]')`, 'pending approval card');
await shot('07-agent-approval-pending-paper');

// Soft keyboard open: the layout viewport shrinks; the composer must stay on screen.
await viewport(412, 470, 'dark');
const composer = await js(`(() => { const r = document.querySelector('.composer-box').getBoundingClientRect(); return [Math.round(r.top), Math.round(r.bottom), innerHeight]; })()`);
await shot('09-keyboard-open-paper');

await click('.tool-card[data-tool-status="pending"] .btn--primary');
await until(`!!document.querySelector('.tool-card[data-tool-status="ok"]') && !!document.querySelector('button[aria-label="Send message"]')`, 'approved command result');
await viewport(1280, 800, 'light');
await openMore();
await click('button[aria-label="Export chat"]');
await until(`!!document.querySelector('.export-popover')`, 'export menu');
await click('.export-popover__item:nth-of-type(3)');
await until(`/copied markdown/i.test(document.querySelector('.export-popover')?.textContent ?? '')`, 'copy feedback', 4000);
await shot('10b-export-menu-copied-paper');
await closeMore();
await sleep(1200);
await viewport(1280, 800, 'dark');
await shot('11-desktop-docked-paper');

// ---- r20: hover actions, conversation search, the voice surface
await viewport(1280, 800, 'dark');
const rowBox = await js(`(() => {
  const el = document.querySelector('.msg-row--assistant');
  if (!el) return null;
  el.scrollIntoView({ block: 'center' });
  const r = el.getBoundingClientRect();
  return [Math.round(r.left + r.width / 2), Math.round(r.top + 24)];
})()`);
const opacityBefore = await js(`(() => { const el = document.querySelector('.msg-row--assistant .msg-actions'); return el ? getComputedStyle(el).opacity : 'missing'; })()`);
if (rowBox) {
  await cdp('Input.dispatchMouseEvent', { type: 'mouseMoved', x: rowBox[0], y: rowBox[1], button: 'none' });
}
await sleep(300);
const opacityAfter = await js(`(() => { const el = document.querySelector('.msg-row--assistant .msg-actions'); return el ? getComputedStyle(el).opacity : 'missing'; })()`);
const hoverMedia = await js(`matchMedia('(hover: hover) and (pointer: fine)').matches`);
await shot('12-message-actions-hover-paper');

await viewport(412, 892, 'dark');
await click('button[aria-label="Toggle conversations sidebar"]');
await sleep(400);
await js(`document.getElementById('chat-search').focus()`);
await cdp('Input.insertText', { text: 'python' });
await sleep(350);
const searchRows = await js(`document.querySelectorAll('.chat-row').length`);
await shot('13-sidebar-search-paper');
await click('button[aria-label="Clear search"]');
await sleep(250);
const clearedRows = await js(`document.querySelectorAll('.chat-row').length`);
await click('button[aria-label="Close sidebar"]');
await sleep(300);

await click('button[aria-label="Start voice input"]');
await until(`!!document.querySelector('.voice-strip')`, 'listening strip');
await js(`window.__omdroidVoiceEmit(JSON.stringify({ type: 'partial', text: 'which kernel is this phone running' }))`);
await until(`document.querySelector('.composer-input').value.length > 10`, 'partial transcript in the input');
await shot('14-voice-listening-paper');

await click('button[aria-label="Voice options"]');
await until(`!!document.querySelector('.voice-panel')`, 'voice menu');
await shot('15-voice-menu-paper');
await click('.voice-option');
await sleep(200);
await click('button[aria-label="Voice options"]');
await sleep(150);

await js(`window.__omdroidVoiceEmit(JSON.stringify({ type: 'final', text: 'and the kernel version' }))`);
await sleep(250);
const committed = await js(`document.querySelector('.composer-input').value`);
await js(`window.__omdroidVoiceEmit(JSON.stringify({ type: 'speakStart' }))`);
await until(`!!document.querySelector('.voice-strip--speaking')`, 'speaking strip');
await shot('16-voice-speaking-paper');
await js(`window.__omdroidVoiceEmit(JSON.stringify({ type: 'speakDone' }))`);
const voiceStarts = await js(`window.__voiceStarts || 0`);

// r20: the failure path. Taking the page offline makes the next send fail for real, so the live
// turn renders its error with Retry — no stubbed state.
await viewport(412, 892, 'dark');
await cdp('Network.emulateNetworkConditions', {
  offline: true,
  latency: 0,
  downloadThroughput: 0,
  uploadThroughput: 0,
});
await type(' offline ping');
await click('button[aria-label="Send message"]');
await until(`!!document.querySelector('.msg-error')`, 'error state with retry', 15000);
await shot('17-error-retry-paper');
await cdp('Network.emulateNetworkConditions', {
  offline: false,
  latency: 0,
  downloadThroughput: -1,
  uploadThroughput: -1,
});

// r20: a sent turn at the 360x640 minimum, where every glyph frame has the least room.
await viewport(360, 640, 'dark');
await shot('18-chat-360x640-paper');

// wide viewport, the tablet's CSS size at dpr 2: the composer must be one row
await viewport(1252, 1128, 'light');
const wide = await js(`(() => {
  const box = document.querySelector('.composer-box');
  const line = document.querySelector('.composer-line');
  const input = document.querySelector('.composer-input');
  const bar = document.querySelector('.composer-bar');
  const send = document.querySelector('.send-btn');
  const mic = document.querySelector('button[aria-label="Start voice input"]');
  if (!box || !line || !input || !bar || !send || !mic) {
    return { missing: [!!box, !!line, !!input, !!bar, !!send, !!mic] };
  }
  const cb = box.getBoundingClientRect();
  const ib = input.getBoundingClientRect();
  const bb = bar.getBoundingClientRect();
  const sb = send.getBoundingClientRect();
  const mb = mic.getBoundingClientRect();
  const mid = (r) => r.top + r.height / 2;
  return {
    missing: null,
    dySend: Math.round(mid(sb) - mid(ib)),
    dyMic: Math.round(mid(mb) - mid(ib)),
    inputRight: Math.round(ib.right),
    barLeft: Math.round(bb.left),
    sendInside: sb.right <= cb.right + 0.5 && sb.bottom <= innerHeight + 0.5,
    micInside: mb.right <= cb.right + 0.5 && mb.bottom <= innerHeight + 0.5,
    boxInView: cb.bottom <= innerHeight + 0.5,
    overlaps: sb.left < ib.right - 0.5 || mb.left < ib.right - 0.5,
  };
})()`);
if (wide.missing) {
  throw new Error(`wide: the composer row is missing a part (${JSON.stringify(wide.missing)})`);
}
if (Math.abs(wide.dySend) > 8 || Math.abs(wide.dyMic) > 8) {
  throw new Error(`wide: SEND or the mic left the input's row (${wide.dySend}px, ${wide.dyMic}px)`);
}
if (!wide.sendInside || !wide.micInside || !wide.boxInView) {
  throw new Error(`wide: a composer control is clipped (${JSON.stringify(wide)})`);
}
if (wide.overlaps) {
  throw new Error(`wide: the Message field runs under the controls (${JSON.stringify(wide)})`);
}
if (wide.barLeft < wide.inputRight - 1) {
  throw new Error(`wide: the input column overlaps the control column (${JSON.stringify(wide)})`);
}
await shot('18b-wide-composer-paper');


// ---- the alternative palette, chosen in the sheet: no reload, one attribute write ----
await viewport(412, 892, 'dark');
await openMore();
await click('button[aria-label="Chat settings"]');
await until(`!!document.querySelector('[data-theme-option="night"]')`, 'theme control');
await shot('21-settings-sheet-paper-control');
await click('[data-theme-option="night"]');
await sleep(250);
const nightTheme = await js(`document.documentElement.getAttribute('data-theme')`);
const nightBg = await js(`getComputedStyle(document.body).backgroundColor`);
if (nightTheme !== 'night') throw new Error(`theme: choosing night rendered "${nightTheme}"`);
if (nightBg !== 'rgb(12, 12, 13)') throw new Error(`theme: the night page is ${nightBg}`);
if ((await js(`window.__themeSentinel`)) !== 'alive') throw new Error('theme: the switch reloaded the page');
await shot('21b-settings-sheet-night');
await click('button[aria-label="Close settings"]');
await sleep(250);
await shot('21c-chat-night');

const offBox = requests.filter((u) => !u.startsWith(origin) && !u.startsWith('data:') && !u.startsWith('about:'));
console.log(`page requests: ${requests.length}, outside ${origin}: ${offBox.length ? offBox.join(' ') : 'none'}`);
console.log(`origin ${origin} (${servesWeb ? 'proxy web/ route' : 'front server'})`);
console.log(`composer box top/bottom/innerHeight with keyboard open: ${composer.join('/')}`);
console.log(`message-actions opacity, no hover -> hovered: ${opacityBefore} -> ${opacityAfter} (this browser matches hover:hover: ${hoverMedia})`);
console.log(`sidebar search "python": ${searchRows} row(s); cleared: ${clearedRows} row(s)`);
console.log(`voice: bridge starts ${voiceStarts}; committed transcript ${JSON.stringify(committed)}`);
for (const f of shots) console.log(f);
ws.close();
children.forEach((c) => c.kill('SIGTERM'));
await sleep(800);
rmSync(sandbox, { recursive: true, force: true, maxRetries: 5 });
process.exit(0);

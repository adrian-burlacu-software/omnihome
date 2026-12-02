#!/usr/bin/env python3
# Image copy of docs/omarchy/tech-demos/qwen/qwen-demo-server.py (original lives there).
"""Serve a chat page for the TensorFold engine and proxy its OpenAI API.

Why a proxy: the engine listens on 127.0.0.1:8080 and a page loaded from it cannot call it
cross-origin without CORS headers. Serving this UI and forwarding /api/chat to the engine keeps
everything same-origin, so Brave on the phone needs nothing special.

stdlib only. Run: python3 qwen-demo-server.py [--port 8081] [--engine http://127.0.0.1:8080]
"""
import argparse
import json
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PAGE = """<!doctype html>
<html lang="en">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="color-scheme" content="light dark">
<title>TensorFold &middot; Local Chat</title>
<style>
  :root {
    color-scheme: light dark;
    --bg: #F6F7FC;
    --surface: #FFFFFF;
    --surface-variant: #EDEFFA;
    --primary: #2336B8;
    --on-primary: #FFFFFF;
    --primary-container: #DFE4FF;
    --on-primary-container: #101A6B;
    --accent: #B02E6E;
    --on-surface: #0B1030;
    --on-surface-variant: #4A5170;
    --outline: #C9CFE8;
    --err-bg: #FDECF2;
    --err-text: #7A103D;
  }
  @media (prefers-color-scheme: dark) {
    :root {
      --bg: #05071F;
      --surface: #10142F;
      --surface-variant: #1B2145;
      --primary: #4C5BF5;
      --on-primary: #FFFFFF;
      --primary-container: #232B7A;
      --on-primary-container: #E8EAF6;
      --accent: #E85D9E;
      --on-surface: #E8EAF6;
      --on-surface-variant: #A9B0D0;
      --outline: #2B3260;
      --err-bg: #2A1226;
      --err-text: #FFD6E5;
    }
  }
  * { box-sizing: border-box; }
  body { margin: 0; font: 16px/1.45 ui-sans-serif, system-ui, sans-serif;
         background: var(--bg); color: var(--on-surface); display: flex; flex-direction: column; min-height: 100vh; }
  header { position: relative; padding: 15px 16px 10px; background: var(--surface); border-bottom: 1px solid var(--outline); }
  header::before { content: ""; position: absolute; top: 0; left: 0; right: 0; height: 3px;
                   background: linear-gradient(90deg, var(--primary), var(--accent)); }
  h1 { margin: 0; font-size: 17px; font-weight: 600; letter-spacing: .2px; color: var(--on-surface); }
  .sub { margin-top: 3px; font-size: 12px; color: var(--on-surface-variant); }
  #log { flex: 1; overflow-y: auto; padding: 14px 16px; display: flex; flex-direction: column; gap: 10px; }
  .msg { max-width: 92%; padding: 10px 12px; border-radius: 14px; white-space: pre-wrap; word-wrap: break-word; }
  .me { align-self: flex-end; background: var(--primary); color: var(--on-primary); border-bottom-right-radius: 4px; }
  .it { align-self: flex-start; background: var(--surface); color: var(--on-surface);
        border: 1px solid var(--outline); border-bottom-left-radius: 4px; }
  .meta { font-size: 11px; color: var(--on-surface-variant); margin-top: 5px; }
  form { display: flex; gap: 8px; padding: 10px 12px calc(10px + env(safe-area-inset-bottom));
         border-top: 1px solid var(--outline); background: var(--surface); position: sticky; bottom: 0; }
  input { flex: 1; padding: 12px 14px; border-radius: 12px; border: 1px solid var(--outline);
          background: var(--surface-variant); color: var(--on-surface); font: inherit; }
  input::placeholder { color: var(--on-surface-variant); opacity: 1; }
  input:focus { outline: 2px solid var(--primary); outline-offset: -1px; }
  button { padding: 0 18px; border-radius: 12px; border: 0; background: var(--primary); color: var(--on-primary);
           font: inherit; font-weight: 650; }
  button[disabled] { background: var(--surface-variant); color: var(--on-surface-variant); }
  .err { background: var(--err-bg); color: var(--err-text); border-color: var(--accent); }
</style>
<header>
  <h1>TensorFold &middot; Vulkan</h1>
  <div class="sub" id="status">checking engine&hellip;</div>
</header>
<div id="log"></div>
<form id="f">
  <input id="q" placeholder="Ask the phone GPU something" autocomplete="off" autocapitalize="sentences">
  <button id="send">Send</button>
</form>
<script>
const log = document.getElementById('log');
const statusEl = document.getElementById('status');
const form = document.getElementById('f');
const input = document.getElementById('q');
const send = document.getElementById('send');

function bubble(text, cls) {
  const d = document.createElement('div');
  d.className = 'msg ' + cls;
  d.textContent = text;
  log.appendChild(d);
  log.scrollTop = log.scrollHeight;
  return d;
}
function meta(el, text) {
  const m = document.createElement('div');
  m.className = 'meta';
  m.textContent = text;
  el.appendChild(m);
}

fetch('/api/status').then(r => r.json()).then(d => {
  statusEl.textContent = d.model ? ('serving ' + d.model) : 'engine up';
}).catch(() => { statusEl.textContent = 'engine not reachable yet'; });

let active = null;

send.addEventListener('click', (e) => {
  if (active) { e.preventDefault(); active.abort(); }
});

form.addEventListener('submit', async (e) => {
  e.preventDefault();
  const text = input.value.trim();
  if (!text || active) return;
  input.value = '';
  bubble(text, 'me');
  const out = bubble('', 'it');
  meta(out, 'waiting for first token\u2026');
  const t0 = performance.now();
  const ctrl = new AbortController();
  active = ctrl;
  send.textContent = 'Stop';
  let first = null, tokens = 0, answer = '';
  try {
    const r = await fetch('/api/chat/stream', {
      method: 'POST',
      headers: {'content-type': 'application/json'},
      body: JSON.stringify({prompt: text}),
      signal: ctrl.signal
    });
    if (!r.ok || !r.body) throw new Error('stream failed: HTTP ' + r.status);
    const reader = r.body.getReader();
    const dec = new TextDecoder();
    let buf = '';
    for (;;) {
      const chunk = await reader.read();
      if (chunk.done) break;
      buf += dec.decode(chunk.value, {stream: true});
      let cut;
      while ((cut = buf.indexOf('\\n\\n')) >= 0) {
        const frame = buf.slice(0, cut);
        buf = buf.slice(cut + 2);
        const line = frame.split('\\n').filter(l => l.startsWith('data: '))[0];
        if (!line) continue;
        const data = line.slice(6).trim();
        if (!data || data === '[DONE]') continue;
        let j = null;
        try { j = JSON.parse(data); } catch (_) { continue; }
        const piece = ((((j.choices || [])[0] || {}).delta) || {}).content || '';
        if (!piece) continue;
        if (first === null) first = performance.now();
        answer += piece;
        tokens += 1;
        out.textContent = answer;
        log.scrollTop = log.scrollHeight;
        if (tokens % 3 === 0) {
          const el = (performance.now() - first) / 1000;
          meta(out, tokens + ' tok \u00b7 ' + (tokens / Math.max(el, 0.001)).toFixed(1) + ' tok/s');
        }
      }
    }
    const secs = ((performance.now() - t0) / 1000).toFixed(1);
    const ttft = first === null ? '\u2014' : ((first - t0) / 1000).toFixed(1);
    const decode = first === null ? 0 : (performance.now() - first) / 1000;
    meta(out, tokens + ' tok \u00b7 first token ' + ttft + ' s \u00b7 ' +
         (tokens / Math.max(decode, 0.001)).toFixed(1) + ' tok/s \u00b7 ' + secs + ' s total');
    if (!answer) out.textContent = '(empty answer)';
  } catch (err) {
    if (err && err.name === 'AbortError') {
      meta(out, 'stopped' + (answer ? ' after ' + tokens + ' tok' : ''));
    } else {
      out.classList.add('err');
      out.textContent = 'request failed: ' + err;
      meta(out, '');
    }
  } finally {
    active = null;
    send.textContent = 'Send';
    input.focus();
  }
});
</script>
"""


class Handler(BaseHTTPRequestHandler):
    engine = "http://127.0.0.1:8080"

    def log_message(self, fmt, *args):  # keep the guest log readable
        print("demo: " + (fmt % args), flush=True)

    def _json(self, code, payload):
        body = json.dumps(payload).encode()
        self.send_response(code)
        self.send_header("content-type", "application/json")
        self.send_header("content-length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _stream_engine(self, payload):
        data = json.dumps(payload).encode()
        req = urllib.request.Request(
            self.engine + "/v1/chat/completions", data=data,
            headers={"content-type": "application/json",
                     "accept": "text/event-stream"})
        try:
            upstream = urllib.request.urlopen(req, timeout=600)
        except urllib.error.HTTPError as error:
            self._json(502, {"error": "engine HTTP %s" % error.code,
                             "detail": error.read()[:400].decode(errors="replace")})
            return
        except Exception as error:
            self._json(502, {"error": str(error)})
            return
        self.send_response(200)
        self.send_header("content-type", "text/event-stream; charset=utf-8")
        self.send_header("cache-control", "no-cache")
        self.send_header("x-accel-buffering", "no")
        self.send_header("connection", "close")
        self.end_headers()
        tokens = 0
        try:
            with upstream as response:
                for raw in response:
                    line = raw.decode("utf-8", "replace").rstrip("\r\n")
                    if not line:
                        continue
                    if line.startswith("data: ") and "[DONE]" not in line:
                        tokens += 1
                    self.wfile.write((line + "\n\n").encode())
                    self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError):
            print("demo: client disconnected mid-stream after %d chunks" % tokens, flush=True)
            return
        print("demo: stream finished, %d chunks" % tokens, flush=True)

    def _engine(self, path, payload=None, timeout=600):
        data = json.dumps(payload).encode() if payload is not None else None
        req = urllib.request.Request(self.engine + path, data=data,
                                     headers={"content-type": "application/json"})
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.loads(r.read())

    def do_GET(self):
        if self.path in ("/", "/index.html"):
            body = PAGE.encode()
            self.send_response(200)
            self.send_header("content-type", "text/html; charset=utf-8")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif self.path == "/api/status":
            try:
                models = self._engine("/v1/models", timeout=10)
                ids = [m.get("id") for m in models.get("data", [])]
                self._json(200, {"model": ids[0] if ids else None})
            except Exception as error:
                self._json(503, {"error": str(error)})
        else:
            self._json(404, {"error": "not found"})

    def do_POST(self):
        if self.path not in ("/api/chat", "/api/chat/stream"):
            self._json(404, {"error": "not found"})
            return
        try:
            length = int(self.headers.get("content-length") or 0)
            body = json.loads(self.rfile.read(length) or b"{}")
            prompt = (body.get("prompt") or "").strip()
            if not prompt:
                self._json(400, {"error": "empty prompt"})
                return
            payload = {
                "model": body.get("model") or "qwen3.5-9b",
                "messages": [{"role": "user", "content": prompt}],
                "max_tokens": int(body.get("max_tokens") or 256),
                "temperature": 0,
            }
            if self.path == "/api/chat/stream":
                payload["stream"] = True
                self._stream_engine(payload)
                return
            reply = self._engine("/v1/chat/completions", payload)
            choice = (reply.get("choices") or [{}])[0]
            answer = (choice.get("message") or {}).get("content", "")
            usage = reply.get("usage") or {}
            self._json(200, {
                "answer": answer,
                "completion_tokens": usage.get("completion_tokens"),
                "tokens_per_sec": reply.get("tokens_per_sec") or usage.get("tok_per_sec"),
            })
        except urllib.error.HTTPError as error:
            self._json(502, {"error": "engine HTTP %s" % error.code, "detail": error.read()[:400].decode(errors="replace")})
        except Exception as error:
            self._json(502, {"error": str(error)})


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8081)
    ap.add_argument("--engine", default="http://127.0.0.1:8080")
    args = ap.parse_args()
    Handler.engine = args.engine.rstrip("/")
    srv = ThreadingHTTPServer(("0.0.0.0", args.port), Handler)
    print("demo: serving on http://0.0.0.0:%d (engine %s)" % (args.port, Handler.engine), flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()

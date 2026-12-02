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
<title>Qwen3.5-9B on the phone GPU</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  body { margin: 0; font: 16px/1.45 ui-sans-serif, system-ui, sans-serif;
         background: #14100f; color: #efe6e2; display: flex; flex-direction: column; min-height: 100vh; }
  header { padding: 14px 16px 10px; border-bottom: 1px solid #2c2422; }
  h1 { margin: 0; font-size: 17px; font-weight: 600; letter-spacing: .2px; }
  .sub { margin-top: 3px; font-size: 12px; color: #a89791; }
  #log { flex: 1; overflow-y: auto; padding: 14px 16px; display: flex; flex-direction: column; gap: 10px; }
  .msg { max-width: 92%; padding: 10px 12px; border-radius: 14px; white-space: pre-wrap; word-wrap: break-word; }
  .me { align-self: flex-end; background: #2f6f5e; color: #f2fffa; border-bottom-right-radius: 4px; }
  .it { align-self: flex-start; background: #241d1b; border: 1px solid #352b28; border-bottom-left-radius: 4px; }
  .meta { font-size: 11px; color: #8d7d77; margin-top: 5px; }
  form { display: flex; gap: 8px; padding: 10px 12px calc(10px + env(safe-area-inset-bottom));
         border-top: 1px solid #2c2422; background: #181312; position: sticky; bottom: 0; }
  input { flex: 1; padding: 12px 14px; border-radius: 12px; border: 1px solid #3a2f2c;
          background: #1f1917; color: inherit; font: inherit; }
  button { padding: 0 18px; border-radius: 12px; border: 0; background: #e0703f; color: #1b0f0a;
           font: inherit; font-weight: 650; }
  button[disabled] { opacity: .55; }
  .err { color: #ff9f86; }
</style>
<header>
  <h1>Qwen3.5-9B &middot; TensorFold &middot; Vulkan</h1>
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

form.addEventListener('submit', async (e) => {
  e.preventDefault();
  const text = input.value.trim();
  if (!text || send.disabled) return;
  input.value = '';
  bubble(text, 'me');
  send.disabled = true;
  const out = bubble('', 'it');
  meta(out, 'thinking\u2026');
  const t0 = performance.now();
  try {
    const r = await fetch('/api/chat', {
      method: 'POST',
      headers: {'content-type': 'application/json'},
      body: JSON.stringify({prompt: text})
    });
    const d = await r.json();
    out.textContent = d.answer || '(empty answer)';
    const secs = ((performance.now() - t0) / 1000).toFixed(1);
    const tps = d.completion_tokens ? (d.completion_tokens / (d.completion_ms / 1000)).toFixed(1) : '?';
    meta(out, d.tokens_per_sec ? (d.tokens_per_sec + ' tok/s decode \u00b7 ' + secs + ' s total')
                               : (secs + ' s total'));
  } catch (err) {
    out.textContent = 'request failed: ' + err;
    out.classList.add('err');
    meta(out, '');
  } finally {
    send.disabled = false;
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
        if self.path != "/api/chat":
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

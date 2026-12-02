#!/usr/bin/env python3
# Image copy of docs/omarchy/tech-demos/qwen/qwen-demo-server.py (original lives there).
"""Serve a local chat client for the TensorFold engine and proxy its OpenAI API.

Why a proxy: the engine listens on 127.0.0.1:8080 and a page loaded from it cannot call it
cross-origin without CORS headers. Serving this UI and forwarding chat requests keeps everything
same-origin, so Brave and Android WebView need nothing special.

Single-user local app on loopback only. Conversations are stored as atomic JSON files under
$HOME/.local/share/tensorfold/chats/.

stdlib only. Run: python3 qwen-demo-server.py [--host 127.0.0.1] [--port 8081] [--engine http://127.0.0.1:8080]
"""
import argparse
import datetime
import json
import os
import re
import socket
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DEFAULT_SYSTEM = ""
DEFAULT_TEMPERATURE = 0.0
DEFAULT_MAX_TOKENS = 256
DEFAULT_SEED = None
DEFAULT_MODEL = "qwen3.5-9b"
MAX_REQUEST_BYTES = 2 * 1024 * 1024
CHAT_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
TOOL_STATUSES = ("ok", "error", "denied", "stopped")


def now_iso():
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"


def get_home_dir():
    return os.environ.get("HOME") or os.path.expanduser("~")


def get_chats_dir():
    return os.path.join(get_home_dir(), ".local", "share", "tensorfold", "chats")


def derive_title(text):
    cleaned = re.sub(r"\s+", " ", str(text or "")).strip()
    if not cleaned:
        return "New chat"
    if len(cleaned) > 48:
        return cleaned[:47].rstrip() + "\u2026"
    return cleaned


def parse_temperature(val, default=DEFAULT_TEMPERATURE):
    if val is None or val == "":
        return float(default)
    if isinstance(val, bool):
        raise ValueError("temperature must be a number")
    num = float(val)
    if num != num or num in (float("inf"), float("-inf")):
        raise ValueError("temperature must be finite")
    if num < 0.0:
        return 0.0
    if num > 2.0:
        return 2.0
    return round(num, 4)


def parse_max_tokens(val, default=DEFAULT_MAX_TOKENS):
    if val is None or val == "":
        return int(default)
    if isinstance(val, bool):
        raise ValueError("max_tokens must be an integer")
    num = int(val)
    if num < 1:
        return 1
    if num > 4096:
        return 4096
    return num


def parse_seed(val):
    if val is None or val == "":
        return None
    if isinstance(val, bool):
        raise ValueError("seed must be an integer")
    return int(val)


def find_models_json(override=None):
    here = os.path.dirname(os.path.abspath(__file__))
    candidates = [
        override,
        os.environ.get("TENSORFOLD_MODELS_JSON"),
        os.path.join(here, "models.json"),
        "/etc/phoshdroid/ai/models.json",
        os.path.normpath(os.path.join(here, "..", "..", "..", "..", "rootfs", "overlay", "etc", "phoshdroid", "ai", "models.json")),
    ]
    for path in candidates:
        if path and os.path.isfile(path):
            return path
    return None


def read_configured_model_path():
    cfg = os.path.join(get_home_dir(), ".config", "omdroid", "ai-model")
    if not os.path.isfile(cfg):
        return None
    try:
        with open(cfg, "r", encoding="utf-8") as fh:
            line = fh.readline().strip()
        return line or None
    except OSError:
        return None


def load_catalogue(override=None):
    path = find_models_json(override)
    if not path:
        return []
    try:
        with open(path, "r", encoding="utf-8") as fh:
            data = json.load(fh)
    except Exception:
        return []
    raw_models = data.get("models") if isinstance(data, dict) else None
    if not isinstance(raw_models, list):
        return []
    models_root = os.path.join(get_home_dir(), "models")
    out = []
    for entry in raw_models:
        if not isinstance(entry, dict):
            continue
        mid = str(entry.get("id") or "").strip()
        mpath = str(entry.get("path") or "").strip()
        if not mid or not mpath:
            continue
        safe_path = ("/" not in mpath) and ("\\" not in mpath) and (mpath not in (".", ".."))
        installed = bool(safe_path and os.path.isdir(os.path.join(models_root, mpath)))
        out.append({
            "id": mid,
            "name": str(entry.get("name") or mid),
            "arch": str(entry.get("arch") or ""),
            "weights_gib": entry.get("weights_gib"),
            "path": mpath,
            "status": str(entry.get("status") or ""),
            "licence": str(entry.get("licence") or ""),
            "installed": installed,
        })
    return out


class ChatStore:
    """Thread-safe atomic JSON chat store under $HOME/.local/share/tensorfold/chats/."""

    def __init__(self, base_dir=None):
        self._base_dir = base_dir
        self._lock = threading.RLock()

    @property
    def root(self):
        return self._base_dir if self._base_dir is not None else get_chats_dir()

    def _path_for(self, chat_id):
        if not isinstance(chat_id, str) or not CHAT_ID_RE.match(chat_id):
            raise ValueError("invalid chat id")
        return os.path.join(self.root, chat_id + ".json")

    def _atomic_write(self, path, data):
        directory = os.path.dirname(path)
        os.makedirs(directory, exist_ok=True)
        fd, tmp_path = tempfile.mkstemp(prefix=".tmp-", suffix=".json", dir=directory)
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as fh:
                json.dump(data, fh, ensure_ascii=False, indent=2)
                fh.write("\n")
                fh.flush()
                os.fsync(fh.fileno())
            os.replace(tmp_path, path)
        except Exception:
            try:
                os.unlink(tmp_path)
            except OSError:
                pass
            raise

    def _normalize_message(self, item, fallback_ts):
        if not isinstance(item, dict):
            return None
        mtype = str(item.get("type") or item.get("role") or "")
        if mtype not in ("user", "assistant", "tool"):
            return None
        ts = str(item.get("ts") or fallback_ts)
        if mtype == "tool":
            status = str(item.get("status") or "ok")
            if status not in TOOL_STATUSES:
                status = "error"
            msg = {
                "type": "tool",
                "role": "tool",
                "command": str(item.get("command") if item.get("command") is not None else ""),
                "output": str(item.get("output") if item.get("output") is not None else ""),
                "status": status,
                "ts": ts,
            }
            if isinstance(item.get("exit_code"), int) and not isinstance(item.get("exit_code"), bool):
                msg["exit_code"] = item["exit_code"]
            return msg
        msg = {
            "type": mtype,
            "role": mtype,
            "content": str(item.get("content") if item.get("content") is not None else ""),
            "ts": ts,
        }
        if mtype == "assistant":
            msg["truncated"] = bool(item.get("truncated", False))
            if isinstance(item.get("stats"), dict):
                msg["stats"] = item["stats"]
        return msg

    def _normalize(self, raw, chat_id):
        ts = now_iso()
        messages = []
        raw_msgs = raw.get("messages")
        if isinstance(raw_msgs, list):
            for item in raw_msgs:
                norm = self._normalize_message(item, ts)
                if norm is not None:
                    messages.append(norm)
        return {
            "id": str(raw.get("id") or chat_id),
            "title": str(raw.get("title") or "New chat"),
            "created": str(raw.get("created") or ts),
            "updated": str(raw.get("updated") or raw.get("created") or ts),
            "system": str(raw.get("system") if raw.get("system") is not None else DEFAULT_SYSTEM),
            "temperature": parse_temperature(raw.get("temperature", DEFAULT_TEMPERATURE)),
            "max_tokens": parse_max_tokens(raw.get("max_tokens", DEFAULT_MAX_TOKENS)),
            "seed": parse_seed(raw.get("seed", DEFAULT_SEED)),
            "model": str(raw.get("model") or ""),
            "messages": messages,
        }

    def list_chats(self):
        with self._lock:
            directory = self.root
            if not os.path.isdir(directory):
                return []
            items = []
            for name in os.listdir(directory):
                if not name.endswith(".json") or name.startswith("."):
                    continue
                cid = name[:-5]
                if not CHAT_ID_RE.match(cid):
                    continue
                path = os.path.join(directory, name)
                try:
                    with open(path, "r", encoding="utf-8") as fh:
                        raw = json.load(fh)
                    if not isinstance(raw, dict):
                        continue
                    chat = self._normalize(raw, cid)
                    items.append({
                        "id": chat["id"],
                        "title": chat["title"],
                        "updated": chat["updated"],
                        "message_count": len(chat["messages"]),
                    })
                except Exception:
                    continue
            items.sort(key=lambda c: c["updated"], reverse=True)
            return items

    def create(self, title=None, system=None, temperature=None, max_tokens=None, seed=None, model=None):
        with self._lock:
            cid = uuid.uuid4().hex[:16]
            ts = now_iso()
            clean_title = str(title or "").strip()[:120] or "New chat"
            chat = {
                "id": cid,
                "title": clean_title,
                "created": ts,
                "updated": ts,
                "system": str(system) if system is not None else DEFAULT_SYSTEM,
                "temperature": parse_temperature(temperature) if temperature is not None else DEFAULT_TEMPERATURE,
                "max_tokens": parse_max_tokens(max_tokens) if max_tokens is not None else DEFAULT_MAX_TOKENS,
                "seed": parse_seed(seed),
                "model": str(model).strip() if model else "",
                "messages": [],
            }
            self._atomic_write(self._path_for(cid), chat)
            return chat

    def get(self, chat_id):
        with self._lock:
            path = self._path_for(chat_id)
            if not os.path.isfile(path):
                return None
            with open(path, "r", encoding="utf-8") as fh:
                raw = json.load(fh)
            if not isinstance(raw, dict):
                return None
            return self._normalize(raw, chat_id)

    def update(self, chat_id, fields):
        with self._lock:
            chat = self.get(chat_id)
            if chat is None:
                return None
            if "title" in fields and fields["title"] is not None:
                title = str(fields["title"]).strip()
                chat["title"] = title[:120] if title else "New chat"
            if "system" in fields and fields["system"] is not None:
                chat["system"] = str(fields["system"])
            if "temperature" in fields and fields["temperature"] is not None:
                chat["temperature"] = parse_temperature(fields["temperature"])
            if "max_tokens" in fields and fields["max_tokens"] is not None:
                chat["max_tokens"] = parse_max_tokens(fields["max_tokens"])
            if "seed" in fields:
                chat["seed"] = parse_seed(fields["seed"])
            if "model" in fields and fields["model"] is not None:
                chat["model"] = str(fields["model"]).strip()
            if "truncate_to" in fields and fields["truncate_to"] is not None:
                if isinstance(fields["truncate_to"], bool):
                    raise ValueError("truncate_to must be an integer")
                idx = int(fields["truncate_to"])
                if idx < 0 or idx > len(chat["messages"]):
                    raise ValueError("truncate_to out of range")
                chat["messages"] = chat["messages"][:idx]
            chat["updated"] = now_iso()
            self._atomic_write(self._path_for(chat_id), chat)
            return chat

    def append_message(
        self,
        chat_id,
        role,
        content="",
        truncated=False,
        stats=None,
        auto_title=False,
        command=None,
        output=None,
        status=None,
        exit_code=None,
    ):
        with self._lock:
            chat = self.get(chat_id)
            if chat is None:
                return None
            if role not in ("user", "assistant", "tool"):
                raise ValueError("invalid message type")
            if role == "tool":
                st = str(status if status is not None else "ok")
                if st not in TOOL_STATUSES:
                    raise ValueError("invalid tool status")
                msg = {
                    "type": "tool",
                    "role": "tool",
                    "command": str(command if command is not None else ""),
                    "output": str(output if output is not None else ""),
                    "status": st,
                    "ts": now_iso(),
                }
                if exit_code is not None:
                    if isinstance(exit_code, bool):
                        raise ValueError("exit_code must be an integer")
                    msg["exit_code"] = int(exit_code)
            else:
                msg = {
                    "type": role,
                    "role": role,
                    "content": str(content),
                    "ts": now_iso(),
                }
                if role == "assistant":
                    msg["truncated"] = bool(truncated)
                    if stats is not None:
                        msg["stats"] = stats
            chat["messages"].append(msg)
            if auto_title and role == "user" and chat["title"] in ("", "New chat"):
                chat["title"] = derive_title(content)
            chat["updated"] = now_iso()
            self._atomic_write(self._path_for(chat_id), chat)
            return chat

    def prepare_turn(
        self,
        chat_id=None,
        prompt=None,
        system=None,
        temperature=None,
        max_tokens=None,
        seed=None,
        seed_set=False,
        model=None,
        regenerate=False,
        edit_index=None,
    ):
        with self._lock:
            if chat_id:
                chat = self.get(chat_id)
                if chat is None:
                    return None
            else:
                if regenerate:
                    raise ValueError("chat_id required for regenerate")
                chat = self.create()

            if system is not None:
                chat["system"] = str(system)
            if temperature is not None:
                chat["temperature"] = parse_temperature(temperature)
            if max_tokens is not None:
                chat["max_tokens"] = parse_max_tokens(max_tokens)
            if seed_set:
                chat["seed"] = parse_seed(seed)
            if model is not None and str(model).strip():
                chat["model"] = str(model).strip()

            if regenerate:
                if chat["messages"] and (chat["messages"][-1].get("type") or chat["messages"][-1].get("role")) == "assistant":
                    chat["messages"].pop()
                if not chat["messages"] or (chat["messages"][-1].get("type") or chat["messages"][-1].get("role")) != "user":
                    raise ValueError("no user message to regenerate")
            else:
                text = str(prompt or "").strip()
                if not text:
                    raise ValueError("empty prompt")
                if edit_index is not None:
                    if isinstance(edit_index, bool):
                        raise ValueError("edit_index must be an integer")
                    idx = int(edit_index)
                    if idx < 0 or idx > len(chat["messages"]):
                        raise ValueError("edit_index out of range")
                    chat["messages"] = chat["messages"][:idx]
                chat["messages"].append({
                    "type": "user",
                    "role": "user",
                    "content": text,
                    "ts": now_iso(),
                })
                if chat["title"] in ("", "New chat"):
                    chat["title"] = derive_title(text)

            chat["updated"] = now_iso()
            self._atomic_write(self._path_for(chat["id"]), chat)
            return chat

    def delete(self, chat_id):
        with self._lock:
            path = self._path_for(chat_id)
            if not os.path.isfile(path):
                return False
            os.unlink(path)
            return True


PAGE = r"""<!doctype html>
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
    --code-bg: #E6E9F7;
    --scrim: rgba(5, 7, 31, 0.45);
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
      --code-bg: #0A0D24;
      --scrim: rgba(0, 0, 0, 0.62);
    }
  }
  * { box-sizing: border-box; }
  html, body { height: 100%; margin: 0; }
  body {
    font: 15px/1.5 ui-sans-serif, system-ui, -apple-system, sans-serif;
    background: var(--bg);
    color: var(--on-surface);
    display: flex;
    height: 100vh;
    height: 100dvh;
    overflow: hidden;
  }

  /* Sidebar */
  #scrim {
    display: none;
    position: fixed;
    inset: 0;
    background: var(--scrim);
    z-index: 20;
  }
  #scrim.open { display: block; }
  aside#sidebar {
    width: 272px;
    flex: 0 0 272px;
    background: var(--surface);
    border-right: 1px solid var(--outline);
    display: flex;
    flex-direction: column;
    min-height: 0;
    z-index: 30;
    transition: margin-left 0.18s ease, transform 0.18s ease;
  }
  aside#sidebar.collapsed { margin-left: -272px; }
  .sb-head {
    padding: 12px;
    border-bottom: 1px solid var(--outline);
    display: flex;
    gap: 8px;
    align-items: center;
  }
  .sb-head .new-btn {
    flex: 1;
    padding: 9px 12px;
    border-radius: 10px;
    border: 0;
    background: var(--primary);
    color: var(--on-primary);
    font: inherit;
    font-weight: 600;
    cursor: pointer;
    text-align: left;
  }
  .sb-head .new-btn:hover { filter: brightness(1.06); }
  .sb-close {
    display: none;
    padding: 8px 10px;
    border-radius: 10px;
    border: 1px solid var(--outline);
    background: var(--surface-variant);
    color: var(--on-surface);
    font: inherit;
    cursor: pointer;
  }
  #chat-list {
    flex: 1;
    overflow-y: auto;
    padding: 8px;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .chat-empty-list {
    padding: 18px 10px;
    font-size: 13px;
    color: var(--on-surface-variant);
    text-align: center;
  }
  .chat-item {
    border-radius: 10px;
    padding: 8px 10px;
    border: 1px solid transparent;
    cursor: pointer;
    display: flex;
    flex-direction: column;
    gap: 4px;
    background: transparent;
    color: var(--on-surface);
  }
  .chat-item:hover { background: var(--surface-variant); }
  .chat-item.active {
    background: var(--primary-container);
    color: var(--on-primary-container);
    border-color: var(--primary);
  }
  .chat-row {
    display: flex;
    align-items: center;
    gap: 6px;
    min-width: 0;
  }
  .chat-title {
    flex: 1;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    font-size: 14px;
    font-weight: 500;
  }
  .chat-time {
    font-size: 11px;
    color: var(--on-surface-variant);
  }
  .chat-item.active .chat-time { color: var(--on-primary-container); opacity: 0.8; }
  .chat-tools {
    display: flex;
    gap: 4px;
    flex-shrink: 0;
  }
  .icon-btn {
    padding: 3px 6px;
    border-radius: 6px;
    border: 1px solid var(--outline);
    background: var(--surface);
    color: var(--on-surface-variant);
    font-size: 12px;
    line-height: 1.2;
    cursor: pointer;
  }
  .icon-btn:hover { color: var(--on-surface); border-color: var(--primary); }
  .icon-btn.danger:hover { color: var(--err-text); background: var(--err-bg); border-color: var(--accent); }
  .inline-edit-row, .confirm-row {
    display: flex;
    gap: 4px;
    align-items: center;
    margin-top: 2px;
  }
  .inline-edit-row input {
    flex: 1;
    min-width: 0;
    padding: 5px 8px;
    border-radius: 7px;
    border: 1px solid var(--primary);
    background: var(--surface);
    color: var(--on-surface);
    font: inherit;
    font-size: 13px;
  }
  .confirm-row span { font-size: 12px; color: var(--err-text); font-weight: 600; flex: 1; }
  .sb-foot {
    padding: 10px 12px;
    border-top: 1px solid var(--outline);
    font-size: 11px;
    color: var(--on-surface-variant);
  }

  /* Main column */
  main {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    height: 100%;
    overflow: hidden;
  }
  header {
    position: relative;
    padding: 11px 12px 9px;
    background: var(--surface);
    border-bottom: 1px solid var(--outline);
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
  }
  header::before {
    content: "";
    position: absolute;
    top: 0;
    left: 0;
    right: 0;
    height: 3px;
    background: linear-gradient(90deg, var(--primary), var(--accent));
  }
  .hdr-left {
    display: flex;
    align-items: center;
    gap: 8px;
    min-width: 0;
    flex: 1 1 180px;
  }
  .hdr-titles { min-width: 0; }
  h1 {
    margin: 0;
    font-size: 16px;
    font-weight: 650;
    letter-spacing: 0.2px;
    color: var(--on-surface);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .sub {
    margin-top: 1px;
    font-size: 11.5px;
    color: var(--on-surface-variant);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .hdr-controls {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
  }
  .tool-btn {
    padding: 6px 10px;
    border-radius: 9px;
    border: 1px solid var(--outline);
    background: var(--surface-variant);
    color: var(--on-surface);
    font: inherit;
    font-size: 13px;
    font-weight: 500;
    cursor: pointer;
    white-space: nowrap;
  }
  .tool-btn:hover { border-color: var(--primary); }
  .tool-btn.active {
    background: var(--primary-container);
    color: var(--on-primary-container);
    border-color: var(--primary);
  }
  select#model-select {
    max-width: 220px;
    padding: 6px 8px;
    border-radius: 9px;
    border: 1px solid var(--outline);
    background: var(--surface-variant);
    color: var(--on-surface);
    font: inherit;
    font-size: 13px;
  }
  .export-wrap { position: relative; }
  .export-menu {
    display: none;
    position: absolute;
    right: 0;
    top: calc(100% + 4px);
    min-width: 168px;
    background: var(--surface);
    border: 1px solid var(--outline);
    border-radius: 10px;
    box-shadow: 0 8px 24px rgba(0, 0, 0, 0.2);
    padding: 4px;
    z-index: 40;
  }
  .export-menu.open { display: flex; flex-direction: column; gap: 2px; }
  .export-menu button {
    width: 100%;
    text-align: left;
    padding: 8px 10px;
    border: 0;
    border-radius: 7px;
    background: transparent;
    color: var(--on-surface);
    font: inherit;
    font-size: 13px;
    cursor: pointer;
  }
  .export-menu button:hover { background: var(--surface-variant); }

  /* Parameters panel */
  #settings-panel {
    display: none;
    background: var(--surface);
    border-bottom: 1px solid var(--outline);
    padding: 12px 14px;
    flex-direction: column;
    gap: 10px;
    max-height: 50vh;
    overflow-y: auto;
  }
  #settings-panel.open { display: flex; }
  .param-field { display: flex; flex-direction: column; gap: 4px; }
  .param-field label {
    font-size: 12px;
    font-weight: 600;
    color: var(--on-surface-variant);
    display: flex;
    justify-content: space-between;
    align-items: center;
  }
  .param-field textarea, .param-field input[type="number"] {
    padding: 8px 10px;
    border-radius: 9px;
    border: 1px solid var(--outline);
    background: var(--surface-variant);
    color: var(--on-surface);
    font: inherit;
    font-size: 13.5px;
  }
  .param-field textarea { resize: vertical; min-height: 58px; }
  .param-grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
    gap: 10px;
    align-items: end;
  }
  .range-row { display: flex; gap: 8px; align-items: center; }
  .range-row input[type="range"] { flex: 1; accent-color: var(--primary); }
  .range-row input[type="number"] { width: 68px; }
  .param-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
  }
  .param-note { font-size: 11.5px; color: var(--on-surface-variant); }

  /* Chat log */
  #log {
    flex: 1;
    overflow-y: auto;
    padding: 16px;
    display: flex;
    flex-direction: column;
    gap: 14px;
  }
  .empty-state {
    margin: auto;
    max-width: 460px;
    text-align: center;
    padding: 24px 18px;
    border-radius: 16px;
    background: var(--surface);
    border: 1px solid var(--outline);
  }
  .empty-state h2 { margin: 0 0 6px; font-size: 18px; color: var(--on-surface); }
  .empty-state p { margin: 4px 0; font-size: 13.5px; color: var(--on-surface-variant); }

  .msg-wrap {
    display: flex;
    flex-direction: column;
    max-width: min(92%, 780px);
    gap: 4px;
  }
  .msg-wrap.me { align-self: flex-end; align-items: flex-end; }
  .msg-wrap.it, .msg-wrap.tool { align-self: flex-start; align-items: flex-start; width: min(94%, 780px); }
  .msg {
    padding: 10px 14px;
    border-radius: 14px;
    word-wrap: break-word;
    overflow-wrap: anywhere;
    max-width: 100%;
  }
  .msg.me {
    background: var(--primary);
    color: var(--on-primary);
    border-bottom-right-radius: 4px;
    white-space: pre-wrap;
  }
  .msg.it {
    background: var(--surface);
    color: var(--on-surface);
    border: 1px solid var(--outline);
    border-bottom-left-radius: 4px;
    width: 100%;
  }
  .msg.tool {
    background: var(--code-bg);
    color: var(--on-surface);
    border: 1px solid var(--outline);
    border-radius: 12px;
    width: 100%;
    padding: 0;
    overflow: hidden;
  }
  .tool-head {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 7px 10px;
    background: var(--surface-variant);
    border-bottom: 1px solid var(--outline);
    font-size: 12px;
  }
  .tool-cmd {
    flex: 1;
    min-width: 0;
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    overflow-x: auto;
    white-space: nowrap;
  }
  .tool-status {
    padding: 1px 7px;
    border-radius: 99px;
    font-size: 10.5px;
    font-weight: 650;
    text-transform: uppercase;
    flex-shrink: 0;
  }
  .tool-status.st-ok { background: var(--primary-container); color: var(--on-primary-container); }
  .tool-status.st-error, .tool-status.st-denied { background: var(--err-bg); color: var(--err-text); }
  .tool-status.st-stopped { background: var(--surface); color: var(--on-surface-variant); border: 1px solid var(--outline); }
  .tool-out {
    margin: 0;
    padding: 9px 12px;
    overflow-x: auto;
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 12.5px;
    line-height: 1.45;
    white-space: pre-wrap;
  }
  .msg.err {
    background: var(--err-bg);
    color: var(--err-text);
    border-color: var(--accent);
  }
  .msg-actions {
    display: flex;
    gap: 6px;
    align-items: center;
    flex-wrap: wrap;
    padding: 0 2px;
  }
  .act-btn {
    padding: 3px 8px;
    border-radius: 7px;
    border: 1px solid var(--outline);
    background: var(--surface);
    color: var(--on-surface-variant);
    font: inherit;
    font-size: 11.5px;
    cursor: pointer;
  }
  .act-btn:hover { color: var(--on-surface); border-color: var(--primary); }
  .act-btn[disabled] { opacity: 0.45; cursor: default; }
  .meta {
    font-size: 11px;
    color: var(--on-surface-variant);
    margin-top: 6px;
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
  }
  .badge-trunc {
    display: inline-block;
    padding: 1px 6px;
    border-radius: 99px;
    background: var(--err-bg);
    color: var(--err-text);
    border: 1px solid var(--accent);
    font-size: 10.5px;
    font-weight: 600;
  }

  /* Inline user message editor */
  .edit-box {
    width: min(88vw, 640px);
    display: flex;
    flex-direction: column;
    gap: 6px;
    background: var(--surface);
    border: 1px solid var(--primary);
    border-radius: 12px;
    padding: 10px;
  }
  .edit-box textarea {
    width: 100%;
    min-height: 70px;
    padding: 8px 10px;
    border-radius: 8px;
    border: 1px solid var(--outline);
    background: var(--surface-variant);
    color: var(--on-surface);
    font: inherit;
    resize: vertical;
  }
  .edit-box .edit-btns { display: flex; gap: 6px; justify-content: flex-end; }
  .btn-primary {
    padding: 6px 12px;
    border-radius: 8px;
    border: 0;
    background: var(--primary);
    color: var(--on-primary);
    font: inherit;
    font-size: 13px;
    font-weight: 600;
    cursor: pointer;
  }

  /* Markdown typography inside assistant bubble */
  .md-body > :first-child { margin-top: 0; }
  .md-body > :last-child { margin-bottom: 0; }
  .md-body p { margin: 0.45em 0; }
  .md-body h1, .md-body h2, .md-body h3, .md-body h4, .md-body h5, .md-body h6 {
    margin: 0.7em 0 0.35em;
    line-height: 1.3;
    font-weight: 650;
  }
  .md-body h1 { font-size: 1.3em; }
  .md-body h2 { font-size: 1.18em; }
  .md-body h3 { font-size: 1.08em; }
  .md-body h4, .md-body h5, .md-body h6 { font-size: 1em; }
  .md-body ul, .md-body ol { margin: 0.4em 0; padding-left: 1.45em; }
  .md-body li { margin: 0.2em 0; }
  .md-body blockquote {
    margin: 0.5em 0;
    padding: 4px 10px;
    border-left: 3px solid var(--primary);
    background: var(--surface-variant);
    border-radius: 0 8px 8px 0;
    color: var(--on-surface-variant);
  }
  .md-body hr {
    border: 0;
    border-top: 1px solid var(--outline);
    margin: 0.8em 0;
  }
  .md-body a { color: var(--primary); text-decoration: underline; }
  .md-body code {
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 0.9em;
    background: var(--code-bg);
    padding: 1px 5px;
    border-radius: 5px;
  }
  .code-block {
    margin: 0.6em 0;
    border: 1px solid var(--outline);
    border-radius: 10px;
    overflow: hidden;
    background: var(--code-bg);
  }
  .code-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 5px 10px;
    background: var(--surface-variant);
    border-bottom: 1px solid var(--outline);
    font-size: 11.5px;
    color: var(--on-surface-variant);
  }
  .code-lang { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }
  .code-copy {
    padding: 2px 8px;
    border-radius: 6px;
    border: 1px solid var(--outline);
    background: var(--surface);
    color: var(--on-surface);
    font: inherit;
    font-size: 11px;
    cursor: pointer;
  }
  .code-copy:hover { border-color: var(--primary); }
  .code-block pre {
    margin: 0;
    padding: 10px 12px;
    overflow-x: auto;
  }
  .code-block pre code {
    background: transparent;
    padding: 0;
    border-radius: 0;
    font-size: 13px;
    line-height: 1.45;
    white-space: pre;
  }

  /* Composer */
  form#f {
    display: flex;
    gap: 8px;
    align-items: flex-end;
    padding: 10px 12px calc(10px + env(safe-area-inset-bottom));
    border-top: 1px solid var(--outline);
    background: var(--surface);
  }
  textarea#q {
    flex: 1;
    min-height: 44px;
    max-height: 160px;
    padding: 10px 13px;
    border-radius: 12px;
    border: 1px solid var(--outline);
    background: var(--surface-variant);
    color: var(--on-surface);
    font: inherit;
    line-height: 1.4;
    resize: none;
    overflow-y: auto;
  }
  textarea#q::placeholder { color: var(--on-surface-variant); opacity: 1; }
  textarea#q:focus { outline: 2px solid var(--primary); outline-offset: -1px; }
  button#send {
    min-height: 44px;
    padding: 0 18px;
    border-radius: 12px;
    border: 0;
    background: var(--primary);
    color: var(--on-primary);
    font: inherit;
    font-weight: 650;
    cursor: pointer;
    flex-shrink: 0;
  }
  button#send.stopping { background: var(--accent); }
  button#send[disabled] { background: var(--surface-variant); color: var(--on-surface-variant); cursor: default; }

  @media (max-width: 767px) {
    aside#sidebar {
      position: fixed;
      top: 0;
      bottom: 0;
      left: 0;
      margin-left: 0;
      transform: translateX(-100%);
      box-shadow: 0 8px 32px rgba(0, 0, 0, 0.35);
    }
    aside#sidebar.collapsed { margin-left: 0; transform: translateX(-100%); }
    aside#sidebar.mobile-open { transform: translateX(0); }
    .sb-close { display: inline-block; }
    select#model-select { max-width: 150px; }
  }
</style>

<div id="scrim"></div>
<aside id="sidebar" aria-label="Conversations">
  <div class="sb-head">
    <button type="button" id="new-chat" class="new-btn">+ New chat</button>
    <button type="button" id="close-sb" class="sb-close" aria-label="Close sidebar">&#x2715;</button>
  </div>
  <div id="chat-list"></div>
  <div class="sb-foot">Local only &middot; saved on device</div>
</aside>

<main>
  <header>
    <div class="hdr-left">
      <button type="button" id="toggle-sb" class="tool-btn" aria-label="Toggle conversations">&#x2630;</button>
      <div class="hdr-titles">
        <h1 id="page-title">TensorFold &middot; Local Chat</h1>
        <div class="sub" id="status">checking engine&hellip;</div>
      </div>
    </div>
    <div class="hdr-controls">
      <select id="model-select" aria-label="Model"></select>
      <button type="button" id="toggle-params" class="tool-btn">Parameters</button>
      <div class="export-wrap">
        <button type="button" id="export-btn" class="tool-btn">Export</button>
        <div id="export-menu" class="export-menu" role="menu">
          <button type="button" id="export-md">Download Markdown (.md)</button>
          <button type="button" id="export-json">Download JSON (.json)</button>
        </div>
      </div>
    </div>
  </header>

  <section id="settings-panel" aria-label="Conversation parameters">
    <div class="param-field">
      <label for="sys-prompt">System prompt</label>
      <textarea id="sys-prompt" rows="2" placeholder="Optional instructions sent before the conversation"></textarea>
    </div>
    <div class="param-grid">
      <div class="param-field">
        <label for="temp-num"><span>Temperature</span><span id="temp-label">0</span></label>
        <div class="range-row">
          <input type="range" id="temp-range" min="0" max="2" step="0.1" value="0">
          <input type="number" id="temp-num" min="0" max="2" step="0.1" value="0">
        </div>
      </div>
      <div class="param-field">
        <label for="max-tokens">Max tokens</label>
        <input type="number" id="max-tokens" min="1" max="4096" step="16" value="256">
      </div>
      <div class="param-field">
        <label for="seed-input">Seed (optional)</label>
        <input type="number" id="seed-input" step="1" placeholder="auto">
      </div>
    </div>
    <div class="param-foot">
      <span id="param-note" class="param-note">Saved per conversation.</span>
      <button type="button" id="reset-params" class="tool-btn">Reset to defaults</button>
    </div>
  </section>

  <div id="log"></div>

  <form id="f">
    <textarea id="q" rows="1" placeholder="Ask the local model something (Enter to send, Shift+Enter for newline)" autocomplete="off" autocapitalize="sentences"></textarea>
    <button type="submit" id="send">Send</button>
  </form>
</main>

<script>
const DEFAULTS = { system: '', temperature: 0, max_tokens: 256, seed: null };

const sidebar = document.getElementById('sidebar');
const scrim = document.getElementById('scrim');
const toggleSbBtn = document.getElementById('toggle-sb');
const closeSbBtn = document.getElementById('close-sb');
const newChatBtn = document.getElementById('new-chat');
const chatListEl = document.getElementById('chat-list');
const pageTitleEl = document.getElementById('page-title');
const statusEl = document.getElementById('status');
const modelSelect = document.getElementById('model-select');
const toggleParamsBtn = document.getElementById('toggle-params');
const settingsPanel = document.getElementById('settings-panel');
const sysPromptEl = document.getElementById('sys-prompt');
const tempRangeEl = document.getElementById('temp-range');
const tempNumEl = document.getElementById('temp-num');
const tempLabelEl = document.getElementById('temp-label');
const maxTokensEl = document.getElementById('max-tokens');
const seedInputEl = document.getElementById('seed-input');
const paramNoteEl = document.getElementById('param-note');
const resetParamsBtn = document.getElementById('reset-params');
const exportBtn = document.getElementById('export-btn');
const exportMenu = document.getElementById('export-menu');
const exportMdBtn = document.getElementById('export-md');
const exportJsonBtn = document.getElementById('export-json');
const logEl = document.getElementById('log');
const form = document.getElementById('f');
const inputEl = document.getElementById('q');
const sendBtn = document.getElementById('send');

const state = {
  chats: [],
  currentChat: null,
  models: [],
  engineUp: false,
  engineModel: null,
  contextLength: null,
  draftSettings: { system: '', temperature: 0, max_tokens: 256, seed: null, model: '' },
  renamingId: null,
  confirmDeleteId: null,
  editingMsgIdx: null,
  activeCtrl: null,
  saveTimer: null
};

function isMobile() {
  return window.innerWidth < 768;
}

function openMobileSidebar() {
  sidebar.classList.add('mobile-open');
  scrim.classList.add('open');
}

function closeMobileSidebar() {
  sidebar.classList.remove('mobile-open');
  scrim.classList.remove('open');
}

toggleSbBtn.addEventListener('click', () => {
  if (isMobile()) {
    if (sidebar.classList.contains('mobile-open')) closeMobileSidebar();
    else openMobileSidebar();
  } else {
    sidebar.classList.toggle('collapsed');
  }
});
closeSbBtn.addEventListener('click', closeMobileSidebar);
scrim.addEventListener('click', closeMobileSidebar);

function copyText(text, btn) {
  const done = () => {
    if (!btn) return;
    const prev = btn.textContent;
    btn.textContent = 'Copied';
    setTimeout(() => { btn.textContent = prev; }, 1400);
  };
  if (navigator.clipboard && navigator.clipboard.writeText) {
    navigator.clipboard.writeText(text).then(done).catch(() => fallbackCopy(text, done));
  } else {
    fallbackCopy(text, done);
  }
}

function fallbackCopy(text, onDone) {
  const ta = document.createElement('textarea');
  ta.value = text;
  ta.setAttribute('readonly', '');
  ta.style.position = 'fixed';
  ta.style.opacity = '0';
  document.body.appendChild(ta);
  ta.select();
  try { document.execCommand('copy'); } catch (_) {}
  document.body.removeChild(ta);
  if (onDone) onDone();
}

function isSafeUrl(raw) {
  const trimmed = String(raw || '').trim();
  if (!trimmed) return false;
  return /^(?:https?:\/\/|mailto:)/i.test(trimmed);
}

// Pure DOM markdown renderer: builds elements with createElement and textContent only.
function appendInline(parent, text) {
  const str = String(text || '');
  let i = 0;
  const n = str.length;
  let plain = '';

  const flush = () => {
    if (plain) {
      parent.appendChild(document.createTextNode(plain));
      plain = '';
    }
  };

  while (i < n) {
    const ch = str[i];

    // Escaped punctuation
    if (ch === '\\' && i + 1 < n && /[\\`*_{}\[\]()#+\-.!~]/.test(str[i + 1])) {
      plain += str[i + 1];
      i += 2;
      continue;
    }

    // Inline code
    if (ch === '`') {
      let ticks = 1;
      while (i + ticks < n && str[i + ticks] === '`') ticks++;
      const closeIdx = str.indexOf('`'.repeat(ticks), i + ticks);
      if (closeIdx !== -1) {
        flush();
        const code = document.createElement('code');
        code.textContent = str.slice(i + ticks, closeIdx);
        parent.appendChild(code);
        i = closeIdx + ticks;
        continue;
      }
    }

    // Link [label](url)
    if (ch === '[') {
      const closeBracket = str.indexOf(']', i + 1);
      if (closeBracket !== -1 && str[closeBracket + 1] === '(') {
        const closeParen = str.indexOf(')', closeBracket + 2);
        if (closeParen !== -1) {
          const label = str.slice(i + 1, closeBracket);
          const href = str.slice(closeBracket + 2, closeParen).trim();
          if (isSafeUrl(href)) {
            flush();
            const a = document.createElement('a');
            a.href = href;
            a.target = '_blank';
            a.rel = 'noopener noreferrer';
            appendInline(a, label);
            parent.appendChild(a);
            i = closeParen + 1;
            continue;
          }
        }
      }
    }

    // Bold + italic ***...*** or ___...___
    if ((str.startsWith('***', i) || str.startsWith('___', i))) {
      const marker = str.slice(i, i + 3);
      const end = str.indexOf(marker, i + 3);
      if (end > i + 3) {
        flush();
        const strong = document.createElement('strong');
        const em = document.createElement('em');
        appendInline(em, str.slice(i + 3, end));
        strong.appendChild(em);
        parent.appendChild(strong);
        i = end + 3;
        continue;
      }
    }

    // Bold **...** or __...__
    if (str.startsWith('**', i) || str.startsWith('__', i)) {
      const marker = str.slice(i, i + 2);
      const end = str.indexOf(marker, i + 2);
      if (end > i + 2) {
        flush();
        const strong = document.createElement('strong');
        appendInline(strong, str.slice(i + 2, end));
        parent.appendChild(strong);
        i = end + 2;
        continue;
      }
    }

    // Strikethrough ~~...~~
    if (str.startsWith('~~', i)) {
      const end = str.indexOf('~~', i + 2);
      if (end > i + 2) {
        flush();
        const del = document.createElement('del');
        appendInline(del, str.slice(i + 2, end));
        parent.appendChild(del);
        i = end + 2;
        continue;
      }
    }

    // Italic *...* or _..._ (avoid splitting snake_case identifiers)
    if (ch === '*' || ch === '_') {
      const prevChar = i > 0 ? str[i - 1] : '';
      const nextChar = i + 1 < n ? str[i + 1] : '';
      const okStart = nextChar && !/\s/.test(nextChar) && (ch === '*' || !/[A-Za-z0-9]/.test(prevChar));
      if (okStart) {
        let end = i + 1;
        while (end < n) {
          const found = str.indexOf(ch, end);
          if (found === -1) { end = -1; break; }
          const beforeEnd = str[found - 1];
          const afterEnd = found + 1 < n ? str[found + 1] : '';
          if (!/\s/.test(beforeEnd) && (ch === '*' || !/[A-Za-z0-9]/.test(afterEnd))) {
            end = found;
            break;
          }
          end = found + 1;
        }
        if (end > i + 1) {
          flush();
          const em = document.createElement('em');
          appendInline(em, str.slice(i + 1, end));
          parent.appendChild(em);
          i = end + 1;
          continue;
        }
      }
    }

    plain += ch;
    i += 1;
  }
  flush();
}

function makeCodeBlock(lang, codeText) {
  const wrap = document.createElement('div');
  wrap.className = 'code-block';
  const head = document.createElement('div');
  head.className = 'code-head';
  const label = document.createElement('span');
  label.className = 'code-lang';
  label.textContent = lang || 'code';
  const btn = document.createElement('button');
  btn.type = 'button';
  btn.className = 'code-copy';
  btn.textContent = 'Copy';
  btn.addEventListener('click', () => copyText(codeText, btn));
  head.appendChild(label);
  head.appendChild(btn);

  const pre = document.createElement('pre');
  const code = document.createElement('code');
  code.textContent = codeText;
  pre.appendChild(code);

  wrap.appendChild(head);
  wrap.appendChild(pre);
  return wrap;
}

function isBlockStart(line) {
  return (
    /^\s*(`{3,}|~{3,})/.test(line) ||
    /^\s*#{1,6}\s+/.test(line) ||
    /^\s*(?:[-*_]\s*){3,}$/.test(line) ||
    /^\s*>\s?/.test(line) ||
    /^\s*[-*+]\s+/.test(line) ||
    /^\s*\d+[.)]\s+/.test(line)
  );
}

function renderMarkdown(source) {
  const frag = document.createDocumentFragment();
  const lines = String(source || '').replace(/\r\n?/g, '\n').split('\n');
  let i = 0;

  while (i < lines.length) {
    const line = lines[i];

    // Blank line
    if (!line.trim()) {
      i++;
      continue;
    }

    // Fenced code block
    const fence = line.match(/^\s*(`{3,}|~{3,})\s*([^\s`~]*)/);
    if (fence) {
      const markerChar = fence[1][0];
      const markerLen = fence[1].length;
      const lang = fence[2] || '';
      i++;
      const buf = [];
      const closeRe = new RegExp('^\\s*' + markerChar + '{' + markerLen + ',}\\s*$');
      while (i < lines.length && !closeRe.test(lines[i])) {
        buf.push(lines[i]);
        i++;
      }
      if (i < lines.length && closeRe.test(lines[i])) i++;
      frag.appendChild(makeCodeBlock(lang, buf.join('\n')));
      continue;
    }

    // Horizontal rule
    if (/^\s*(?:[-*_]\s*){3,}$/.test(line)) {
      frag.appendChild(document.createElement('hr'));
      i++;
      continue;
    }

    // Heading
    const heading = line.match(/^\s*(#{1,6})\s+(.*?)\s*#*\s*$/);
    if (heading) {
      const h = document.createElement('h' + heading[1].length);
      appendInline(h, heading[2]);
      frag.appendChild(h);
      i++;
      continue;
    }

    // Blockquote
    if (/^\s*>\s?/.test(line)) {
      const qLines = [];
      while (i < lines.length && /^\s*>\s?/.test(lines[i])) {
        qLines.push(lines[i].replace(/^\s*>\s?/, ''));
        i++;
      }
      const bq = document.createElement('blockquote');
      bq.appendChild(renderMarkdown(qLines.join('\n')));
      frag.appendChild(bq);
      continue;
    }

    // Unordered list
    if (/^\s*[-*+]\s+/.test(line)) {
      const ul = document.createElement('ul');
      while (i < lines.length && /^\s*[-*+]\s+/.test(lines[i])) {
        const li = document.createElement('li');
        appendInline(li, lines[i].replace(/^\s*[-*+]\s+/, ''));
        ul.appendChild(li);
        i++;
      }
      frag.appendChild(ul);
      continue;
    }

    // Ordered list
    if (/^\s*\d+[.)]\s+/.test(line)) {
      const ol = document.createElement('ol');
      while (i < lines.length && /^\s*\d+[.)]\s+/.test(lines[i])) {
        const li = document.createElement('li');
        appendInline(li, lines[i].replace(/^\s*\d+[.)]\s+/, ''));
        ol.appendChild(li);
        i++;
      }
      frag.appendChild(ol);
      continue;
    }

    // Paragraph
    const pLines = [];
    while (i < lines.length && lines[i].trim() && !isBlockStart(lines[i])) {
      pLines.push(lines[i]);
      i++;
    }
    const p = document.createElement('p');
    pLines.forEach((pl, idx) => {
      if (idx > 0) p.appendChild(document.createElement('br'));
      appendInline(p, pl);
    });
    frag.appendChild(p);
  }
  return frag;
}

function formatShortTime(iso) {
  if (!iso) return '';
  const d = new Date(iso);
  if (isNaN(d.getTime())) return '';
  const now = new Date();
  if (d.toDateString() === now.toDateString()) {
    return d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
  }
  return d.toLocaleDateString([], { month: 'short', day: 'numeric' });
}

function formatStatsText(stats, truncated) {
  if (!stats) return truncated ? 'stopped' : '';
  const parts = [];
  if (typeof stats.tokens === 'number') parts.push(stats.tokens + ' tok');
  if (stats.ttft_s !== null && stats.ttft_s !== undefined) parts.push('first token ' + Number(stats.ttft_s).toFixed(1) + ' s');
  if (typeof stats.tok_per_sec === 'number' && stats.tokens > 0) parts.push(Number(stats.tok_per_sec).toFixed(1) + ' tok/s');
  if (typeof stats.total_s === 'number') parts.push(Number(stats.total_s).toFixed(1) + ' s total');
  return parts.join(' \u00b7 ');
}

function updateParamButtonBadge() {
  const src = state.currentChat || state.draftSettings;
  const customized = Boolean(
    (src.system || '').trim() ||
    Number(src.temperature || 0) !== DEFAULTS.temperature ||
    Number(src.max_tokens || DEFAULTS.max_tokens) !== DEFAULTS.max_tokens ||
    (src.seed !== null && src.seed !== undefined && src.seed !== '')
  );
  toggleParamsBtn.textContent = customized ? 'Parameters \u2022' : 'Parameters';
}

function syncSettingsControls() {
  const src = state.currentChat || state.draftSettings;
  sysPromptEl.value = src.system || '';
  const temp = src.temperature !== undefined && src.temperature !== null ? Number(src.temperature) : DEFAULTS.temperature;
  tempRangeEl.value = String(temp);
  tempNumEl.value = String(temp);
  tempLabelEl.textContent = String(temp);
  maxTokensEl.value = String(src.max_tokens || DEFAULTS.max_tokens);
  seedInputEl.value = (src.seed !== null && src.seed !== undefined) ? String(src.seed) : '';
  syncModelSelectValue();
  updateParamButtonBadge();
  updateParamNote();
}

function updateParamNote() {
  const bits = ['Saved per conversation'];
  if (state.contextLength) {
    bits.push('engine context window: ' + state.contextLength + ' tokens (fixed at launch)');
  }
  paramNoteEl.textContent = bits.join(' \u00b7 ') + '.';
}

function readSettingsFromControls() {
  let temp = parseFloat(tempNumEl.value);
  if (isNaN(temp)) temp = DEFAULTS.temperature;
  temp = Math.max(0, Math.min(2, temp));
  let maxTok = parseInt(maxTokensEl.value, 10);
  if (isNaN(maxTok)) maxTok = DEFAULTS.max_tokens;
  maxTok = Math.max(1, Math.min(4096, maxTok));
  const rawSeed = seedInputEl.value.trim();
  const seed = rawSeed === '' ? null : parseInt(rawSeed, 10);
  return {
    system: sysPromptEl.value,
    temperature: temp,
    max_tokens: maxTok,
    seed: (seed !== null && !isNaN(seed)) ? seed : null,
    model: modelSelect.value || ''
  };
}

function scheduleSaveSettings() {
  const vals = readSettingsFromControls();
  if (state.currentChat) {
    Object.assign(state.currentChat, vals);
  } else {
    Object.assign(state.draftSettings, vals);
  }
  updateParamButtonBadge();
  if (!state.currentChat) return;
  if (state.saveTimer) clearTimeout(state.saveTimer);
  const cid = state.currentChat.id;
  state.saveTimer = setTimeout(() => {
    fetch('/api/chats/' + encodeURIComponent(cid), {
      method: 'PATCH',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(vals)
    }).then(r => r.ok ? r.json() : null).then(updated => {
      if (updated && state.currentChat && state.currentChat.id === updated.id) {
        state.currentChat.updated = updated.updated;
      }
    }).catch(() => {});
  }, 250);
}

tempRangeEl.addEventListener('input', () => {
  tempNumEl.value = tempRangeEl.value;
  tempLabelEl.textContent = tempRangeEl.value;
  scheduleSaveSettings();
});
tempNumEl.addEventListener('input', () => {
  const v = parseFloat(tempNumEl.value);
  if (!isNaN(v)) {
    const clamped = Math.max(0, Math.min(2, v));
    tempRangeEl.value = String(clamped);
    tempLabelEl.textContent = String(clamped);
  }
  scheduleSaveSettings();
});
sysPromptEl.addEventListener('input', scheduleSaveSettings);
maxTokensEl.addEventListener('change', scheduleSaveSettings);
seedInputEl.addEventListener('change', scheduleSaveSettings);
modelSelect.addEventListener('change', () => {
  scheduleSaveSettings();
  updateStatusLine();
});

resetParamsBtn.addEventListener('click', () => {
  sysPromptEl.value = DEFAULTS.system;
  tempRangeEl.value = String(DEFAULTS.temperature);
  tempNumEl.value = String(DEFAULTS.temperature);
  tempLabelEl.textContent = String(DEFAULTS.temperature);
  maxTokensEl.value = String(DEFAULTS.max_tokens);
  seedInputEl.value = '';
  scheduleSaveSettings();
});

toggleParamsBtn.addEventListener('click', () => {
  const open = settingsPanel.classList.toggle('open');
  toggleParamsBtn.classList.toggle('active', open);
});

exportBtn.addEventListener('click', (e) => {
  e.stopPropagation();
  exportMenu.classList.toggle('open');
});
document.addEventListener('click', () => exportMenu.classList.remove('open'));
exportMenu.addEventListener('click', (e) => e.stopPropagation());

function slugifyTitle(title) {
  const s = String(title || 'chat').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
  return (s || 'chat').slice(0, 48);
}

function downloadBlob(filename, content, mime) {
  const blob = new Blob([content], { type: mime });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function buildMarkdownExport(chat) {
  const lines = [];
  lines.push('# ' + (chat.title || 'New chat'));
  lines.push('');
  if (chat.model) lines.push('- **Model:** ' + chat.model);
  if (chat.updated) lines.push('- **Updated:** ' + chat.updated);
  lines.push('- **Temperature:** ' + chat.temperature);
  lines.push('- **Max tokens:** ' + chat.max_tokens);
  if (chat.seed !== null && chat.seed !== undefined) lines.push('- **Seed:** ' + chat.seed);
  if (chat.system && chat.system.trim()) {
    lines.push('');
    lines.push('## System');
    lines.push('');
    lines.push(chat.system.trim());
  }
  (chat.messages || []).forEach((m) => {
    const mtype = m.type || m.role || 'assistant';
    lines.push('');
    if (mtype === 'tool') {
      lines.push('## Tool (' + (m.status || 'ok') + ')');
      lines.push('');
      lines.push('```sh');
      lines.push(m.command || '');
      lines.push('```');
      if (m.output) {
        lines.push('');
        lines.push('```');
        lines.push(m.output);
        lines.push('```');
      }
      return;
    }
    lines.push('## ' + (mtype === 'user' ? 'User' : 'Assistant'));
    lines.push('');
    lines.push(m.content || '');
    const metaBits = [];
    if (m.truncated) metaBits.push('truncated');
    const st = formatStatsText(m.stats, false);
    if (st) metaBits.push(st);
    if (metaBits.length) {
      lines.push('');
      lines.push('*' + metaBits.join(' \u00b7 ') + '*');
    }
  });
  lines.push('');
  return lines.join('\n');
}

exportMdBtn.addEventListener('click', () => {
  exportMenu.classList.remove('open');
  const chat = state.currentChat || Object.assign({ id: 'draft', title: 'New chat', messages: [] }, readSettingsFromControls());
  downloadBlob(slugifyTitle(chat.title) + '.md', buildMarkdownExport(chat), 'text/markdown;charset=utf-8');
});

exportJsonBtn.addEventListener('click', () => {
  exportMenu.classList.remove('open');
  const chat = state.currentChat || Object.assign({ id: 'draft', title: 'New chat', messages: [] }, readSettingsFromControls());
  downloadBlob(slugifyTitle(chat.title) + '.json', JSON.stringify(chat, null, 2) + '\n', 'application/json;charset=utf-8');
});

function renderModelsPicker() {
  modelSelect.textContent = '';
  if (!state.models.length) {
    const opt = document.createElement('option');
    opt.value = '';
    opt.textContent = state.engineModel ? ('Engine: ' + state.engineModel) : 'No models in catalogue';
    modelSelect.appendChild(opt);
    return;
  }
  state.models.forEach((m) => {
    const opt = document.createElement('option');
    opt.value = m.id;
    const tag = m.installed ? 'installed' : 'not installed';
    const size = m.weights_gib ? (' \u00b7 ' + m.weights_gib + ' GiB') : '';
    opt.textContent = m.name + size + ' (' + tag + ')';
    modelSelect.appendChild(opt);
  });
  syncModelSelectValue();
}

function syncModelSelectValue() {
  if (!state.models.length) return;
  const preferred = (state.currentChat && state.currentChat.model) || state.draftSettings.model;
  if (preferred && state.models.some(m => m.id === preferred)) {
    modelSelect.value = preferred;
    return;
  }
  const firstInstalled = state.models.find(m => m.installed);
  if (firstInstalled) {
    modelSelect.value = firstInstalled.id;
  } else if (state.models[0]) {
    modelSelect.value = state.models[0].id;
  }
}

function updateStatusLine() {
  if (state.engineUp) {
    const base = state.engineModel ? ('serving ' + state.engineModel) : 'engine up';
    statusEl.textContent = state.contextLength ? (base + ' \u00b7 ctx ' + state.contextLength) : base;
  } else {
    statusEl.textContent = 'engine offline \u00b7 history and settings available';
  }
}

function renderSidebar() {
  chatListEl.textContent = '';
  if (!state.chats.length) {
    const empty = document.createElement('div');
    empty.className = 'chat-empty-list';
    empty.textContent = 'No conversations yet.';
    chatListEl.appendChild(empty);
    return;
  }
  const activeId = state.currentChat ? state.currentChat.id : null;
  state.chats.forEach((item) => {
    const row = document.createElement('div');
    row.className = 'chat-item' + (item.id === activeId ? ' active' : '');

    if (state.renamingId === item.id) {
      const editRow = document.createElement('div');
      editRow.className = 'inline-edit-row';
      const inp = document.createElement('input');
      inp.type = 'text';
      inp.value = item.title || '';
      inp.maxLength = 120;
      const saveB = document.createElement('button');
      saveB.type = 'button';
      saveB.className = 'icon-btn';
      saveB.textContent = 'Save';
      const cancelB = document.createElement('button');
      cancelB.type = 'button';
      cancelB.className = 'icon-btn';
      cancelB.textContent = 'Cancel';

      const commit = () => renameChat(item.id, inp.value);
      saveB.addEventListener('click', (e) => { e.stopPropagation(); commit(); });
      cancelB.addEventListener('click', (e) => { e.stopPropagation(); state.renamingId = null; renderSidebar(); });
      inp.addEventListener('click', (e) => e.stopPropagation());
      inp.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') { e.preventDefault(); commit(); }
        if (e.key === 'Escape') { state.renamingId = null; renderSidebar(); }
      });

      editRow.appendChild(inp);
      editRow.appendChild(saveB);
      editRow.appendChild(cancelB);
      row.appendChild(editRow);
      chatListEl.appendChild(row);
      setTimeout(() => { inp.focus(); inp.select(); }, 0);
      return;
    }

    const top = document.createElement('div');
    top.className = 'chat-row';
    const titleSpan = document.createElement('span');
    titleSpan.className = 'chat-title';
    titleSpan.textContent = item.title || 'New chat';
    top.appendChild(titleSpan);

    const tools = document.createElement('div');
    tools.className = 'chat-tools';
    const renBtn = document.createElement('button');
    renBtn.type = 'button';
    renBtn.className = 'icon-btn';
    renBtn.textContent = 'Rename';
    renBtn.addEventListener('click', (e) => {
      e.stopPropagation();
      state.confirmDeleteId = null;
      state.renamingId = item.id;
      renderSidebar();
    });
    const delBtn = document.createElement('button');
    delBtn.type = 'button';
    delBtn.className = 'icon-btn danger';
    delBtn.textContent = 'Del';
    delBtn.addEventListener('click', (e) => {
      e.stopPropagation();
      state.renamingId = null;
      state.confirmDeleteId = (state.confirmDeleteId === item.id) ? null : item.id;
      renderSidebar();
    });
    tools.appendChild(renBtn);
    tools.appendChild(delBtn);
    top.appendChild(tools);
    row.appendChild(top);

    const timeEl = document.createElement('div');
    timeEl.className = 'chat-time';
    timeEl.textContent = formatShortTime(item.updated);
    row.appendChild(timeEl);

    if (state.confirmDeleteId === item.id) {
      const conf = document.createElement('div');
      conf.className = 'confirm-row';
      const msg = document.createElement('span');
      msg.textContent = 'Delete chat?';
      const yesB = document.createElement('button');
      yesB.type = 'button';
      yesB.className = 'icon-btn danger';
      yesB.textContent = 'Delete';
      const noB = document.createElement('button');
      noB.type = 'button';
      noB.className = 'icon-btn';
      noB.textContent = 'Keep';
      yesB.addEventListener('click', (e) => { e.stopPropagation(); deleteChat(item.id); });
      noB.addEventListener('click', (e) => { e.stopPropagation(); state.confirmDeleteId = null; renderSidebar(); });
      conf.appendChild(msg);
      conf.appendChild(yesB);
      conf.appendChild(noB);
      row.appendChild(conf);
    }

    row.addEventListener('click', () => {
      if (state.currentChat && state.currentChat.id === item.id) {
        closeMobileSidebar();
        return;
      }
      selectChat(item.id);
      closeMobileSidebar();
    });

    chatListEl.appendChild(row);
  });
}

function renderMessages() {
  logEl.textContent = '';
  const chat = state.currentChat;
  pageTitleEl.textContent = (chat && chat.title && chat.title !== 'New chat') ? chat.title : 'TensorFold \u00b7 Local Chat';
  const msgs = chat ? (chat.messages || []) : [];

  if (!msgs.length) {
    const card = document.createElement('div');
    card.className = 'empty-state';
    const h2 = document.createElement('h2');
    h2.textContent = 'TensorFold Local Chat';
    const p1 = document.createElement('p');
    p1.textContent = 'Conversations and settings are stored locally on this device.';
    const p2 = document.createElement('p');
    p2.textContent = 'Press Enter to send, Shift+Enter for a newline.';
    card.appendChild(h2);
    card.appendChild(p1);
    card.appendChild(p2);
    logEl.appendChild(card);
    return;
  }

  msgs.forEach((m, idx) => {
    const mtype = m.type || m.role || 'assistant';
    if (mtype === 'tool') {
      const wrap = document.createElement('div');
      wrap.className = 'msg-wrap tool';
      const card = document.createElement('div');
      card.className = 'msg tool';
      const head = document.createElement('div');
      head.className = 'tool-head';
      const st = String(m.status || 'ok');
      const badge = document.createElement('span');
      badge.className = 'tool-status st-' + (['ok', 'error', 'denied', 'stopped'].includes(st) ? st : 'error');
      badge.textContent = st;
      const cmdEl = document.createElement('span');
      cmdEl.className = 'tool-cmd';
      cmdEl.textContent = '$ ' + (m.command || '');
      const copyCmd = document.createElement('button');
      copyCmd.type = 'button';
      copyCmd.className = 'code-copy';
      copyCmd.textContent = 'Copy';
      const fullCopy = (m.command || '') + (m.output ? ('\n' + m.output) : '');
      copyCmd.addEventListener('click', () => copyText(fullCopy, copyCmd));
      head.appendChild(badge);
      head.appendChild(cmdEl);
      head.appendChild(copyCmd);
      card.appendChild(head);
      if (m.output) {
        const pre = document.createElement('pre');
        pre.className = 'tool-out';
        pre.textContent = m.output;
        card.appendChild(pre);
      }
      wrap.appendChild(card);
      logEl.appendChild(wrap);
      return;
    }

    const isUser = mtype === 'user';
    const wrap = document.createElement('div');
    wrap.className = 'msg-wrap ' + (isUser ? 'me' : 'it');

    if (isUser && state.editingMsgIdx === idx) {
      const box = document.createElement('div');
      box.className = 'edit-box';
      const ta = document.createElement('textarea');
      ta.value = m.content || '';
      const btns = document.createElement('div');
      btns.className = 'edit-btns';
      const cancelB = document.createElement('button');
      cancelB.type = 'button';
      cancelB.className = 'tool-btn';
      cancelB.textContent = 'Cancel';
      const saveB = document.createElement('button');
      saveB.type = 'button';
      saveB.className = 'btn-primary';
      saveB.textContent = 'Save & resend';
      cancelB.addEventListener('click', () => {
        state.editingMsgIdx = null;
        renderMessages();
      });
      saveB.addEventListener('click', () => {
        const nextText = ta.value.trim();
        if (!nextText) return;
        state.editingMsgIdx = null;
        streamTurn({ prompt: nextText, editIndex: idx });
      });
      btns.appendChild(cancelB);
      btns.appendChild(saveB);
      box.appendChild(ta);
      box.appendChild(btns);
      wrap.appendChild(box);
      logEl.appendChild(wrap);
      setTimeout(() => { ta.focus(); }, 0);
      return;
    }

    const bubble = document.createElement('div');
    bubble.className = 'msg ' + (isUser ? 'me' : 'it');
    if (isUser) {
      bubble.textContent = m.content || '';
    } else {
      const body = document.createElement('div');
      body.className = 'md-body';
      if (m.content) {
        body.appendChild(renderMarkdown(m.content));
      } else {
        body.textContent = '(empty answer)';
      }
      bubble.appendChild(body);
      const statsStr = formatStatsText(m.stats, m.truncated);
      if (statsStr || m.truncated) {
        const metaEl = document.createElement('div');
        metaEl.className = 'meta';
        if (statsStr) {
          const sp = document.createElement('span');
          sp.textContent = statsStr;
          metaEl.appendChild(sp);
        }
        if (m.truncated) {
          const badge = document.createElement('span');
          badge.className = 'badge-trunc';
          badge.textContent = 'truncated';
          metaEl.appendChild(badge);
        }
        bubble.appendChild(metaEl);
      }
    }
    wrap.appendChild(bubble);

    const actions = document.createElement('div');
    actions.className = 'msg-actions';
    const copyB = document.createElement('button');
    copyB.type = 'button';
    copyB.className = 'act-btn';
    copyB.textContent = 'Copy';
    copyB.addEventListener('click', () => copyText(m.content || '', copyB));
    actions.appendChild(copyB);

    if (isUser) {
      const editB = document.createElement('button');
      editB.type = 'button';
      editB.className = 'act-btn';
      editB.textContent = 'Edit';
      editB.disabled = Boolean(state.activeCtrl);
      editB.addEventListener('click', () => {
        if (state.activeCtrl) return;
        state.editingMsgIdx = idx;
        renderMessages();
      });
      actions.appendChild(editB);

      if (idx === msgs.length - 1) {
        const retryB = document.createElement('button');
        retryB.type = 'button';
        retryB.className = 'act-btn';
        retryB.textContent = 'Generate';
        retryB.disabled = Boolean(state.activeCtrl);
        retryB.addEventListener('click', () => {
          if (state.activeCtrl) return;
          streamTurn({ regenerate: true });
        });
        actions.appendChild(retryB);
      }
    } else if (idx === msgs.length - 1) {
      const regenB = document.createElement('button');
      regenB.type = 'button';
      regenB.className = 'act-btn';
      regenB.textContent = 'Regenerate';
      regenB.disabled = Boolean(state.activeCtrl);
      regenB.addEventListener('click', () => {
        if (state.activeCtrl) return;
        streamTurn({ regenerate: true });
      });
      actions.appendChild(regenB);
    }

    wrap.appendChild(actions);
    logEl.appendChild(wrap);
  });

  logEl.scrollTop = logEl.scrollHeight;
}

async function loadChats(autoSelect) {
  try {
    const r = await fetch('/api/chats');
    if (!r.ok) return;
    const data = await r.json();
    state.chats = data.chats || [];
    if (autoSelect) {
      if (state.chats.length > 0) {
        await selectChat(state.chats[0].id);
        return;
      }
      state.currentChat = null;
      syncSettingsControls();
      renderMessages();
    }
    renderSidebar();
  } catch (_) {}
}

function clearPendingSave() {
  if (state.saveTimer) {
    clearTimeout(state.saveTimer);
    state.saveTimer = null;
  }
}

async function selectChat(chatId) {
  clearPendingSave();
  if (state.activeCtrl) state.activeCtrl.abort();
  state.editingMsgIdx = null;
  state.renamingId = null;
  state.confirmDeleteId = null;
  try {
    const r = await fetch('/api/chats/' + encodeURIComponent(chatId));
    if (!r.ok) return;
    state.currentChat = await r.json();
    syncSettingsControls();
    renderSidebar();
    renderMessages();
  } catch (_) {}
}

async function createChat() {
  clearPendingSave();
  if (state.activeCtrl) state.activeCtrl.abort();
  state.editingMsgIdx = null;
  const vals = readSettingsFromControls();
  try {
    const r = await fetch('/api/chats', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({
        title: 'New chat',
        system: vals.system,
        temperature: vals.temperature,
        max_tokens: vals.max_tokens,
        seed: vals.seed,
        model: vals.model
      })
    });
    if (!r.ok) return null;
    const chat = await r.json();
    state.currentChat = chat;
    await loadChats(false);
    syncSettingsControls();
    renderMessages();
    closeMobileSidebar();
    inputEl.focus();
    return chat;
  } catch (_) {
    return null;
  }
}

async function renameChat(chatId, newTitle) {
  const clean = String(newTitle || '').trim();
  state.renamingId = null;
  if (!clean) {
    renderSidebar();
    return;
  }
  try {
    const r = await fetch('/api/chats/' + encodeURIComponent(chatId), {
      method: 'PATCH',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ title: clean })
    });
    if (r.ok) {
      const updated = await r.json();
      if (state.currentChat && state.currentChat.id === updated.id) {
        state.currentChat.title = updated.title;
        state.currentChat.updated = updated.updated;
        pageTitleEl.textContent = updated.title;
      }
      await loadChats(false);
      return;
    }
  } catch (_) {}
  renderSidebar();
}

async function deleteChat(chatId) {
  clearPendingSave();
  state.confirmDeleteId = null;
  if (state.activeCtrl && state.currentChat && state.currentChat.id === chatId) {
    state.activeCtrl.abort();
  }
  try {
    const r = await fetch('/api/chats/' + encodeURIComponent(chatId), { method: 'DELETE' });
    if (r.ok) {
      const wasCurrent = state.currentChat && state.currentChat.id === chatId;
      await loadChats(false);
      if (wasCurrent) {
        if (state.chats.length > 0) {
          await selectChat(state.chats[0].id);
        } else {
          state.currentChat = null;
          syncSettingsControls();
          renderMessages();
        }
      }
    }
  } catch (_) {}
  renderSidebar();
}

newChatBtn.addEventListener('click', () => createChat());

async function loadStatusAndModels() {
  fetch('/api/status').then(r => r.ok ? r.json() : Promise.reject()).then(d => {
    state.engineUp = true;
    state.engineModel = d.model || null;
    updateStatusLine();
  }).catch(() => {
    state.engineUp = false;
    state.engineModel = null;
    updateStatusLine();
  });

  fetch('/api/models').then(r => r.ok ? r.json() : null).then(d => {
    if (!d) return;
    state.models = d.models || [];
    if (d.engine_up) {
      state.engineUp = true;
      if (d.active_model) state.engineModel = d.active_model;
    }
    if (d.context_length) state.contextLength = d.context_length;
    renderModelsPicker();
    updateStatusLine();
    updateParamNote();
  }).catch(() => {});
}

function autoResizeInput() {
  inputEl.style.height = 'auto';
  inputEl.style.height = Math.min(inputEl.scrollHeight, 160) + 'px';
}

inputEl.addEventListener('input', autoResizeInput);
inputEl.addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault();
    if (!state.activeCtrl) {
      const text = inputEl.value.trim();
      if (text) {
        inputEl.value = '';
        autoResizeInput();
        streamTurn({ prompt: text });
      }
    }
  }
});

sendBtn.addEventListener('click', (e) => {
  if (state.activeCtrl) {
    e.preventDefault();
    state.activeCtrl.abort();
  }
});

form.addEventListener('submit', (e) => {
  e.preventDefault();
  if (state.activeCtrl) return;
  const text = inputEl.value.trim();
  if (!text) return;
  inputEl.value = '';
  autoResizeInput();
  streamTurn({ prompt: text });
});

async function streamTurn(opts) {
  if (state.activeCtrl) return;
  clearPendingSave();
  const settings = readSettingsFromControls();

  if (!state.currentChat) {
    const created = await createChat();
    if (!created) return;
  }

  const chat = state.currentChat;
  Object.assign(chat, settings);
  if (opts.regenerate) {
    if (chat.messages.length && (chat.messages[chat.messages.length - 1].type || chat.messages[chat.messages.length - 1].role) === 'assistant') {
      chat.messages.pop();
    }
    if (!chat.messages.length || (chat.messages[chat.messages.length - 1].type || chat.messages[chat.messages.length - 1].role) !== 'user') return;
  } else {
    if (typeof opts.editIndex === 'number') {
      chat.messages = chat.messages.slice(0, opts.editIndex);
    }
    chat.messages.push({ type: 'user', role: 'user', content: opts.prompt, ts: new Date().toISOString() });
    if (!chat.title || chat.title === 'New chat') {
      const clean = opts.prompt.replace(/\s+/g, ' ').trim();
      chat.title = clean.length > 48 ? (clean.slice(0, 47).trim() + '\u2026') : (clean || 'New chat');
    }
  }

  renderMessages();

  // Live streaming bubble
  const wrap = document.createElement('div');
  wrap.className = 'msg-wrap it';
  const bubble = document.createElement('div');
  bubble.className = 'msg it';
  const bodyEl = document.createElement('div');
  bodyEl.className = 'md-body';
  const metaEl = document.createElement('div');
  metaEl.className = 'meta';
  metaEl.textContent = 'waiting for first token\u2026';
  bubble.appendChild(bodyEl);
  bubble.appendChild(metaEl);
  wrap.appendChild(bubble);
  logEl.appendChild(wrap);
  logEl.scrollTop = logEl.scrollHeight;

  const ctrl = new AbortController();
  state.activeCtrl = ctrl;
  sendBtn.textContent = 'Stop';
  sendBtn.classList.add('stopping');

  const t0 = performance.now();
  let first = null;
  let tokens = 0;
  let answer = '';
  let renderPending = false;

  const paintAnswer = () => {
    renderPending = false;
    bodyEl.textContent = '';
    bodyEl.appendChild(renderMarkdown(answer));
    logEl.scrollTop = logEl.scrollHeight;
  };

  const reqBody = {
    chat_id: chat.id,
    system: settings.system,
    temperature: settings.temperature,
    max_tokens: settings.max_tokens,
    seed: settings.seed,
    model: settings.model
  };
  if (opts.regenerate) {
    reqBody.regenerate = true;
  } else {
    reqBody.prompt = opts.prompt;
    if (typeof opts.editIndex === 'number') reqBody.edit_index = opts.editIndex;
  }

  let finishedOk = false;
  let wasAborted = false;

  try {
    const r = await fetch('/api/chat/stream', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(reqBody),
      signal: ctrl.signal
    });
    if (!r.ok || !r.body) {
      let detail = 'HTTP ' + r.status;
      try {
        const ej = await r.json();
        if (ej && ej.error) detail = ej.error;
      } catch (_) {}
      throw new Error(detail);
    }

    const reader = r.body.getReader();
    const dec = new TextDecoder();
    let buf = '';
    for (;;) {
      const chunk = await reader.read();
      if (chunk.done) break;
      buf += dec.decode(chunk.value, { stream: true });
      let cut;
      while ((cut = buf.indexOf('\n\n')) >= 0) {
        const frame = buf.slice(0, cut);
        buf = buf.slice(cut + 2);
        const line = frame.split('\n').filter(l => l.startsWith('data: '))[0];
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
        if (!renderPending) {
          renderPending = true;
          requestAnimationFrame(paintAnswer);
        }
        if (tokens === 1 || tokens % 3 === 0) {
          const el = (performance.now() - first) / 1000;
          metaEl.textContent = tokens + ' tok \u00b7 ' + (tokens / Math.max(el, 0.001)).toFixed(1) + ' tok/s';
        }
      }
    }
    paintAnswer();
    const secs = Number(((performance.now() - t0) / 1000).toFixed(2));
    const ttft = first === null ? null : Number(((first - t0) / 1000).toFixed(2));
    const decode = first === null ? 0 : (performance.now() - first) / 1000;
    const tps = tokens > 0 ? Number((tokens / Math.max(decode, 0.001)).toFixed(1)) : 0;
    chat.messages.push({
      type: 'assistant',
      role: 'assistant',
      content: answer,
      ts: new Date().toISOString(),
      truncated: false,
      stats: { tokens: tokens, ttft_s: ttft, tok_per_sec: tps, total_s: secs }
    });
    finishedOk = true;
  } catch (err) {
    if (err && err.name === 'AbortError') {
      wasAborted = true;
      paintAnswer();
      if (answer) {
        const secs = Number(((performance.now() - t0) / 1000).toFixed(2));
        const ttft = first === null ? null : Number(((first - t0) / 1000).toFixed(2));
        const decode = first === null ? 0 : (performance.now() - first) / 1000;
        const tps = tokens > 0 ? Number((tokens / Math.max(decode, 0.001)).toFixed(1)) : 0;
        chat.messages.push({
          type: 'assistant',
          role: 'assistant',
          content: answer,
          ts: new Date().toISOString(),
          truncated: true,
          stats: { tokens: tokens, ttft_s: ttft, tok_per_sec: tps, total_s: secs }
        });
      }
    } else {
      bubble.classList.add('err');
      bodyEl.textContent = 'request failed: ' + (err && err.message ? err.message : err);
      metaEl.textContent = '';
    }
  } finally {
    if (state.activeCtrl === ctrl) {
      state.activeCtrl = null;
      sendBtn.textContent = 'Send';
      sendBtn.classList.remove('stopping');
    }
    if ((finishedOk || wasAborted) && state.currentChat && state.currentChat.id === chat.id) {
      renderMessages();
    }
    loadChats(false);
    inputEl.focus();
  }
}

loadStatusAndModels();
loadChats(true);
</script>
"""


class Handler(BaseHTTPRequestHandler):
    engine = "http://127.0.0.1:8080"
    store = ChatStore()
    models_json_path = None

    def log_message(self, fmt, *args):  # keep the guest log readable
        print("demo: " + (fmt % args), flush=True)

    def _json(self, code, payload):
        body = json.dumps(payload).encode("utf-8")
        self.send_response(code)
        self.send_header("content-type", "application/json; charset=utf-8")
        self.send_header("content-length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _read_json_body(self):
        raw_len = self.headers.get("content-length")
        if not raw_len:
            return {}
        try:
            length = int(raw_len)
        except ValueError:
            raise ValueError("invalid content-length")
        if length < 0 or length > MAX_REQUEST_BYTES:
            raise ValueError("request body too large")
        if length == 0:
            return {}
        raw = self.rfile.read(length)
        if not raw:
            return {}
        try:
            obj = json.loads(raw.decode("utf-8"))
        except Exception:
            raise ValueError("invalid json body")
        if not isinstance(obj, dict):
            raise ValueError("json body must be an object")
        return obj

    def _parse_chat_id(self, path):
        if not path.startswith("/api/chats/"):
            return None
        tail = path[len("/api/chats/"):]
        if not tail or "/" in tail:
            return ""
        return urllib.parse.unquote(tail)

    def _engine(self, path, payload=None, timeout=600):
        data = json.dumps(payload).encode("utf-8") if payload is not None else None
        req = urllib.request.Request(
            self.engine + path,
            data=data,
            headers={"content-type": "application/json"},
        )
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read())

    def _build_upstream_messages(self, chat):
        msgs = []
        system = (chat.get("system") or "").strip()
        if system:
            msgs.append({"role": "system", "content": system})
        for item in chat.get("messages") or []:
            mtype = item.get("type") or item.get("role")
            if mtype in ("user", "assistant"):
                msgs.append({"role": mtype, "content": item.get("content") or ""})
            elif mtype == "tool":
                cmd = item.get("command") or ""
                out = item.get("output") or ""
                status = item.get("status") or "ok"
                summary = "$ %s\n[%s]\n%s" % (cmd, status, out) if out else "$ %s\n[%s]" % (cmd, status)
                msgs.append({"role": "tool", "content": summary})
        return msgs

    def _stream_engine(self, payload, chat_id=None):
        data = json.dumps(payload).encode("utf-8")
        req = urllib.request.Request(
            self.engine + "/v1/chat/completions",
            data=data,
            headers={
                "content-type": "application/json",
                "accept": "text/event-stream",
            },
        )
        try:
            upstream = urllib.request.urlopen(req, timeout=600)
        except urllib.error.HTTPError as error:
            out = {
                "error": "engine HTTP %s" % error.code,
                "detail": error.read()[:400].decode(errors="replace"),
            }
            if chat_id:
                out["chat_id"] = chat_id
            self._json(502, out)
            return
        except Exception as error:
            out = {"error": str(error)}
            if chat_id:
                out["chat_id"] = chat_id
            self._json(502, out)
            return

        self.send_response(200)
        self.send_header("content-type", "text/event-stream; charset=utf-8")
        self.send_header("cache-control", "no-cache")
        self.send_header("x-accel-buffering", "no")
        if chat_id:
            self.send_header("x-chat-id", chat_id)
        self.send_header("connection", "close")
        self.end_headers()

        t0 = time.monotonic()
        first_tok = None
        tokens = 0
        answer_parts = []
        aborted = False

        try:
            with upstream as response:
                for raw in response:
                    line = raw.decode("utf-8", "replace").rstrip("\r\n")
                    if not line:
                        continue
                    piece = ""
                    if line.startswith("data: "):
                        body_str = line[6:].strip()
                        if body_str and body_str != "[DONE]":
                            try:
                                parsed = json.loads(body_str)
                                choices = parsed.get("choices") or []
                                delta = (choices[0] or {}).get("delta") if choices else None
                                piece = (delta or {}).get("content") or ""
                            except Exception:
                                piece = ""
                    try:
                        self.wfile.write((line + "\n\n").encode("utf-8"))
                        self.wfile.flush()
                    except (BrokenPipeError, ConnectionResetError, OSError):
                        aborted = True
                        break
                    if piece:
                        if first_tok is None:
                            first_tok = time.monotonic()
                        tokens += 1
                        answer_parts.append(piece)
        except (BrokenPipeError, ConnectionResetError):
            aborted = True
        except Exception as error:
            aborted = True
            print("demo: upstream stream interrupted: %s" % error, flush=True)

        if not aborted:
            try:
                so_err = self.connection.getsockopt(socket.SOL_SOCKET, socket.SO_ERROR)
                if so_err != 0:
                    aborted = True
            except OSError:
                aborted = True

        now_t = time.monotonic()
        total_s = round(now_t - t0, 2)
        ttft_s = round(first_tok - t0, 2) if first_tok is not None else None
        decode_s = (now_t - first_tok) if first_tok is not None else 0.0
        tok_per_sec = round(tokens / max(decode_s, 0.001), 1) if tokens > 0 else 0.0
        stats = {
            "tokens": tokens,
            "ttft_s": ttft_s,
            "tok_per_sec": tok_per_sec,
            "total_s": total_s,
        }
        answer = "".join(answer_parts)

        if chat_id and (answer or not aborted):
            try:
                self.store.append_message(
                    chat_id,
                    "assistant",
                    answer,
                    truncated=aborted,
                    stats=stats,
                )
            except Exception as error:
                print("demo: failed to persist assistant message: %s" % error, flush=True)

        if aborted:
            print("demo: client disconnected mid-stream after %d chunks" % tokens, flush=True)
        else:
            print("demo: stream finished, %d chunks" % tokens, flush=True)

    def do_GET(self):
        path = urllib.parse.urlsplit(self.path).path
        if path in ("/", "/index.html"):
            body = PAGE.encode("utf-8")
            self.send_response(200)
            self.send_header("content-type", "text/html; charset=utf-8")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif path == "/favicon.ico":
            self.send_response(204)
            self.end_headers()
        elif path == "/api/status":
            try:
                models = self._engine("/v1/models", timeout=10)
                ids = [m.get("id") for m in models.get("data", [])]
                self._json(200, {"model": ids[0] if ids else None})
            except Exception as error:
                self._json(503, {"error": str(error)})
        elif path == "/api/models":
            catalogue = load_catalogue(self.models_json_path)
            active_model = None
            context_length = None
            engine_up = False
            try:
                models = self._engine("/v1/models", timeout=1.5)
                data = models.get("data") or []
                engine_up = True
                if data and isinstance(data[0], dict):
                    active_model = data[0].get("id")
                    ctx = data[0].get("context_length")
                    if isinstance(ctx, int) and ctx > 0:
                        context_length = ctx
            except Exception:
                pass
            self._json(200, {
                "models": catalogue,
                "active_model": active_model,
                "configured_path": read_configured_model_path(),
                "context_length": context_length,
                "engine_up": engine_up,
            })
        elif path == "/api/chats":
            self._json(200, {"chats": self.store.list_chats()})
        elif path.startswith("/api/chats/"):
            chat_id = self._parse_chat_id(path)
            try:
                chat = self.store.get(chat_id)
            except ValueError as error:
                self._json(400, {"error": str(error)})
                return
            if chat is None:
                self._json(404, {"error": "chat not found"})
                return
            self._json(200, chat)
        else:
            self._json(404, {"error": "not found"})

    def do_POST(self):
        path = urllib.parse.urlsplit(self.path).path
        if path == "/api/chats":
            try:
                body = self._read_json_body()
                chat = self.store.create(
                    title=body.get("title"),
                    system=body.get("system"),
                    temperature=body.get("temperature"),
                    max_tokens=body.get("max_tokens"),
                    seed=body.get("seed"),
                    model=body.get("model"),
                )
            except ValueError as error:
                self._json(400, {"error": str(error)})
                return
            self._json(201, chat)
            return

        if path == "/api/chat/stream":
            try:
                body = self._read_json_body()
                chat = self.store.prepare_turn(
                    chat_id=body.get("chat_id"),
                    prompt=body.get("prompt"),
                    system=body.get("system") if "system" in body else None,
                    temperature=body.get("temperature") if "temperature" in body else None,
                    max_tokens=body.get("max_tokens") if "max_tokens" in body else None,
                    seed=body.get("seed"),
                    seed_set="seed" in body,
                    model=body.get("model") if "model" in body else None,
                    regenerate=bool(body.get("regenerate")),
                    edit_index=body.get("edit_index") if "edit_index" in body else None,
                )
            except ValueError as error:
                self._json(400, {"error": str(error)})
                return
            if chat is None:
                self._json(404, {"error": "chat not found"})
                return
            payload = {
                "model": chat.get("model") or DEFAULT_MODEL,
                "messages": self._build_upstream_messages(chat),
                "max_tokens": chat["max_tokens"],
                "temperature": chat["temperature"],
                "stream": True,
            }
            if chat.get("seed") is not None:
                payload["seed"] = chat["seed"]
            self._stream_engine(payload, chat_id=chat["id"])
            return

        if path == "/api/chat":
            try:
                body = self._read_json_body()
                prompt = (body.get("prompt") or "").strip()
                if not prompt:
                    self._json(400, {"error": "empty prompt"})
                    return
                msgs = []
                system = str(body.get("system") or "").strip()
                if system:
                    msgs.append({"role": "system", "content": system})
                msgs.append({"role": "user", "content": prompt})
                payload = {
                    "model": body.get("model") or DEFAULT_MODEL,
                    "messages": msgs,
                    "max_tokens": parse_max_tokens(body.get("max_tokens")),
                    "temperature": parse_temperature(body.get("temperature")),
                }
                seed = parse_seed(body.get("seed"))
                if seed is not None:
                    payload["seed"] = seed
                reply = self._engine("/v1/chat/completions", payload)
                choice = (reply.get("choices") or [{}])[0]
                answer = (choice.get("message") or {}).get("content", "")
                usage = reply.get("usage") or {}
                self._json(200, {
                    "answer": answer,
                    "completion_tokens": usage.get("completion_tokens"),
                    "tokens_per_sec": reply.get("tokens_per_sec") or usage.get("tok_per_sec"),
                })
            except ValueError as error:
                self._json(400, {"error": str(error)})
            except urllib.error.HTTPError as error:
                self._json(502, {
                    "error": "engine HTTP %s" % error.code,
                    "detail": error.read()[:400].decode(errors="replace"),
                })
            except Exception as error:
                self._json(502, {"error": str(error)})
            return

        self._json(404, {"error": "not found"})

    def do_PATCH(self):
        path = urllib.parse.urlsplit(self.path).path
        if not path.startswith("/api/chats/"):
            self._json(404, {"error": "not found"})
            return
        chat_id = self._parse_chat_id(path)
        try:
            body = self._read_json_body()
            chat = self.store.update(chat_id, body)
        except ValueError as error:
            self._json(400, {"error": str(error)})
            return
        if chat is None:
            self._json(404, {"error": "chat not found"})
            return
        self._json(200, chat)

    def do_DELETE(self):
        path = urllib.parse.urlsplit(self.path).path
        if not path.startswith("/api/chats/"):
            self._json(404, {"error": "not found"})
            return
        chat_id = self._parse_chat_id(path)
        try:
            deleted = self.store.delete(chat_id)
        except ValueError as error:
            self._json(400, {"error": str(error)})
            return
        if not deleted:
            self._json(404, {"error": "chat not found"})
            return
        self._json(200, {"deleted": chat_id})


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=8081)
    ap.add_argument("--engine", default="http://127.0.0.1:8080")
    args = ap.parse_args()
    Handler.engine = args.engine.rstrip("/")
    srv = ThreadingHTTPServer((args.host, args.port), Handler)
    print("demo: serving on http://%s:%d (engine %s)" % (args.host, args.port, Handler.engine), flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()

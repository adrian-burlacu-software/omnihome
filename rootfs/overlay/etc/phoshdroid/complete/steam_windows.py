"""Observe a single Steam app in the current Omarchy compositor, without capturing its display."""
import json
import os
from pathlib import Path
import re
import socket
import time

CLOSE_GRACE = 8.0
STEAM_GRACE = 4.0
# A generic Steam window appears during updates and before the sign-in panel.
# In a private task allow a normal cold launch to complete behind Home's cover.
PRIVATE_STEAM_GRACE = 40.0
GAME_STABLE = 1.5
REMAP_GRACE = 120.0
STEAM = {"steam", "steam.exe", "steamwebhelper", "steamwebhelper.exe"}
SHELL = {"", "steam", "steam big picture mode", "steam big picture"}
PROMPT = re.compile(
    r"\b(?:sign[ -]?in|log[ -]?in|steam guard|activation|authentication|error|upc\.exe)\b|"
    r"ubisoft ?connect|ubisoft ?game ?launcher|uplay|ea app|rockstar games launcher|"
    r"wine (?:configuration|gecko|mono)|setup wizard", re.I)
# Steam can give the game's class and environment to a separate launcher.
GAME_PROMPT = re.compile(
    r"launcher(?:\.exe)?\b|\b(?:eula|licen[cs]e agreement|steam cloud|cloud conflict|save conflict)\b", re.I)
ADDRESS = re.compile(r"0x[0-9a-fA-F]{1,16}")


def _request(command):
    path = Path(os.environ["XDG_RUNTIME_DIR"]) / "hypr" / os.environ["HYPRLAND_INSTANCE_SIGNATURE"] / ".socket.sock"
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
        sock.settimeout(1)
        sock.connect(str(path))
        sock.sendall(command.encode("ascii"))
        with sock.makefile("rb") as stream:
            data = stream.read(2 * 1024 * 1024 + 1)
            if len(data) > 2 * 1024 * 1024:
                raise ValueError("Compositor reply too large")
            return data


def _clients():
    try:
        rows = json.loads(_request("j/clients"))
        if not isinstance(rows, list):
            return None
        clients = {}
        for w in rows:
            # A bad snapshot is never evidence of a window closing.
            if not isinstance(w, dict) or not ADDRESS.fullmatch(w["address"]) or type(w["mapped"]) is not bool:
                return None
            if not w["mapped"]:
                continue
            if (type(w["pid"]) is not int or not isinstance(w["class"], str)
                    or not isinstance(w["title"], str) or not isinstance(w.get("stableId", ""), str)
                    or not isinstance(w.get("tags", []), list)
                    or not all(isinstance(tag, str) for tag in w.get("tags", []))
                    or not isinstance(w["size"], list) or len(w["size"]) != 2
                    or not all(type(n) is int for n in w["size"])):
                return None
            clients[w["address"], w["pid"], w.get("stableId", "")] = w
        return clients
    except (OSError, ValueError, KeyError, TypeError, RecursionError):
        return None


def _steam_id(pid, appid=None):
    # Steam exports these to native games. Never keep or forward other environment fields.
    if pid <= 0:
        return None if appid is None else False
    try:
        with open(f"/proc/{pid}/environ", "rb") as env:
            data = b"\0" + env.read(128 * 1024 + 1)
            if appid is None:
                # For Desktop exit, an unreadable or truncated record is
                # inconclusive. Only an explicit negative permits handoff.
                if len(data) > 128 * 1024 + 1:
                    return None
                return bool(re.search(rb"\x00Steam(?:App|Game)Id=[1-9][0-9]*\x00", data))
            return any(f"\0{key}={appid}\0".encode("ascii") in data for key in ("SteamGameId", "SteamAppId"))
    except OSError:
        return None if appid is None else False


def _preferred(active, candidates):
    def area(key):
        width, height = candidates[key]["size"]
        return width * height

    return active if active in candidates else max(candidates, key=area)


def _prompt(w, *, contained=False):
    if contained and (GAME_PROMPT.search(w["title"]) or GAME_PROMPT.search(w["class"])):
        return True
    return bool(PROMPT.search(w["title"]) or PROMPT.search(w["class"]) or (
        w["class"].lower() in STEAM and w["title"].strip().lower() not in SHELL))


def _present(w, active):
    # Use only validated addresses and an integer PID. Recheck the target and
    # foreground together inside Hyprland in case a dialog opened after our poll.
    guard = f'a and a.address == "{active["address"]}"' if active else "not a"
    _request(f'/eval local w = hl.get_window("address:{w["address"]}") '
             'local a = hl.get_active_window() '
             f'if w and w.pid == {w["pid"]} and w.mapped and not w.hidden and {guard} then '
             'if not w.active then hl.dispatch(hl.dsp.focus({window = w})) end '
             'if w.active and (w.fullscreen or 0) < 2 then '
             'hl.dispatch(hl.dsp.window.fullscreen({mode = "fullscreen", action = "set", window = w})) '
             'end end')


class Watch:
    """Snapshot before launch, then poll. No IPC failure can advance the close timer."""

    def __init__(self, appid, *, contained=False):
        if not re.fullmatch("[1-9][0-9]{0,9}", appid) or int(appid) > 4294967295:
            raise ValueError("Invalid Steam app ID")
        self.appid = appid
        self.contained = contained
        self.candidate = None
        self.last_pid = None
        self.before = set(_clients() or ())
        self.steam_since = None
        self.native = {}
        self.presented = set()
        self.running = False
        self.missing = None

    def _game(self, key, w):
        cls = w["class"].lower()
        if cls in STEAM or _prompt(w, contained=self.contained):
            return False
        # Browsers, terminals and launchers started by the game can inherit its ID.
        tags = set(w.get("tags", ()))
        if tags & {"chromium-based-browser", "firefox-based-browser", "terminal"}:
            return False
        if cls.startswith("steam_app_"):
            return cls == "steam_app_" + self.appid
        if key in self.before and not tags & {"steam-game", "game"}:
            return False
        # A newly mapped native window can race its first /proc read. Allow
        # one retry in the private task without continuously reading a PID.
        if key not in self.native:
            self.native[key] = _steam_id(w["pid"], self.appid) or (None if self.contained else False)
        elif self.native[key] is None:
            self.native[key] = _steam_id(w["pid"], self.appid)
        return self.native[key]

    def _private(self, active, front, games, candidates):
        now = time.monotonic()
        pending = "transition" if self.running else "waiting"
        shell = front and front["class"].lower() in STEAM and not _prompt(front, contained=True)
        if not shell:
            self.steam_since = None
        elif self.steam_since is None:
            self.steam_since = now
        if shell and not self.running and now - self.steam_since >= PRIVATE_STEAM_GRACE:
            # Leave generic login views accessible while an unfocused game
            # is still being confirmed. A late game can still take focus.
            pending = "prompt"
        # Even between game windows the focused client may be a sign-in,
        # licence or save dialog. Never fullscreen through it or time it out.
        if front and not shell and (active not in games or (
                active not in candidates and front.get("acceptsInput"))):
            self.candidate = self.missing = None
            return "prompt"

        if candidates and (not front or shell or active in candidates):
            self.missing = None
            key = _preferred(active, candidates)
            w = candidates[key]
            if key in self.presented:
                self.candidate = None
                self.last_pid = w["pid"]
                return "prompt" if shell else "running"
            # A splash can use the same app ID as the eventual game. Never
            # start the post-game close timer for a transient first surface.
            if self.candidate != key:
                self.candidate = key
                self.candidate_since = now
            if now - self.candidate_since < GAME_STABLE:
                return pending
            try:
                _present(w, front)
            except (OSError, ValueError, KeyError):
                self.candidate = None
                return "unavailable"
            if active != key:
                # The Lua guard can decline a focus change. Verify on a later
                # snapshot before reporting play or allowing a close request.
                self.candidate_since = now
                return pending
            self.presented.add(key)
            self.last_pid = w["pid"]
            self.running = True
            return "running"

        self.candidate = None
        if self.presented.intersection(games):
            # A minimized game remains alive. Don't count a never-presented,
            # hidden helper left over after the actual game window closed.
            self.missing = None
            return "prompt" if shell else "running"
        if self.running:
            if self.missing is None:
                self.missing = now
            gap = now - self.missing
            # Wine can spend a long time recreating a window. Only extend
            # the short exit delay for the last game's own live process.
            if gap < CLOSE_GRACE or (gap < REMAP_GRACE and _steam_id(self.last_pid, self.appid)):
                return "transition"
            return "closed"
        return pending

    def poll(self):
        clients = _clients()
        if clients is None or (self.contained and any(
                type(w.get("focusHistoryID")) is not int or
                any(type(w.get(field)) is not bool for field in ("visible", "hidden", "acceptsInput"))
                for w in clients.values())):
            self.candidate = self.missing = None
            return "unavailable"
        self.native = {key: value for key, value in self.native.items() if key in clients}
        self.presented.intersection_update(clients)
        active = next((key for key, w in clients.items()
                       if w.get("focusHistoryID") == 0 and w.get("visible") and not w.get("hidden")), None)
        front = clients.get(active)
        games = {key: w for key, w in clients.items() if self._game(key, w)}
        candidates = {k: w for k, w in games.items()
                      if (not self.contained or w["visible"]) and not w.get("hidden") and w.get("acceptsInput")
                      and w["size"][0] >= 320 and w["size"][1] >= 180}
        if self.contained:
            return self._private(active, front, games, candidates)
        steam = front and front["class"].lower() in STEAM
        dialog = front and _prompt(front)
        if dialog and (steam or front["class"].lower() == "steam_app_" + self.appid
                       or active in self.presented):
            # A splash may hand off to a login panel before the real game.
            self.missing = None
            return "prompt"
        # An unrelated window left open after playing must not block the return
        # to Android. Allow a splash to disappear and a new game surface to map.
        if self.running and not games:
            now = time.monotonic()
            if self.missing is None:
                self.missing = now
            return "closed" if now - self.missing >= CLOSE_GRACE else "transition"
        self.missing = None
        # A launcher can have the same steam_app_ class as the eventual game.
        # Do not take focus from a dialog or a newly focused, unidentified app.
        if dialog or (front and not steam and active not in games and active not in self.before):
            return "prompt"
        # The updater and some sign-in views have the same generic Steam title.
        if steam and active not in self.before and not games:
            now = time.monotonic()
            if self.steam_since is None:
                self.steam_since = now
            if now - self.steam_since >= STEAM_GRACE:
                return "prompt"
        else:
            self.steam_since = None
        if games:
            if active in games and active not in candidates:
                return "prompt"
            if candidates:
                key = _preferred(active, candidates)
                w = candidates[key]
                if key not in self.presented and (not self.running or active == key):
                    try:
                        _present(w, front)
                    except (OSError, ValueError, KeyError):
                        return "unavailable"
                    self.presented.add(key)
                if w.get("visible"):
                    self.running = True
        return "running" if self.running else "waiting"

#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Backend helper for the Omdroid App Store (omdroid.store).

Reads Arch ARM / Omarchy pacman sync & local databases, optional AppStream
metadata, desktop entries, and curated ARM64 apps/web apps without requiring
systemd, PackageKit, or Flatpak. Package installs/removals/upgrades run through
Omdroid's passwordless `sudo` broker (non-TTY pipe) or `yay` for AUR, streaming
NDJSON progress events to stdout.
"""
import argparse
import fcntl
import gzip
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True

HERE = Path(__file__).resolve().parent
CATALOG_PATH = HERE / "catalog.json"

PKG_RE = re.compile(r"^[a-z0-9@._+][a-z0-9@._+-]{0,127}$")
URL_RE = re.compile(r"^https?://[^\s\x00-\x1f\x7f]+$", re.I)
ICON_RE = re.compile(r"^[^\s\x00-\x1f\x7f]{1,256}$")

PROTECTED_PACKAGES = frozenset({
    "omdroid-graphics-runtime",
    "hyprland",
    "aquamarine",
    "quickshell",
    "cage",
    "mesa",
    "glibc",
    "bash",
    "coreutils",
    "pacman",
    "pacman-contrib",
    "python",
    "dbus",
    "systemd-libs",
    "filesystem",
    "base",
    "omarchy-keyring",
    "archlinux-keyring",
    "archlinuxarm-keyring",
})

REPOS = ("omarchy", "extra", "core")


def _home():
    return Path(os.environ.get("HOME") or str(Path.home()))


def _pacman_db():
    return Path(os.environ.get("OMDROID_STORE_PACMAN_DB") or "/var/lib/pacman")


def _cache_dir():
    base = os.environ.get("OMDROID_STORE_CACHE")
    if base:
        return Path(base)
    xdg = os.environ.get("XDG_CACHE_HOME") or str(_home() / ".cache")
    return Path(xdg) / "omdroid-store"


def _lock_path():
    custom = os.environ.get("OMDROID_STORE_LOCK")
    if custom:
        return Path(custom)
    runtime = os.environ.get("XDG_RUNTIME_DIR") or "/tmp"
    return Path(runtime) / "omdroid-store.lock"


def _app_dirs():
    custom = os.environ.get("OMDROID_STORE_APP_DIRS")
    if custom:
        return [Path(p) for p in custom.split(":") if p]
    data_home = Path(os.environ.get("XDG_DATA_HOME") or str(_home() / ".local/share"))
    return [
        data_home / "applications",
        Path("/usr/local/share/applications"),
        Path("/usr/share/applications"),
    ]


def emit(event):
    sys.stdout.write(json.dumps(event, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def valid_pkg(name):
    return isinstance(name, str) and bool(PKG_RE.fullmatch(name)) and not name.startswith("-")


def valid_webapp_name(name):
    if not isinstance(name, str):
        return False
    clean = name.strip()
    if not clean or len(clean) > 80:
        return False
    if "/" in clean or ".." in clean or re.search(r"[\x00-\x1f\x7f]", clean):
        return False
    return True


def normalize_url(url):
    text = str(url or "").strip()
    if not text:
        return None
    if not re.match(r"^https?://", text, re.I):
        text = "https://" + text
    if not URL_RE.fullmatch(text):
        return None
    return text


# ---------------------------------------------------------------- pacman DBs


def parse_desc(text):
    """Parse one pacman `desc` file into a dict of section -> list[str]."""
    sections = {}
    current = None
    for raw in text.splitlines():
        line = raw.strip()
        if line.startswith("%") and line.endswith("%") and len(line) > 2:
            current = line[1:-1]
            sections.setdefault(current, [])
        elif current is not None and line:
            sections[current].append(line)
    return sections


def _first(sections, key, default=""):
    vals = sections.get(key)
    return vals[0] if vals else default


def _int(sections, key, default=0):
    try:
        return int(_first(sections, key, "0"))
    except ValueError:
        return default


def read_local_packages(db_root):
    """Return {pkg_name: metadata_dict} from /var/lib/pacman/local/*/desc."""
    local_dir = db_root / "local"
    pkgs = {}
    if not local_dir.is_dir():
        return pkgs
    for entry in local_dir.iterdir():
        if not entry.is_dir():
            continue
        desc = entry / "desc"
        if not desc.is_file():
            continue
        try:
            sec = parse_desc(desc.read_text(encoding="utf-8", errors="replace"))
        except OSError:
            continue
        name = _first(sec, "NAME")
        if not name:
            continue
        pkgs[name] = {
            "id": name,
            "name": name,
            "version": _first(sec, "VERSION"),
            "description": _first(sec, "DESC"),
            "url": _first(sec, "URL"),
            "installedSize": _int(sec, "SIZE"),
            "explicit": _first(sec, "REASON", "0") == "0",
            "installed": True,
        }
    return pkgs


def _open_sync_tar(db_path):
    """Open a pacman sync DB tarball (.gz, .xz, .zst, or raw .tar)."""
    try:
        return tarfile.open(db_path, "r:*")
    except tarfile.ReadError:
        zstd = shutil.which("zstd")
        if zstd:
            proc = subprocess.run([zstd, "-dc", str(db_path)], capture_output=True, timeout=30)
            if proc.returncode == 0:
                return tarfile.open(fileobj=io.BytesIO(proc.stdout), mode="r:")
        raise


def _sync_db_signature(db_root):
    sig = []
    sync_dir = db_root / "sync"
    for repo in REPOS:
        p = sync_dir / f"{repo}.db"
        try:
            st = p.stat()
            sig.append([repo, st.st_size, st.st_mtime_ns])
        except OSError:
            sig.append([repo, 0, 0])
    return sig


def read_sync_packages(db_root, refresh=False):
    """Return {pkg_name: metadata_dict} from sync DBs, cached by DB mtime/size."""
    cache_file = _cache_dir() / "repo-index-v1.json"
    sig = _sync_db_signature(db_root)
    if not refresh and cache_file.is_file():
        try:
            cached = json.loads(cache_file.read_text(encoding="utf-8"))
            if cached.get("version") == 1 and cached.get("sig") == sig and isinstance(cached.get("packages"), dict):
                return cached["packages"]
        except (OSError, ValueError):
            pass

    pkgs = {}
    sync_dir = db_root / "sync"
    # Read lowest-priority repo first so `omarchy` overrides `extra` overrides `core`.
    for repo in reversed(REPOS):
        db_path = sync_dir / f"{repo}.db"
        if not db_path.is_file():
            continue
        try:
            with _open_sync_tar(db_path) as tf:
                for member in tf.getmembers():
                    if not member.isfile() or not member.name.endswith("/desc"):
                        continue
                    fh = tf.extractfile(member)
                    if fh is None:
                        continue
                    sec = parse_desc(fh.read().decode("utf-8", errors="replace"))
                    name = _first(sec, "NAME")
                    if not name:
                        continue
                    pkgs[name] = {
                        "id": name,
                        "name": name,
                        "version": _first(sec, "VERSION"),
                        "description": _first(sec, "DESC"),
                        "url": _first(sec, "URL"),
                        "repo": repo,
                        "downloadSize": _int(sec, "CSIZE"),
                        "installedSize": _int(sec, "ISIZE"),
                        "depends": sec.get("DEPENDS", [])[:16],
                    }
        except (OSError, tarfile.TarError, subprocess.SubprocessError):
            continue

    try:
        cache_file.parent.mkdir(parents=True, exist_ok=True)
        tmp = cache_file.with_suffix(f".tmp.{os.getpid()}")
        tmp.write_text(json.dumps({"version": 1, "sig": sig, "packages": pkgs}, separators=(",", ":")), encoding="utf-8")
        os.replace(tmp, cache_file)
    except OSError:
        pass
    return pkgs


# ---------------------------------------------------------------- AppStream (optional)


def read_appstream_enrichment():
    """Optionally enrich package display names & summaries from AppStream XML."""
    info = {}
    roots = []
    custom = os.environ.get("OMDROID_STORE_APPSTREAM_DIR")
    if custom:
        roots.append(Path(custom))
    else:
        roots.extend([Path("/usr/share/swcatalog/xml"), Path("/usr/share/metainfo")])

    for root in roots:
        if not root.is_dir():
            continue
        for path in sorted(root.iterdir()):
            if not path.is_file():
                continue
            name_lower = path.name.lower()
            if not (name_lower.endswith(".xml") or name_lower.endswith(".xml.gz")):
                continue
            try:
                raw = gzip.decompress(path.read_bytes()) if name_lower.endswith(".xml.gz") else path.read_bytes()
                doc = ET.fromstring(raw)
            except (OSError, ET.ParseError, EOFError):
                continue
            components = doc.findall(".//component") if doc.tag != "component" else [doc]
            for comp in components:
                pkg = (comp.findtext("pkgname") or "").strip()
                if not pkg:
                    continue
                display = (comp.findtext("name") or "").strip()
                summary = (comp.findtext("summary") or "").strip()
                if display or summary:
                    info[pkg] = {"displayName": display, "summary": summary}
    return info


# ---------------------------------------------------------------- desktop entries & web apps


def read_desktop_entries():
    """Scan XDG applications dirs; return (desktop_by_exec_or_id, installed_webapps)."""
    by_token = {}
    webapps = {}
    for app_dir in _app_dirs():
        if not app_dir.is_dir():
            continue
        for entry_file in sorted(app_dir.glob("*.desktop")):
            if not entry_file.is_file():
                continue
            data = {}
            in_group = False
            try:
                for raw in entry_file.read_text(encoding="utf-8", errors="replace").splitlines():
                    line = raw.strip()
                    if not line or line.startswith("#"):
                        continue
                    if line.startswith("["):
                        in_group = line == "[Desktop Entry]"
                        continue
                    if in_group and "=" in line:
                        k, v = line.split("=", 1)
                        k = k.strip()
                        if "[" not in k and k not in data:
                            data[k] = v.strip()
            except OSError:
                continue
            if data.get("NoDisplay", "").lower() == "true" or data.get("Hidden", "").lower() == "true":
                continue
            desktop_id = entry_file.stem
            exec_line = data.get("Exec", "")
            name = data.get("Name", desktop_id)
            icon = data.get("Icon", "")
            # Index by stem, lowercase stem, and first non-wrapper executable token.
            by_token.setdefault(desktop_id, desktop_id)
            by_token.setdefault(desktop_id.lower(), desktop_id)
            if exec_line:
                first_word = os.path.basename(exec_line.split()[0])
                if first_word and first_word not in ("env", "sh", "bash", "setsid", "uwsm-app", "omarchy-launch-webapp", "omarchy-launch-tui"):
                    by_token.setdefault(first_word.lower(), desktop_id)
            # Detect installed Web Apps.
            url_match = None
            if "omarchy-launch-webapp" in exec_line:
                m = re.search(r"https?://[^\s'\"]+", exec_line)
                if m:
                    url_match = m.group(0)
            elif "--app=" in exec_line:
                m = re.search(r"--app=['\"]?(https?://[^\s'\"]+)", exec_line)
                if m:
                    url_match = m.group(1)
            if url_match:
                webapps[name.lower()] = {
                    "id": "webapp:" + desktop_id.lower(),
                    "name": name,
                    "desktopId": desktop_id,
                    "url": url_match,
                    "icon": icon,
                    "kind": "webapp",
                    "installed": True,
                    "path": str(entry_file),
                }
    return by_token, webapps


def link_webapp_icon(name):
    """Ensure a newly created web app's PNG icon is symlinked into hicolor immediately."""
    data_home = Path(os.environ.get("XDG_DATA_HOME") or str(_home() / ".local/share"))
    apps_dir = data_home / "applications"
    desktop = apps_dir / f"{name}.desktop"
    png = apps_dir / "icons" / f"{name}.png"
    if not desktop.is_file() or not png.is_file():
        return
    icon = ""
    try:
        for line in desktop.read_text(encoding="utf-8", errors="replace").splitlines():
            if line.startswith("Icon="):
                icon = line[5:].strip()
                break
    except OSError:
        return
    if not icon or "/" in icon or " " in icon:
        return
    hicolor_dir = data_home / "icons/hicolor/512x512/apps"
    dst = hicolor_dir / f"{icon}.png"
    try:
        if dst.is_symlink():
            if os.readlink(dst) != str(png):
                dst.unlink()
                dst.symlink_to(png)
        elif not dst.exists():
            hicolor_dir.mkdir(parents=True, exist_ok=True)
            dst.symlink_to(png)
    except OSError:
        pass


# ---------------------------------------------------------------- catalog / search / updates


def _load_curated():
    try:
        return json.loads(CATALOG_PATH.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {"categories": [], "featured": [], "webapps": []}


def _resolve_desktop_id(pkg_id, desktop_candidates, desktop_map):
    for cand in desktop_candidates or []:
        if cand in desktop_map:
            return desktop_map[cand]
        if cand.lower() in desktop_map:
            return desktop_map[cand.lower()]
    if pkg_id in desktop_map:
        return desktop_map[pkg_id]
    if pkg_id.lower() in desktop_map:
        return desktop_map[pkg_id.lower()]
    return ""


def _infer_category(pkg_id, desc):
    text = (pkg_id + " " + desc).lower()
    if any(k in text for k in ("browser", "firefox", "chromium", "brave", "chat", "mail", "telegram", "matrix")):
        return "browsers"
    if any(k in text for k in ("gimp", "inkscape", "krita", "blender", "photo", "draw", "svg", "vector", "video edit")):
        return "creative"
    if any(k in text for k in ("video", "audio", "music", "player", "mpv", "vlc", "image viewer", "media")):
        return "media"
    if any(k in text for k in ("compiler", "editor", "git", "python", "rust", "go ", "debug", "terminal", "shell", "sdk", "lsp")):
        return "developer"
    if any(k in text for k in ("office", "pdf", "document", "markdown", "note", "calc", "calendar", "writer")):
        return "productivity"
    return "utilities"


def cmd_catalog(args):
    db_root = _pacman_db()
    curated = _load_curated()
    local_pkgs = read_local_packages(db_root)
    sync_pkgs = read_sync_packages(db_root, refresh=args.refresh)
    appstream = read_appstream_enrichment()
    desktop_map, installed_webapps = read_desktop_entries()

    featured_ids = set()
    featured_items = []
    for entry in curated.get("featured", []):
        pkg_id = entry["id"]
        featured_ids.add(pkg_id)
        sync = sync_pkgs.get(pkg_id, {})
        loc = local_pkgs.get(pkg_id)
        as_meta = appstream.get(pkg_id, {})
        installed = loc is not None
        desktop_id = _resolve_desktop_id(pkg_id, entry.get("desktopIds"), desktop_map) if installed else ""
        featured_items.append({
            "id": pkg_id,
            "name": entry.get("name") or as_meta.get("displayName") or pkg_id,
            "summary": entry.get("summary") or as_meta.get("summary") or sync.get("description") or (loc or {}).get("description", ""),
            "description": sync.get("description") or (loc or {}).get("description") or entry.get("summary", ""),
            "category": entry.get("category", "utilities"),
            "glyph": entry.get("glyph", "󰏖"),
            "repo": sync.get("repo") or entry.get("repo", "extra"),
            "version": (loc or sync).get("version", ""),
            "availableVersion": sync.get("version", ""),
            "url": (loc or sync).get("url", ""),
            "downloadSize": sync.get("downloadSize", 0),
            "installedSize": (loc or sync).get("installedSize", 0),
            "depends": sync.get("depends", []),
            "installed": installed,
            "desktopId": desktop_id,
            "featured": True,
            "protected": pkg_id in PROTECTED_PACKAGES,
            "kind": "package",
            "available": bool(sync) or installed,
        })

    # Merge curated web apps + user's installed custom web apps.
    webapps_list = []
    seen_webapps = set()
    for wa in curated.get("webapps", []):
        key = wa["name"].lower()
        seen_webapps.add(key)
        inst = installed_webapps.get(key)
        webapps_list.append({
            "id": "webapp:" + key,
            "name": wa["name"],
            "url": (inst or wa)["url"],
            "icon": wa.get("icon", ""),
            "category": wa.get("category", "browsers"),
            "glyph": wa.get("glyph", "󰖟"),
            "summary": wa.get("summary", wa["url"]),
            "description": wa.get("summary", wa["url"]),
            "installed": inst is not None,
            "desktopId": inst["desktopId"] if inst else "",
            "featured": True,
            "kind": "webapp",
        })
    for key, inst in sorted(installed_webapps.items()):
        if key in seen_webapps:
            continue
        webapps_list.append({
            "id": inst["id"],
            "name": inst["name"],
            "url": inst["url"],
            "icon": inst.get("icon", ""),
            "category": "browsers",
            "glyph": "󰖟",
            "summary": inst["url"],
            "description": inst["url"],
            "installed": True,
            "desktopId": inst["desktopId"],
            "featured": False,
            "kind": "webapp",
        })

    # Installed list: installed featured + installed web apps + installed explicit/desktop packages.
    installed_items = []
    seen_inst = set()
    for item in featured_items:
        if item["installed"]:
            installed_items.append(item)
            seen_inst.add(item["id"])
    for wa in webapps_list:
        if wa["installed"]:
            installed_items.append(wa)
            seen_inst.add(wa["id"])
    for pkg_id, loc in sorted(local_pkgs.items()):
        if pkg_id in seen_inst:
            continue
        desktop_id = _resolve_desktop_id(pkg_id, None, desktop_map)
        if not desktop_id and not loc.get("explicit"):
            continue
        sync = sync_pkgs.get(pkg_id, {})
        as_meta = appstream.get(pkg_id, {})
        installed_items.append({
            "id": pkg_id,
            "name": as_meta.get("displayName") or pkg_id,
            "summary": as_meta.get("summary") or loc.get("description", ""),
            "description": loc.get("description", ""),
            "category": _infer_category(pkg_id, loc.get("description", "")),
            "glyph": "󰀻" if desktop_id else "󰏖",
            "repo": sync.get("repo", "local"),
            "version": loc.get("version", ""),
            "availableVersion": sync.get("version", ""),
            "url": loc.get("url", ""),
            "downloadSize": sync.get("downloadSize", 0),
            "installedSize": loc.get("installedSize", 0),
            "depends": sync.get("depends", []),
            "installed": True,
            "desktopId": desktop_id,
            "featured": False,
            "protected": pkg_id in PROTECTED_PACKAGES,
            "kind": "package",
        })

    payload = {
        "categories": curated.get("categories", []),
        "featured": featured_items,
        "webapps": webapps_list,
        "installed": installed_items,
        "repoCount": len(sync_pkgs),
        "installedCount": len(local_pkgs),
        "graphicsGuard": "omdroid-graphics-runtime" in local_pkgs,
        "aurAvailable": bool(shutil.which(os.environ.get("OMDROID_STORE_YAY") or "yay")),
    }
    sys.stdout.write(json.dumps(payload, ensure_ascii=False) + "\n")
    return 0


def _aur_search(query, limit):
    base = os.environ.get("OMDROID_STORE_AUR_URL") or "https://aur.archlinux.org/rpc/v5/search/"
    url = base.rstrip("/") + "/" + urllib.parse.quote(query, safe="") + "?by=name-desc"
    req = urllib.request.Request(url, headers={"User-Agent": "omdroid-store/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=8) as resp:
            raw = resp.read(512 * 1024)
        data = json.loads(raw.decode("utf-8", errors="replace"))
    except (urllib.error.URLError, TimeoutError, OSError, ValueError) as exc:
        return [], f"AUR search failed: {exc}"
    results = []
    for row in (data.get("results") or [])[:limit]:
        name = str(row.get("Name") or "")
        if not valid_pkg(name):
            continue
        results.append({
            "id": name,
            "name": name,
            "version": str(row.get("Version") or ""),
            "summary": str(row.get("Description") or ""),
            "description": str(row.get("Description") or ""),
            "url": str(row.get("URL") or ""),
            "repo": "aur",
            "source": "aur",
            "votes": int(row.get("NumVotes") or 0),
            "popularity": float(row.get("Popularity") or 0.0),
            "outOfDate": bool(row.get("OutOfDate")),
            "aurWarning": True,
            "category": _infer_category(name, str(row.get("Description") or "")),
            "glyph": "󰣇",
            "kind": "package",
        })
    results.sort(key=lambda r: (-r["votes"], r["name"]))
    return results, ""


def cmd_search(args):
    query = (args.query or "").strip()
    q = query.lower()
    limit = max(1, min(200, int(args.limit)))
    db_root = _pacman_db()
    local_pkgs = read_local_packages(db_root)
    sync_pkgs = read_sync_packages(db_root, refresh=False)
    appstream = read_appstream_enrichment()
    desktop_map, _ = read_desktop_entries()

    results = []
    warning = ""

    if args.source in ("all", "repo"):
        scored = []
        for pkg_id, sync in sync_pkgs.items():
            desc = sync.get("description", "")
            as_meta = appstream.get(pkg_id, {})
            dname = as_meta.get("displayName") or pkg_id
            summary = as_meta.get("summary") or desc
            if q:
                id_l = pkg_id.lower()
                dn_l = dname.lower()
                s_l = (summary + " " + desc).lower()
                if id_l == q or dn_l == q:
                    score = 1000
                elif id_l.startswith(q) or dn_l.startswith(q):
                    score = 700
                elif q in id_l or q in dn_l:
                    score = 450
                elif q in s_l:
                    score = 150
                else:
                    continue
            else:
                score = 200 if sync.get("repo") == "omarchy" else 100
            if sync.get("repo") == "omarchy":
                score += 40
            if pkg_id in local_pkgs:
                score += 20
            scored.append((score, pkg_id, sync, dname, summary))
        scored.sort(key=lambda t: (-t[0], t[1]))
        for _, pkg_id, sync, dname, summary in scored[:limit]:
            installed = pkg_id in local_pkgs
            results.append({
                "id": pkg_id,
                "name": dname,
                "version": (local_pkgs[pkg_id] if installed else sync).get("version", ""),
                "availableVersion": sync.get("version", ""),
                "summary": summary,
                "description": sync.get("description", ""),
                "url": sync.get("url", ""),
                "repo": sync.get("repo", "extra"),
                "downloadSize": sync.get("downloadSize", 0),
                "installedSize": sync.get("installedSize", 0),
                "depends": sync.get("depends", []),
                "category": _infer_category(pkg_id, summary),
                "glyph": "󰣇" if sync.get("repo") == "omarchy" else "󰏖",
                "installed": installed,
                "desktopId": _resolve_desktop_id(pkg_id, None, desktop_map) if installed else "",
                "protected": pkg_id in PROTECTED_PACKAGES,
                "kind": "package",
            })

    if args.source == "aur":
        if len(query) < 2:
            warning = "Type at least 2 characters to search the AUR."
        else:
            aur_rows, aur_err = _aur_search(query, limit)
            if aur_err:
                warning = aur_err
            for row in aur_rows:
                row["installed"] = row["id"] in local_pkgs
                if row["installed"]:
                    row["desktopId"] = _resolve_desktop_id(row["id"], None, desktop_map)
                row["protected"] = row["id"] in PROTECTED_PACKAGES
                results.append(row)

    sys.stdout.write(json.dumps({"query": query, "source": args.source, "results": results, "warning": warning}, ensure_ascii=False) + "\n")
    return 0


def cmd_updates(_args):
    db_root = _pacman_db()
    local_pkgs = read_local_packages(db_root)
    sync_pkgs = read_sync_packages(db_root, refresh=False)
    graphics_guard = "omdroid-graphics-runtime" in local_pkgs
    checker = os.environ.get("OMDROID_STORE_CHECKUPDATES") or shutil.which("checkupdates")
    updates = []
    warning = ""

    if checker:
        try:
            proc = subprocess.run([checker], capture_output=True, text=True, timeout=60)
            # checkupdates exits 2 when there are 0 updates, 0 when updates exist.
            if proc.returncode in (0, 2):
                for line in proc.stdout.splitlines():
                    parts = line.split()
                    if len(parts) >= 4 and parts[2] == "->":
                        pkg = parts[0]
                        sync = sync_pkgs.get(pkg, {})
                        updates.append({
                            "id": pkg,
                            "name": pkg,
                            "currentVersion": parts[1],
                            "availableVersion": parts[3],
                            "version": parts[1],
                            "repo": sync.get("repo", "extra"),
                            "description": (local_pkgs.get(pkg) or sync).get("description", ""),
                            "summary": f"{parts[1]} → {parts[3]}",
                            "installed": True,
                            "hasUpdate": True,
                            "protected": pkg in PROTECTED_PACKAGES,
                            "glyph": "󰚰",
                            "kind": "package",
                        })
            else:
                warning = (proc.stderr or proc.stdout or f"checkupdates exited {proc.returncode}").strip()
        except (OSError, subprocess.SubprocessError) as exc:
            warning = f"Could not check for updates: {exc}"
    else:
        warning = "checkupdates (pacman-contrib) is not installed."

    sys.stdout.write(json.dumps({
        "updates": updates,
        "count": len(updates),
        "graphicsGuard": graphics_guard,
        "warning": warning,
    }, ensure_ascii=False) + "\n")
    return 0


# ---------------------------------------------------------------- transactions


class StoreLock:
    def __init__(self, path):
        self.path = path
        self.fh = None

    def __enter__(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.fh = open(self.path, "w", encoding="utf-8")
        try:
            fcntl.flock(self.fh.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            self.fh.close()
            self.fh = None
            raise RuntimeError("Another App Store operation is already running.")
        self.fh.write(f"{os.getpid()}\n")
        self.fh.flush()
        return self

    def __exit__(self, *_exc):
        if self.fh is not None:
            try:
                fcntl.flock(self.fh.fileno(), fcntl.LOCK_UN)
                self.fh.close()
            except OSError:
                pass


def _parse_pacman_progress(line):
    """Map pacman/yay output lines to user-friendly (phase, progress) hints."""
    low = line.lower()
    if "synchronizing package databases" in low:
        return "Refreshing package lists…", 10
    if "resolving dependencies" in low or "looking for conflicting" in low:
        return "Resolving dependencies…", 20
    if "retrieving packages" in low or "downloading" in low:
        return "Downloading packages…", 40
    if "checking keyring" in low or "checking package integrity" in low:
        return "Verifying signatures…", 60
    if "loading package files" in low or "checking for file conflicts" in low:
        return "Checking files…", 70
    if "installing " in low or "upgrading " in low or "removing " in low:
        return line.strip()[:80], 82
    if "running post-transaction hooks" in low:
        return "Finishing hooks…", 92
    pct = re.search(r"\((\d+)/(\d+)\)", line)
    if pct:
        done, total = int(pct.group(1)), int(pct.group(2))
        if total > 0 and done <= total:
            return None, min(95, 35 + int(55 * done / total))
    return None, None


def _run_streaming(argv, start_phase):
    emit({"type": "phase", "phase": start_phase, "progress": 5})
    try:
        proc = subprocess.Popen(
            argv,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            bufsize=1,
        )
    except OSError as exc:
        emit({"type": "error", "message": f"Failed to start {argv[0]}: {exc}"})
        return 1

    last_lines = []
    assert proc.stdout is not None
    for raw in proc.stdout:
        line = raw.rstrip("\r\n")
        if not line:
            continue
        last_lines.append(line)
        if len(last_lines) > 12:
            last_lines.pop(0)
        emit({"type": "log", "line": line})
        phase, pct = _parse_pacman_progress(line)
        if phase is not None or pct is not None:
            ev = {"type": "progress"}
            if phase is not None:
                ev["message"] = phase
            if pct is not None:
                ev["progress"] = pct
            emit(ev)
    rc = proc.wait()
    if rc != 0:
        detail = next((l for l in reversed(last_lines) if "error:" in l.lower() or "refused" in l.lower()), last_lines[-1] if last_lines else f"exit code {rc}")
        emit({"type": "error", "message": detail, "code": rc})
        return rc
    return 0


def _sudo_bin():
    return os.environ.get("OMDROID_STORE_SUDO") or shutil.which("sudo") or "/usr/local/bin/sudo"


def _pacman_bin():
    return os.environ.get("OMDROID_STORE_PACMAN") or "pacman"


def _yay_bin():
    return os.environ.get("OMDROID_STORE_YAY") or shutil.which("yay") or "yay"


def _refresh_home_catalog():
    """Best-effort refresh of Omdroid Home's live Linux catalog after mutations."""
    runtime = Path(os.environ.get("OMDROID_STORE_HOME_RUNTIME") or "/tmp/omarchy-runtime")
    helper = Path(os.environ.get("OMDROID_STORE_HOME_APP") or "/etc/phoshdroid/complete/home-app.py")
    if runtime.is_symlink() or not runtime.is_dir() or not helper.is_file():
        return
    env = os.environ.copy()
    env["XDG_RUNTIME_DIR"] = str(runtime)
    try:
        subprocess.run(
            [sys.executable, str(helper), "--publish"],
            env=env,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            timeout=15,
            check=False,
        )
    except (OSError, subprocess.SubprocessError):
        pass


def cmd_install(args):
    pkg = args.package
    if not valid_pkg(pkg):
        emit({"type": "error", "message": f"Invalid package name: {pkg}"})
        return 2
    try:
        with StoreLock(_lock_path()):
            if args.source == "aur":
                argv = [_yay_bin(), "-S", "--noconfirm", "--needed", "--", pkg]
                rc = _run_streaming(argv, f"Building {pkg} from AUR…")
            else:
                flags = ["-Sy" if args.refresh_db else "-S", "--noconfirm", "--needed", "--", pkg]
                argv = [_sudo_bin(), _pacman_bin(), *flags]
                rc = _run_streaming(argv, f"Installing {pkg}…")
            if rc != 0:
                return rc
            _refresh_home_catalog()
            desktop_map, _ = read_desktop_entries()
            desktop_id = _resolve_desktop_id(pkg, None, desktop_map)
            emit({"type": "done", "message": f"Installed {pkg}", "package": pkg, "desktopId": desktop_id})
            return 0
    except RuntimeError as exc:
        emit({"type": "error", "message": str(exc)})
        return 1


def cmd_remove(args):
    pkg = args.package
    if not valid_pkg(pkg):
        emit({"type": "error", "message": f"Invalid package name: {pkg}"})
        return 2
    if pkg in PROTECTED_PACKAGES:
        emit({"type": "error", "message": f"{pkg} is a required Omdroid system package and cannot be removed here."})
        return 2
    try:
        with StoreLock(_lock_path()):
            flag = "-R" if args.keep_deps else "-Rns"
            argv = [_sudo_bin(), _pacman_bin(), flag, "--noconfirm", "--", pkg]
            rc = _run_streaming(argv, f"Removing {pkg}…")
            if rc != 0:
                return rc
            _refresh_home_catalog()
            emit({"type": "done", "message": f"Removed {pkg}", "package": pkg})
            return 0
    except RuntimeError as exc:
        emit({"type": "error", "message": str(exc)})
        return 1


def cmd_upgrade(args):
    pkgs = list(args.packages or [])
    for p in pkgs:
        if not valid_pkg(p):
            emit({"type": "error", "message": f"Invalid package name: {p}"})
            return 2
    if not pkgs and not args.allow_unprotected:
        local_pkgs = read_local_packages(_pacman_db())
        if "omdroid-graphics-runtime" not in local_pkgs:
            emit({"type": "error", "message": "Refusing full system upgrade without omdroid-graphics-runtime ABI guard."})
            return 2
    try:
        with StoreLock(_lock_path()):
            if pkgs:
                argv = [_sudo_bin(), _pacman_bin(), "-S", "--noconfirm", "--needed", "--", *pkgs]
                label = f"Updating {', '.join(pkgs[:3])}…"
            else:
                argv = [_sudo_bin(), _pacman_bin(), "-Syu", "--noconfirm"]
                label = "Updating system packages…"
            rc = _run_streaming(argv, label)
            if rc != 0:
                return rc
            _refresh_home_catalog()
            emit({"type": "done", "message": "Updates installed"})
            return 0
    except RuntimeError as exc:
        emit({"type": "error", "message": str(exc)})
        return 1


def cmd_webapp_install(args):
    name = (args.name or "").strip()
    url = normalize_url(args.url)
    icon = (args.icon or "").strip()
    if not valid_webapp_name(name):
        emit({"type": "error", "message": f"Invalid web app name: {name}"})
        return 2
    if not url:
        emit({"type": "error", "message": f"Invalid URL: {args.url}"})
        return 2
    if icon and not ICON_RE.fullmatch(icon):
        emit({"type": "error", "message": "Invalid icon reference."})
        return 2

    try:
        with StoreLock(_lock_path()):
            helper = os.environ.get("OMDROID_STORE_WEBAPP_INSTALL") or shutil.which("omarchy-webapp-install")
            if helper:
                argv = [helper, name, url]
                if icon:
                    argv.append(icon)
                rc = _run_streaming(argv, f"Adding web app {name}…")
                if rc != 0:
                    return rc
            else:
                emit({"type": "phase", "phase": f"Creating {name}.desktop…", "progress": 50})
                data_home = Path(os.environ.get("XDG_DATA_HOME") or str(_home() / ".local/share"))
                apps_dir = data_home / "applications"
                apps_dir.mkdir(parents=True, exist_ok=True)
                desktop = apps_dir / f"{name}.desktop"
                icon_val = icon or re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-") or "web-browser"
                desktop.write_text(
                    "[Desktop Entry]\n"
                    "Version=1.0\n"
                    f"Name={name}\n"
                    f"Exec=omarchy-launch-webapp {url}\n"
                    "Terminal=false\n"
                    "Type=Application\n"
                    f"Icon={icon_val}\n"
                    "StartupNotify=true\n",
                    encoding="utf-8",
                )
            link_webapp_icon(name)
            _refresh_home_catalog()
            emit({"type": "done", "message": f"Added {name}", "desktopId": name})
            return 0
    except (OSError, RuntimeError) as exc:
        emit({"type": "error", "message": str(exc)})
        return 1


def cmd_webapp_remove(args):
    name = (args.name or "").strip()
    if not valid_webapp_name(name):
        emit({"type": "error", "message": f"Invalid web app name: {name}"})
        return 2
    try:
        with StoreLock(_lock_path()):
            helper = os.environ.get("OMDROID_STORE_WEBAPP_REMOVE") or shutil.which("omarchy-webapp-remove")
            if helper:
                rc = _run_streaming([helper, name], f"Removing web app {name}…")
                if rc != 0:
                    return rc
            else:
                data_home = Path(os.environ.get("XDG_DATA_HOME") or str(_home() / ".local/share"))
                desktop = data_home / "applications" / f"{name}.desktop"
                if desktop.is_file():
                    desktop.unlink()
            _refresh_home_catalog()
            emit({"type": "done", "message": f"Removed {name}"})
            return 0
    except (OSError, RuntimeError) as exc:
        emit({"type": "error", "message": str(exc)})
        return 1


def cmd_launch(args):
    desktop_id = (args.desktop_id or "").strip()
    if not desktop_id or "/" in desktop_id or ".." in desktop_id or re.search(r"[\x00-\x1f\x7f]", desktop_id):
        emit({"type": "error", "message": f"Invalid desktop id: {desktop_id}"})
        return 2
    launcher = os.environ.get("OMDROID_STORE_LAUNCH") or shutil.which("omamobile-launch")
    if launcher:
        argv = [launcher, "app", desktop_id]
    else:
        argv = ["uwsm-app", "--", "gtk-launch", desktop_id if desktop_id.endswith(".desktop") else desktop_id + ".desktop"]
    try:
        subprocess.Popen(argv, start_new_session=True, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        emit({"type": "done", "message": f"Launched {desktop_id}"})
        return 0
    except OSError as exc:
        emit({"type": "error", "message": f"Could not launch {desktop_id}: {exc}"})
        return 1


def build_parser():
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest="command", required=True)

    c = sub.add_parser("catalog")
    c.add_argument("--refresh", action="store_true")
    c.set_defaults(func=cmd_catalog)

    s = sub.add_parser("search")
    s.add_argument("query", nargs="?", default="")
    s.add_argument("--source", choices=("all", "repo", "aur"), default="repo")
    s.add_argument("--limit", type=int, default=60)
    s.set_defaults(func=cmd_search)

    u = sub.add_parser("updates")
    u.set_defaults(func=cmd_updates)

    i = sub.add_parser("install")
    i.add_argument("package")
    i.add_argument("--source", choices=("repo", "aur"), default="repo")
    i.add_argument("--refresh-db", action="store_true")
    i.set_defaults(func=cmd_install)

    r = sub.add_parser("remove")
    r.add_argument("package")
    r.add_argument("--keep-deps", action="store_true")
    r.set_defaults(func=cmd_remove)

    g = sub.add_parser("upgrade")
    g.add_argument("packages", nargs="*")
    g.add_argument("--allow-unprotected", action="store_true")
    g.set_defaults(func=cmd_upgrade)

    wi = sub.add_parser("webapp-install")
    wi.add_argument("name")
    wi.add_argument("url")
    wi.add_argument("icon", nargs="?", default="")
    wi.set_defaults(func=cmd_webapp_install)

    wr = sub.add_parser("webapp-remove")
    wr.add_argument("name")
    wr.set_defaults(func=cmd_webapp_remove)

    la = sub.add_parser("launch")
    la.add_argument("desktop_id")
    la.set_defaults(func=cmd_launch)

    return p


def main(argv=None):
    args = build_parser().parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())

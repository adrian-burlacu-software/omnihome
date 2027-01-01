"""Offline title hints from one Steam user's cache. Never an entitlement or install check.

The public metadata formats are documented at https://github.com/xPaw/SteamAppInfo.
As in https://github.com/aesxsc/steam-game-list-exporter, require common/type=game.
Unlike that exporter, never use shared artwork directories to infer a user's games.
"""
from contextlib import contextmanager, suppress
from itertools import islice
import os
from pathlib import Path
import re
import stat
import struct

MAX_GAMES = 20_000
MAX_CONFIG = 8 * 1024 * 1024
LOCAL = b"userlocalconfigstore"
ROAMING = b"userroamingconfigstore"
APPS = [b"software", b"valve", b"steam", b"apps"]
HISTORY = {b"lastplayed", b"playtime", b"playtime2wks", b"playtimedisconnected"}
TOKEN = re.compile(rb'\s*(?:"([^"\\]*(?:\\.[^"\\]*)*)"|([{}]))')
NUMBER = re.compile(rb"[1-9][0-9]{0,9}")
V40, V41, V42 = 0x07564428, 0x07564429, 0x0756442A


@contextmanager
def _directory(parent, name):
    fd = os.open(name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent)
    try:
        yield fd
    finally:
        os.close(fd)


def _profile_ids(parent, filename, store):
    """Scan one bounded KeyValues file for app IDs. Ignore settings and launch options."""
    fd = os.open(filename, os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW, dir_fd=parent)
    try:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or not 0 < info.st_size <= MAX_CONFIG:
            return set()
        data = os.pread(fd, info.st_size, 0)
        if len(data) != info.st_size or os.fstat(fd).st_mtime_ns != info.st_mtime_ns:
            return set()
    finally:
        os.close(fd)

    data = data.removeprefix(b"\xef\xbb\xbf").rstrip()
    path, key, pos = [], None, 0
    result = set()
    # Retain only the current path, never a dictionary of personal config data.
    for _ in range(500_000):
        if pos == len(data):
            return result if not path and key is None else set()
        token = TOKEN.match(data, pos, pos + 256 * 1024)
        if not token:
            return set()
        pos = token.end()
        bracket = token[2]
        if bracket == b"{":
            if key is None or len(path) >= 32 or (not path and key != store):
                return set()
            path.append(key)
            key = None
        elif bracket == b"}":
            if not path or key is not None:
                return set()
            path.pop()
            if not path and pos != len(data):
                return set()
        elif key is None:
            key = token[1].lower()
        else:
            if not path:
                return set()
            # App records may also exist after a store visit. Require positive
            # play history or a user-assigned tag (including favourites).
            if len(path) in (6, 7) and path[1:5] == APPS and NUMBER.fullmatch(path[5]):
                appid = int(path[5])
                played = store == LOCAL and len(path) == 6 and key in HISTORY and NUMBER.fullmatch(token[1])
                tagged = (store == ROAMING and len(path) == 7 and path[6] == b"tags"
                          and key.isdigit() and token[1].strip())
                if appid <= 0xffffffff and (played or tagged):
                    result.add(appid)
            key = None
    return set()


def _cached_ids(config):
    # Read filenames only. The JSON itself can contain private per-user information.
    with _directory(config, "librarycache") as games, os.scandir(games) as entries:
        result = set()
        for entry in islice(entries, 65_536):
            match = re.fullmatch(r"([1-9][0-9]{0,9})\.json", entry.name)
            if match and int(match[1]) <= 0xffffffff and entry.is_file(follow_symlinks=False):
                result.add(int(match[1]))
        return result


def _candidates(root, account):
    with _directory(root, "userdata") as users, _directory(users, account) as user:
        # Any of these stores can be absent, especially on a new installation.
        result = set()
        with suppress(OSError), _directory(user, "config") as config:
            with suppress(OSError):
                result.update(_cached_ids(config))
            result.update(_profile_ids(config, "localconfig.vdf", LOCAL))
        with suppress(OSError), _directory(user, "7") as cloud, _directory(cloud, "remote") as remote:
            result.update(_profile_ids(remote, "sharedconfig.vdf", ROAMING))
        return result


def _read(fd, offset, size):
    data = os.pread(fd, size, offset)
    if len(data) != size:
        raise ValueError("short appinfo read")
    return data


def _table(fd, start, length, count):
    if not 1 <= count <= 500_000 or not count <= length <= 16 * 1024 * 1024:
        raise ValueError("bad key table size")
    data = _read(fd, start, length)
    if not data.endswith(b"\0") or data.count(b"\0") != count:
        raise ValueError("bad key table")
    return data[:-1].split(b"\0")


def _legacy(fd, size, version):
    pos, end, keys = 8, size, None
    if version == V41:
        end, = struct.unpack("<Q", _read(fd, 8, 8))
        if not 16 <= end <= size - 4:
            raise ValueError("bad key table offset")
        count, = struct.unpack("<I", _read(fd, end, 4))
        keys = _table(fd, end + 4, size - end - 4, count)
        pos = 16
    # Skip the 60-byte metadata header and seek over unselected binary entries.
    for _ in range(500_000):
        if pos + 8 > end:
            return
        appid, length = struct.unpack("<II", _read(fd, pos, 8))
        if not appid:
            return
        if length < 60 or pos + 8 + length > end:
            raise ValueError("invalid appinfo entry")
        yield appid, pos + 68, length - 60, keys
        pos += 8 + length


def _shard(fd, size):
    count, index_size, nkeys, key_size, data_size = struct.unpack("<5I", _read(fd, 16, 20))
    start = 44 + index_size + key_size
    if (start + data_size > size or count > 4096 or index_size > 1024 * 1024
            or key_size > 2 * 1024 * 1024 or nkeys > 100_000):
        raise ValueError("invalid shard bounds")
    index = _read(fd, 44, index_size)
    keys = _table(fd, 44 + index_size, key_size, nkeys)
    pos = 0
    for _ in range(count):
        appid, offset, length, summary = struct.unpack_from("<4I", index, pos)
        pos += 16 + summary
        if pos > index_size:
            raise ValueError("invalid shard index")
        if length < 20 or offset + length > data_size:
            # A placeholder without metadata must not mask later games.
            continue
        # Offsets are relative to the start of the data, each entry starts with a hash.
        yield appid, start + offset + 20, length - 20, keys


def _title(blob, keys):
    # Read only the leading KeyValues fields we need. Do not recurse into
    # potentially large depot manifests or interpret arbitrary launch commands.
    pos, path, fields = 0, [], {}
    for _ in range(256):
        tag = blob[pos]
        pos += 1
        if tag == 8:
            if not path or path == [b"appinfo", b"common"]:
                return None
            path.pop()
            continue
        if keys is None:
            end = blob.index(0, pos)
            key, pos = blob[pos:end], end + 1
        else:
            key = keys[struct.unpack_from("<I", blob, pos)[0]]
            pos += 4
        if tag == 0:
            if len(path) >= 16:
                return None
            path.append(key)
        elif tag in (1, 5):
            if tag == 1:
                end = blob.index(0, pos)
                value, pos = blob[pos:end], end + 1
            else:
                end = pos
                while end + 2 <= len(blob) and blob[end:end + 2] != b"\0\0":
                    end += 2
                if end + 2 > len(blob):
                    return None
                value, pos = blob[pos:end], end + 2
            if path == [b"appinfo", b"common"] and key in (b"name", b"type"):
                fields[key] = value.decode("utf-8" if tag == 1 else "utf-16-le")
                if len(fields) == 2:
                    name = " ".join(fields[b"name"].split())
                    if fields[b"type"].lower() == "game" and 1 <= len(name) <= 100 and name.isprintable():
                        return name
                    return None
        elif tag in (2, 3, 4, 6, 7):
            pos += 8 if tag == 7 else 4
        else:
            return None
    return None


def _titles(parent, file, wanted, result, sharded):
    try:
        fd = os.open(file, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
        with os.fdopen(fd, "rb") as src:
            info = os.fstat(src.fileno())
            if not stat.S_ISREG(info.st_mode) or not 8 <= info.st_size <= 1024 ** 3:
                return
            version, universe = struct.unpack("<II", _read(fd, 0, 8))
            if universe != 1 or version not in ((V42,) if sharded else (V40, V41)):
                return
            entries = _shard(fd, info.st_size) if sharded else _legacy(fd, info.st_size, version)
            for appid, offset, length, keys in entries:
                if appid not in wanted:
                    continue
                wanted.remove(appid)
                try:
                    title = _title(_read(fd, offset, min(length, 4096)), keys)
                except (IndexError, ValueError, struct.error):
                    continue
                if title:
                    result[str(appid)] = title
                if not wanted or len(result) >= MAX_GAMES:
                    return
    except (OSError, ValueError, struct.error):
        # Steam may replace a shard during the scan. Other shards are independent.
        return


def library(root: Path, account=None):
    """Map decimal Steam app IDs to display names for one local SteamID32."""
    if (not isinstance(account, str) or not re.fullmatch("[1-9][0-9]{0,9}", account)
            or int(account) > 0xffffffff):
        return {}
    result = {}
    try:
        with _directory(None, root) as steam, _directory(steam, "appcache") as cache:
            wanted = _candidates(steam, account)
            if not wanted:
                return {}
            try:
                with _directory(cache, "appinfo") as folder, os.scandir(folder) as files:
                    shards = sorted(file.name for file in islice(files, 1024)
                                    if re.fullmatch(r"appinfo_[0-9a-f]{2}\.vdf", file.name))
                    if shards:
                        for shard in shards:
                            _titles(folder, shard, wanted, result, True)
                            if not wanted or len(result) >= MAX_GAMES:
                                break
                        return result
            except FileNotFoundError:
                pass
            _titles(cache, "appinfo.vdf", wanted, result, False)
    except OSError:
        return {}
    return result

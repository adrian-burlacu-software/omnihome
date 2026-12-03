#!/usr/bin/env python3
"""Image update tooling: manifests, delta overlays and the reconstruction gate.

The formats are specified in docs/omarchy/image-updates-formats.md. Read that first; this file implements it
and refuses anything it cannot express rather than inventing a variant.

Subcommands
  manifest <tree>            write the tree's manifest to stdout
  diff      <old> <new>      with --new-tree and --out, build overlay + remove list
  verify    <base-image>     extract the base, apply the overlays, compare with the expected manifest

Every command is deterministic: same inputs, same bytes out.
"""

from __future__ import annotations

import argparse
import hashlib
import io
import os
import stat
import subprocess
import sys
import tarfile
import tempfile
from pathlib import Path

# Paths that describe the update state rather than the image. The gate ignores them on both sides.
IGNORED_PREFIXES = ("./.omdroid", "./.extraction_complete")


def _sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _mode(mode: int) -> str:
    return format(stat.S_IMODE(mode), "04o")


def manifest_entries(root: Path):
    """Yield (type, mode, size, sha256, path, target) for every entry under root, sorted by path."""
    root = Path(root)
    if not root.is_dir():
        raise SystemExit(f"not a directory: {root}")

    # Hard links are recorded once, against the first path seen in sorted order, so the manifest is
    # independent of directory-iteration order.
    inode_first_path: dict[tuple[int, int], str] = {}
    rows: list[tuple[str, str, int, str, str, str]] = []

    for parent, dirs, files in os.walk(root, followlinks=False):
        dirs.sort()
        files.sort()
        parent_path = Path(parent)
        for name in dirs + files:
            full = parent_path / name
            rel = "./" + str(full.relative_to(root)).replace(os.sep, "/")
            if "\t" in rel or "\n" in rel:
                raise SystemExit(f"path contains a tab or newline, which this format cannot express: {rel!r}")
            st = os.lstat(full)
            if stat.S_ISLNK(st.st_mode):
                target = os.readlink(full)
                sha = hashlib.sha256(target.encode()).hexdigest()
                rows.append(("l", _mode(st.st_mode), len(target), sha, rel, target))
            elif stat.S_ISDIR(st.st_mode):
                rows.append(("d", _mode(st.st_mode), 0, "-", rel, "-"))
            elif stat.S_ISREG(st.st_mode):
                key = (st.st_dev, st.st_ino)
                if st.st_nlink > 1 and key in inode_first_path:
                    rows.append(("h", _mode(st.st_mode), st.st_size, _sha256_file(full), rel, inode_first_path[key]))
                else:
                    if st.st_nlink > 1:
                        inode_first_path[key] = rel
                    rows.append(("f", _mode(st.st_mode), st.st_size, _sha256_file(full), rel, "-"))
            else:
                raise SystemExit(f"unsupported file type at {rel} (mode {_mode(st.st_mode)})")

    rows.sort(key=lambda row: row[4].encode())
    return rows


def write_manifest(root: Path, out) -> int:
    count = 0
    for row in manifest_entries(root):
        out.write("\t".join([row[0], row[1], str(row[2]), row[3], row[4], row[5]]) + "\n")
        count += 1
    return count


def read_manifest(path: Path) -> dict[str, tuple[str, str, int, str, str]]:
    entries: dict[str, tuple[str, str, int, str, str]] = {}
    with Path(path).open(encoding="utf-8") as handle:
        for number, line in enumerate(handle, 1):
            line = line.rstrip("\n")
            if not line:
                continue
            parts = line.split("\t")
            if len(parts) != 6:
                raise SystemExit(f"{path}:{number}: expected 6 tab-separated fields, got {len(parts)}: {line[:120]}")
            kind, mode, size, sha, rel, target = parts
            entries[rel] = (kind, mode, int(size), sha, target)
    return entries


def _emit(tar: tarfile.TarFile, root: Path, rel: str, row: tuple[str, str, int, str, str]) -> None:
    kind, mode, size, _sha, target = row
    source = root / rel[2:]
    info = tarfile.TarInfo(rel[2:])
    info.mode = int(mode, 8)
    info.uid = info.gid = 0
    info.uname = info.gname = ""
    info.mtime = 0
    if kind == "d":
        info.type = tarfile.DIRTYPE
        tar.addfile(info)
    elif kind == "l":
        info.type = tarfile.SYMTYPE
        info.linkname = target
        tar.addfile(info)
    elif kind == "h":
        info.type = tarfile.LNKTYPE
        info.linkname = target[2:]
        tar.addfile(info)
    elif kind == "f":
        info.type = tarfile.REGTYPE
        info.size = size
        with source.open("rb") as handle:
            tar.addfile(info, handle)
    else:
        raise SystemExit(f"unknown manifest type {kind!r} for {rel}")


def build_overlay(old_manifest: Path, new_manifest: Path, new_tree: Path, out: Path) -> dict[str, int]:
    old = read_manifest(old_manifest)
    new = read_manifest(new_manifest)

    added = [rel for rel in new if rel not in old]
    changed = [rel for rel in new if rel in old and new[rel] != old[rel]]
    removed = sorted((rel for rel in old if rel not in new), key=lambda rel: rel.encode())

    # A path that changes type (file -> directory, say) cannot be expressed by "write, then delete":
    # the deletion would remove the new member. Refuse it and let the release re-base.
    for rel in changed:
        if old[rel][0] != new[rel][0]:
            raise SystemExit(
                f"type change at {rel} ({old[rel][0]} -> {new[rel][0]}) is not expressible as an overlay; "
                "cut a new base image instead"
            )

    members = sorted(added + changed, key=lambda rel: rel.encode())
    remove_paths = [rel[2:] for rel in removed]

    out.parent.mkdir(parents=True, exist_ok=True)
    with out.open("wb") as raw:
        proc = subprocess.Popen(["zstd", "-19", "-T0", "-q", "-c"], stdin=subprocess.PIPE, stdout=raw)
        assert proc.stdin is not None
        with tarfile.open(fileobj=proc.stdin, mode="w|") as tar:
            body = ("\n".join(remove_paths) + ("\n" if remove_paths else "")).encode()
            info = tarfile.TarInfo(".omdroid/remove.txt")
            info.size = len(body)
            info.mode = 0o644
            info.uid = info.gid = 0
            info.mtime = 0
            tar.addfile(info, io.BytesIO(body))
            for rel in members:
                _emit(tar, Path(new_tree), rel, new[rel])
        proc.stdin.close()
        if proc.wait() != 0:
            raise SystemExit("zstd failed while writing the overlay")

    return {"added": len(added), "changed": len(changed), "removed": len(removed), "members": len(members)}


def apply_overlay(overlay: Path, tree: Path) -> None:
    """Apply one overlay the way the installer does: members first, then the removal list."""
    with tempfile.TemporaryDirectory() as scratch:
        extract_dir = Path(scratch) / "x"
        extract_dir.mkdir()
        with subprocess.Popen(["zstd", "-dc", str(overlay)], stdout=subprocess.PIPE) as proc:
            assert proc.stdout is not None
            with tarfile.open(fileobj=proc.stdout, mode="r|") as tar:
                tar.extractall(extract_dir, filter='fully_trusted')
        remove_file = extract_dir / ".omdroid" / "remove.txt"
        if not remove_file.is_file():
            raise SystemExit(f"{overlay}: no .omdroid/remove.txt")
        removals = [line.strip() for line in remove_file.read_text().splitlines() if line.strip()]

        # Members, minus the removal list itself, copied over the tree.
        for entry in sorted(extract_dir.rglob("*")):
            rel = entry.relative_to(extract_dir)
            if rel.as_posix().startswith(".omdroid"):
                continue
            target = tree / rel
            if entry.is_symlink():
                target.parent.mkdir(parents=True, exist_ok=True)
                if target.is_symlink() or target.exists():
                    target.unlink()
                target.symlink_to(os.readlink(entry))
            elif entry.is_dir():
                target.mkdir(parents=True, exist_ok=True)
            else:
                target.parent.mkdir(parents=True, exist_ok=True)
                if target.is_symlink():
                    target.unlink()
                target.write_bytes(entry.read_bytes())
                os.chmod(target, stat.S_IMODE(entry.stat().st_mode))

        for rel in removals:
            target = tree / rel.lstrip("/")
            if target.is_symlink() or target.is_file():
                target.unlink()
            elif target.is_dir():
                try:
                    target.rmdir()
                except OSError:
                    pass


def extract_image(image: Path, tree: Path) -> None:
    tree.mkdir(parents=True, exist_ok=True)
    with subprocess.Popen(["zstd", "-dc", str(image)], stdout=subprocess.PIPE) as proc:
        assert proc.stdout is not None
        with tarfile.open(fileobj=proc.stdout, mode="r|") as tar:
            tar.extractall(tree, filter='fully_trusted')


def cmd_manifest(args: argparse.Namespace) -> int:
    if args.out and args.out != "-":
        with open(args.out, "w", encoding="utf-8") as handle:
            count = write_manifest(Path(args.tree), handle)
        print(f"manifest: {count} entries -> {args.out}")
    else:
        count = write_manifest(Path(args.tree), sys.stdout)
        print(f"manifest: {count} entries", file=sys.stderr)
    return 0


def cmd_diff(args: argparse.Namespace) -> int:
    stats = build_overlay(Path(args.old), Path(args.new), Path(args.new_tree), Path(args.out))
    size = Path(args.out).stat().st_size
    print(
        f"overlay: {stats['members']} members ({stats['added']} added, {stats['changed']} changed), "
        f"{stats['removed']} removed, {size} bytes -> {args.out}"
    )
    return 0


def cmd_verify(args: argparse.Namespace) -> int:
    expected = read_manifest(Path(args.expected))
    with tempfile.TemporaryDirectory(dir=args.scratch) as scratch:
        tree = Path(scratch) / "tree"
        print(f"extracting base {args.base} ...")
        extract_image(Path(args.base), tree)
        for overlay in args.overlays:
            print(f"applying {overlay} ...")
            apply_overlay(Path(overlay), tree)
        print("manifesting the result ...")
        got_path = Path(scratch) / "manifest.txt"
        with got_path.open("w", encoding="utf-8") as handle:
            write_manifest(tree, handle)
        got = read_manifest(got_path)

    def interesting(entries: dict[str, tuple[str, str, int, str, str]]):
        return {rel: row for rel, row in entries.items() if not rel.startswith(IGNORED_PREFIXES)}

    got = interesting(got)
    want = interesting(expected)
    if got == want:
        print(f"PASS reconstruction: {len(want)} entries identical")
        return 0

    missing = sorted(set(want) - set(got))
    extra = sorted(set(got) - set(want))
    differ = sorted(rel for rel in set(got) & set(want) if got[rel] != want[rel])
    print(f"FAIL reconstruction: {len(missing)} missing, {len(extra)} extra, {len(differ)} differ")
    for label, sample in (("missing", missing), ("extra", extra), ("differ", differ)):
        for rel in sample[:8]:
            want_row = want.get(rel)
            got_row = got.get(rel)
            print(f"  {label}: {rel}")
            if want_row and got_row:
                print(f"    want {want_row}")
                print(f"    got  {got_row}")
    return 1


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)

    p = sub.add_parser("manifest", help="write a tree's manifest")
    p.add_argument("tree")
    p.add_argument("-o", "--out", default="-")
    p.set_defaults(func=cmd_manifest)

    p = sub.add_parser("diff", help="build an overlay from two manifests")
    p.add_argument("old")
    p.add_argument("new")
    p.add_argument("--new-tree", required=True)
    p.add_argument("--out", required=True)
    p.set_defaults(func=cmd_diff)

    p = sub.add_parser("verify", help="reconstruction gate")
    p.add_argument("base")
    p.add_argument("--overlay", dest="overlays", action="append", default=[])
    p.add_argument("--expected", required=True)
    p.add_argument("--scratch", default=None)
    p.set_defaults(func=cmd_verify)

    args = parser.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))

#!/usr/bin/env python3
"""Give the agent guest image a runtime cohort it actually owns.

The agent image carries no graphics stack, so the desktop graphics cohort cannot
apply to it. The app still requires the APK and the guest to agree on one runtime
identity (graphics_version + manifest hash + target id), so this writes a cohort
that describes the agent runtime and nothing else:

  usr/share/omdroid/graphics-runtime.json   manifest (its sha is the identity)
  usr/share/omdroid/runtime-target          target id marker
  var/lib/pacman/local/omdroid-graphics-runtime-<ver>/{desc,files}

Reads a tar stream on stdin, writes a tar stream on stdout, and writes the
matching guest-runtime.properties to --props-out.

    zstd -dc rootfs-agent.bin | python3 author-cohort.py --props-out p.properties | zstd -19 -T0 -o new.bin
"""
import argparse
import hashlib
import io
import json
import sys
import tarfile

VERSION = '20261202-2-agent1'
NAME = 'omdroid-graphics-runtime'


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--props-out', required=True)
    ap.add_argument('--version', default=VERSION)
    args = ap.parse_args()

    manifest = {
        'format': 1,
        'name': NAME,
        'version': args.version,
        'arch': 'aarch64',
        'variant': 'agent',
        'packages': [],
        'note': 'The Omdroid Agent image carries python, the engine and the Vulkan ICD; '
                'it has no graphics stack. This cohort exists so that the APK and the '
                'guest agree on one runtime identity instead of inheriting the desktop one.',
    }
    manifest_bytes = (json.dumps(manifest, indent=1, sort_keys=True) + '\n').encode()
    manifest_sha = hashlib.sha256(manifest_bytes).hexdigest()
    target_id = hashlib.sha256(manifest_bytes + b'\nagent-runtime-target\n').hexdigest()

    desc = (
        f'%NAME%\n{NAME}\n\n'
        f'%VERSION%\n{args.version}\n\n'
        '%BASE%\nagent-runtime\n\n'
        '%ARCH%\naarch64\n\n'
        '%BUILDDATE%\n1759968000\n\n'
        '%PACKAGER%\nOmdroid agent image\n\n'
        '%SIZE%\n' + str(len(manifest_bytes)) + '\n'
    ).encode()
    files = b'%FILES%\nusr/share/omdroid/graphics-runtime.json\nusr/share/omdroid/runtime-target\n\n'

    pkg_dir = f'var/lib/pacman/local/{NAME}-{args.version}'
    additions = [
        (f'{pkg_dir}/', True, b''),
        (f'{pkg_dir}/desc', False, desc),
        (f'{pkg_dir}/files', False, files),
        ('usr/share/omdroid/', True, b''),
        ('usr/share/omdroid/graphics-runtime.json', False, manifest_bytes),
        ('usr/share/omdroid/runtime-target', False, (target_id + '\n').encode()),
    ]

    src = tarfile.open(fileobj=sys.stdin.buffer, mode='r|')
    out = tarfile.open(fileobj=sys.stdout.buffer, mode='w|', format=tarfile.PAX_FORMAT)
    seen = set()
    for member in src:
        name = member.name.lstrip('./')
        if name in {a[0].rstrip('/') for a in additions}:
            continue  # replace rather than duplicate
        seen.add(name)
        handle = src.extractfile(member) if member.isreg() else None
        out.addfile(member, handle)

    for name, is_dir, payload in additions:
        info = tarfile.TarInfo(name.rstrip('/') if is_dir else name)
        info.uid = info.gid = 0
        info.uname = info.gname = 'root'
        info.mode = 0o755 if is_dir else 0o644
        info.mtime = 1759968000
        if is_dir:
            info.type = tarfile.DIRTYPE
            out.addfile(info)
        else:
            info.size = len(payload)
            out.addfile(info, io.BytesIO(payload))
    out.close()
    src.close()

    with open(args.props_out, 'w') as fh:
        fh.write(
            'format=1\n'
            f'graphics_version={args.version}\n'
            f'graphics_manifest_sha256={manifest_sha}\n'
            f'target_id={target_id}\n'
        )
    sys.stderr.write(f'cohort={args.version} manifest_sha={manifest_sha} target={target_id}\n')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())

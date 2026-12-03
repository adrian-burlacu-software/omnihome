#!/usr/bin/env python3
"""Build or test the pinned loader backport without installing it anywhere."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess

HERE = Path(__file__).resolve().parent


def run(args, **kwargs):
    args = list(map(str, args))
    print(shlex.join(args), flush=True)
    return subprocess.run(args, check=True, text=True, **kwargs)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def prepare(work, spec, control):
    for name, expected in spec["patches"].items():
        if digest(HERE / "patches" / name) != expected:
            raise RuntimeError("Patch checksum mismatch: " + name)
    tree = work / "source"
    run(["git", "init", tree])
    run(["git", "-C", tree, "fetch", "--depth=1", spec["repository"], spec["revision"]])
    run(["git", "-C", tree, "checkout", "--detach", "FETCH_HEAD"])
    actual = run(["git", "-C", tree, "rev-parse", "HEAD"], capture_output=True).stdout.strip()
    if actual != spec["revision"]:
        raise RuntimeError("Source revision mismatch")
    for name in sorted(spec["patches"]):
        if name.startswith("0004-"):
            shutil.copy2(tree / "src/core/scan.cpp", work / "control-scan.cpp")
            if control:
                continue
        run(["git", "apply", HERE / "patches" / name], cwd=tree)
    return tree


def scanner_tests(work, tree, jobs):
    build = work / "scanner-test"
    run(["cmake", "-S", HERE / "test", "-B", build, "-DCMAKE_BUILD_TYPE=Debug",
         "-DQS_SOURCE=" + str(tree), "-DCONTROL_SOURCE=" + str(work / "control-scan.cpp")])
    run(["cmake", "--build", build, "-j", jobs])
    counts = {}
    for variant in ["control", "candidate"]:
        result = run([build / ("scanner_" + variant)], capture_output=True,
                     env=os.environ | {"LD_PRELOAD": str(build / "libscanner_counts.so")})
        print(result.stdout, end="")
        (work / (variant + "-test.log")).write_text(result.stdout + result.stderr)
        values = re.search(r"statx=(\d+) stat64=(\d+) lstat64=(\d+)", result.stdout)
        if values is None:
            raise RuntimeError("Missing filesystem-operation counters")
        counts[variant] = sum(map(int, values.groups()))
    if not 0 < counts["candidate"] < counts["control"]:
        raise RuntimeError("The probe did not demonstrate fewer metadata calls: " + str(counts))
    (work / "scanner-counts.json").write_text(json.dumps(counts, indent=2) + "\n")


def cmake_string(value):
    return '"' + str(value).replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$") + '"'


def arm_build(args, work, tree, spec):
    root, host, cli = args.sysroot.resolve(), args.host_tools.resolve(), args.cli11_dir.resolve()
    for module in ["Core", "Qml", "Quick"]:
        qt = (root / f"usr/lib/pkgconfig/Qt6{module}.pc").read_text()
        version = re.search(r"^Version:\s*(\S+)", qt, re.M)
        if version is None or version[1] != spec["qt_version"]:
            raise RuntimeError("Rebuild against the pinned Qt private ABI: Qt6" + module)
    cli_version = (cli / "CLI11ConfigVersion.cmake").read_text()
    if f'set(PACKAGE_VERSION "{spec["cli11_version"]}")' not in cli_version:
        raise RuntimeError("Use the pinned header-only CLI11 version")
    flags = []
    for source, replacement in [(Path.home(), "/usr/src/builder"), (work, "/usr/src/omdroid-build"),
                                (tree, "/usr/src/quickshell"), (host, "/usr/src/toolchain"), (root, "")]:
        for kind in ["file", "macro"]:
            flags.append(f"-f{kind}-prefix-map={source}={replacement}")
    values = {
        "CMAKE_SYSTEM_NAME": "Linux", "CMAKE_SYSTEM_PROCESSOR": "aarch64", "CMAKE_SYSROOT": root,
        "CMAKE_C_COMPILER": shutil.which("clang"), "CMAKE_CXX_COMPILER": shutil.which("clang++"),
        "CMAKE_C_COMPILER_TARGET": "aarch64-unknown-linux-gnu", "CMAKE_CXX_COMPILER_TARGET": "aarch64-unknown-linux-gnu",
        "CMAKE_C_COMPILER_EXTERNAL_TOOLCHAIN": root / "usr", "CMAKE_CXX_COMPILER_EXTERNAL_TOOLCHAIN": root / "usr",
        "CMAKE_FIND_ROOT_PATH": root, "CMAKE_FIND_ROOT_PATH_MODE_PROGRAM": "NEVER",
        "CMAKE_FIND_ROOT_PATH_MODE_LIBRARY": "ONLY", "CMAKE_FIND_ROOT_PATH_MODE_INCLUDE": "ONLY",
        "CMAKE_FIND_ROOT_PATH_MODE_PACKAGE": "ONLY",
        "CMAKE_C_FLAGS_INIT": shlex.join(flags), "CMAKE_CXX_FLAGS_INIT": shlex.join(flags),
        "CMAKE_CROSSCOMPILING_EMULATOR": f"{shutil.which('qemu-aarch64-static')};-L;{root}",
    }
    for kind in ["EXE", "SHARED", "MODULE"]:
        values[f"CMAKE_{kind}_LINKER_FLAGS_INIT"] = "-fuse-ld=" + str(host / "usr/bin/ld.lld")
    toolchain = work / "arm.cmake"
    toolchain.write_text("".join(f"set({key} {cmake_string(value)})\n" for key, value in values.items()))
    env = os.environ | {
        "LD_LIBRARY_PATH": str(host / "usr/lib"), "PKG_CONFIG_SYSROOT_DIR": str(root),
        "PKG_CONFIG_LIBDIR": f"{root}/usr/lib/pkgconfig:{root}/usr/share/pkgconfig",
    }
    build = work / "build"
    run(["cmake", "-S", tree, "-B", build, "-G", "Ninja",
         "-DCMAKE_MAKE_PROGRAM=" + str(host / "usr/bin/ninja"),
         "-DCMAKE_TOOLCHAIN_FILE=" + str(toolchain), "-DCMAKE_BUILD_TYPE=Release",
         "-DCMAKE_INSTALL_PREFIX=/usr", "-DQT_HOST_PATH=" + str(args.qt_host.resolve()),
         "-DCLI11_DIR=" + str(cli), "-DNO_PCH=ON", "-DCRASH_REPORTER=Off",
         "-DDISTRIBUTOR=Omdroid-loader-probe", "-DINSTALL_QML_PREFIX=lib/qt6/qml",
         "-DCRASHREPORT_URL=https://github.com/zweck/omdroid/issues"], env=env)
    run(["cmake", "--build", build, "-j", args.jobs], env=env)
    output = work / "quickshell"
    shutil.copy2(build / "src/quickshell", output)
    if b"/home/" in output.read_bytes() or b"/Users/" in output.read_bytes():
        raise RuntimeError("Binary contains a personal build path")
    run(["qemu-aarch64-static", "-L", root, output, "--version"])
    record = {"source": spec, "control": args.control, "sha256": digest(output), "bytes": output.stat().st_size}
    (work / "build-record.json").write_text(json.dumps(record, indent=2) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work", type=Path, required=True, help="New disposable build directory")
    parser.add_argument("--test-only", action="store_true", help="Run the native Linux scanner harness")
    parser.add_argument("--control", action="store_true", help="Build an ARM control without the fast path")
    parser.add_argument("--sysroot", type=Path)
    parser.add_argument("--host-tools", type=Path)
    parser.add_argument("--cli11-dir", type=Path)
    parser.add_argument("--qt-host", type=Path, default=Path("/usr"))
    parser.add_argument("--jobs", type=int, default=4)
    args = parser.parse_args()
    if args.jobs < 1 or (args.test_only and args.control):
        parser.error("Use positive jobs; --test-only already compares both variants")
    if not args.test_only and not all([args.sysroot, args.host_tools, args.cli11_dir]):
        parser.error("ARM builds require --sysroot, --host-tools and --cli11-dir")
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=False)
    spec = json.loads((HERE / "sources.json").read_text())
    tree = prepare(work, spec, args.control)
    if args.test_only:
        scanner_tests(work, tree, args.jobs)
    else:
        arm_build(args, work, tree, spec)


if __name__ == "__main__":
    main()

#!/usr/bin/env bash
# Build, sign and describe a guest-script overlay bundle for the in-app OTA
# (docs/omarchy/overlay-ota.md). Publishes nothing: it writes three files and
# prints the upload command.
#
#   OMDROID_OVERLAY_SIGNING_KEY=/path/to/key.pem \
#   rootfs/pack-overlay.sh --generation 6 --version-name 0.1.17 --version-code 108 --min-app 0 [--out DIR]
#
#   overlay-<versionName>-<versionCode>.tar.zst   guest-overlay.manifest + guest-overlay/etc/phoshdroid/...
#   overlay.json                                  the signed release manifest (omdroid-overlay-release-v2)
#   overlay.json.sig                              detached ECDSA P-256 / SHA-256 signature (DER)
#
# The file selection is not repeated here: it is what `:app:syncGuestOverlay` copies into the APK
# (app/build.gradle.kts), so the bundle carries exactly the overlay an APK built from this tree would.
# Rebuilding unchanged inputs gives byte-identical bundle and overlay.json (sorted names, fixed mtime,
# owner and mode, one zstd thread); only the signature differs, because ECDSA is randomised.
#
# --generation is the only number that orders overlays: an app takes a bundle only when its generation is
# above the overlay it has (the APK's baseline, or the bundle already applied), and it refuses any lower
# one. Give it explicitly, once per published bundle (it is deliberately not derived from git or a clock).
# The baseline is rootfs/overlay/GENERATION, the one file that app/build.gradle.kts also reads (through
# rootfs/overlay-generation.py, the same parser), so the packer cannot disagree with the APK: it refuses a
# --generation that is not above the file, and after a successful pack it WRITES the new generation into the
# file (so the next APK built from this tree carries it as its baseline; commit it with the release).
# --no-record packs without touching the file, for a trial run. --version-name and --version-code are
# labels for people and for the file name; nothing compares them. --min-app is a floor on the installed
# app's own versionCode (0 = any). The two APK flavours keep separate versionCode lines (omdroid and
# tensorfold), so a floor above the lower line locks that flavour out of the bundle.
#
# The private key is read from OMDROID_OVERLAY_SIGNING_KEY and nowhere else. It is never copied, and the
# script refuses a key that lives inside this repository or that the committed public key does not match.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
PUBKEY="$PROJECT_DIR/app/src/main/assets/overlay-pubkey.pem"

VERSION_NAME=""
VERSION_CODE=""
GENERATION=""
MIN_APP=""
RECORD=1
OUT="$PROJECT_DIR/build/overlay-ota"
TREE="$PROJECT_DIR/app/build/generated/guestOverlay"
RUN_GRADLE=1

die() { echo "pack-overlay: $*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --version-name) VERSION_NAME="${2:?--version-name needs a value}"; shift 2 ;;
        --version-code) VERSION_CODE="${2:?--version-code needs a value}"; shift 2 ;;
        --generation) GENERATION="${2:?--generation needs a value}"; shift 2 ;;
        --min-app) MIN_APP="${2:?--min-app needs a value}"; shift 2 ;;
        --out) OUT="${2:?--out needs a directory}"; shift 2 ;;
        --tree) TREE="${2:?--tree needs a directory}"; RUN_GRADLE=0; shift 2 ;;
        --no-gradle) RUN_GRADLE=0; shift ;;
        --no-record) RECORD=0; shift ;;
        -h|--help) sed -n '2,/^set -euo/p' "$0" | sed '$d' | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) die "unknown argument: $1" ;;
    esac
done

[[ "$VERSION_NAME" =~ ^[0-9A-Za-z][0-9A-Za-z._+-]{0,63}$ ]] || die "--version-name is required (letters, digits, . _ + -)"
[[ "$VERSION_CODE" =~ ^[1-9][0-9]{0,8}$ ]] || die "--version-code is required (a positive integer)"
[[ "$GENERATION" =~ ^[1-9][0-9]{0,8}$ ]] || die "--generation is required (a positive integer, one above the last published bundle)"
[[ "$MIN_APP" =~ ^[0-9]{1,9}$ ]] || die "--min-app is required (an integer; 0 = any installed app)"

# An APK built from this tree carries rootfs/overlay/GENERATION as its baseline; a bundle that is not above it
# is one that APK (and every newer one) would call up to date or refuse. The file is parsed by the script the
# Gradle build uses, and a missing or malformed one stops here rather than reading as 0.
GENERATION_FILE="$PROJECT_DIR/rootfs/overlay/GENERATION"
BASELINE="$(python3 "$SCRIPT_DIR/overlay-generation.py" read "$GENERATION_FILE")" || die "the tree's overlay generation is unusable (above)"
[ "$GENERATION" -gt "$BASELINE" ] || die "--generation $GENERATION is not above this tree's rootfs/overlay/GENERATION ($BASELINE)"

# --- the signing key: from the environment, outside the repository, matching the committed public key ---
KEY="${OMDROID_OVERLAY_SIGNING_KEY:-}"
[ -n "$KEY" ] || die "OMDROID_OVERLAY_SIGNING_KEY is not set: refusing to build an unsigned overlay"
[ -f "$KEY" ] || die "OMDROID_OVERLAY_SIGNING_KEY does not name a file: $KEY"
KEY_REAL="$(realpath "$KEY")"
case "$KEY_REAL/" in
    "$PROJECT_DIR"/*) die "the signing key is inside the repository ($KEY_REAL); keep it outside the work tree" ;;
esac
command -v openssl >/dev/null || die "openssl is required"
command -v zstd >/dev/null || die "zstd is required"
openssl ec -in "$KEY" -noout -text 2>/dev/null | grep -q 'prime256v1\|NIST CURVE: P-256' \
    || die "$KEY is not an ECDSA P-256 private key (openssl ecparam -name prime256v1 -genkey -noout)"

WORK="$(mktemp -d "${TMPDIR:-/tmp}/omdroid-overlay.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT
openssl ec -in "$KEY" -pubout -out "$WORK/derived.pem" 2>/dev/null || die "cannot derive the public key from $KEY"
python3 - "$PUBKEY" "$WORK/derived.pem" <<'PY' || die "the signing key is not one of the keys in app/src/main/assets/overlay-pubkey.pem; the app would reject the bundle"
import re, sys
def blocks(path):
    text = open(path).read()
    return {re.sub(r"\s+", "", b) for b in re.findall(r"-----BEGIN PUBLIC KEY-----(.*?)-----END PUBLIC KEY-----", text, re.S)}
sys.exit(0 if blocks(sys.argv[2]) <= blocks(sys.argv[1]) and blocks(sys.argv[2]) else 1)
PY

# --- the overlay tree: whatever the APK would carry ---
if [ "$RUN_GRADLE" = 1 ]; then
    echo "pack-overlay: :app:syncGuestOverlay (the APK's own file selection) ..."
    # shellcheck disable=SC2086
    "$PROJECT_DIR/gradlew" -q ${OMDROID_GRADLE_ARGS:-} :app:syncGuestOverlay >&2
fi
[ -f "$TREE/guest-overlay.manifest" ] && [ -d "$TREE/guest-overlay" ] \
    || die "no overlay tree at $TREE (expected guest-overlay.manifest and guest-overlay/)"
if grep -rIlE -e '-----BEGIN [A-Z ]*PRIVATE KEY-----' "$TREE/guest-overlay" >/dev/null 2>&1; then
    die "a private key is inside the overlay tree; refusing to publish it"
fi

mkdir -p "$OUT"
BUNDLE_NAME="overlay-${VERSION_NAME}-${VERSION_CODE}.tar.zst"

# --- deterministic tar: manifest first, then files in sorted order, fixed owner, mode and mtime ---
python3 - "$TREE" "$WORK/overlay.tar" <<'PY'
import hashlib, io, os, sys, tarfile
tree, out = sys.argv[1], sys.argv[2]
epoch = int(os.environ.get("SOURCE_DATE_EPOCH", "0"))
lines = open(os.path.join(tree, "guest-overlay.manifest")).read().split("\n")
if lines[0] != "omdroid-overlay-v1":
    sys.exit("manifest header is not omdroid-overlay-v1")
rows = [line.split("\t") for line in lines[1:] if line]
names = []
for sha, size, path in rows:
    if not path.startswith("etc/phoshdroid/") or ".." in path.split("/") or path.startswith("/"):
        sys.exit("manifest names a path outside etc/phoshdroid: " + path)
    full = os.path.join(tree, "guest-overlay", path)
    if os.path.islink(full) or not os.path.isfile(full):
        sys.exit("not a regular file: " + path)
    data = open(full, "rb").read()
    if len(data) != int(size) or hashlib.sha256(data).hexdigest() != sha:
        sys.exit("stale manifest: " + path + " differs from guest-overlay.manifest")
    names.append(path)
on_disk = sorted(
    os.path.relpath(os.path.join(d, f), os.path.join(tree, "guest-overlay"))
    for d, _, fs in os.walk(os.path.join(tree, "guest-overlay")) for f in fs
)
if on_disk != sorted(names):
    sys.exit("files on disk and in the manifest differ: " + str(set(on_disk) ^ set(names)))
members = [("guest-overlay.manifest", os.path.join(tree, "guest-overlay.manifest"))] + [
    ("guest-overlay/" + p, os.path.join(tree, "guest-overlay", p)) for p in sorted(names)
]
with tarfile.open(out, "w", format=tarfile.GNU_FORMAT) as tar:
    for arcname, path in members:
        data = open(path, "rb").read()
        info = tarfile.TarInfo(arcname)
        info.size, info.mtime, info.mode = len(data), epoch, 0o644
        info.uid = info.gid = 0
        info.uname = info.gname = ""
        tar.addfile(info, io.BytesIO(data))
print("pack-overlay: %d files" % len(names), file=sys.stderr)
PY
zstd -19 -T1 -q -f -o "$OUT/$BUNDLE_NAME" "$WORK/overlay.tar"

# --- the signed release manifest ---
python3 - "$OUT/$BUNDLE_NAME" "$OUT/overlay.json" "$VERSION_NAME" "$VERSION_CODE" "$MIN_APP" "$GENERATION" <<'PY'
import hashlib, json, os, sys
bundle, out, name, code, min_app, generation = sys.argv[1:7]
data = open(bundle, "rb").read()
doc = {
    "schema": "omdroid-overlay-release-v2",
    "versionName": name,
    "versionCode": int(code),
    "generation": int(generation),
    "minAppVersionCode": int(min_app),
    "bundle": os.path.basename(bundle),
    "sha256": hashlib.sha256(data).hexdigest(),
    "size": len(data),
}
with open(out, "w") as f:
    f.write(json.dumps(doc, separators=(",", ":")) + "\n")
PY
openssl dgst -sha256 -sign "$KEY" -out "$OUT/overlay.json.sig" "$OUT/overlay.json"
openssl dgst -sha256 -verify "$WORK/derived.pem" -signature "$OUT/overlay.json.sig" "$OUT/overlay.json" >&2 \
    || die "the signature just made does not verify"

if [ "$RECORD" = 1 ]; then
    python3 "$SCRIPT_DIR/overlay-generation.py" record "$GENERATION_FILE" "$GENERATION" >/dev/null \
        || die "the bundle is built but rootfs/overlay/GENERATION could not be raised to $GENERATION"
    echo "recorded    rootfs/overlay/GENERATION $BASELINE -> $GENERATION (commit it with the release: it is the next APK's baseline)"
else
    echo "recorded    no (--no-record): rootfs/overlay/GENERATION stays $BASELINE"
fi
echo "generation  $GENERATION"
echo "bundle      $OUT/$BUNDLE_NAME"
echo "bundle_sha256  $(sha256sum "$OUT/$BUNDLE_NAME" | cut -d' ' -f1)"
echo "manifest    $OUT/overlay.json"
echo "manifest_sha256 $(sha256sum "$OUT/overlay.json" | cut -d' ' -f1)"
echo "signature   $OUT/overlay.json.sig"
echo
echo "Publish (not run): the rolling release the app reads, https://github.com/zweck/omdroid/releases/tag/overlay-ota"
echo "  gh release view overlay-ota >/dev/null 2>&1 || gh release create overlay-ota --prerelease --title 'Guest-script overlay' --notes 'Signed guest-script bundles read by the app.'"
echo "  gh release upload overlay-ota '$OUT/$BUNDLE_NAME' '$OUT/overlay.json' '$OUT/overlay.json.sig' --clobber"

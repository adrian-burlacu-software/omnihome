#!/bin/bash
# Host test for omdroid-backgrounds.sh and its overlay registration (no device needed).
#
# Runs the shipped repair script against scratch HOME directories with
# OMDROID_BACKGROUNDS_SRC pointed at the repo overlay (or a missing path), and
# verifies:
#   - empty state dir gets all eight wallpapers and a resolving default link
#   - a dangling current/background link is repointed to 0-winding-road.webp
#   - a second run changes nothing (inodes, mtimes, target, output)
#   - an owner-chosen link that resolves is left alone
#   - a same-named existing file is not overwritten
#   - a missing source directory reports one error line on stderr, exits 1,
#     and leaves no broken state
#
# usage: backgrounds-test.sh
# Exit status 0 when every check passes.
set -u

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../../.." && pwd)"
script="$root/rootfs/overlay/etc/phoshdroid/omdroid-backgrounds.sh"
bg_src="$root/rootfs/overlay/etc/phoshdroid/backgrounds"
start="$root/rootfs/overlay/etc/phoshdroid/start.sh"
gradle="$root/app/build.gradle.kts"
packager="$root/rootfs/package-omarchy-rootfs.sh"
fail=0

expected=(
  "0-winding-road.webp"
  "1-quattro.webp"
  "2-swirl-buck.webp"
  "3-sunset-lake.webp"
  "4-omakub.webp"
  "5-oma-cityscape.jpg"
  "6-oma.webp"
  "omarchy.webp"
)

say() { printf '%s %s\n' "$1" "$2"; }
pass() { say PASS "$1"; }
bad() { say FAIL "$1"; fail=1; }

if bash -n "$script"; then
  pass "bash -n omdroid-backgrounds.sh"
else
  bad "bash -n omdroid-backgrounds.sh"
  echo "VERDICT: FAIL"
  exit 1
fi

if bash -n "$start"; then
  pass "bash -n start.sh"
else
  bad "bash -n start.sh"
fi

# Verify start.sh runs omdroid-backgrounds.sh after HOME setup and before the session starts.
home_line="$(grep -n '^export HOME=/home/omarchy$' "$start" | head -1 | cut -d: -f1)"
call_line="$(grep -n '^bash /etc/phoshdroid/omdroid-backgrounds\.sh$' "$start" | head -1 | cut -d: -f1)"
session_line="$(grep -n '^exec dbus-run-session' "$start" | head -1 | cut -d: -f1)"
if [ -n "$home_line" ] && [ -n "$call_line" ] && [ -n "$session_line" ] &&
   [ "$call_line" -gt "$home_line" ] && [ "$call_line" -lt "$session_line" ]; then
  pass "start.sh calls omdroid-backgrounds.sh at line $call_line (after HOME=$home_line, before session=$session_line)"
else
  bad "start.sh wiring: HOME=$home_line call=$call_line session=$session_line"
fi

# Verify all eight shipped files are present in the overlay.
missing_src=0
for f in "${expected[@]}"; do
  if [ ! -s "$bg_src/$f" ]; then
    missing_src=$((missing_src + 1))
  fi
done
if [ "$missing_src" -eq 0 ]; then
  pass "overlay ships all ${#expected[@]} non-empty wallpapers"
else
  bad "overlay missing $missing_src of ${#expected[@]} wallpapers in $bg_src"
fi

# Verify registration in syncGuestOverlay and package-omarchy-rootfs.sh.
if grep -q '"omdroid-backgrounds\.sh"' "$gradle" && grep -q '"backgrounds/\*\*"' "$gradle"; then
  pass "app/build.gradle.kts registers omdroid-backgrounds.sh and backgrounds/**"
else
  bad "app/build.gradle.kts missing omdroid-backgrounds.sh or backgrounds/**"
fi

if grep -q 'omdroid-backgrounds\.sh' "$packager" && grep -q 'etc/phoshdroid/backgrounds' "$packager"; then
  pass "rootfs/package-omarchy-rootfs.sh registers omdroid-backgrounds.sh and backgrounds"
else
  bad "rootfs/package-omarchy-rootfs.sh missing omdroid-backgrounds.sh or backgrounds"
fi

work="$(mktemp -d "${TMPDIR:-/tmp}/backgrounds-test.XXXXXX")" || exit 1
trap 'rm -rf "$work"' EXIT

run_repair() { # home src_dir out_file err_file -> returns script exit code
  HOME="$1" OMDROID_BACKGROUNDS_SRC="$2" bash "$script" >"$3" 2>"$4"
}

# --- Case 1: empty/fresh state dir gets all eight and default link
h1="$work/case1"
mkdir -p "$h1"
run_repair "$h1" "$bg_src" "$work/c1.out" "$work/c1.err"
rc=$?
bg1="$h1/.local/state/omarchy/current/theme/backgrounds"
link1="$h1/.local/state/omarchy/current/background"
if [ "$rc" -eq 0 ] && [ ! -s "$work/c1.out" ] && [ ! -s "$work/c1.err" ]; then
  pass "empty state dir: exit 0 and quiet on stdout/stderr"
else
  bad "empty state dir: rc=$rc out=[$(cat "$work/c1.out")] err=[$(cat "$work/c1.err")]"
fi

diff_count=0
for f in "${expected[@]}"; do
  if [ ! -f "$bg1/$f" ] || ! cmp -s "$bg_src/$f" "$bg1/$f"; then
    diff_count=$((diff_count + 1))
  fi
done
if [ "$diff_count" -eq 0 ]; then
  pass "empty state dir: all ${#expected[@]} wallpapers copied byte-identical"
else
  bad "empty state dir: $diff_count wallpapers missing or mismatched"
fi

if [ -L "$link1" ] && [ -e "$link1" ] && [ "$(readlink "$link1")" = "$bg1/0-winding-road.webp" ]; then
  pass "empty state dir: current/background points to 0-winding-road.webp and resolves"
else
  bad "empty state dir: unexpected background link ($(readlink "$link1" 2>/dev/null || echo missing))"
fi

# --- Case 2: dangling link (0.0.26-alpha device state) is repointed
h2="$work/case2"
bg2="$h2/.local/state/omarchy/current/theme/backgrounds"
link2="$h2/.local/state/omarchy/current/background"
mkdir -p "$bg2"
ln -s "$bg2/1-white.webp" "$link2"
run_repair "$h2" "$bg_src" "$work/c2.out" "$work/c2.err"
rc=$?
if [ "$rc" -eq 0 ] && [ ! -s "$work/c2.out" ] && [ ! -s "$work/c2.err" ] &&
   [ -L "$link2" ] && [ -e "$link2" ] && [ "$(readlink "$link2")" = "$bg2/0-winding-road.webp" ] &&
   [ "$(find "$bg2" -maxdepth 1 -type f | wc -l)" -eq "${#expected[@]}" ]; then
  pass "dangling link: repointed to 0-winding-road.webp and all ${#expected[@]} files populated"
else
  bad "dangling link: rc=$rc link=$(readlink "$link2" 2>/dev/null) count=$(find "$bg2" -maxdepth 1 -type f | wc -l)"
fi

# --- Case 3: second run is idempotent (changes nothing)
for f in "${expected[@]}"; do
  touch -d '2020-01-01 00:00:00 UTC' "$bg2/$f"
done
touch -h -d '2020-01-01 00:00:00 UTC' "$link2"
before_stat="$(stat -c '%n %i %Y %s' "$bg2"/* "$link2" | sort)"
run_repair "$h2" "$bg_src" "$work/c3.out" "$work/c3.err"
rc=$?
after_stat="$(stat -c '%n %i %Y %s' "$bg2"/* "$link2" | sort)"
if [ "$rc" -eq 0 ] && [ ! -s "$work/c3.out" ] && [ ! -s "$work/c3.err" ] &&
   [ "$before_stat" = "$after_stat" ] && [ "$(readlink "$link2")" = "$bg2/0-winding-road.webp" ]; then
  pass "second run: exit 0, quiet, inodes/mtimes/target unchanged"
else
  bad "second run: rc=$rc stat-match=$([ "$before_stat" = "$after_stat" ] && echo yes || echo no)"
fi

# --- Case 4: owner-chosen link that resolves is left alone
h4="$work/case4"
bg4="$h4/.local/state/omarchy/current/theme/backgrounds"
link4="$h4/.local/state/omarchy/current/background"
custom4="$h4/Pictures/owner-wallpaper.webp"
mkdir -p "$h4/Pictures" "$h4/.local/state/omarchy/current"
printf 'owner-image-bytes\n' > "$custom4"
ln -s "$custom4" "$link4"
run_repair "$h4" "$bg_src" "$work/c4.out" "$work/c4.err"
rc=$?
if [ "$rc" -eq 0 ] && [ ! -s "$work/c4.out" ] && [ ! -s "$work/c4.err" ] &&
   [ -L "$link4" ] && [ "$(readlink "$link4")" = "$custom4" ] &&
   [ "$(find "$bg4" -maxdepth 1 -type f | wc -l)" -eq "${#expected[@]}" ]; then
  pass "owner-chosen link: preserved while seeding all ${#expected[@]} theme wallpapers"
else
  bad "owner-chosen link: rc=$rc link=$(readlink "$link4" 2>/dev/null)"
fi

# --- Case 5: same-named existing file is not overwritten
h5="$work/case5"
bg5="$h5/.local/state/omarchy/current/theme/backgrounds"
link5="$h5/.local/state/omarchy/current/background"
mkdir -p "$bg5"
sentinel="owner-custom-0-winding-road"
printf '%s\n' "$sentinel" > "$bg5/0-winding-road.webp"
touch -d '2020-01-01 00:00:00 UTC' "$bg5/0-winding-road.webp"
before5="$(stat -c '%i %Y %s' "$bg5/0-winding-road.webp")"
run_repair "$h5" "$bg_src" "$work/c5.out" "$work/c5.err"
rc=$?
after5="$(stat -c '%i %Y %s' "$bg5/0-winding-road.webp")"
others_ok=1
for f in "${expected[@]}"; do
  [ "$f" = "0-winding-road.webp" ] && continue
  if ! cmp -s "$bg_src/$f" "$bg5/$f"; then
    others_ok=0
  fi
done
if [ "$rc" -eq 0 ] && [ ! -s "$work/c5.out" ] && [ ! -s "$work/c5.err" ] &&
   [ "$(cat "$bg5/0-winding-road.webp")" = "$sentinel" ] &&
   [ "$before5" = "$after5" ] && [ "$others_ok" -eq 1 ] &&
   [ "$(readlink "$link5")" = "$bg5/0-winding-road.webp" ]; then
  pass "same-named file: untouched, other 7 copied, link resolves to owner file"
else
  bad "same-named file: rc=$rc content=[$(cat "$bg5/0-winding-road.webp")] stat-match=$([ "$before5" = "$after5" ] && echo yes || echo no) others_ok=$others_ok"
fi

# --- Case 6: missing source directory reports one line on stderr and exits 1 cleanly
h6="$work/case6"
mkdir -p "$h6"
missing_dir="$work/no-such-backgrounds"
run_repair "$h6" "$missing_dir" "$work/c6.out" "$work/c6.err"
rc=$?
err_lines="$(wc -l < "$work/c6.err")"
if [ "$rc" -eq 1 ] && [ ! -s "$work/c6.out" ] && [ "$err_lines" -eq 1 ] &&
   grep -q "missing source directory $missing_dir" "$work/c6.err" &&
   [ ! -e "$h6/.local" ] && [ ! -L "$h6/.local/state/omarchy/current/background" ]; then
  pass "missing source dir: exit 1, one error line on stderr, no broken state created"
else
  bad "missing source dir: rc=$rc out=[$(cat "$work/c6.out")] err_lines=$err_lines err=[$(cat "$work/c6.err")]"
fi

if [ "$fail" -eq 0 ]; then
  echo "VERDICT: PASS"
  exit 0
fi
echo "VERDICT: FAIL"
exit 1

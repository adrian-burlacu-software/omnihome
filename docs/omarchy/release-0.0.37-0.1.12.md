# Releases 0.0.37-alpha (desktop) and 0.1.12-alpha (agent)

Round: publish both Omdroid packages from one host, rewrite the README so a
stranger can act on it.

Branch `release/0.0.37-agent`, cut from `origin/main` = `25708dc` (contains PR
#120, the llama.cpp unix-socket backend).

## STATUS TABLE

| # | Item | Status | Proof |
|---|------|--------|-------|
| 1 | Version bump: desktop 36 -> 37, agent 40 -> 41 | PASS | `app/build.gradle.kts` |
| 2 | `:app:assembleTensorfoldDebug` (agent APK, vc 41) | PASS | `BUILD SUCCESSFUL in 1m 39s`; APK 349,571,140 B, aapt2: `versionCode='41' versionName='0.1.12-alpha'`; carries `assets/bootstrap.bin`, `assets/rootfs-agent.bin`, `assets/models.json` |
| 3 | `./rootfs/package-omarchy-rootfs.sh` (desktop guest image) | PASS | `PKG_EXIT=0`; `rootfs.bin` 984,203,942 B, 72,589 members, sha256 `6bd7fba6…`; `desktop.bin` 26,138,661 B sha256 `2e0003c1…`; overlay applied (fake root, uv 0.13.12, `/etc/phoshdroid/ai`, cage + wlroots + libliftoff) |
| 3b | Agent guest image verification | PASS | `./rootfs/verify-agent-image.sh app/src/main/assets/rootfs-agent.bin`: `Members: 24996, compressed 206M, VERDICT: PASS`; the image carries `etc/phoshdroid/ai/bin/llama-server`, `omdroid-ai.sh`, `qwen-demo-server.py`, `models.json` |
| 4 | `./gradlew :app:assembleOmdroidDebug` (desktop APK) | PENDING | |
| 5 | `./gradlew :app:test` | PENDING | |
| 6 | `./gradlew :app:lintDebug` | PENDING | |
| 7 | Leak gate on the staged diff | PENDING | |
| 8 | Release `v0.1.12-alpha` with the agent APK attached | PENDING | |
| 9 | Release `v0.0.37-alpha` with the desktop APK attached | PENDING | |
| 10 | README rewritten for both packages | PENDING | |
| 11 | Pull request open | PENDING | |

## Assets

| Asset | Bytes | sha256 |
|---|---|---|
| `omdroid-agent-0.1.12-alpha.apk` | 349,571,140 | `c391366277635597c53aa68bbc955835ea248ad242bd880bf9d844057e01cd89` |
| `omdroid-0.0.37-alpha.apk` | 1,144,934,995 | `61d5f541c884e7579ed8a1c3ecd5a269d20583d76ed0cee48b959976a6983d68` |

The agent APK's two images are byte-identical to the build measured on the device
(bootstrap.bin `0aaedff7…`, rootfs-agent.bin `b31fa0d5…`); the only difference from
that measured build is the version stamp (vc 40 -> 41).

## Premise checks

- **"The agent guest image and bootstrap now ship in the APK" — not a change.**
  0.1.11 already shipped both: its APK carries `assets/rootfs-agent.bin`
  (207,949,647 B) and `assets/bootstrap.bin` (91,623,594 B). What changed is their
  content: the new image (214,978,089 B) carries `ai/bin/llama-server` and the
  unix-socket supervisor, the catalogue has the Qwen4 entry (`models.json` 3,092 ->
  4,204 B), and the bootstrap is smaller (71,844,011 B). The release notes say that
  instead of claiming the image is new to the APK.
- The agent APK the brief described (349,572,784 B, sha256 `fb6b5c63…`, built from
  `25708dc` in the `build/agent-image` worktree) was rebuilt here from the same
  commit to move the version stamp to vc 41; its two images are byte-identical to
  the measured build.
- `rootfs/overlays/` does not exist in this tree, so 0.0.37's APK carries no delta
  overlay (`syncGuestImageOverlays` NO-SOURCE). The desktop image is new, so an
  update extracts the new base over the existing tree.
- No device is attached (`adb devices` empty), so neither APK was installed this
  round.

## Notes for the owner

PENDING
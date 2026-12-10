# Overlay OTA: guest-script fixes without an APK repack

`GuestOverlay` copies `rootfs/overlay/etc/phoshdroid/**` from the APK into the guest on every cold start, so a
one-line fix to a guest script used to mean a repack, an APK build and a sideload. The overlay can now also
arrive as a **signed bundle published as a GitHub Release asset**. The app verifies it, keeps it, and syncs
from it instead of the APK assets when it is newer. The APK's own overlay stays the baseline: a fresh install,
an install with no network and every failure below behave exactly as before this feature.

Code: `launch/OverlayRelease.kt` (manifest, key, verifier), `OverlayBundle.kt` (strict extractor),
`OverlayOtaStore.kt` (storage, source resolution, `GuestOverlaySync`), `OverlayOtaUpdater.kt` (the check),
`OverlayOtaHttp.kt` and `OverlayOta.kt` (Android edge), `SettingsFragment` (the action). Host side:
`rootfs/pack-overlay.sh`.

## Release assets

All three sit in one GitHub Release, the rolling pre-release tagged **`overlay-ota`**
(`https://github.com/zweck/omdroid/releases/download/overlay-ota/`). Not `/releases/latest`: GitHub's "latest"
skips pre-releases, and every Omdroid release is one.

| asset | content |
| --- | --- |
| `overlay-<versionName>-<versionCode>.tar.zst` | `guest-overlay.manifest` first, then `guest-overlay/etc/phoshdroid/...`: the layout the APK carries as assets |
| `overlay.json` | the signed manifest, below |
| `overlay.json.sig` | detached DER ECDSA P-256 / SHA-256 signature over the exact bytes of `overlay.json` |

```json
{"schema":"omdroid-overlay-release-v2","versionName":"0.1.22","versionCode":122,"generation":7,
 "minAppVersionCode":37,"bundle":"overlay-0.1.22-122.tar.zst","sha256":"<64 lower-case hex>","size":1234567}
```

What each number means, and what it must never be used for:

| field | meaning |
| --- | --- |
| `generation` | **The only number that orders overlays.** A required integer >= 1, raised by one for every published bundle, given to the packer explicitly (`--generation`), never derived from git or a clock |
| `minAppVersionCode` | A pure floor on the **installed app's own `versionCode`**: an app below it refuses the bundle. It says nothing about which overlay is newer |
| `versionName`, `versionCode` | Labels for people and for the bundle's file name. No decision compares them. The two APK flavours keep unrelated `versionCode` lines (omdroid 37, tensorfold 107 at the time of writing), which is exactly why they cannot order anything |

`bundle` must equal `overlay-<versionName>-<versionCode>.tar.zst`; `versionName` is `[0-9A-Za-z][0-9A-Za-z._+-]{0,63}`;
`sha256` and `size` describe the whole `.tar.zst`. Unknown keys are ignored. **Schema choice: v2, strict.** The first
draft had no `generation` (schema `...-v1`); nothing was ever published, so instead of reading a missing generation as
0, a v1 manifest is refused as an unsupported schema, and so is any manifest without a valid `generation`.

## Trust

An ECDSA P-256 public key is compiled into the app as `app/src/main/assets/overlay-pubkey.pem`
(`java.security.Signature("SHA256withECDSA")`; Ed25519 is not reliably present from API 31). The file may hold
**several** `PUBLIC KEY` blocks (a key ring); each must be P-256 or the whole file is refused, which turns the
feature off rather than trusting something unintended. The private key is never in the repository:
`rootfs/pack-overlay.sh` reads its path from `OMDROID_OVERLAY_SIGNING_KEY`, refuses a key inside the work tree,
and refuses a key the committed public key does not contain.

**Rotation.** The trust root is the APK, so rotating means shipping an APK:

1. Generate the new key. Put **both** public keys in `overlay-pubkey.pem` and release an APK with it.
2. Start signing with the new key once the installs you care about have that APK. Installs that still run an
   older APK trust only the old key and simply stop seeing updates (they keep the APK baseline); nothing breaks.
3. Release an APK whose `overlay-pubkey.pem` holds only the new key. A downloaded bundle that is stored on disk
   but signed by a key no longer in the file is dropped at the next start (it is re-verified every time).

There is no remote revocation: a leaked private key stays trusted by every installed APK that carries its public
half until that APK is replaced. That is the cost of a trust root with no server of its own. A bad signed bundle is superseded by publishing a good
one with a **higher generation**, for installs that check again.

**Consequence of the persisted generation (read before relying on rotation to recover from a leak).** The high-water
mark outlives a key rotation, an app update and a dropped bundle, so a leaked key that signs a very high `generation`
(up to 2,147,483,647) can push it past anything the legitimate key publishes next, on every device that checked in
the meantime. Recovery is a legitimate release with a still higher generation; against the maximum there is none
short of clearing the app's data. The straightforward fix, if this risk matters, is to store the trust ring's
fingerprint beside the mark and forget the mark when an APK ships a different ring. It is not implemented.

## Version gate

Let **`baseline`** be `OVERLAY_BASELINE_GENERATION` in `app/build.gradle.kts` (the generation of the overlay the APK
carries in its assets; 0 until a release raises it), **`applied`** the generation of the verified downloaded bundle on
disk (0 if none), and **`high-water`** the highest generation this device ever promoted (below).
`have = max(baseline, applied)` is what the device runs; `seen = max(have, high-water)` is the most it ever had.

| a release with generation `g` | result |
| --- | --- |
| `g < seen` | **refused** (`OLDER_GENERATION`, "Update refused: ..."), nothing downloaded: a rollback, or a mistake |
| `g == have` | **up to date**, nothing downloaded, whatever its `versionCode`, `versionName` or files say |
| `g > have`, `minAppVersionCode > installed versionCode` | refused (`APP_TOO_OLD`), nothing downloaded |
| `g > have` otherwise | download, verify, promote. `g == high-water > have` is allowed: the bundle that earned the mark was dropped, and the same generation heals it |

A downloaded overlay is used at a cold start only while its generation is above `baseline`; an app update that
carries it (or something newer) retires the stored bundle. A higher `versionCode` alone never retires or replaces
anything.

**`baseline` is an addition to the gate as first specified** ("compare with the applied bundle's generation"): without
it, an APK update that contains newer scripts than a stored download would be shadowed by that download for as long as
no newer bundle was published. It ships as `0`, which is exactly the original rule. When cutting an APK, raise it to
the generation of the newest published bundle whose scripts the tree contains; `pack-overlay.sh` refuses a
`--generation` that is not above it.

## Where the applied generation lives

Under the app's private `files/overlay-ota/`, **beside the guest, not inside it**:

- `current/overlay.json` + `.sig` (the signed manifest of the bundle in use, re-verified at every cold start), and
- `high-water-generation`, a one-line file written by `OverlayOtaStore.promote` (before the swap, `fsync` + rename) and
  never removed by anything that drops a bundle.

| event | generation kept? |
| --- | --- |
| app update (`pm install -r`) | yes: `filesDir` is preserved, and `allowBackup` is off so nothing is restored over it |
| guest re-extraction, "Reset to Factory", a guest migration | yes: those replace `installed-rootfs/omarchy*` only. The next cold start writes the stored bundle into the fresh guest |
| a damaged, stale or rotated-out bundle is dropped | the bundle goes, **the high-water mark stays**, so an older signed release cannot replace it (this was the one way the first design lost it: the generation lived only inside `current/`) |
| the high-water file is lost or garbled | it reads as 0 and is restored from the verified bundle at the next cold start if one is still there; if both are gone, the device is where a fresh install is |
| app data cleared / app uninstalled | no: nothing survives, and the guest is gone too, so it is a fresh install on the APK baseline |

## Apply path

1. Fetch `overlay.json` and `overlay.json.sig` (size-capped); **verify the signature, then parse**.
2. Apply the generation gate and the app floor (above). Nothing has been downloaded yet if either says no.
3. Download the bundle to staging: exactly the signed `size`, SHA-256 equal to the signed `sha256`.
4. Extract: every member must be a plain file (or directory) at `guest-overlay/etc/phoshdroid/...` valid under
   `GuestOverlay.validPath` (no absolute names, `..`, `.`, empty segments, backslashes, control characters, links,
   devices, duplicates), within 5,000 members and 512 MiB; the files must be exactly the ones
   `guest-overlay.manifest` lists, with its sizes and SHA-256. This is stricter than the APK's overlay, which may
   name any path under the guest root.
5. Record the generation as the high-water mark, then swap the verified tree in as `files/overlay-ota/current/` with
   one directory rename (with the signed `overlay.json` and signature beside it).
6. At the **next cold start** `GuestOverlaySync` re-verifies the stored signature and gate, then runs the existing
   `GuestOverlay.sync` from it: same per-file checksum check, state file and mode repair as the APK path. The
   check never rewrites a running guest.

Any failure (no release, 404, network error, bad signature, short or padded download, checksum mismatch, unsafe
or inconsistent bundle, a release needing a newer app, a lower generation) leaves `current/` as it was and is shown as the status
line. If a stored bundle later turns out unusable, or fails while it is copied, it is dropped and the APK's
overlay is synced instead, which also puts back any file the failed attempt had replaced.
The cold start logs `overlay-source=apk` or `overlay-source=ota <versionName> (<versionCode>)`.

## Trigger

Settings, "Guest scripts": **Check for guest-script update** (the summary is the status line: which scripts are
active, what the last check said and when) and **Check at start** (default **off**; unmetered network only; at
most every six hours; its own thread, never blocking the launch). No service, no job scheduler.

## Publishing

```sh
export OMDROID_OVERLAY_SIGNING_KEY=/path/outside/the/repo/key.pem
rootfs/pack-overlay.sh --generation 7 --version-name 0.1.23 --version-code 123 --min-app 0
# prints the sha256s and the gh commands; nothing is uploaded by the script
```

`--generation` is required and must be above the tree's `OVERLAY_BASELINE_GENERATION` (and, by your own bookkeeping,
one above the last bundle you published). `--version-name`/`--version-code` are labels. `--min-app` is the floor on the
installed app's `versionCode`: `0` for any app, and a value above 37 locks the omdroid flavour out, above 107 the
tensorfold one too. The packer runs `:app:syncGuestOverlay`, so the bundle is exactly what an APK
built from the same tree carries. Rebuilding unchanged inputs gives a byte-identical bundle and `overlay.json`
(the signature differs: ECDSA is randomised). Upload the bundle, then `overlay.json.sig`, then `overlay.json`
(`gh release upload overlay-ota ... --clobber`); a client that fetches between the last two sees a manifest that
does not match its signature, refuses it and tries again later.

## Limits

- `minAppVersionCode` is one number against two unrelated `versionCode` lines (omdroid 37, tensorfold 107). It is
  only meaningful as `0`, or as a floor valid for both lines, or when a bundle is published for one flavour's users.
  A per-flavour floor would need a schema change.
- Ordering is by `generation` only, so two different bundles must never share one: the app calls the second "up to date".
- A bundle never deletes a file; a script removed upstream stays in the guest, as with the APK overlay.
- Binaries in the overlay (`ai/bin/*`, `lib/*.so`) can depend on the guest's package cohort
  (`GuestRuntimeCompatibility`). Use `--min-app` for such a bundle; the app does not check the cohort itself.

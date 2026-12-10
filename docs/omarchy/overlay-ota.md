# Overlay OTA: guest-script fixes without an APK repack

> **Omnihome:** off. `app/src/main/assets/overlay-pubkey.pem` holds no key (upstream Omdroid's was taken out:
> its bundles carry Omdroid's guest scripts and would replace Omnihome's), the release URL is this repository's
> own (`BuildConfig.UPDATE_REPO`), and the "Guest scripts" settings are hidden while no key is trusted. To turn
> it on, commit Omnihome's own P-256 public key there and publish bundles to this repository's `overlay-ota` release.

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

**Rotation recovers the update channel, because the high-water mark is kept per signing key.** The mark of the
highest generation a device ever promoted is recorded against the fingerprint of the key that signed it
(`OverlayTrust.fingerprint`: SHA-256 over the P-256 point) and counts **only while that key is in the running APK's
ring**:

| situation | result |
| --- | --- |
| a leaked key signs generation 900000 while it is still in the ring | accepted and applied (it is trusted: this is the attack), and every legitimate release below 900000 is refused on the devices that took it |
| the next APK ships a ring without that key | the forged bundle no longer verifies and is dropped; **its mark stops counting and is deleted at the next write**; the new key publishes from where it left off |
| the surviving key had earned generation 7 and the ring changes | its mark stays: replaying that key's older bundles (generation 5) is still refused. A ring-wide reset would forget it, and would also fire on the first step of a rotation, which only *adds* a key |
| a mark is lost, garbled, or in the pre-fingerprint format (a bare integer) | it reads as no mark and is restored from the verified bundle at the next cold start |

What rotation does **not** do, so that nobody leans on it for more than it gives:

- It only reaches devices that install the new APK. A device that keeps the old APK keeps trusting the leaked key.
- During the overlap (both keys in the ring, step 1 below) the leaked key can still poison the mark. Keep the overlap
  short, and cut the APK that drops the old key as soon as the new key is publishing.
- It does not undo what a forged bundle already did. Its scripts ran in the guest, and nothing is deleted from the
  guest: a file the APK carries is restored at the next cold start (the bytes differ), but a file the forged bundle
  added, and anything its scripts wrote elsewhere in the guest, stays. A leak that was exploited needs a guest reset.
- A rotation APK is also the floor for everything published before it was cut: its baseline (`rootfs/overlay/GENERATION`,
  below) refuses older generations whoever signed them. The per-key mark only has to cover what a dropped key earned
  *after* that APK was cut.

## Version gate

Let **`baseline`** be `BuildConfig.OVERLAY_BASELINE_GENERATION` (the generation of the overlay the APK carries in
its assets, read from `rootfs/overlay/GENERATION` at build time; see below), **`applied`** the generation of the
verified downloaded bundle on disk (0 if none), and **`high-water`** the highest generation this device ever promoted
under a key the running APK still trusts (below).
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
no newer bundle was published. Nobody types it: it is the one integer in the committed file **`rootfs/overlay/GENERATION`**, and
both `app/build.gradle.kts` (for `BuildConfig`) and `rootfs/pack-overlay.sh` read it through the same parser,
`rootfs/overlay-generation.py`. The packer refuses a `--generation` that is not above the file and, once the bundle is
built and signed, **writes the new generation into the file**, so the next APK built from the tree carries it as its
baseline and there is no release step that can forget it. The file is strict: exactly one integer from 0 to
999,999,999 with no sign, padding or leading zeros. A missing, empty or malformed file stops the Gradle build
("The overlay generation is unusable...") and the packer; it is never read as 0, which would let an older bundle apply
over this APK's scripts. It sits outside `etc/phoshdroid/`, so it is not shipped into the guest.

One thing is still a person's: **commit the file with the release** (`git status` shows it modified after the pack).
A pack whose file is not committed leaves the next APK with the old baseline.

## Where the applied generation lives

Under the app's private `files/overlay-ota/`, **beside the guest, not inside it**:

- `current/overlay.json` + `.sig` (the signed manifest of the bundle in use, re-verified at every cold start), and
- `high-water-generation`, written by `OverlayOtaStore.promote` (before the swap, `fsync` + rename) and never
  removed by anything that drops a bundle. A header line (`omdroid-overlay-high-water-v2`) and one
  `<signer fingerprint>\t<generation>` line per key that has promoted a bundle and is still in the ring.

| event | generation kept? |
| --- | --- |
| app update (`pm install -r`) | yes: `filesDir` is preserved, and `allowBackup` is off so nothing is restored over it |
| guest re-extraction, "Reset to Factory", a guest migration | yes: those replace `installed-rootfs/omarchy*` only. The next cold start writes the stored bundle into the fresh guest |
| a damaged or stale bundle is dropped | the bundle goes, **the high-water mark stays**, so an older signed release cannot replace it (this was the one way the first design lost it: the generation lived only inside `current/`) |
| the bundle's key is rotated out of the ring | the bundle goes, and so does the mark that key earned: a leaked key must not be able to hold the channel; the surviving key's mark stays |
| the high-water file is lost or garbled | it reads as no mark and is restored from the verified bundle at the next cold start if one is still there; if both are gone, the device is where a fresh install is |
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

`--generation` is required and must be above the tree's `rootfs/overlay/GENERATION`, which the packer then raises to
it (`--no-record` packs without touching the file, for a trial). Commit the file with the release. `--version-name`/`--version-code` are labels. `--min-app` is the floor on the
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

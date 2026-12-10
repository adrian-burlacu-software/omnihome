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
{"schema":"omdroid-overlay-release-v1","versionName":"0.1.22","versionCode":122,
 "minAppVersionCode":112,"bundle":"overlay-0.1.22-122.tar.zst","sha256":"<64 lower-case hex>","size":1234567}
```

`bundle` must equal `overlay-<versionName>-<versionCode>.tar.zst`; `versionName` is `[0-9A-Za-z][0-9A-Za-z._+-]{0,63}`;
`sha256` and `size` describe the whole `.tar.zst`. Unknown keys are ignored, a different `schema` is refused.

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
half until that APK is replaced. That is the cost of a trust root with no server of its own. Overwriting the
three release assets with a fresh signed bundle does supersede a bad one for installs that check again.

## Version gate

A release is taken only when `versionCode >` the larger of the installed APK's `versionCode` and the version of
the overlay already downloaded, **and** `minAppVersionCode <=` the installed `versionCode`. A downloaded overlay
is used only while its `versionCode` is still greater than the APK's; an APK update that catches up retires it.

## Apply path

1. Fetch `overlay.json` and `overlay.json.sig` (size-capped); **verify the signature, then parse**.
2. Apply the gate. Nothing has been downloaded yet if it says no.
3. Download the bundle to staging: exactly the signed `size`, SHA-256 equal to the signed `sha256`.
4. Extract: every member must be a plain file (or directory) at `guest-overlay/etc/phoshdroid/...` valid under
   `GuestOverlay.validPath` (no absolute names, `..`, `.`, empty segments, backslashes, control characters, links,
   devices, duplicates), within 5,000 members and 512 MiB; the files must be exactly the ones
   `guest-overlay.manifest` lists, with its sizes and SHA-256. This is stricter than the APK's overlay, which may
   name any path under the guest root.
5. Swap the verified tree in as `files/overlay-ota/current/` with one directory rename (with the signed
   `overlay.json` and signature beside it).
6. At the **next cold start** `GuestOverlaySync` re-verifies the stored signature and gate, then runs the existing
   `GuestOverlay.sync` from it: same per-file checksum check, state file and mode repair as the APK path. The
   check never rewrites a running guest.

Any failure (no release, 404, network error, bad signature, short or padded download, checksum mismatch, unsafe
or inconsistent bundle, a release needing a newer app) leaves `current/` as it was and is shown as the status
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
rootfs/pack-overlay.sh --version-name 0.1.23 --version-code 123 --min-app 107
# prints the sha256s and the gh commands; nothing is uploaded by the script
```

`--version-code` must exceed the `versionCode` of every APK that should take the update, and `--min-app` is the
lowest `versionCode` that may. The packer runs `:app:syncGuestOverlay`, so the bundle is exactly what an APK
built from the same tree carries. Rebuilding unchanged inputs gives a byte-identical bundle and `overlay.json`
(the signature differs: ECDSA is randomised). Upload the bundle, then `overlay.json.sig`, then `overlay.json`
(`gh release upload overlay-ota ... --clobber`); a client that fetches between the last two sees a manifest that
does not match its signature, refuses it and tries again later.

## Limits

- The two flavours have independent `versionCode` lines (`omdroid` 37, `tensorfold` 107 at the time of writing),
  and the desktop line does not advance when scripts change. `versionCode >` installed is therefore a weak
  "newer than the scripts in this APK" test for the `omdroid` flavour, and one `minAppVersionCode` cannot say
  "needs host feature X" for both lines. A dedicated overlay generation number, stamped into the APK and the
  bundle by the same build, would fix both; the comparison number is one parameter (`installedVersionCode`).
- A bundle never deletes a file; a script removed upstream stays in the guest, as with the APK overlay.
- Binaries in the overlay (`ai/bin/*`, `lib/*.so`) can depend on the guest's package cohort
  (`GuestRuntimeCompatibility`). Use `--min-app` for such a bundle; the app does not check the cohort itself.

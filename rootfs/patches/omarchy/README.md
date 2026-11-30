# Pinned Omarchy Android adaptations

`../../desktop.lock.json` pins Omarchy **v4.6.0-rc1**, resolved commit
`745271ccd293fc2e7a233b269004a9926a5c6cb4`, and its source archive checksum.
`package-desktop.py` applies these patches with `git apply --check`, copies the
maintained Android bridge from the overlay, and builds a deterministic payload.
Neither a moving branch nor `latest` selects the desktop source.

The patch retains the upstream 4.6 UI and command behavior while adapting:

- Shell launch, application launch and IPC to a guest without user systemd.
- Plugin discovery to the prebuilt, length-framed index. First-party adapters
  live inside their original source directories, preserving 4.6's trust checks.
- Wi-Fi, Bluetooth and audio to the existing Android bridge, using native
  Omarchy panel components and retaining Android's permission/confirmation flow.
- Display controls to the nested output, and services without guest hardware.
- Codex launch to Omdroid's existing explicit consent wrapper.
- Version reporting and desktop updates to the APK's pinned release.
- Agent usage refresh after the startup cover finishes, with at most two
  collectors running concurrently under PRoot. Cached records remain visible;
  explicit refreshes and the normal periodic refresh are retained.
- On-demand bar-widget components under PRoot: the built-in bar publishes all
  widget metadata, but imports a widget implementation only when configured in
  the layout. Native sessions and custom bars retain eager component loading.
- Cacheable shared QML modules: Commons and Ui retain their module identifiers
  while loading from the APK's fixed `/usr/share/omarchy` installation path.
- Initial wallpaper path reuse under PRoot: consume the launcher's resolved
  path once; later service creation and plugin reload resolve the current link.

The older runtime adaptations originate in BlackFireAlex/omarchy-android
v0.1.1 (MIT; see `LICENSE.android`). They are rebased here onto 4.6 rather than
applying the old patches with rejected hunks. Existing Omdroid Android controls
are likewise ported to the current upstream panels. The source tree retains
Omarchy's own license.

The existing Hyprland, aquamarine, Mesa, Qt and Quickshell binaries remain
pinned by the base bundle and Omdroid's compositor packages. This does not run
desktop package migrations, install Omarchy's entire desktop application set,
or perform an Arch system upgrade. Application packages already installed by
the user remain in place.

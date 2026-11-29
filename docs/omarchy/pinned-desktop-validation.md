# Omarchy 4.6.0-rc1 validation

Validated on 2026-11-29 with the pinned source commit
`745271ccd293fc2e7a233b269004a9926a5c6cb4` and the existing v0.1.1 ARM64
Android base. The APK is version code 26, `0.0.26-alpha`; the tablet build
uses the existing local development signing identity and a development suffix.

## Automated checks

- App lint: zero errors, 41 warnings.
- Full debug and release JVM suites: 348 passed and one existing asset-dependent
  test skipped in each variant. The new eight updater tests all passed,
  including installation of the actual generated desktop archive.
- Guest CI checks passed for display scale, socket discovery, fullscreen tools,
  Android network/Bluetooth models and adapters, agents, completeness hooks,
  and audio. The framed plugin-index test passed, including forged delimiters
  in an untrusted manifest. The final patched shell commands pass `bash -n`.
- The existing ARM64 Hyprland binary accepts the 4.6 configuration (`config ok`).
  On-device compilation of 47 shell/plugin QML entrypoints reported zero failures.
- Two independently packaged desktop archives are byte-identical. The payload
  identity in the fresh image matches the APK's incremental update payload.

## Device checks

- Updated the existing v0.0.25 install without uninstalling or clearing data.
  The app replaced the managed source tree, reached the ready marker, and
  removed the completed transaction and previous tree.
- A second cold start reached the ready marker without replacing the payload;
  its identity and marker modification time stayed unchanged, no transaction
  remained, and the corrected logo was still visible.
- All 77 sampled configuration/preference file hashes matched after the initial
  upgrade. After the final restart, 76 still matched; Android's own `IDSCount`
  runtime counter changed from 1 to 2. User configuration samples stayed
  unchanged. Full home and configuration backups were retained outside the
  repository.
- Display probe passed: X root, cage and Hyprland agree at 2800×1752, scale 2;
  the shell surfaces fit the 1400×876 logical desktop.
- Opened the native Android-backed Wi-Fi, Bluetooth and audio panels. Wi-Fi
  details and connected Bluetooth devices were shown; audio displayed Android's
  current media volume after extending the shared status model.
- Terminal and Files launch successfully; Files uses the installed Nautilus
  when Folio is absent. The symlinked `omarchy` CLI discovers the updated commands.
- The corner logo renders correctly after explicitly loading the bundled
  Omarchy font. U+E900 otherwise resolves to the Nerd Font COBOL glyph.

## Scope and limits

This upgrades the pinned Omarchy source, shell and Android adaptations. It keeps
the existing graphics stack and application packages; it does not perform an
Arch package upgrade or install the full desktop application set. A fresh image
was built and its payload identity verified; the device test used an existing
installation to exercise preservation, rather than wiping the tablet.

The guest still emits nonfatal warnings for unavailable desktop services such
as UPower, NetworkManager and PipeWire, and a network-panel layout binding
warning. The Android-backed controls and desktop readiness checks passed.
Private device logs, screenshots, backups and signing material are not included
in this repository.

# Vendored Wayland protocol: input-method-unstable-v2

`input-method-unstable-v2.xml` is the input-method protocol the guest
compositor implements. It is **not** in the guest image's wayland-protocols
(1.49 ships `unstable/input-method/input-method-unstable-v1.xml` only), so the
sensor's build needs its own copy.

Source: `hyprwm/Hyprland`, tag `v0.56.1`, file `protocols/input-method-unstable-v2.xml`
(the same file the guest's `/opt/omarchy-android/hyprland/bin/Hyprland` was
generated from). The compositor's copy is the authority for the wire format:
this revision's `zwp_input_method_v2.commit` carries a `serial` argument, and
the generated server code in Hyprland is built from exactly this XML.

- sha256: `99414dbad9458e71aa1fa01bc45f94ca6685787bfcb4d98948f72c1b45b60703`
- licence: MIT (the copyright block is in the file), the same licence as
  wayland-protocols
- pinned in `rootfs/build-text-focus.sh`, which refuses to build when the file
  changes

Upgrade policy: replace the file together with the Hyprland version in the
guest image, update the checksum in `build-text-focus.sh`, and rerun
`./rootfs/build-text-focus.sh` so the committed binary and the protocol agree.

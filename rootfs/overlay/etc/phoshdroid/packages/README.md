# Pinned guest package update

`vapoursynth-81-1-aarch64.pkg.tar.xz` is the unmodified official Arch Linux ARM
package, including its detached signature. It replaces the base image's 77-2
package through pacman on the first guest start after installation/update.
No download happens at runtime. Subsequent starts skip the transaction; removed
packages and versions newer than this pin are left alone.

- Package: http://mirror.archlinuxarm.org/aarch64/extra/vapoursynth-81-1-aarch64.pkg.tar.xz
- Signature: the same URL with `.sig` appended.
- SHA-256: `ed98272865ca1f0e23f4c175e19d74fc98bad9bf936fcdf3d3fd2a31e6b5fee6`
- Verified signing key: `68B3537F39A313B3E574D06777193F152BDBE6A6`, Arch Linux ARM Build System.
- Signature verified against the pinned base image's pacman keyring.
- Package information: https://archlinuxarm.org/packages/aarch64/vapoursynth
- Upstream source, tag R81: https://github.com/vapoursynth/vapoursynth/tree/R81
- Arch packaging source: https://gitlab.archlinux.org/archlinux/packaging/packages/vapoursynth
- Licenses: LGPL-2.1-or-later and OFL-1.1; license files are included in the package.

The package's stock login profile exports the library path directly. Omdroid
does not rewrite that profile. The tablet's existing glibc, libgcc, libstdc++,
zimg and Python satisfy the dependencies; no other package upgrade was needed.

Keep this directory in both the rootfs packager and `syncGuestOverlay`. When
changing the pin, update the helper's version/checksum and device validation.

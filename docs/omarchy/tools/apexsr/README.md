# Omdroid Apex SR 2 renderer check

Run `docs/omarchy/tools/apexsr/check.sh` on a Linux host with CMake, a C compiler, Mesa, and EGL and GLES development files. It runs the app's GL code and embedded shader on surfaceless Mesa with GLES 3.1, then checks the GLES 3.0 bilinear fallback. Add `--host-gpu` to run just the spatial test on the host's default surfaceless GLES 3.1+ driver.

The harness uses synthetic RGBA8 content. It fits a 1280 × 720 frame into 3200 × 2136, checks colour and orientation at the corners, verifies the black bars, checks the effect of sharpening and compares against bilinear scaling. Green channel reconstruction must stay inside the nearest 2 × 2 texel range within two levels of 8-bit quantization. A translucent overlay tests premultiplied blending and clipping. Counts can differ across drivers.

The source kernel is the spatial path in ApexGP `game/shaders/apex_sr2.gdshaderinc` at `22e69cfad22ddbf9fbcdfc8cf94da4489cd529af`. The port excludes temporal history and game-specific focus weighting. Home uploads the Android compositor's private RGBA copy of each shared-memory layer. The shader runs on enlarged opaque game layers. Popups and translucent layers use ordinary filtering. A failed EGL context or swap returns the window to the existing CPU drawing path.

This check covers the GLES programs, texture upload and draw calls. It does not exercise Android SurfaceHolder, Wayland transport, the game client or on-device frame pacing.

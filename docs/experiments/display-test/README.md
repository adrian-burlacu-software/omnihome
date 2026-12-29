# GPU display test

Can the desktop's own GPU driver draw straight into Android's screen buffers? If it can, a
desktop could reach the screen without the X server and without copying frames (the design
Portal calls Anland; no Portal code is used here, see the project's licence decision).

Two steps, both written for Omnihome:

1. `dma-heap-test.c` runs in the desktop alone: it takes a buffer from Android's kernel
   allocator (`/dev/dma_heap/system`), imports it into Vulkan, has the GPU write a pattern and
   reads it back. Galaxy S25 FE (Xclipse, `RADV GALILEO` on amdgpu DRM 3.49), 2026-12-29:
   65,536 of 65,536 pixels correct with a LINEAR modifier.
2. `omnihome-display-test.c` is the desktop half of **Settings > Experiments > GPU display
   test**. The app (`display-test/`, `app/.../experiments/DisplayTest.kt`) allocates a buffer
   from Android's display allocator (GPU sampled + colour output + composer overlay, no CPU
   access), serves it on `$XDG_RUNTIME_DIR/omnihome-display-test.sock` with
   `AHardwareBuffer_sendHandleToUnixSocket`, and shows it once this program has drawn into it.
   The program prints the buffer's layout (stride, usage, gralloc handle ints) and imports the
   first fd as a LINEAR image with that stride. A tiled buffer shows as scrambled blocks.

Build both with `./build.sh` (NDK clang plus a glibc sysroot from the desktop's own locked
packages); copy `out/omnihome-display-test` into the desktop and run it from a terminal after
tapping the setting.

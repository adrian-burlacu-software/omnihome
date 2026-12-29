# GPU display test

Can the desktop's own GPU driver draw straight into Android's screen buffers? If it can, a
desktop could reach the screen without the X server and without copying frames (the design
Portal calls Anland; no Portal code is used here, see the project's licence decision).

Three steps, all written for Omnihome:

1. `dma-heap-test.c` runs in the desktop alone: it takes a buffer from Android's kernel
   allocator (`/dev/dma_heap/system`), imports it into Vulkan, has the GPU write a pattern and
   reads it back. Galaxy S26 FE (Xclipse, `RADV GALILEO` on amdgpu DRM 3.49), 2026-12-29:
   65,536 of 65,536 pixels correct with a LINEAR modifier.
2. `omnihome-display-test.c` was the desktop half of **Settings > Experiments > GPU display
   test** (0.3.6 and 0.3.7 only; the app side was removed once it passed, and is in git history
   from commit 7a69ee5 to 8ae8294). The app (`display-test/`, `app/.../experiments/DisplayTest.kt`) allocated a buffer
   from Android's display allocator (GPU sampled + colour output + composer overlay, no CPU
   access), served it on `$XDG_RUNTIME_DIR/display-test.sock` with
   `AHardwareBuffer_sendHandleToUnixSocket`, and showed it once this program had drawn into it.
   The program prints the buffer's layout (stride, usage, gralloc handle ints) and imports the
   first fd as a LINEAR image with that stride. A tiled buffer shows as scrambled blocks.

   Galaxy S26 FE, 0.3.7, 2026-12-29: **passed**. Android's buffer (512x512 RGBA8888, usage 0xb00,
   stride 512 px; two fds, 1 MB of pixels and 16 KB of metadata) imported into RADV as DRM
   modifier LINEAR, the GPU drew the pattern, all 262,144 pixels read back correct, and
   Android showed the picture clean. A zero-copy display path without X11 is viable there.

3. `fence-test.c` (part C) asks whether the desktop's Vulkan driver can hand Android the
   "GPU done" fence that Android's BufferQueue wants with every frame, and take Android's
   release fence back. Galaxy S26 FE, 2026-12-29, during a 48 ms GPU job on a 16 MB buffer
   from Android's system heap:
   - a semaphore and a fence each exported as a real sync_file (timeline `drm_sched-gfx`),
     pending while the job ran and signalled when it ended (about 35 ms in);
   - a pending sync_file imported into a semaphore held a second job back until it signalled;
   - **but** the dma-buf's own implicit fence (`DMA_BUF_IOCTL_EXPORT_SYNC_FILE`) was a stub,
     already signalled while the GPU was still writing. The kernel does not track this GPU's
     writes on such buffers, so a display path must pass explicit fences everywhere and must
     not rely on implicit sync, inside the desktop too (between apps and the compositor).

Build them with `./build.sh` (NDK clang plus a glibc sysroot from the desktop's own locked
packages); `omnihome-display-test` needs the app side, so it runs only against those builds.

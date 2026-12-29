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

## Stage 1: direct display

`omnihome-display-demo.c` and the app's `direct-display/` module (Settings > Experiments >
Direct display) put the three results together into a moving picture. The app owns four
AHardwareBuffers (RGBA8888, GPU sampled + colour output + composer overlay) at the screen's
size and lends them, one at a time, to the demo over `$XDG_RUNTIME_DIR/direct-display.sock`
(SOCK_SEQPACKET). The protocol, ours:

- app to desktop: HELLO (width, height, buffer count), then each buffer as
  `AHardwareBuffer_sendHandleToUnixSocket` sends it;
- app to desktop: REQUEST buffer i, with Android's release fence attached when there is one;
- desktop to app: DONE buffer i, with the GPU's acquire fence attached.

The app asks for frames on the display's vsync (AChoreographer), at most two in flight, and
shows each with an ASurfaceTransaction; `ASurfaceTransaction_setBufferWithRelease` (Android 16+)
hands every buffer back with its own release fence. The demo imports that fence into a
semaphore its GPU waits on and exports its finished semaphore as the acquire fence, so neither
CPU waits for a GPU. Only public NDK APIs are used.

Build them with `./build.sh` (NDK clang plus a glibc sysroot from the desktop's own locked
packages); `omnihome-display-test` needs the app side, so it runs only against those builds.

### Stage 1 result (Galaxy S26 FE, Omnihome 0.3.10)

The app side (direct-display/, Settings > Experiments) was removed after this test; it is in
commit 7242033 for Stage 2 to build on.

Works: the desktop's GPU draws a full-screen 1080x2340 frame straight into Android's display
buffers, cleanly, at the display's own rate (74-81 fps on the 120 Hz panel, where X11 holds
60), in 7.7 ms of GPU time, with the CPU waiting 0.5 ms per frame.

Two layout findings on the way, both about Samsung's allocator and RADV:

- RADV wants an image's rows 256-byte aligned, so the app pads the width to a multiple of 64
  pixels (1080 to 1088) and crops it back (`ASurfaceTransaction_setCrop`).
- Screen-sized buffers asked for only as GPU and composer buffers come back in AMD's tiled block
  order (allocated 1152x2432, stride 0, uncompressed). Drawn as rows they show black. Adding
  `AHARDWAREBUFFER_USAGE_CPU_READ_RARELY` gets plain rows (stride 1088). Drawing the tiled
  layout itself is a later optimisation; the demo prints each buffer's description to help
  with it.

## Stage 2: Hyprland on direct display

Settings > Display > Direct display (experimental). Hyprland itself draws into Android's
buffers: no cage, no X server, no copy.

- **Compositor side.** A new aquamarine backend, `CAndroidBackend`
  (`rootfs/graphics-runtime/patches/aquamarine-direct-display.patch`), stands in for DRM when
  `AQ_ANDROID_DISPLAY` names the app's socket. Hyprland is unchanged. The backend imports the
  lent buffers as linear dma-bufs, hands the compositor's EGL fence back as DONE's acquire fence,
  and turns the TOUCH (3) and KEY (4) messages into an aquamarine touch device and keyboard.
- **Built as a second library.** `rootfs/graphics-runtime/build-direct-display.sh` cross-builds
  it on the host (no emulator) against the base pack plus the locked build packages, into
  `rootfs/overlay/etc/phoshdroid/lib-direct/`. The stock library in `lib/` is untouched. If an
  aquamarine update stops the patch applying, the script says so and the old build stays; a
  session that does not find the library takes the X11 path.
- **App side.** `direct-display/` (native) and `app/.../direct/`:
  - The app lends buffers from the moment the session starts, because the desktop is not ready
    until Hyprland draws. Until `DirectDesktopActivity`'s surface exists, the newest frame is
    kept and then shown at once.
  - If no frame arrives within 45 s, the launcher stops the session and starts it again on X11.
    It does not try Direct again in that app process.
  - Settings > Show display path puts a DIRECT (fps) or X11 (with the fallback reason) badge on
    the desktop.
- **Input.** Touch and hardware keys go straight to Hyprland's own devices. Android's keyboard,
  Back and Home go through the guest's typing helper, the same as on X11.
- **Testing without the app.** `omnihome-fake-display.c` plays the app's part with dma-heap
  buffers and can save a frame as a PPM.

### Stage 2 result so far (Galaxy S26 FE)

With the fake display, a second, unchanged Hyprland 0.57.2 on the backend drew 300 frames in
2.7 s, each with a GPU fence. The saved frame showed Foot, the wallpaper and the cursor at
1080x2340, scale 2. The app path is not tested on a device yet.

Not done yet:
- rotation is handled by new buffers and a reconnect (a short blank on turning), not tested yet;
- the AMD tiled layout (buffers are linear);
- the IME's composing text (only committed text and editing keys reach the desktop).

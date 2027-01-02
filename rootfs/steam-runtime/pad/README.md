# Home gamepad bridge

The opt-in applies to a new Steam game document or Home Desktop. Android owns one physical
controller at a time. Its button, stick and trigger snapshots are described
in the [launch contract](../../../docs/omarchy/launch-contract.md#optional-steam-controller).
A neutral pad is present at launch, so a reconnect can acquire a new Android
device ID while games keep the same controller slot.

* `steam_pad.py` in the managed overlay verifies each helper against its
  SHA-256 before use. The original Steam client in an opted-in Home Desktop
  or private launch receives the Steam helper. Only the selected private
  game receives the Wine helpers. Steam's saved input preferences are unchanged.
* `sdl.c` attaches a standard Xbox 360 layout when the ARM64 client enumerates
  gamepads through its loaded SDL3. The descriptor supplies normal gamepad
  buttons and six axes. Input stays inside Steam's own event loop.
* `uinput.c` implements a single virtual Xbox output for Steam. Only the
  selected client can open this virtual device. Its descriptor is an unbound
  datagram socket so an idle force feedback reader can poll it. The helper
  accepts the legacy setup structure and modern axis setup, scales ranges,
  publishes complete input frames at SYN_REPORT, and releases ownership on
  destroy or close. No Linux kernel device, root access, system input
  injection or new Android permission is needed.
* `wine-loader.c` handles the local SDL2 load from GE-Proton's ARM64
  Winebus driver in the selected game. The returned library exposes its
  own `SDL_Init` and links the guest's SDL2 for all other SDL symbols.
  This keeps the override private to Winebus and leaves Steam's SDL3 alone.
* `wine.c` removes `SDL_INIT_HAPTIC` from the flags passed to
  `SDL_InitSubSystem`. The virtual pad has no vibration backend. The Linux
  haptics backend can fail the entire controller initialization when it
  cannot open a udev monitor, even with joystick udev discovery disabled.
  The helper attaches one pad after successful game controller initialization.
  The managed launcher uses the SDL backend to avoid a second Wine controller
  path. A reserved output gets 60 ms on the first physical input to send a
  mapped action. If Steam stays silent, direct input passes through (including
  replaying a short first tap that released before 60 ms); any buffered tap is
  dropped on remap, reservation change, focus loss or disconnect. A mapped
  output keeps priority through neutral releases until closed.
  The Wine USB and Bluetooth drivers stay disabled. The Witcher profile also
  keeps its previous network-driver exclusion. Native game input still
  depends on the title, the compatibility tool and the user's Steam settings.

One pad only. No vibration, motion sensors or touchpads. The output adapter
covers Steam's Xbox gamepad events. Keyboard/mouse layouts remain available
in Home. The current Steam and Wine integrations depend on dynamic-library
interfaces and should be checked again after client or GE-Proton upgrades.

## Local checks

On Linux with SDL3 and SDL2 development headers, run from the repository root.

```sh
rootfs/steam-runtime/pad/test-sdl.sh
rootfs/steam-runtime/pad/test-uinput.sh
rootfs/steam-runtime/pad/test-wine.sh
python3 -B -m unittest discover -s docs/omarchy/tools -p 'test_steam*.py'
./gradlew :app:test :app:lintDebug
```

The tests exercise a local SDL3 client, kernel-format events on the virtual
descriptor, and a Winebus-style SDL2 consumer. With libseccomp development
files present, the SDL2 test also blocks the udev event socket in a test process
and checks discovery, polling and releases. The tests run without a game or
Steam account. The real client should log the product name
`Omdroid Xbox 360 Controller` in `logs/controller.txt`. Verify a deliberately
changed binding in a game before relying on per-game layouts.

## Rebuild

Run `rootfs/steam-runtime/pad/build.sh /path/to/arch-arm64-root` with Clang,
LLD and the guest glibc, Linux, SDL2 and SDL3 headers. An optional second
argument writes the libraries to a separate existing directory. Review any
binary differences before updating the pinned hashes in
`rootfs/overlay/etc/phoshdroid/complete/steam_pad.py`. The APK and rootfs
packager already include the complete overlay directory.

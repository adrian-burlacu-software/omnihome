# Cursor SHM stride and bounds

The cursor-focus plugin used the third return value of `beginDataPtr()` as
the row stride. That value is the mapped byte length. For a 24×24 ARGB8888
cursor, it advanced 2,304 bytes per row instead of 96, reading outside the
image on the second row and potentially crashing Hyprland.

`cursor_buffer_access.hpp` now reads `shm().stride`, rejects invalid dimensions
and strides, and checks that every pixel fits inside the returned byte length
before invoking the classifier. The check uses subtraction and division to
avoid overflow; it permits padding between rows without requiring padding
after the final row. An RAII guard pairs every successful `beginDataPtr()` call
with `endDataPtr()`, including early returns and consumer exceptions. Rejected
mappings do not enter the focus tracker.

Run the host regression suite with:

```sh
bash rootfs/test-text-focus-cursor.sh
```

CI runs this suite with AddressSanitizer and UndefinedBehaviorSanitizer. It
covers the reported 24×24 layout, padded and unaligned rows, missing final-row
padding, truncated mappings, null pointers, invalid strides and dimensions,
overflow, maximum dimensions, transparency, and mapping cleanup. The same
tests run in the existing guest builder's full `--self-test` mode.

Validated locally on 2026-11-30:

- Original length-as-stride reproducer: ASan reports heap-buffer-overflow.
- Fixed host bounds suite and full cursor/theme/focus self-test: pass with
  ASan/UBSan. Leak detection was disabled because the execution environment
  uses tracing, which LeakSanitizer does not support.
- AArch64 build and full self-test under QEMU: pass against main's Hyprland
  0.56.1 headers and runtime. Plugin API 0.1 and the full ABI string match
  `Hyprland --version`; all 101 required dynamic symbols resolve, and required
  GLIBC/GLIBCXX symbol versions are present.
- Separate AArch64 build against the RC2 branch's Hyprland 0.57.2: full self-test
  and API 0.2/full ABI probe pass. Only the generated RC2 probe's expected API
  version was adjusted, matching that branch's existing self-test.

The included overlay binary targets main's Hyprland 0.56.1, commit
`5c897c03500d98ff6be4d04663a6217f25601a62`. It was cross-built with Clang 23.1.5,
GCC 16.1.1 C++ headers, and the matching 0.56.1 guest headers and runtime
libraries. SHA-256:

```text
a4a8866aa7c35e47b78f8591d7ff6cc70a368aa02857d8c703f7abcf6ab9f8c0
```

`rootfs/build-text-focus-cursor.sh` remains the standard guest-container rebuild
path. The RC2 branch needs its own ABI-matched binary when applying this source
fix; the 0.56.1 overlay binary must not be copied into that graphics cohort.

The review rebuild maps source, sysroot and compiler paths to neutral names
with `-ffile-prefix-map` and `-fmacro-prefix-map`. No home-directory strings
remain in the artifact. Full AArch64 self-tests and the exact API/ABI probe pass;
there are no new dynamic-symbol requirements. The standard container builder
applies these flags to every compilation as well.

Tablet validation passed on 2026-12-01 in a newly extracted disposable guest
using the preceding 0.56.1/API 0.1 build
`7388b2fe6e84dc4bc48bf24d8571d9d106a7f4a78f820cdafc1727611d895686`.
The path-remapped rebuild above has not repeated that device run; classifier,
bounds and mapping-cleanup source is unchanged. A compositor-launched X11 fixture
mapped on Hyprland's selected `:2` without a display override. Three cycles of
text/arrow theme cursors, explicit 24×24 ARGB and transparent cursors, text
input, config reload and close/relaunch retained the same compositor PID and
start time with no new crash report. The loaded plugin hash and full compositor
ABI were checked on the device. A separate run also verified text/nontext
focus records, actual Android/Wayland clipboard transfer and rotation; see
[display routing validation](xwayland-display-routing.md).

The local test APK was built from `33e447a370c4c152f7e63f42287fbabcf4979cb6`;
its only source adjustment selected an isolated guest name. APK SHA-256:

```text
39f5742ddb446f3ea106efe3129077b166c322fa275a9adb53dcf17fd2b7c67c
```

The old image's two XWayland executables were checksum-verified against the
image and given their declared execute bits (0700 → 0711) before the test.
Their contents were unchanged. This fixture preparation does not establish
fresh-extraction permission correctness; PR #71 fixes and tests that separately.
The exact reference APK was restored afterward, and all 634 original
configuration files matched their pre-test hashes. No release has been made.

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
7388b2fe6e84dc4bc48bf24d8571d9d106a7f4a78f820cdafc1727611d895686
```

`rootfs/build-text-focus-cursor.sh` remains the standard guest-container rebuild
path. The RC2 branch needs its own ABI-matched binary when applying this source
fix; the 0.56.1 overlay binary must not be copied into that graphics cohort.

Tablet validation remains pending. Before release, repeat the XWayland cursor
reproducer in a disposable guest, exercise text/nontext and hidden cursors, and
verify compositor stability and focus records. This change has not been
packaged into an APK, installed on the tablet, or released.

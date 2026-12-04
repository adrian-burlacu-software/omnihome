# Composed keyboard input on RC3

Omdroid previously requested raw Android key events and disabled predictive/Chinese
composition. Enabling composition alone exposed a second limitation: the nested
Xlorie → cage → Hyprland keyboard path carries physical keycodes without the
Unicode mapping created by the outer X server. This predates the RC3 upgrade.

The desktop now accepts Android composition through an optional embedded-X11 hook
and an app-UID-restricted local socket. The guest routes edits to a native Wayland
virtual keyboard or the focused inner XWayland keyboard. Text stays in memory;
the bridge never uses the clipboard or reads guest field contents. Password/PIN
focus selects a password editor, and every bridged editor disables personalized
learning. Standalone Termux:X11 retains its existing input route.

The Android side computes minimal preedit replacements, avoids duplicating an
unchanged commit, converts known UTF-16 suffix deletion to code points, and clears
composition after physical caret movement or transport loss. Focus generations
reject obsolete edits. A supervisor and an idle-disconnect reader recover the
receiver without consuming the first subsequent keystroke.

XWayland requires one keymap update per batch. The initial implementation changed
individual keys; 40–150-character probes lost their entire commit while the client
processed map notifications. Batched updates pass the same probes at 1, 2, 10,
40, 100, 120, 121 and 150 distinct characters. Borrowed mappings are restored after
each edit. Native Wayland sends literal characters on printable keycodes, with
bounded maps and UTF-8 supplied through standard input.

## Tested artifact

- Parent source: `f13c71aa1356a3c7dd41797c7d7a53a5d320e337`.
- Embedded X11: `10bbe3b32720c378a54524b1b7af751066c92ca3`.
- RC3 test APK SHA-256: `eb7e38f5d7edecf9c5e3ab7c24b6dcb8779c25826857acd606b080cff4089f1d`.
- APK overlay manifest: all 144 entries verified; the guest image and signed
  package cohort are unchanged from the migration/reset-tested RC3 image.

## Android validation — December 3, 2026

A temporary test input method called the real Android `InputConnection` in the
installed APK. An isolated Qt fixture checked exact expected text hashes in both
XWayland and native Wayland. The packaged receiver was used, without a diagnostic
replacement. All 64 recorded cases passed, including:

- Chinese preedit `ni` → `nih` → `你好`, followed by an unchanged commit.
- Prediction replacement `hellp` → `hello`, without duplicated text.
- Emoji insertion, UTF-16 backspace, code-point deletion and IME Backspace.
- Cursor navigation and insertion in the middle of text.
- Password editor attributes, masked-field edits and preservation of the normal field.
- Rejection of an obsolete focus generation, followed by successful fresh input.
- A native cursor-key event during composition, followed by a new candidate.
- Termination of only the receiver during an active preedit; supervisor recovery
  and the first new composition/commit, with the compositor unchanged.
- A 150-character Chinese commit crossing keymap batch boundaries, then deletion.
- IME Ctrl+A and replacement, cancellation of preedit, and rapid correction/commit
  in a single Android batch edit.

Samsung Keyboard was restored and the temporary test input method was removed.
Installing this candidate required no Android reboot. All 634 checked original
desktop configuration files remained unchanged after installation; input tests
used the separate RC3 guest. The candidate remains installed for a hands-on retry.

Both parent flavors pass lint and 560 unit tests each (one conditional generated-
payload skip); embedded X11 passes 63 tests. All 12 guest harnesses pass, including
seven IME protocol tests. The native helper build is documented in
[the source README](../../rootfs/text-input/README.md); lifecycle and framing are in
[the launch contract](launch-contract.md#composed-input-host---guest).

## Hands-on confirmation and remaining checks

On the tested APK above, the user confirmed that Samsung Keyboard Chinese
candidate selection and English predictions reach the normal text field.
The user also verified a physical keyboard and mouse connected over Bluetooth.
These are hands-on results, separate from the automated InputConnection suite.

Dock/external-display behavior and audible audio remain to be checked on the
reconciled build. Main-branch integration validation and dependency landing are
separate merge requirements; the input result alone does not establish that the
whole integration is ready to merge.

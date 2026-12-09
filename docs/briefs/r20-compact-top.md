# r20 · compress the panel's top chrome, make Start/Stop an icon

Phil, on the installed 0.1.16 build: "The top can be compressed, you know, where you've got the model
listed and the stop button and all that. That can be compressed, maybe even be in the models. The button
should be an icon, even a sidebar-style icon."

Today the panel spends four bands of vertical space before `MODELS` gets a look in:

1. `OMDROID` … `AGENT · 07:19` over a full-width hairline
2. `● SESSION RUNNING · ENGINE WARM` … a wide boxed `STOP` plate
3. `Free RAM: 3.14 GiB / 10.83 GiB total`
4. the engine line (`Qwen4-35B-A3B-UD-IQ2_XXS-GGUF`, status, and the model picker)

On a 613 dp-tall window most of the first screen is chrome. Compress it.

## Target

One bar, at most ~64 dp tall, holding:

- the wordmark, small;
- a status dot plus one word — `RUNNING` / `STOPPED` / `STARTING` — never a sentence;
- the live clock, small, right-aligned with the model id beneath or beside it in mono 10-11 sp;
- **one 44 dp square icon button** for start/stop, drawn from the mono glyph set, not an icon font and
  not a word: `■` to stop, `▶` to start, with the same hairline border treatment as the other controls
  and a disabled state while `STARTING`. Give it a real content description (`Stop session` /
  `Start session`), `stateDescription` for the busy state, and a 48 dp touch target.

Fold `Free RAM` and the engine/model line into the `MODELS` section header — one tracked-caps `MODELS`
row that carries `3.14 GiB free` and the selected model id on the same line, right-aligned or beneath in
10 sp mono, instead of two separate full-width bands.

If the refactor makes a compact two-line bar the honest result, take it — but nothing above `MODELS` may
look like a paragraph, and the first model row must sit in the first screenful at 613 dp tall.

## Do not lose behaviour

Every existing control stays reachable after the compression: start, stop, model selection, download,
delete, the Wi-Fi-only switch, the new `VOICE` row and its sheet, and the status log. Keep every view id
the Kotlin queries, or change layout + Kotlin in the same commit. Keep the theme/palette rules from this
screen's own report (`docs/omarchy/r20-panel-art-direction.md`): one resolved palette, no DayNight parent,
no gradients, hairlines only, `isAppearanceLightStatusBars` following the palette.

Read `/home/phil/.hermes/skills/software-development/android-view-ui-restyle/SKILL.md` before editing —
it is this screen's rulebook (it is not in any skill system you have; open it as a file).

## Gates

`./gradlew :app:test :app:lintDebug :app:assembleTensorfoldDebug` — all green. Add or update tests that
pin the compressed bar: the start/stop control is a single icon button with a content description, the
status row never prints a sentence, `MODELS` still exposes the free-RAM and model-id text, and every
previously reachable action has a view id that still exists. No weakened tests.

Report `docs/omarchy/r20-compact-top.md`: the before/after band heights in dp, the final row structure,
what moved where, and what cannot be verified without a device render (you cannot render). Do not install
on the phone; the parent does that. Do not touch `rootfs/overlay/etc/phoshdroid/ai/web` — another agent
owns the web tree.

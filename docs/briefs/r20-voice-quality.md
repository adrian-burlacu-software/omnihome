# r20 · a more human voice

Phil: "I'd like a more human sounding voice if possible."

Today `app/src/main/kotlin/com/phoshdroid/app/agent/VoiceBridge.kt` (590 lines) speaks every chunk through
`android.speech.tts.TextToSpeech` with `setSpeechRate(1.0f)`, the default engine and the default voice for
the locale. On his tablet the default engine is **`com.samsung.SMT`** (robotic), while
**`com.google.android.tts` is installed** — its high-quality voices are much closer to human. Nothing in
the app currently chooses an engine or a voice at all.

## What to build

1. **Choose the best voice, automatically, every launch.**
   - Enumerate engines with `TextToSpeech.getEngines()`; prefer `com.google.android.tts` when present.
   - Rank that engine's voices: `Voice.QUALITY_VERY_HIGH` > `HIGH` > `NORMAL` > `LOW`; then
     `LATENCY_NORMAL` > `LATENCY_VERY_HIGH` (== very low latency); then locale match (language+region,
     then language); prefer a local voice when the device is offline and a network voice when online and
     the user has allowed it.
   - Make the ranking a **pure function** in its own file so it is unit-testable without Android.
   - Never crash on a missing engine, a missing voice, or an engine that dies mid-session: degrade to the
     next candidate and say so in the panel log.
2. **Let the user override it.** Add a `VOICE` row to the native panel that opens a sheet listing the
   installed engines and their voices with quality labels, the currently chosen one marked, and a
   `Speak sample` action that speaks one fixed sentence with the selected voice. Persist the choice in
   the existing preference store; `AUTO` is the default.
3. **Prosody.** Default rate 0.95–1.0 and pitch 1.0 (measure, do not assume the engine's own default is
   natural), `AudioAttributes` `USAGE_ASSISTANCE_ACCESSIBILITY` / `CONTENT_TYPE_SPEECH`, and make sure the
   first syllable of each chunk is not clipped. The web side already splits speech into sentences with
   punctuation pauses — verify that path still ends up as separate `QUEUE_ADD` utterances.
4. **Tell the truth when quality is poor.** If the best available voice is `QUALITY_NORMAL` or lower,
   the panel's VOICE row says so and offers to open the system TTS settings to install a better engine.

## Out of scope

Bundling a neural TTS model (Kokoro/Piper) — this round is about choosing and driving the best installed
engine properly. Write a short "if we wanted neural" paragraph in the report instead.

## Gates

`./gradlew :app:test :app:lintDebug :app:assembleTensorfoldDebug` — all green, no weakened tests, new
pure-function tests for the ranking (VeryHigh beats Normal, offline prefers local, locale mismatch
rejected, empty list degrades to default). Do not install on the phone; the parent does that. Do not
touch anything under `rootfs/overlay/etc/phoshdroid/ai/web` — another agent owns the web tree.

Report `docs/omarchy/r20-voice-quality.md`: what was chosen and why, the ranking table, what the device
default was, what is unverified without a listen test. PR into `r20/integration`.

# r20 · a subtle working tone while the agent runs

Phil, in voice mode: he wants "a subtle thinking or working tone so that you know that something's
going on" — while the page now speaks only the final answer, so silence during a long turn is ambiguous.

## Contract (the web side lands separately)

The page will call a new JavaScript-interface method on the existing `OmdroidVoice` bridge:

```
setWorking(true)   // a turn started streaming
setWorking(false)  // the turn settled, was stopped, or failed
```

Add it to `VoiceBridge.kt` next to `speak` / `stopSpeaking`, annotated `@JavascriptInterface`, tolerant
of `true`/`false` and of being called twice, and safe to call before TTS initialises. The web side
guards with `typeof bridge.setWorking === 'function'`, so an old APK is unaffected — but your build lands
with it.

## Behaviour

- While working, play a **quiet, repeating pulse**: a short (~50–80 ms) low-level tone (600–700 Hz), once
  every ~2.5 s, at no more than ~8 % of the music stream's maximum volume. It must be recognisably
  present, never musical, never startling. It stops the instant the tone is no longer needed.
- Stop and stay quiet when: `setWorking(false)` arrives, TTS starts speaking (the answer is audible now,
  so the pulse must not sit under it), the session stops, the app leaves the foreground, the user taps
  the mic, or the device is in silent/vibrate (`AudioManager.ringerMode`) or the stream volume is 0.
- Never take audio focus. Use a `ToneGenerator` on a short-lived stream with its own volume, released in
  `onDestroy` and after the last pulse. Nothing may leak into the telephone or assistant usage streams.
- Make the cadence and the gating a **pure, unit-tested function**: given (working, speaking,
  ringerMode, volume, foreground) decide whether the pulse may sound now. The `ToneGenerator` call
  itself sits behind a small interface so the logic is testable on the JVM.

## Gates

`./gradlew :app:test :app:lintDebug :app:assembleTensorfoldDebug` — all green, new tests for the gating
matrix, no weakened tests. Push the branch and open the PR (do not install on the phone).

Report `docs/omarchy/r20-working-tone.md`: the cadence and volume you chose and why, the gating table,
the tests, and what is unverifiable without listening (the perceived subtlety).

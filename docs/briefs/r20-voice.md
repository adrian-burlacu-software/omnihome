# r20 stream A — voice-to-voice (native) + control-panel tidy

Read `docs/briefs/r20-COMMON.md` first. You own all Kotlin and resources; you do not touch the web bundle.

Worktree `<repo>-r20-voice`, branch `feat/agent-voice`, PR into `r20/integration`.

## 1. Voice bridge (the point of the round)

Add a WebView JavaScript bridge that gives the chat UI a real microphone and speaker without any
web-side audio capture, so the loop stays on-device and works in the WebView.

- New `app/src/main/kotlin/com/phoshdroid/app/agent/VoiceBridge.kt` (package beside the existing
  `ai/` helpers) exposing exactly the contract in COMMON: `available()`, `start()`, `stop()`,
  `speak(text)`, `stopSpeaking()`, all `@JavascriptInterface`; results emitted through
  `window.__omdroidVoiceEmit(<json>)` on the UI thread with the documented payload types.
- Recogniser: `SpeechRecognizer.createOnDeviceSpeechRecognizer` when the device supports it
  (`SpeechRecognizer.isOnDeviceRecognitionAvailable`, API 31+), else `createSpeechRecognizer`;
  `EXTRA_PARTIAL_RESULTS`, `EXTRA_PREFER_OFFLINE`, `EXTRA_LANGUAGE` = device locale, and a
  `RecognitionListener` that maps `onPartialResults`/`onResults`/`onError`/`onEndOfSpeech` onto the
  bridge events. One utterance per `start()`; `start()` while listening restarts cleanly; a recogniser
  that reports `ERROR_RECOGNIZER_BUSY` or `ERROR_CLIENT` must `destroy()` and recreate once, then
  surface `error` — never wedge.
- Speech: Android `TextToSpeech`. Queue text **by sentence** so a streamed answer starts speaking at
  the first sentence; `stopSpeaking()` flushes the queue (also called when the mic opens, so the
  assistant never talks over the user). Request audio focus for the duration and abandon it after.
  Speak only the answer body, not tool cards or reasoning.
- Lifecycle: destroy the recogniser and shut TTS down with the activity; stop everything on
  `onPause` unless voice mode is active in the foreground; no leaked callbacks after `onDestroy`.
- Manifest: `android.permission.RECORD_AUDIO`. Runtime request from `TensorFoldActivity` with
  `ActivityResultContracts.RequestPermission`, asked the first time the UI starts listening; on
  denial the bridge's `available()` returns `"0"` and the web UI hides its buttons.
- Attach: `chatWebView.addJavascriptInterface(..., "OmdroidVoice")` on the chat WebView only, before
  the first page load. Keep `WebView` settings as they are otherwise.

Keep the bridge testable: put the JSON payload builder and the sentence chunker in pure Kotlin
(`VoiceEvents.kt`, `SentenceChunker.kt`) with JUnit 5 tests in the repo's backtick style, and keep the
Android classes thin wrappers around them.

## 2. Control-panel tidy (same PR)

`activity_tensorfold.xml` / `item_tensorfold_model.xml` / `TensorFoldActivity.kt` work but read as a
debug panel. Make it a clean launcher without redesigning:

- One clear hierarchy: engine state (running/stopped/starting, model name, engine URL/port) at the top,
  model list in the middle with a single obvious action per row (download / start / remove), the
  Start–Stop control as the primary action, chat entry point obvious when the engine is ready.
- Every state has a visible label and no control is enabled when it cannot act (no Start before a model
  is present, no Remove while running, download progress visible with bytes and a cancel).
- Consistent spacing/typography from existing Material resources; strings go in `res/values/strings.xml`
  (no hard-coded literals), and the screen must survive a rotation without losing state.
- Do not change model download/serve behaviour — presentation and enablement only (plus the voice
  permission plumbing above).

## Gates (all must pass, log them in the report)

```
./gradlew :app:test -Dorg.gradle.jvmargs="-Xmx6g -Dfile.encoding=UTF-8"
./gradlew :app:lintDebug -Dorg.gradle.jvmargs="-Xmx6g -Dfile.encoding=UTF-8"
./gradlew :app:compileTensorfoldDebugKotlin -Dorg.gradle.jvmargs="-Xmx8g -Dfile.encoding=UTF-8"
```

**Both APK flavours are unbuildable in this checkout** (the desktop guest-asset gate and the agent image
verification both fail on assets built before this round). That is known and not yours to fix: do not
touch `app/src/main/assets/*.bin` or `rootfs/`. Compilation, lint and unit tests are your proof.

## Report

`docs/omarchy/r20-voice.md`: the bridge API as implemented (exact strings), the recogniser/TTS choices
and their fallbacks, what the panel now shows in each state, gate results, and an explicit list of what
is unverified without a device (real mic, offline recognition pack presence, TTS voice quality,
barge-in timing).

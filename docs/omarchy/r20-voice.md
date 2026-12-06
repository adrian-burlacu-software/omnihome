# r20 stream A — voice-to-voice (native) and control-panel tidy

Branch `feat/agent-voice`, cut from `r20/integration` at `4dec78e`. Scope: `app/src/main/kotlin/**`,
`AndroidManifest.xml`, `app/src/main/res/**`. The web bundle was not touched; this stream implements
the contract in `docs/briefs/r20-COMMON.md` and stream B consumes it.

## What landed

| Commit | What |
|---|---|
| `feat(agent): add voice event payloads and sentence chunker` | `agent/VoiceEvents.kt`, `agent/SentenceChunker.kt` + 19 JUnit 5 tests |
| `feat(agent): add the native voice bridge for the chat web view` | `agent/VoiceBridge.kt` |
| `fix(agent): ignore a cancelled recogniser's late error` | a `stop()`/pause cancel cannot turn into a mic restart |
| `fix(agent): use on-device recognition on every supported API` | the on-device calls are API 31 = minSdk, not 33 |
| `feat(agent): wire the voice bridge into the chat view and tidy the panel` | `TensorFoldActivity`, manifest, layouts, strings |

## The bridge as implemented

`chatWebView.addJavascriptInterface(bridge, "OmdroidVoice")` in `configureWebView()`, before the first
`loadUrl` of the chat page — the chat WebView only.

Page → native (all `@JavascriptInterface`, all hop to the main thread):

| Call | Behaviour |
|---|---|
| `window.OmdroidVoice.available()` | `"1"` when a recogniser service exists and TTS has not failed; `"0"` after a microphone denial or when either side is unusable |
| `window.OmdroidVoice.start()` | one utterance; requests `RECORD_AUDIO` on first use; calling it while listening cancels and restarts cleanly |
| `window.OmdroidVoice.stop()` | ends listening early (the page still receives `end`) |
| `window.OmdroidVoice.speak(text)` | queues answer text for speech. Accepts either the next streamed fragment or the accumulated answer so far (a prefix-extension is diffed, so the same sentence is never queued twice) |
| `window.OmdroidVoice.stopSpeaking()` | flushes the TTS queue and pending text; emits `speakDone` if it was speaking (also called on barge-in when the mic opens) |

Native → page, exactly one call per event:

```
window.__omdroidVoiceEmit("{\"type\":\"partial\",\"text\":\"…\"}")
window.__omdroidVoiceEmit("{\"type\":\"final\",\"text\":\"…\"}")
window.__omdroidVoiceEmit("{\"type\":\"error\",\"code\":<int>,\"message\":\"…\"}")
window.__omdroidVoiceEmit("{\"type\":\"end\"}")
window.__omdroidVoiceEmit("{\"type\":\"speakStart\"}")
window.__omdroidVoiceEmit("{\"type\":\"speakDone\"}")
```

The argument is a JSON string literal, escaped once by `VoiceEvents.quote` (quotes, backslashes,
control characters, U+2028/U+2029) and wrapped by `VoiceEvents.invocation`. Error codes are the
platform `SpeechRecognizer` constants where one exists (1…9), plus 1001 microphone denied, 1002 no
recogniser, 1003 internal failure after the allowed recreation.

`end` is emitted once per utterance. Android delivers `onEndOfSpeech` before `onResults`, so the page
sees `partial…`, `end`, `final`; when a recogniser skips `onEndOfSpeech`, `end` follows the
`final`/`error` instead. A page that appends `final` and keys its listening state off `end` works with
both orders.

### Recognition

- `SpeechRecognizer.isOnDeviceRecognitionAvailable()` → `createOnDeviceSpeechRecognizer()`; otherwise
  `createSpeechRecognizer()`. Both on-device calls are public API 31 (the platform's
  `api-versions.xml` records `since="31"`), which is `minSdk`, so no version guard is needed — audio
  stays on the phone wherever an offline pack is installed.
- Intent extras: `EXTRA_LANGUAGE_MODEL = LANGUAGE_MODEL_FREE_FORM`, `EXTRA_PARTIAL_RESULTS = true`,
  `EXTRA_PREFER_OFFLINE = true`, `EXTRA_LANGUAGE = Locale.getDefault().toLanguageTag()`,
  `EXTRA_CALLING_PACKAGE`, `EXTRA_MAX_RESULTS = 1`. One utterance per `start()`.
- `onPartialResults` → `partial` (first alternative), `onResults` → `final` (trimmed, empty result
  reported as `ERROR_NO_MATCH`), `onError` → platform code + message.
- `ERROR_RECOGNIZER_BUSY` / `ERROR_CLIENT` destroy the recogniser and recreate it once after 60 ms,
  restarting the same utterance; a second failure surfaces as `error` instead of looping. A
  `stop()`/pause cancel sets a marker so a late `ERROR_CLIENT` from the cancelled session cannot
  restart the microphone.

### Speech

- Android `TextToSpeech`, initialised once with the application context. The device locale is tried
  first, `Locale.US` second; if neither is available `available()` returns `"0"`.
- Text is queued **by sentence**. `SentenceChunker` releases a sentence when its terminator and the
  following whitespace have arrived (CJK terminators cut without whitespace; decimals such as `3.14`
  are not split; closing quotes stay with the sentence; a run longer than 320 characters is wrapped
  at a word boundary). A trailing unterminated fragment is flushed after 700 ms of silence, so a
  streamed answer starts speaking at its first sentence and numbers are not cut in half.
- `speakStart` is emitted when the first sentence reaches TTS; `speakDone` once the queue has drained
  **and** no new text arrived for 900 ms (a mid-answer stream pause must not make a hands-free page
  reopen the mic while the answer is still coming).
- Audio focus: `AUDIOFOCUS_GAIN_TRANSIENT` with `USAGE_ASSISTANT` / `CONTENT_TYPE_SPEECH`, abandoned
  when speech finishes, is stopped, or focus is lost (a loss also stops speech and emits
  `speakDone`).
- Barge-in: `start()` calls `stopSpeaking()` before listening, so the assistant never talks over the
  user. Only the answer body is spoken because the page sends only that text; tool cards and
  reasoning never reach `speak()` from this stream.
- Lifecycle: `onPause` stops listening and speech; `onResume` re-enables both without recreating the
  recogniser; `onDestroy` destroys the recogniser, shuts TTS down and drops every pending callback.
  A destroyed bridge emits nothing further.

### Permission

`RECORD_AUDIO` is declared in the main manifest with
`<uses-feature android:name="android.hardware.microphone" android:required="false"/>`, plus Android 11
visibility `<queries>` for `android.speech.RecognitionService` and `TTS_SERVICE` (without them
`isRecognitionAvailable` and TTS cannot see the services). `TensorFoldActivity` requests the grant
through `ActivityResultContracts.RequestPermission` the first time the page calls `start()`;
`available()` is deliberately optimistic (`"1"`) before the first request so the page can show its
buttons, and returns `"0"` for good after a denial (the denial is also reported as error 1001).

## The control panel

Presentation and enablement only; downloads and engine serving are unchanged.

- Header, top to bottom: engine status line, free RAM, and a new engine line naming the selected
  model and the chat server (`<model> · chat server 127.0.0.1:8081`), or `No model selected`.
- Start/Stop stays the single primary action in the header. The model list keeps one primary action
  per row; selection is the radio/row tap.

| State | What the panel shows | Controls |
|---|---|---|
| No catalogue / load failure | status stopped, error card (tap to copy) | Start disabled |
| No model installed | `No model selected`, no-models card | Start disabled |
| Model selected, stopped | engine line names model + chat server | Start primary, Delete enabled |
| Starting | `Session starting · Starting engine…`, progress card with the last log lines | Stop enabled, rows locked |
| Waiting | `Waiting for engine…` / `Waiting for chat UI…`, progress card | Stop enabled |
| Ready | `Session running · Engine answering`, chat WebView replaces the picker | Stop; Open chat appears if the picker is shown again |
| WebView load failure while ready | error card + `Open chat` button (reloads the page) | Stop, Open chat |
| Downloading | row badge `Downloading`, progress bar with percent, MiB/total, MiB/s, file n/m | Cancel; other rows' downloads disabled |
| Verifying | row badge `Verifying`, indeterminate bar with path and size | Cancel |
| Resumable | row badge `Resumable`, staged bytes vs total | Resume, Discard |
| Engine running that model | row badge `In use` | Delete disabled for that row only; Delete of other models still works |
| Exit / timeout | `Session stopped (exit n)` / `Engine did not answer in time`, error card with output tail | Start re-enabled |

Rotation does not recreate the activity (`configChanges` already covers orientation/screen size/
night mode), so the WebView, download state and selected model survive; the night-mode path re-themes
the new engine line and chat button.

## Gates (host-side)

| Gate | Result |
|---|---|
| `./gradlew :app:test -Dorg.gradle.jvmargs="-Xmx6g -Dfile.encoding=UTF-8"` | **BUILD SUCCESSFUL** — 653 tests in 78 suites, 0 failures, 0 errors (19 new: 11 `SentenceChunkerTest`, 8 `VoiceEventsTest`) |
| `./gradlew :app:lintDebug -Dorg.gradle.jvmargs="-Xmx6g -Dfile.encoding=UTF-8"` | **BUILD SUCCESSFUL** — 0 errors; 74 warnings tensorfold / 72 omdroid, all pre-existing style warnings (`UseKtx`, obsolete target SDK, etc.) |
| `./gradlew :app:compileTensorfoldDebugKotlin -Dorg.gradle.jvmargs="-Xmx8g -Dfile.encoding=UTF-8"` | **BUILD SUCCESSFUL** |

Both APK flavours are unbuildable in this checkout (guest asset gates on an image built before this
round), so no APK was assembled and nothing on the device was run.

One tooling note: the first `:app:lintDebug` invocation crashed inside lint's own
`RepeatOnLifecycleDetector` (`AsyncExecutionService.getService must not return null` — an AGP/Kotlin
UAST bug, not a finding); the same command passed on re-run and the report above is from the passing
run.

## Unverified without a device

- Real microphone capture and partial-result cadence, including whether the on-device recognition
  pack for the device locale is installed (the platform recogniser fallback covers its absence, but
  that path is untested too).
- Whether the device's TTS engine has a voice for the locale; speech quality, rate and barge-in
  timing (how quickly `stopSpeaking()` cuts the current sentence).
- The runtime permission dialog flow end to end (first tap → grant/deny → page hides its controls).
- Delivery of `evaluateJavascript` events into the real chat bundle and the hands-free loop
  (auto-listen after `speakDone`) — stream B consumes the bridge and was verified separately.
- Rotation/onPause behaviour on hardware.
- The engine itself: no session was started and no model was downloaded or served.

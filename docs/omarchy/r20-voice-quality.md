# r20 · a more human voice — report

Branch `feat/voice-quality`, cut from `r20/integration` (`552f30f` + brief `fe9546e`). Scope:
`app/src/main/kotlin/**`, `app/src/main/res/**`, `app/src/test/**`. Nothing under
`rootfs/overlay/etc/phoshdroid/ai/web` was modified, and nothing was installed on the tablet —
device listen testing is the parent's step.

## What was chosen and why

### Device default vs chosen engine

On Phil's Samsung tablet, Android's default TTS engine is **`com.samsung.SMT`**, whose default
voices are robotic concatenative/standard synthesis, while **`com.google.android.tts`** (Speech
Recognition & Synthesis from Google) is already installed alongside it. Previously `VoiceBridge`
called `TextToSpeech(appContext, this)` with no engine argument and never called `setVoice()`, so
every reply went straight to `com.samsung.SMT`'s default voice.

On every launch now, `VoiceBridge` enumerates installed engines through `TextToSpeech.getEngines()`
and binds **`com.google.android.tts`** first when present (unless the user explicitly pinned
another engine in the `VOICE` sheet). If the preferred engine is missing, fails `onInit`, has no
usable voice/language, or dies mid-session, `VoiceBridge` degrades cleanly to the next engine in
order (`com.samsung.SMT` / system default, then any other installed engine) and logs the fallback
both to logcat and to the native panel's voice log.

### Ranking table

Engine ranking (`VoiceRanking.rankEngines`, pure Kotlin in
`app/src/main/kotlin/com/phoshdroid/app/agent/VoiceRanking.kt`):

| Priority | Engine |
|---|---|
| 1 | Explicit user override (`VoiceChoice.Manual.enginePackage`), if installed |
| 2 | `com.google.android.tts` (Google Speech Services) |
| 3 | Device system default engine (`TextToSpeech.getDefaultEngine()`) |
| 4 | Any remaining installed engines, sorted by package name |

Voice ranking within an engine (`VoiceRanking.rankVoices`, pure JVM function):

| Step | Rule | Notes |
|---|---|---|
| Filter 1 | Exclude `KEY_FEATURE_NOT_INSTALLED` (`notInstalled`) and blank names | Prevents choosing undownloaded Google voice packs |
| Filter 2 | Reject language mismatches (`localeMatch == NONE`) | Legacy Java codes (`iw`/`he`, `in`/`id`, `ji`/`yi`) are normalised; empty result degrades to engine default |
| Rank 1 | Offline or `allowNetworkVoices == false`: local (`!requiresNetwork`) > network | Keeps speech working offline and preserves local-first privacy by default |
| Rank 2 | Quality descending: `QUALITY_VERY_HIGH` (500) > `HIGH` (400) > `NORMAL` (300) > `LOW` (200) > `VERY_LOW` (100) | Highest naturalness always wins among usable voices |
| Rank 3 | Online and `allowNetworkVoices == true`: network > local within the same quality tier | Lets an opted-in user prefer Google's cloud voices even when they report higher latency |
| Rank 4 | Latency ascending (lower is faster): `LATENCY_VERY_LOW` (100) > `LOW` (200) > `NORMAL` (300) > `HIGH` (400) > `VERY_HIGH` (500) | Invalid/zero latency sorts last |
| Rank 5 | Locale specificity: language + region (`EXACT`) > language only (`LANGUAGE_ONLY`) | e.g. `en-US` beats `en-GB` on an `en-US` device |
| Rank 6 | Engine default voice (`isEngineDefault`), then voice name ascending | Honours Android TTS default voice on ties; otherwise deterministic |

### Prosody, audio attributes, clipping, and web sentence-splitting

- **Rate & pitch:** Explicitly pinned to **`0.96f`** (inside the `0.95–1.0` natural envelope) and
  **`1.0f`** pitch, re-applied after every `setVoice()` call because some OEM engines reset
  prosody when switching voices. Pitch stays strictly `1.0f` to avoid vocoder pitch-shift artefacts
  on neural voices.
- **Audio attributes:** Shared `AudioAttributes` with
  `USAGE_ASSISTANCE_ACCESSIBILITY` and `CONTENT_TYPE_SPEECH` applied to **both**
  `TextToSpeech.setAudioAttributes(...)` and `AudioFocusRequest.Builder.setAudioAttributes(...)`
  (previously `VoiceBridge` never called `engine.setAudioAttributes` and requested focus with
  `USAGE_ASSISTANT`).
- **First-syllable anti-clipping:** Each spoken turn prepends a **`150 ms`** silent utterance
  (`TextToSpeech.playSilentUtterance(..., QUEUE_ADD, ...)`) so the Android audio HAL / speaker amp
  / Bluetooth link wakes before syllable 1 is played. Subsequent `QUEUE_ADD` chunks get a
  **`120 ms`** silent pause so sentences breathe naturally and never clip on track reopen.
- **Web sentence-splitting bug caught and fixed (`SpeechIngest.kt`):** Auditing
  `rootfs/overlay/etc/phoshdroid/ai/web/src/lib/voice.ts` (`SpeechChunker` + `speakText`) against
  `VoiceBridge.onSpeakText` revealed that the web side calls `bridge.speak(chunk.trim())` once per
  sentence with **no trailing space**. Previously `SentenceChunker` held every trimmed sentence
  waiting for whitespace after `.`, so consecutive sentences from the web (`"First sentence."`,
  `"Second sentence?"`) were concatenated into `"First sentence.Second sentence?"`, stalled until
  the 700 ms idle timer, and sent as one glued utterance instead of separate `QUEUE_ADD` calls.
  `SpeechIngest` now detects standalone trimmed complete sentences and emits each one immediately
  as its own `QUEUE_ADD` utterance while keeping decimal splits (`"3."` + `"14"`), accumulated
  prefixes, raw subword token deltas, and wrapped 240-char web chunks intact.

### Native panel `VOICE` row, sheet, override, and poor-quality truth

- Added a gallery-styled **`VOICE`** row to `activity_tensorfold.xml` (below the model list,
  above the thermal notice) showing the active mode (`AUTO` / manual), engine, voice name, and
  quality tier.
- Tapping `VOICE` opens `sheet_tensorfold_voice.xml` (`BottomSheetDialog`, flat surface, hairlines,
  JetBrains Mono, 48 dp targets):
  - `AUTO` row at top showing what auto ranking currently resolves to.
  - `Allow network voices` switch (default `false`, persisted in `tensorfold_prefs`).
  - All installed engines probed live and listed with their voices, quality labels, and
    `Local` / `Network` / `Active` markers; the currently selected entry is marked with the
    vermilion rule and radio button.
  - Fixed two-sentence **`Speak sample`** button (`"Hello. This is how your local assistant will
    sound when reading replies aloud."`), isolated from `chatWebView`'s `speakStart`/`speakDone`
    events so testing a voice never accidentally arms hands-free mic listening.
  - Persists `AUTO` (default) or `Manual(enginePackage, voiceName)` in `tensorfold_prefs`
    (`VoicePreferences`).
- **Poor-quality truth:** When the best available voice is `QUALITY_NORMAL` (300) or lower — or no
  usable engine exists — the panel's `VOICE` row displays an explicit warning in `tf_accent_ink`
  and surfaces a `TTS SETTINGS` button that opens Android's system TTS settings
  (`com.android.settings.TTS_SETTINGS`, with safe fallback to `ACTION_INSTALL_TTS_DATA` and
  `ACTION_SETTINGS`). Returning from settings re-enumerates engines and voices automatically.

## If we wanted neural (out of scope for r20)

If installed system TTS engines ever prove inconsistent across OEMs or offline-only users want one
guaranteed studio-quality voice regardless of Google Play Services, the next step would be an
in-app on-device neural TTS engine — either **Kokoro-82M** (INT8 ONNX via `onnxruntime-android`,
~85–95 MB weights + espeak-ng/misaki phonemiser, noticeably more natural prosody and cadence) or
**Piper** (VITS ONNX, ~15–65 MB per voice, mature Android bindings via `sherpa-onnx`, very fast
real-time factor on ARM64 CPUs). Either would plug cleanly behind a thin `SpeechSynthesizer`
interface next to `TextToSpeech` as an optional downloadable voice pack (reusing
`ModelDownloadService` and `SpeechIngest` so the base APK stays slim) and play PCM chunks through
an `AudioTrack` with the same `USAGE_ASSISTANCE_ACCESSIBILITY` / `CONTENT_TYPE_SPEECH` attributes
and lead-in silence.

## Files touched

| File | Change |
|---|---|
| `app/src/main/kotlin/com/phoshdroid/app/agent/VoiceRanking.kt` (new) | Pure JVM engine + voice ranking, quality tiers, prosody constants, display helpers |
| `app/src/main/kotlin/com/phoshdroid/app/agent/VoicePreferences.kt` (new) | Pure `VoicePreferencesCodec` + `tensorfold_prefs` persistence (`AUTO` default + network opt-in) |
| `app/src/main/kotlin/com/phoshdroid/app/agent/SpeechIngest.kt` (new) | Pure JVM ingest stage ensuring web pre-split sentences become immediate separate `QUEUE_ADD` utterances |
| `app/src/main/kotlin/com/phoshdroid/app/agent/VoiceState.kt` (new) | Pure `VoiceSnapshot`, `EngineCatalogEntry`, and `VoiceLogBuffer` |
| `app/src/main/kotlin/com/phoshdroid/app/agent/VoiceBridge.kt` | Engine enumeration/selection, voice ranking, mid-session degradation, `0.96f`/pitch `1.0f`, accessibility speech `AudioAttributes`, lead-in/inter-chunk silence, sample playback, multi-engine sheet probing |
| `app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt` | Wired `VOICE` row, poor-quality notice + TTS settings launcher, `BottomSheetDialog` voice picker |
| `app/src/main/res/layout/activity_tensorfold.xml` | Added `voiceSection` / `voiceRow` / poor-quality notice / `voiceTtsSettingsButton` / `voiceLogLine` |
| `app/src/main/res/layout/sheet_tensorfold_voice.xml` (new) | Gallery-styled voice picker sheet with `Speak sample`, `Allow network voices`, and voice log |
| `app/src/main/res/layout/item_tensorfold_voice.xml` (new) | Hairline voice row matching `item_tensorfold_model.xml` |
| `app/src/main/res/values/strings.xml` | Native voice row, sheet, and poor-quality notice strings |
| `app/src/test/kotlin/com/phoshdroid/app/agent/{VoiceRankingTest,VoicePreferencesCodecTest,SpeechIngestTest,VoicePanelContractTest}.kt` (new) | 35 new JUnit 5 tests (no existing tests modified or weakened) |

## Gates (host-side)

```bash
rm -f app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk
./gradlew :app:test :app:lintDebug :app:assembleTensorfoldDebug -Dorg.gradle.jvmargs="-Xmx8g -Dfile.encoding=UTF-8"
```

| Gate | Result |
|---|---|
| `:app:test` | **BUILD SUCCESSFUL** — 1,388 tests in 166 suites across both flavours (694 `omdroidDebug` + 694 `tensorfoldDebug`, 54 agent tests per flavour = 35 new), 0 failures, 0 errors, 4 pre-existing environment skips |
| `:app:lintDebug` | **BUILD SUCCESSFUL** — 0 errors (`omdroidDebug`: 93 warnings, `tensorfoldDebug`: 95 warnings; 0 non-style warnings in new voice files) |
| `:app:assembleTensorfoldDebug` | **BUILD SUCCESSFUL** — `app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk` (89,293,875 bytes) |

## Unverified without a listen test on the device

- **Actual voice quality and prosody on hardware:** Whether `DEFAULT_SPEECH_RATE = 0.96f` and
  `DEFAULT_PITCH = 1.0f` sound natural (neither dragging nor rushing) on `com.google.android.tts`'s
  installed `en-*` voices on Phil's Samsung tablet — rate was reasoned from Google TTS defaults,
  not measured by ear.
- **Exact voice catalogue exposed by `com.google.android.tts` and `com.samsung.SMT` on the tablet:**
  Which specific voices carry `QUALITY_VERY_HIGH` vs `QUALITY_HIGH` vs `QUALITY_NORMAL`, which are
  already downloaded locally (`!notInstalled`), and whether `com.google.android.tts` reports
  different latency tiers between local and network variants on that ROM.
- **First-syllable clipping & inter-sentence cadence on real audio hardware:** Whether `150 ms`
  lead-in silence and `120 ms` inter-chunk silence completely prevent clipping on both the tablet
  speakers and Bluetooth audio without feeling sluggish between sentences.
- **Audio focus & routing with `USAGE_ASSISTANCE_ACCESSIBILITY`:** Volume-key routing (media vs
  accessibility slider) and ducking/pause behaviour alongside other apps on One UI.
- **Mid-session engine death and live fallback:** Real binder death / `ERROR_SERVICE` / offline
  `ERROR_NETWORK` transitions on device, and whether `com.samsung.SMT` binds cleanly during
  `probeAllEnginesForSheet()` alongside an active `com.google.android.tts` binding.
- **UI layout and touch flow on screen:** Visual check of the `VOICE` row, the `BottomSheetDialog`
  scrolling with 20+ Google voices, `Speak sample` timing right after switching engines, and the
  `com.android.settings.TTS_SETTINGS` intent landing on One UI's TTS settings screen.

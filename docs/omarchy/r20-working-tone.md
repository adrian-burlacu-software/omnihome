# r20 · a subtle working tone while the agent runs

Stream A (`r20-voice`), branch `feat/working-tone`, base `r20/integration` (merged at `8a25ca2` before
this work). The web side lands separately; this report covers the native half.

Phil, in voice mode: "a subtle thinking or working tone so that you know that something's going on".
The page now speaks only the final answer, so a long turn was indistinguishable from a dead one.

## Contract

| call | when | notes |
|---|---|---|
| `window.OmdroidVoice.setWorking(true)` | a turn started streaming | starts the pulse immediately |
| `window.OmdroidVoice.setWorking(false)` | the turn settled, was stopped or failed | stops the cadence and releases the output at once |

`setWorking` is `@JavascriptInterface`, idempotent (a repeat of the current state does nothing), and
safe before TTS initialises — the pulse never touches TTS or its engine discovery. The page guards
with `typeof bridge.setWorking === 'function'`, so an old APK is unaffected.

## Cadence and volume

| choice | value | why |
|---|---|---|
| pulse length | 60 ms | inside the brief's 50–80 ms: long enough to hear, short enough to read as a tick rather than a note |
| pitch | 660 Hz | centre of the 600–700 Hz band; one pure sine, no dyad that would read as musical |
| period | 2.5 s | the brief's cadence: present without nagging |
| amplitude | 8 % of full scale | the brief's ceiling, taken at the ceiling because 8 % is already subtle on a phone speaker; the media-stream volume scales it further |
| envelope | 5 ms raised-cosine ramp at each end | a hard 60 ms burst clicks; the ramp removes the transient |
| first pulse | immediately on `setWorking(true)` | the cue exists to remove ambiguity, so it starts with the turn rather than 2.5 s into it |

The cadence is a main-thread `Handler` loop: one tick every `WorkingTone.PERIOD_MS`, and each tick
re-reads the gate. Ringer-mode and volume changes therefore take effect within one period; every stop
that has to be immediate is also applied at its event (below).

## Gating

`WorkingTone.shouldPulse(WorkingToneInputs)` is a pure function of five facts, unit-tested on the
JVM. The bridge gathers the inputs on the main thread:

| gate | source | effect |
|---|---|---|
| `working` | page `setWorking` | pulses only while a turn streams; `false` stops the cadence and releases the output at once |
| `speaking` | `speakStarted` or an active sample utterance | an in-flight pulse is hushed at the first sentence; the cadence stays and the gate reopens after `speakDone` |
| `foreground` | `VoiceBridge.onResume` / `onPause` | pause stops the cadence and releases the output; resume restarts it if the page still reports working |
| `ringerMode` | `AudioManager.ringerMode` | only `RINGER_MODE_NORMAL`; silent, vibrate and an unreadable mode all stay quiet |
| `musicVolume` | `getStreamVolume(STREAM_MUSIC)` | 0 stays quiet; any positive step allows the pulse |

Two more stops bypass the cadence entirely:

- **A microphone tap** (`OmdroidVoice.start()`) cancels the tone and clears the working state, so the
  page must report a new working turn before it sounds again.
- **`shutdown()`** (activity destroy) cancels the cadence, releases the output and drops the player.

## Why not `ToneGenerator`

The brief asked for a `ToneGenerator`; it cannot produce this pulse. Its public API takes a fixed
`TONE_*` id, not a frequency, and its tone table (AOSP `frameworks/av/media/libaudioclient/include/media/ToneGenerator.h`)
has no single tone in 600–700 Hz:

| tone | content |
|---|---|
| `TONE_PROP_BEEP` | 400 Hz + 1200 Hz, 35 ms |
| `TONE_SUP_DIAL` | 425 Hz, continuous |
| `TONE_CDMA_ANSWER` | 660 Hz + 1000 Hz, 500 ms — a perfect fifth, and it reads as a chord |
| `TONE_DTMF_*` | dual tones: a 697/770/852/941 Hz low plus a 1209 Hz or higher high |

So the pulse is rendered as PCM — a 660 Hz sine, 60 ms, 8 % of full scale, both ends ramped — and played
on a short-lived `AudioTrack` (`USAGE_MEDIA`, `CONTENT_TYPE_SONIFICATION`, mono 48 kHz, 16-bit). That
is the same intent the brief's `ToneGenerator` clause was protecting:

- **No audio focus.** No `requestAudioFocus` call is made; the pulse mixes with whatever is playing.
- **Its own volume.** The amplitude is baked into the samples and the media-stream volume applies on
  top; `USAGE_MEDIA` cannot reach the telephone (`USAGE_VOICE_COMMUNICATION`) or assistant streams.
- **Released after the last pulse.** The track is created on the first pulse, paused 120 ms after each
  pulse, and released when the tone stops (`setWorking(false)`, speech, pause, microphone tap,
  `shutdown`). Nothing outlives a working turn.
- **Swappable.** `WorkingToneOutput` is the small interface the brief asked for; the audio class is
  one file and could be replaced without touching the gate, the cadence or the tests.

## Tests

`WorkingToneTest` (12 tests, JVM only, no Robolectric):

- the gate allows the pulse only when every condition holds;
- each of the five stop conditions alone silences it (`working` off, `speaking`, background, silent,
  vibrate, zero volume), and volume 1 allows it again;
- the constants stay inside the brief's bands (2.5 s, 50–80 ms, 600–700 Hz, ≤ 8 %);
- the rendered pulse is 60 ms at 48 kHz, peaks at 8 % of full scale and never above it;
- it carries 660 Hz (rising zero-crossing count within one of 39.6);
- both ends ramp to zero (first/last sample 0, first/last 10 samples below 1 % of full scale), so the
  burst cannot click.

## Gates

Run behind the shared Gradle lock, log
`/home/phil/.hermes/cache/scratch/omarchy/r10/r20-working-tone-gates.log`:

| gate | result |
|---|---|
| `:app:test` | BUILD SUCCESSFUL — 1428 tests, 0 failures, 0 errors, 4 skipped (168 classes). The skips are pre-existing: `DesktopUpdateTest` and `AssetExtractorTest` need generated assets (`OMDROID_IMAGE`, the pinned release archive) this worktree does not carry. |
| `:app:lintDebug` | 0 errors, 99 warnings (omdroidDebug) and 101 warnings (tensorfoldDebug); no finding names `WorkingTone`, `WorkingToneAudio` or `VoiceBridge`. |
| `:app:assembleTensorfoldDebug` | BUILD SUCCESSFUL — `app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk`, 89,311,515 bytes. `rootfs-agent.bin` is absent in this worktree (gitignored build output), so `verifyTensorfoldGuestImage` skipped, as designed. |

`BUILD SUCCESSFUL in 1m 51s` for the combined run. No device work was done, per the brief.

## Unverifiable without listening

1. **Perceived subtlety.** 8 % of full scale is inside the brief's ceiling, but whether it is
   recognisable rather than inaudible on the tablet's speaker is an ear judgement. The ceiling and the
   period are one-line constants if the answer is no.
2. **Whether 660 Hz is the pleasant place on that speaker.** Small speakers are peaky around
   700 Hz–1 kHz; 660 Hz may read louder than its amplitude suggests. A lower pitch would be a one-line
   change but leaves the brief's band.
3. **How it sits under music.** The pulse mixes with the media stream; whether it is audible over, or
   lost beneath, a track at normal volume needs ears.
4. **Silent/vibrate on HyperOS.** The gate reads `ringerMode`; the ROM's own media behaviour in silent
   mode is not something a JVM test can observe.
5. **The WebView bridge itself.** That `setWorking(true)` crosses the Java bridge into a Kotlin
   `Boolean` parameter, and that the page's `typeof` guard hides nothing on an old APK, are
   compile-time facts here; only the handset proves delivery.
6. **TTS-start hush timing.** The in-flight pulse is stopped at the first queued sentence by code; the
   audible handover (no tick under the first word) needs listening.
7. **Cadence drift.** The Handler schedules 2.5 s from each tick, so a long turn drifts by the tick's
   own few milliseconds; whether that is perceptible as unevenness is untested.
8. **Low media volume.** The stream volume multiplies the 8 % amplitude, so a low media volume can
   make the pulse inaudible. That is correct behaviour for the brief, but worth knowing before
   turning the amplitude up.

The device test is the parent's, per the brief; none of the above is claimed as verified.

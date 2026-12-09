# r20 COMMON — Omdroid Agent: voice-to-voice, UI tidy, ChatGPT-baseline features

Everything below is shared context for every stream in round r20. Read it before your stream brief.

## The product you are changing

`com.phoshdroid.tensorfold` ("Omdroid Agent", the `tensorfold` Gradle flavour) is a local-model chat app
with two surfaces:

- **Native control panel** — `app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt` (~2000 lines,
  View + XML: `activity_tensorfold.xml`, `item_tensorfold_model.xml`) plus `ai/` helpers
  (`ModelCatalogue`, `ModelDownloader`, `LlamaServerLaunch`, `RamGate`, `TensorFoldHttpProbe`).
  It starts a headless proot guest that serves an OpenAI-compatible engine.
- **Chat UI** — a React/TypeScript bundle at `rootfs/overlay/etc/phoshdroid/ai/web/` (source in `src/`,
  built `index.html` + `assets/` committed), served by the guest proxy `ai/qwen-demo-server.py` at `/`
  and loaded in the app's `WebView`. Chats live on the proxy (`/api/chats`, GET/POST/PATCH/DELETE).

The desktop Omdroid flavour (`com.phoshdroid.app`) shares the Kotlin tree but is **out of scope** this round.

## Round goal

1. **Voice-to-voice** — talk to the local model: mic → speech-to-text → prompt → streamed answer → spoken
   reply, with a hands-free loop (auto-listen after speaking).
2. **Tidy the UI** — the chat surface and the control panel: spacing, hierarchy, states, empty/error cases.
3. **ChatGPT-baseline features** — the ordinary things a ChatGPT-class chat has and ours may lack:
   regenerate, edit-and-resend, copy, message actions, stop, scroll-to-bottom, conversation rename/search,
   model + token/latency footer, code-block copy, streaming cursor, empty-state starters, keyboard shortcuts.
   Inventory what already exists first — the UI is more complete than a blank slate; do not rebuild working parts.

## Ownership (hard)

| Stream | Owns | Must not touch |
|---|---|---|
| A `r20-voice` | `app/src/main/kotlin/**`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/**` | `rootfs/overlay/etc/phoshdroid/ai/web/**`, `qwen-demo-server.py` |
| B `r20-chat-ui` | `rootfs/overlay/etc/phoshdroid/ai/web/**` (source *and* the committed bundle) | all Kotlin, `AndroidManifest.xml`, `res/**` |

Each stream works in its own worktree and branch, and opens a PR into `r20/integration`.
The integration branch is a PR into `main` when both streams are green.

## The voice bridge contract (both streams code against this)

Stream A implements it; stream B consumes it. Names are fixed — do not rename.

`WebView.addJavascriptInterface(bridge, "OmdroidVoice")` on the chat WebView only.

```
window.OmdroidVoice.available() -> "1" | "0"      // recogniser and TTS usable on this device
window.OmdroidVoice.start()                        // begin one recognition
window.OmdroidVoice.stop()                         // end it early
window.OmdroidVoice.speak(text)                    // queue assistant text for speech
window.OmdroidVoice.stopSpeaking()
```

Events flow **one way, web ← native**, through a single page function:

```
native -> evaluateJavascript("window.__omdroidVoiceEmit(<json-string-literal>)")
json: {"type":"partial","text":"..."} | {"type":"final","text":"..."} |
      {"type":"error","code":<int>,"message":"..."} | {"type":"end"} |
      {"type":"speakStart"} | {"type":"speakDone"}
```

Stream B defines `window.__omdroidVoiceEmit` and degrades gracefully when `window.OmdroidVoice` is absent
(a plain browser): the mic/speaker buttons hide, everything else works.

Recognition: `SpeechRecognizer.createOnDeviceSpeechRecognizer` where available (API 31+), otherwise
`createSpeechRecognizer`; `EXTRA_PARTIAL_RESULTS`, `EXTRA_PREFER_OFFLINE`; one utterance per `start()`.
Speech: Android `TextToSpeech`, sentence-chunked as tokens stream in, stopped by `stopSpeaking()`
(also on barge-in when the mic opens).

## Rules

- **Every change lands through a PR.** No pushes to `main`. Branch off `origin/main`; PRs go into
  `r20/integration` with a conventional-commit title (`feat(agent):`, `fix(agent):`, `chore(voice):`, …).
- **Commit early and often** — a compiled/verified step is a commit, in the same turn as its check.
- **No device work.** Neither stream installs anything on, or reads anything from, the phone. Verification
  is host-side only (unit tests, gradle assemble, the web verify harness). The parent runs the device test.
- **Do not post, push, comment or merge anything outside your own branch and PR.**
- **Report file**: write `docs/omarchy/r20-<stream>.md` (what changed, what was measured, what is
  unverified) and commit it with your work. Reply with a short summary plus that path.
- **Never bypass a build gate.** If a gate blocks you (e.g. `verifyOmdroidAssets` on the desktop flavour),
  build the affected flavour only (`:app:assembleTensorfoldDebug`), say so in the report, and do not edit
  guest image assets.
- Rebuild the web bundle with the pinned toolchain (`npm ci`, Node 26, `npm run build`) and commit
  `index.html` + `assets/` — never hand-edit the built bundle.

## Gates

- Stream A: `./gradlew :app:test -Dorg.gradle.jvmargs="-Xmx6g -Dfile.encoding=UTF-8"`,
  `./gradlew :app:lintDebug -Dorg.gradle.jvmargs="-Xmx6g -Dfile.encoding=UTF-8"`,
  `./gradlew :app:compileTensorfoldDebugKotlin -Dorg.gradle.jvmargs="-Xmx8g -Dfile.encoding=UTF-8"`.
  Both APK flavours cannot be assembled in this checkout (guest asset gates); compilation + tests are the gate.
- Stream B: `npm ci`, `npm run typecheck`, `npm run build`, `npm run verify`, `npm run verify:screens -- --out <dir>`
  (view every screenshot it produces, one line of verdict each), `bash verify/static-checks.sh`.

## Baseline

`main` = `43dee9c`. The desktop flavour does not assemble in this checkout (guest asset gate) — that is
known and not yours to fix.

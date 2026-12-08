# r20 · speech starts as the answer streams, not when it finishes

Phil:

> "I would like the text a speech to start after the first sort of 10, 15 words have streamed in."

Today `speakFinalAnswer(parts)` runs once, at settle, and hands the whole answer to `SpeechChunker`.
Waiting for the turn to end means the first sound arrives only after the last token — with a 100 tok/s
local model on a long answer that is many seconds of silence, and it reads as broken.

Speak the final answer **while it streams**: the first chunk goes out once ~12 words of speakable answer
text exist (release the moment a sentence ends after 10 words, or unconditionally at 15 if the sentence
is still running), then every subsequent sentence as it completes, with the remainder flushed at settle.

## The rules that must not bend

- **Only the final answer.** Reasoning (`<think>` and friends), tool calls, tool output and code fences
  are never spoken — that rule was hard-won and holds exactly as it does today.
- **Never speak a word twice, never drop one.** Across the whole turn, the concatenation of spoken chunks
  must equal the speakable text of the final answer (whitespace-normalised). A streaming stripper that
  rewrites earlier text (running the existing full-text `extractSpeakableText` over a growing prefix) will
  both duplicate and lose words; the stripper must be **incremental** — a small state machine over
  (in fence / in inline code / in URL / in HTML tag / in table row) that only ever appends to the pending
  buffer and never revisits what it has passed.
- **Chunk boundaries.** First chunk: at the first sentence end (`.`, `!`, `?`, `…`) at ≥10 speakable
  words, or unconditionally at 15 words at the last comma/space. Later chunks: at each sentence end ≥6
  words, and anything still pending at 30 words. Shorter than that and the TTS prosody thrashes; longer
  and the latency comes back.
- **Interruption.** A mic tap, mute, a new turn or `stopSpeaking()` silences immediately and kills the
  pending buffer; nothing queued may speak after that.
- **Silence when there is nothing to say.** A turn whose answer is only code, a table or a tool card
  speaks nothing at all, before and after settle.

## Where it goes

- `lib/voice.ts`: a `StreamingSpeech` (or equivalent) — incremental stripper + chunker + a `push(delta)`
  that returns the chunks to speak now and a `finish()` that returns the remainder. Pure, no React.
- `components/ChatThread.tsx`: drive it from the streaming assistant part, starting when the final answer
  text begins (the same signal the working mask already uses to un-mask), and `finish()` on settle. Do
  not start it for a turn that is still in the working phase, and do not restart it when the mask
  re-analyses the same text.

## Checks (add to `verify/drive.mjs`; 52 PASS today — add, never weaken)

- `F21` first chunk: with a scripted stream, the first `speak` call carries ≥10 and ≤16 words and arrives
  before the stream's last token.
- `F22` no duplication or loss: concatenating every `speak` call in the turn equals the final answer's
  speakable text.
- `F23` code and URLs: a stream containing a fenced block plus a URL mid-answer speaks neither.
- `F24` interruption and silence: mic tap stops further chunks; a code-only answer speaks nothing.
- Keep `FINAL_SPEECH` (the existing probe) green by feeding it through the streaming path.

## Gates

`npm run typecheck`, `npm run build`, `npm run verify`, `bash verify/static-checks.sh`,
`npm run verify:screens -- --out <fresh dir>`; view the frames that carry a spoken turn. Push the branch
and open the PR into `r20/integration`.

Say in the report which of these you could not prove headlessly — the actual TTS latency, what a
half-sentence chunk sounds like through the Android voice, and whether the first chunk overlaps the
model's first token visibly.

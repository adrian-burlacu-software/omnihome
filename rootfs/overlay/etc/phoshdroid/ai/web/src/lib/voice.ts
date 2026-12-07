/**
 * Typed wrapper over the native voice bridge.
 *
 * The native side (stream A of round r20) installs
 *   WebView.addJavascriptInterface(bridge, "OmdroidVoice")
 * on the chat WebView and pushes events back one way with
 *   evaluateJavascript("window.__omdroidVoiceEmit(<json-string-literal>)")
 * Contract: docs/briefs/r20-COMMON.md.
 *
 * No global is touched at module scope: the bridge is looked up through globalThis on each call,
 * so a plain browser (no bridge at all) and the Node verify harness both import this cleanly.
 */

import type { UiAssistantPart } from './types.ts';

export const VOICE_BRIDGE_KEY = 'OmdroidVoice';
export const VOICE_EMIT_KEY = '__omdroidVoiceEmit';

export type VoiceEventType = 'partial' | 'final' | 'error' | 'end' | 'speakStart' | 'speakDone';

export interface VoiceEvent {
  type: VoiceEventType;
  /** partial / final: the transcript so far. */
  text?: string;
  /** error: the SpeechRecognizer error code. */
  code?: number;
  message?: string;
}

export interface VoiceBridge {
  available(): string;
  start(): void;
  stop(): void;
  speak(text: string): void;
  stopSpeaking(): void;
  setWorking?(working: boolean): void;
}

/** Everything the chat surface needs to draw the voice states. */
export interface VoiceUiState {
  listening: boolean;
  partial: string;
  speaking: boolean;
  error: string | null;
  /** The last final transcript, tagged so the composer commits each one exactly once. */
  final: { text: string; seq: number } | null;
}

export const IDLE_VOICE_STATE: VoiceUiState = {
  listening: false,
  partial: '',
  speaking: false,
  error: null,
  final: null,
};

type GlobalBag = Record<string, unknown>;

function globals(): GlobalBag | null {
  return typeof globalThis === 'undefined' ? null : (globalThis as unknown as GlobalBag);
}

export function readVoiceBridge(): VoiceBridge | null {
  const candidate = globals()?.[VOICE_BRIDGE_KEY];
  if (!candidate || typeof candidate !== 'object') return null;
  const bridge = candidate as Partial<VoiceBridge>;
  if (typeof bridge.start !== 'function' || typeof bridge.stop !== 'function') return null;
  if (typeof bridge.speak !== 'function') return null;
  return candidate as VoiceBridge;
}

/** True only when the host injected a bridge and it reports a usable recogniser plus TTS. */
export function isVoiceAvailable(): boolean {
  const bridge = readVoiceBridge();
  if (!bridge || typeof bridge.available !== 'function') return false;
  try {
    return String(bridge.available()) === '1';
  } catch {
    return false;
  }
}

const KNOWN_TYPES: VoiceEventType[] = ['partial', 'final', 'error', 'end', 'speakStart', 'speakDone'];

/** Validates one bridge payload; anything unrecognised is dropped rather than rendered. */
export function normalizeVoiceEvent(raw: unknown): VoiceEvent | null {
  if (!raw || typeof raw !== 'object') return null;
  const obj = raw as Record<string, unknown>;
  const type = typeof obj.type === 'string' ? obj.type : '';
  if (!KNOWN_TYPES.includes(type as VoiceEventType)) return null;
  const event: VoiceEvent = { type: type as VoiceEventType };
  if (typeof obj.text === 'string') event.text = obj.text;
  if (typeof obj.code === 'number') event.code = obj.code;
  if (typeof obj.message === 'string') event.message = obj.message;
  return event;
}

const listeners = new Set<(event: VoiceEvent) => void>();
let installedOn: GlobalBag | null = null;

/** Installs window.__omdroidVoiceEmit. Idempotent; safe to call from every subscriber. */
export function installVoiceEmit(): boolean {
  const bag = globals();
  if (!bag) return false;
  if (installedOn === bag && typeof bag[VOICE_EMIT_KEY] === 'function') return true;
  bag[VOICE_EMIT_KEY] = (json: unknown) => {
    let parsed: unknown;
    try {
      parsed = JSON.parse(String(json));
    } catch {
      return; // a malformed frame is not worth a page error
    }
    const event = normalizeVoiceEvent(parsed);
    if (!event) return;
    for (const listener of Array.from(listeners)) {
      try {
        listener(event);
      } catch {
        // one broken listener must not take the channel down
      }
    }
  };
  installedOn = bag;
  return true;
}

export function subscribeVoice(listener: (event: VoiceEvent) => void): () => void {
  installVoiceEmit();
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/** Starts one recognition. Barge-in: whatever is being read out stops first. */
export function startListening(): boolean {
  const bridge = readVoiceBridge();
  if (!bridge || !isVoiceAvailable()) return false;
  try {
    bridge.stopSpeaking();
    bridge.start();
    return true;
  } catch {
    return false;
  }
}

/** Ends recognition early (leaving the screen, a send, a stop). */
export function stopListening(): void {
  try {
    readVoiceBridge()?.stop();
  } catch {
    // the bridge is gone; nothing to stop
  }
}

export function speakText(text: string): boolean {
  const bridge = readVoiceBridge();
  const trimmed = text.trim();
  if (!bridge || !trimmed) return false;
  try {
    bridge.speak(trimmed);
    return true;
  } catch {
    return false;
  }
}

export function stopSpeaking(): void {
  try {
    readVoiceBridge()?.stopSpeaking();
  } catch {
    // the bridge is gone; nothing to stop
  }
}

/**
 * Signals the native host that a turn is streaming (drives a subtle working tone on the phone).
 * Guarded with a typeof check because older native builds do not expose setWorking.
 */
export function setVoiceWorking(working: boolean): void {
  const candidate = globals()?.[VOICE_BRIDGE_KEY];
  if (!candidate || typeof candidate !== 'object') return;
  const bridge = candidate as Partial<VoiceBridge>;
  if (typeof bridge.setWorking !== 'function') return;
  try {
    bridge.setWorking(working);
  } catch {
    // older build or detached bridge: ignore without breaking the turn
  }
}

/**
 * SpeechRecognizer errors are codes; the user gets a sentence. 7/13 are silence and 6/1 are
 * transient, so those read as "try again" rather than as a fault.
 */
export function voiceErrorMessage(event: VoiceEvent): string {
  const code = event.code;
  if (code === 7 || code === 13) return 'No speech heard — tap the mic and try again.';
  if (code === 6 || code === 1) return 'Voice input is busy — try again in a moment.';
  if (code === 9) return 'Microphone permission was refused for the app.';
  if (code === 12) return 'Voice input is not available in this app build.';
  return event.message?.trim() || 'Voice input failed — try again.';
}

let voicePromptPending = false;

/** Marks the next append as a voice transcript. Called just before composer.send(). */
export function markVoicePrompt(): void {
  voicePromptPending = true;
}

/** Reads and clears the mark, so one spoken question speaks only its own answer. */
export function consumeVoicePrompt(): boolean {
  const pending = voicePromptPending;
  voicePromptPending = false;
  return pending;
}

const MIN_CHUNK = 12;
const MAX_CHUNK = 240;

const THINK_TAG = '(?:think|thinking|thought|reasoning)';
const THINK_CLOSED_RE = new RegExp(`<${THINK_TAG}\\b[^>]*>[\\s\\S]*?<\\/${THINK_TAG}>`, 'gi');
const THINK_LEADING_CLOSE_RE = new RegExp(`^[\\s\\S]*?<\\/${THINK_TAG}>`, 'i');
const THINK_UNCLOSED_RE = new RegExp(`<${THINK_TAG}\\b[^>]*>[\\s\\S]*$`, 'gi');

function stripFencedCodeBlocks(text: string): string {
  const lines = text.replace(/\r\n?/g, '\n').split('\n');
  const out: string[] = [];
  let fenceChar = '';
  let fenceLen = 0;
  for (const line of lines) {
    if (!fenceChar) {
      const open = /^\s{0,3}(`{3,}|~{3,})(.*)$/.exec(line);
      if (open && (open[1][0] === '~' || !open[2].includes('`'))) {
        fenceChar = open[1][0];
        fenceLen = open[1].length;
        continue;
      }
      out.push(line);
    } else {
      const trimmed = line.trim();
      if (trimmed.length >= fenceLen && [...trimmed].every((ch) => ch === fenceChar)) {
        fenceChar = '';
        fenceLen = 0;
      }
    }
  }
  return out.join('\n');
}

/**
 * Returns only the prose that may be spoken aloud from a settled assistant message:
 * strips thinking/reasoning blocks, fenced code blocks (saying nothing for code blocks),
 * markdown syntax, link URLs, images, table delimiters, and inline code backticks.
 * Returns '' when nothing speakable remains.
 */
export function extractSpeakableText(text: string): string {
  if (!text) return '';
  let cleaned = text.replace(/\r\n?/g, '\n');
  cleaned = cleaned.replace(THINK_CLOSED_RE, ' ');
  cleaned = cleaned.replace(THINK_LEADING_CLOSE_RE, ' ');
  cleaned = cleaned.replace(THINK_UNCLOSED_RE, ' ');
  cleaned = stripFencedCodeBlocks(cleaned);
  return cleaned
    .replace(/^[ \t]*\[[^\]]+\]:[ \t]+\S+.*$/gm, '')
    .replace(/^[ \t]*\|?(?:[ \t]*:?-{2,}:?[ \t]*\|)+[ \t]*:?-{2,}:?[ \t]*\|?[ \t]*$/gm, '')
    .replace(/^[ \t]*(?:[-*_][ \t]*){3,}$/gm, '')
    .replace(/!\[[^\]]*\]\([^)]*\)/g, ' ')
    .replace(/!\[[^\]]*\]\[[^\]]*\]/g, ' ')
    .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
    .replace(/\[([^\]]+)\]\[[^\]]*\]/g, '$1')
    .replace(/<(?:https?:\/\/|mailto:)[^>]+>/gi, ' ')
    .replace(/`+([^`]+)`+/g, '$1')
    .replace(/`/g, '')
    .replace(/^[ \t]*#{1,6}[ \t]+/gm, '')
    .replace(/^[ \t]*>[ \t]?/gm, '')
    .replace(/^[ \t]*[-*+][ \t]+/gm, '')
    .replace(/^[ \t]*\d+[.)][ \t]+/gm, '')
    .replace(/\|/g, ' ')
    .replace(/\*\*\*([^*]+)\*\*\*/g, '$1')
    .replace(/\*\*([^*]+)\*\*/g, '$1')
    .replace(/\*([^*\n]+)\*/g, '$1')
    .replace(/~~([^~]+)~~/g, '$1')
    .replace(/(^|[\s([{"'])___([^_\n]+)___(?=$|[\s.,!?;:)\]}"'])/g, '$1$2')
    .replace(/(^|[\s([{"'])__([^_\n]+)__(?=$|[\s.,!?;:)\]}"'])/g, '$1$2')
    .replace(/(^|[\s([{"'])_([^_\n]+)_(?=$|[\s.,!?;:)\]}"'])/g, '$1$2')
    .replace(/<\/?[a-zA-Z][a-zA-Z0-9-]*(?:\s+[^>]*)?>/g, ' ')
    .replace(/[ \t]+/g, ' ')
    .replace(/\s*\n\s*/g, ' ')
    .trim();
}

/**
 * Extracts only the final assistant answer prose from a settled turn's parts.
 * Tool cards, notices, and any pre-tool narration are excluded; only trailing text parts
 * after the last tool card are spoken. Returns '' if the turn has only tool cards or code.
 */
export function speakableAnswerFromParts(
  parts: readonly UiAssistantPart[] | undefined,
): string {
  if (!parts || parts.length === 0) return '';
  let lastToolIdx = -1;
  for (let i = 0; i < parts.length; i += 1) {
    if (parts[i].kind === 'tool') lastToolIdx = i;
  }
  const trailingText = parts
    .slice(lastToolIdx + 1)
    .filter((part): part is Extract<UiAssistantPart, { kind: 'text' }> => part.kind === 'text')
    .map((part) => part.text)
    .join('\n\n');
  return extractSpeakableText(trailingText);
}

/**
 * Speaks a settled final assistant message once through SpeechChunker so prosody and barge-in
 * behave as before. Returns the spoken chunks (empty when nothing speakable remains).
 */
export function speakFinalAnswer(
  parts: readonly UiAssistantPart[] | undefined,
): string[] {
  const speakable = speakableAnswerFromParts(parts);
  if (!speakable) return [];
  const chunker = new SpeechChunker();
  const chunks = [...chunker.add(speakable), ...chunker.flush()];
  const spoken: string[] = [];
  for (const chunk of chunks) {
    if (speakText(chunk)) {
      spoken.push(chunk);
    }
  }
  return spoken;
}

/** Cuts the markdown that reads badly aloud; identifiers, numbers and code words stay. */
export function cleanForSpeech(text: string): string {
  return extractSpeakableText(text);
}

/**
 * Splits a streaming reply into sentence-sized pieces for the speech queue: one utterance starts
 * sooner, and a stopped turn has less queued behind it.
 */
export class SpeechChunker {
  private buffer = '';

  add(text: string): string[] {
    this.buffer += text;
    return this.take(false);
  }

  flush(): string[] {
    return this.take(true);
  }

  private take(final: boolean): string[] {
    const out: string[] = [];
    const enders = /[.!?\u2026](?=\s|$)/g;
    for (;;) {
      enders.lastIndex = 0;
      let cut = -1;
      let match: RegExpExecArray | null;
      while ((match = enders.exec(this.buffer)) !== null) {
        if (final || match.index + 1 >= MIN_CHUNK) {
          cut = match.index + 1;
          break;
        }
      }
      if (cut <= 0) break;
      out.push(this.buffer.slice(0, cut));
      this.buffer = this.buffer.slice(cut).replace(/^\s+/, '');
    }
    if (this.buffer.length > MAX_CHUNK) {
      const space = this.buffer.lastIndexOf(' ', MAX_CHUNK);
      const cut = space > MIN_CHUNK ? space : MAX_CHUNK;
      out.push(this.buffer.slice(0, cut));
      this.buffer = this.buffer.slice(cut).replace(/^\s+/, '');
    }
    if (final && this.buffer.trim()) {
      out.push(this.buffer);
      this.buffer = '';
    } else if (final) {
      this.buffer = '';
    }
    // A single long sentence is still held to MAX_CHUNK: a spoken reply should start, not wait for
    // 600 characters to queue up.
    const chunks: string[] = [];
    for (const piece of out) {
      let rest = piece;
      while (rest.length > MAX_CHUNK) {
        const space = rest.lastIndexOf(' ', MAX_CHUNK);
        const cut = space > MIN_CHUNK ? space : MAX_CHUNK;
        chunks.push(rest.slice(0, cut));
        rest = rest.slice(cut).replace(/^\s+/, '');
      }
      if (rest.trim()) chunks.push(rest);
    }
    return chunks.map(cleanForSpeech).filter((chunk) => chunk.length > 0);
  }
}

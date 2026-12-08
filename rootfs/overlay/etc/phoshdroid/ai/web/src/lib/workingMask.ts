import type { UiAssistantPart, UiMessage } from './types.ts';

/**
 * Pure state classifier for the streaming working mask.
 *
 * While an assistant turn is streaming and before final answer text exists, the token stream
 * and intermediate steps/tool cards are masked behind the WORKING panel (with a THINKING >
 * disclosure). The instant final answer prose starts, `shouldMask` becomes false so the answer
 * streams immediately without delay.
 */

const THINK_OPEN_TAGS = ['<think>', '<thinking>', '<thought>', '<reasoning>'];
const THINK_CLOSED_RE = /<(think|thinking|thought|reasoning)\b[^>]*>([\s\S]*?)<\/\1>/gi;
const THINK_LEADING_CLOSE_RE = /^([\s\S]*?)<\/(?:think|thinking|thought|reasoning)>/i;
const THINK_UNCLOSED_RE = /<(?:think|thinking|thought|reasoning)\b[^>]*>([\s\S]*)$/i;

export interface StreamingTextSplit {
  /** Extracted thinking/reasoning content for the expandable THINKING > disclosure. */
  thinking: string;
  /** Visible final answer text outside thinking blocks and protocol tool fences. */
  answer: string;
  /** True when the trailing stream currently holds only a tool-call fence (json/sh). */
  isToolFenceOnly: boolean;
}

function isPartialThinkTagPrefix(trimmed: string): boolean {
  if (!trimmed.startsWith('<') || trimmed.includes('>')) return false;
  const lower = trimmed.toLowerCase();
  return THINK_OPEN_TAGS.some((tag) => tag.startsWith(lower) && lower.length < tag.length);
}

/**
 * Detects an in-progress or lone agent tool-protocol fence (` ```json ` / ` ```sh `) with no
 * surrounding final prose yet. Non-tool code fences (e.g. ` ```python `) return false so code
 * answers stream immediately.
 */
function isProtocolToolFenceOnly(trimmed: string): boolean {
  if (!trimmed.startsWith('`')) return false;
  // Opening 1-3 backticks before the fence language token has arrived.
  if (/^`{1,3}$/.test(trimmed)) return true;
  const firstNl = trimmed.indexOf('\n');
  if (firstNl === -1) {
    // Still streaming the fence header line (e.g. ```j, ```json, ```sh).
    return /^```(?:j|js|jso|json|s|sh)?[ \t]*$/i.test(trimmed);
  }
  const header = trimmed.slice(0, firstNl).trim().toLowerCase();
  if (header !== '```json' && header !== '```sh') return false;
  const rest = trimmed.slice(firstNl + 1);
  const closeMatch = /(?:^|\n)[ \t]{0,3}```[ \t]*(?:\n|$)/.exec(rest);
  if (!closeMatch) {
    // Still inside the ```json or ```sh fence. For ```json, release immediately if non-object JSON.
    if (header === '```json') {
      const bodyStart = rest.trimStart();
      if (bodyStart.length > 0 && !bodyStart.startsWith('{')) return false;
    }
    return true;
  }
  const afterClose = rest.slice(closeMatch.index + closeMatch[0].length).trim();
  if (afterClose.length > 0) return false;
  if (header === '```json') {
    const body = rest.slice(0, closeMatch.index).trim();
    if (body.length > 0 && !body.startsWith('{')) return false;
  }
  return true;
}

export function splitStreamingText(raw: string): StreamingTextSplit {
  if (!raw) return { thinking: '', answer: '', isToolFenceOnly: false };
  const normalized = raw.replace(/\r\n?/g, '\n');
  const thinkingParts: string[] = [];

  let outside = normalized.replace(THINK_CLOSED_RE, (_match, _tag, inner: string) => {
    const t = inner.trim();
    if (t) thinkingParts.push(t);
    return '';
  });

  const leadingClose = THINK_LEADING_CLOSE_RE.exec(outside);
  if (leadingClose) {
    const t = leadingClose[1].trim();
    if (t) thinkingParts.push(t);
    outside = outside.slice(leadingClose[0].length);
  }

  const unclosed = THINK_UNCLOSED_RE.exec(outside);
  if (unclosed) {
    const t = unclosed[1].trim();
    if (t) thinkingParts.push(t);
    outside = outside.slice(0, unclosed.index);
  }

  const thinking = thinkingParts.join('\n\n');
  const trimmed = outside.trim();
  if (!trimmed) {
    return { thinking, answer: '', isToolFenceOnly: false };
  }
  if (isPartialThinkTagPrefix(trimmed)) {
    return { thinking, answer: '', isToolFenceOnly: false };
  }
  if (isProtocolToolFenceOnly(trimmed)) {
    return { thinking, answer: '', isToolFenceOnly: true };
  }
  return { thinking, answer: outside.trimStart(), isToolFenceOnly: false };
}

/**
 * Strips closed, template-opened (`...</think>`), and unclosed thinking tags for display
 * without dropping non-tool code fences in settled messages.
 */
export function stripThinkingForDisplay(raw: string): string {
  if (!raw) return '';
  let out = raw.replace(/\r\n?/g, '\n');
  out = out.replace(THINK_CLOSED_RE, '');
  const leadingClose = THINK_LEADING_CLOSE_RE.exec(out);
  if (leadingClose) out = out.slice(leadingClose[0].length);
  const unclosed = THINK_UNCLOSED_RE.exec(out);
  if (unclosed) out = out.slice(0, unclosed.index);
  return out.trimStart();
}

/**
 * The visible final-answer text of a turn: the text parts after the last tool card, with
 * thinking/reasoning removed — the same string the working mask un-masks on. Streaming speech
 * reads exactly this, so what is spoken and what is shown can never disagree.
 */
export function finalAnswerText(msg: UiMessage | undefined): string {
  if (!msg) return '';
  const parts = msg.parts ?? [];
  let lastToolIdx = -1;
  for (let i = 0; i < parts.length; i += 1) {
    if (parts[i].kind === 'tool') lastToolIdx = i;
  }
  const trailingRaw = parts
    .slice(lastToolIdx + 1)
    .filter((p): p is Extract<UiAssistantPart, { kind: 'text' }> => p.kind === 'text')
    .map((p) => p.text)
    .join('\n\n');
  return splitStreamingText(trailingRaw).answer;
}

export interface WorkMaskAnalysis {
  /** True while streaming and before final answer text exists (shows animated WORKING panel). */
  shouldMask: boolean;
  /** True when the turn has non-pending tools or thinking that live under THINKING >. */
  hasWork: boolean;
  /** True once visible final answer text has started arriving. */
  hasFinalAnswer: boolean;
  /** Extracted reasoning text (from <think> blocks or raw in-progress tool fence) for disclosure. */
  thinkingText: string;
  /** Non-pending tool cards hidden inside the THINKING > disclosure (both during and after stream). */
  hiddenParts: UiAssistantPart[];
  /** Pending-approval tool cards kept visible outside the collapsed disclosure. */
  pendingToolParts: Extract<UiAssistantPart, { kind: 'tool' }>[];
  /** True when a shell command is actively running. */
  hasRunningTool: boolean;
}

export function analyzeWorkMask(msg: UiMessage | undefined): WorkMaskAnalysis {
  if (!msg) {
    return {
      shouldMask: false,
      hasWork: false,
      hasFinalAnswer: false,
      thinkingText: '',
      hiddenParts: [],
      pendingToolParts: [],
      hasRunningTool: false,
    };
  }

  const isStreaming = Boolean(msg.isStreaming);
  const parts = msg.parts ?? [];
  let lastToolIdx = -1;
  const pendingToolParts: Extract<UiAssistantPart, { kind: 'tool' }>[] = [];
  const hiddenParts: UiAssistantPart[] = [];
  const thinkingChunks: string[] = [];
  let hasRunningTool = false;

  for (let i = 0; i < parts.length; i += 1) {
    const part = parts[i];
    if (part.kind === 'tool') {
      lastToolIdx = i;
      if (part.tool.status === 'pending') {
        pendingToolParts.push(part);
      } else {
        if (part.tool.status === 'running') hasRunningTool = true;
        hiddenParts.push(part);
      }
    }
  }

  // Any text before the last tool card belongs to intermediate pre-tool steps.
  for (let i = 0; i <= lastToolIdx; i += 1) {
    const part = parts[i];
    if (part.kind === 'text') {
      const split = splitStreamingText(part.text);
      if (split.thinking) thinkingChunks.push(split.thinking);
      else if (part.text.trim()) thinkingChunks.push(part.text.trim());
    }
  }

  const trailingRaw = parts
    .slice(lastToolIdx + 1)
    .filter((p): p is Extract<UiAssistantPart, { kind: 'text' }> => p.kind === 'text')
    .map((p) => p.text)
    .join('');

  const trailingSplit = splitStreamingText(trailingRaw);
  if (trailingSplit.thinking) {
    thinkingChunks.push(trailingSplit.thinking);
  } else if (isStreaming && trailingSplit.isToolFenceOnly && trailingRaw.trim()) {
    thinkingChunks.push(trailingRaw.trim());
  }

  const hasFinalAnswer = isStreaming
    ? trailingSplit.answer.length > 0
    : stripThinkingForDisplay(trailingRaw).length > 0;
  const thinkingText = thinkingChunks.join('\n\n');
  const hasWork = hiddenParts.length > 0 || thinkingText.length > 0;
  const shouldMask = isStreaming && !msg.errorText && !hasFinalAnswer;

  return {
    shouldMask,
    hasWork,
    hasFinalAnswer,
    thinkingText,
    hiddenParts,
    pendingToolParts,
    hasRunningTool,
  };
}

export function formatElapsedSeconds(startedAtMs: number, nowMs: number): string {
  const sec = Math.max(0, Math.floor((nowMs - startedAtMs) / 1000));
  return `${sec}s`;
}

import type {
  LiveStreamMetrics,
  MessageStats,
  ServerMessage,
  ToolCardState,
  UiAssistantPart,
  UiMessage,
} from './types.ts';
import type { NormalizedStreamEvent } from './sse.ts';
import {
  applyToolResult,
  applyToolRunningStatus,
  createToolCardFromRequest,
  normalizeToolApproval,
  normalizeToolStatus,
} from './toolState.ts';

function parseDate(iso?: string): Date {
  if (!iso) return new Date();
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? new Date() : d;
}

/**
 * Converts persisted server messages into grouped UI turns (`user` and `assistant` turns
 * containing interleaved `tool`, `notice`, and `text` parts in exact chronological order).
 */
export function buildTimelineFromServerMessages(
  chatId: string,
  messages: ServerMessage[],
): UiMessage[] {
  const turns: UiMessage[] = [];
  let currentAssistant: UiMessage | null = null;

  const flushAssistant = () => {
    if (currentAssistant) {
      turns.push(currentAssistant);
      currentAssistant = null;
    }
  };

  messages.forEach((msg, idx) => {
    const kind = msg.type ?? ('role' in msg ? msg.role : undefined);
    if (kind === 'user') {
      flushAssistant();
      const userMsg = msg as { content?: string; ts?: string };
      turns.push({
        id: `${chatId}-u-${idx}`,
        role: 'user',
        createdAt: parseDate(userMsg.ts),
        serverIndex: idx,
        userText: String(userMsg.content ?? ''),
      });
      return;
    }

    if (!currentAssistant) {
      currentAssistant = {
        id: `${chatId}-a-${idx}`,
        role: 'assistant',
        createdAt: parseDate(msg.ts),
        parts: [],
        truncated: false,
        isStreaming: false,
      };
    }

    if (kind === 'tool') {
      const t = msg as {
        id?: string;
        command?: string;
        output?: string;
        status?: string;
        exit_code?: number | null;
        approval?: string;
        cwd?: string;
        why?: string;
        reason?: string;
        root?: boolean;
        protocol_violation?: string;
        ts?: string;
      };
      const toolId = t.id || `${chatId}-tool-${idx}`;
      const card: ToolCardState = {
        id: toolId,
        command: String(t.command ?? ''),
        cwd: t.cwd,
        why: t.why ?? t.reason,
        status: normalizeToolStatus(t.status),
        exitCode: typeof t.exit_code === 'number' ? t.exit_code : null,
        output: String(t.output ?? ''),
        approval: normalizeToolApproval(t.approval),
        root: t.root === true,
        protocolViolation: t.protocol_violation,
        autoRun: t.approval === 'auto',
        ts: t.ts,
      };
      currentAssistant.parts!.push({ kind: 'tool', id: toolId, tool: card });
      return;
    }

    if (kind === 'notice') {
      const n = msg as { text?: string; content?: string };
      const text = String(n.text ?? n.content ?? '').trim();
      if (text) {
        currentAssistant.parts!.push({
          kind: 'notice',
          id: `${chatId}-notice-${idx}`,
          text,
        });
      }
      return;
    }

    if (kind === 'assistant') {
      const a = msg as { content?: string; truncated?: boolean; stats?: MessageStats };
      const text = String(a.content ?? '');
      if (text) {
        currentAssistant.parts!.push({
          kind: 'text',
          id: `${chatId}-text-${idx}`,
          text,
        });
      }
      if (a.truncated) {
        currentAssistant.truncated = true;
      }
      if (a.stats) {
        currentAssistant.stats = a.stats;
      }
    }
  });

  flushAssistant();
  return turns;
}

export interface LiveTurnState {
  message: UiMessage;
  chatId?: string;
  chatTitle?: string;
  runId?: string;
  autoRun?: boolean;
  done: boolean;
  doneReason?: string;
}

export function createLiveTurnState(
  id: string,
  nowMs: number = Date.now(),
): LiveTurnState {
  return {
    message: {
      id,
      role: 'assistant',
      createdAt: new Date(nowMs),
      parts: [],
      truncated: false,
      isStreaming: true,
      liveMetrics: {
        startedAtMs: nowMs,
        firstTokenAtMs: null,
        tokenCount: 0,
        tokensPerSec: 0,
        ttftMs: null,
      },
    },
    done: false,
  };
}

function updateLiveMetricsOnToken(
  prev: LiveStreamMetrics | null | undefined,
  nowMs: number,
  step?: number,
): LiveStreamMetrics {
  const startedAtMs = prev?.startedAtMs ?? nowMs;
  const firstTokenAtMs = prev?.firstTokenAtMs ?? nowMs;
  const tokenCount = (prev?.tokenCount ?? 0) + 1;
  const ttftMs = Math.max(0, firstTokenAtMs - startedAtMs);
  const decodeSec = Math.max((nowMs - firstTokenAtMs) / 1000, 0.05);
  const tokensPerSec = tokenCount > 1 ? Math.round((tokenCount / decodeSec) * 10) / 10 : 0;
  return {
    startedAtMs,
    firstTokenAtMs,
    tokenCount,
    tokensPerSec,
    ttftMs,
    step: step ?? prev?.step,
  };
}

/**
 * Pure reducer that applies a single NormalizedStreamEvent onto a live assistant turn.
 * Used both in the React app and in the Node verification harness.
 */
export function reduceLiveTurn(
  state: LiveTurnState,
  event: NormalizedStreamEvent,
  nowMs: number = Date.now(),
): LiveTurnState {
  const parts: UiAssistantPart[] = [...(state.message.parts ?? [])];
  let message: UiMessage = { ...state.message, parts };
  let { chatId, chatTitle, runId, autoRun, done, doneReason } = state;

  switch (event.kind) {
    case 'chat': {
      chatId = event.id;
      if (event.title) chatTitle = event.title;
      if (event.runId) runId = event.runId;
      if (typeof event.autoRun === 'boolean') autoRun = event.autoRun;
      return { message, chatId, chatTitle, runId, autoRun, done, doneReason };
    }

    case 'chat_updated': {
      if (event.chatId) chatId = event.chatId;
      if (event.title) chatTitle = event.title;
      if (typeof event.autoRun === 'boolean') autoRun = event.autoRun;
      return { message, chatId, chatTitle, runId, autoRun, done, doneReason };
    }

    case 'token': {
      const last = parts[parts.length - 1];
      if (last && last.kind === 'text' && last.step === event.step) {
        parts[parts.length - 1] = { ...last, text: last.text + event.text };
      } else {
        parts.push({
          kind: 'text',
          id: `${message.id}-t-${parts.length}`,
          text: event.text,
          step: event.step,
        });
      }
      message = {
        ...message,
        parts,
        liveMetrics: updateLiveMetricsOnToken(message.liveMetrics, nowMs, event.step),
      };
      return { message, chatId, chatTitle, runId, autoRun, done, doneReason };
    }

    case 'step_done': {
      // In v1 agent mode, a step with a command streamed its raw ```sh fence before the tool card.
      // Drop that transient fence text so the structured tool card renders cleanly instead.
      if (event.hasCommand && event.step !== undefined) {
        const filtered = parts.filter(
          (p) => !(p.kind === 'text' && p.step === event.step),
        );
        message = { ...message, parts: filtered };
      } else if (event.stats) {
        message = { ...message, stats: event.stats };
      }
      return { message, chatId, chatTitle, runId, autoRun, done, doneReason };
    }

    case 'tool_request': {
      const card = createToolCardFromRequest({
        id: event.id,
        command: event.command,
        cwd: event.cwd,
        why: event.why,
        autoRun: event.autoRun,
        expiresAt: event.expiresAt,
        root: event.root,
        step: event.step,
        protocolViolation: event.protocolViolation,
      });
      const existingIdx = parts.findIndex((p) => p.kind === 'tool' && p.id === card.id);
      if (existingIdx >= 0) {
        parts[existingIdx] = { kind: 'tool', id: card.id, tool: card };
      } else {
        parts.push({ kind: 'tool', id: card.id, tool: card });
      }
      if (event.autoRun) {
        autoRun = true;
      }
      message = { ...message, parts };
      return { message, chatId, chatTitle, runId, autoRun, done, doneReason };
    }

    case 'tool_status': {
      const idx = parts.findIndex((p) => p.kind === 'tool' && p.id === event.id);
      if (idx >= 0) {
        const existing = parts[idx];
        if (existing.kind === 'tool') {
          parts[idx] = {
            ...existing,
            tool: applyToolRunningStatus(existing.tool, event.approval),
          };
        }
      }
      if (event.approval === 'auto') {
        autoRun = true;
      }
      message = { ...message, parts };
      return { message, chatId, chatTitle, runId, autoRun, done, doneReason };
    }

    case 'tool_result': {
      const idx = parts.findIndex((p) => p.kind === 'tool' && p.id === event.id);
      const existingTool =
        idx >= 0 && parts[idx].kind === 'tool' ? parts[idx].tool : undefined;
      const updated = applyToolResult(existingTool, {
        id: event.id,
        command: event.command,
        cwd: event.cwd,
        why: event.why,
        status: event.status,
        exitCode: event.exitCode,
        output: event.output,
        approval: event.approval,
        root: event.root,
        protocolViolation: event.protocolViolation,
      });
      if (idx >= 0) {
        parts[idx] = { kind: 'tool', id: updated.id, tool: updated };
      } else {
        parts.push({ kind: 'tool', id: updated.id, tool: updated });
      }
      if (event.approval === 'auto') {
        autoRun = true;
      }
      message = { ...message, parts };
      return { message, chatId, chatTitle, runId, autoRun, done, doneReason };
    }

    case 'notice': {
      parts.push({
        kind: 'notice',
        id: `${message.id}-n-${parts.length}`,
        text: event.text,
      });
      message = { ...message, parts };
      return { message, chatId, chatTitle, runId, autoRun, done, doneReason };
    }

    case 'error': {
      const errText = event.detail ? `${event.error}: ${event.detail}` : event.error;
      message = {
        ...message,
        errorText: errText,
        isStreaming: false,
      };
      return { message, chatId, chatTitle, runId, autoRun, done: true, doneReason: 'error' };
    }

    case 'done': {
      const live = message.liveMetrics;
      const computedTotalS = live ? Math.round(((nowMs - live.startedAtMs) / 1000) * 100) / 100 : undefined;
      const stats: MessageStats = {
        ...(message.stats ?? {}),
        tokens: event.completionTokens ?? message.stats?.tokens ?? live?.tokenCount,
        completion_tokens: event.completionTokens ?? message.stats?.completion_tokens,
        tok_per_sec: event.tokensPerSec ?? message.stats?.tok_per_sec ?? live?.tokensPerSec,
        tokens_per_sec: event.tokensPerSec ?? message.stats?.tokens_per_sec,
        first_token_ms: event.firstTokenMs ?? message.stats?.first_token_ms ?? live?.ttftMs,
        ttft_s:
          event.firstTokenMs !== undefined
            ? Math.round((event.firstTokenMs / 1000) * 100) / 100
            : message.stats?.ttft_s ??
              (live?.ttftMs !== null && live?.ttftMs !== undefined
                ? Math.round((live.ttftMs / 1000) * 100) / 100
                : undefined),
        total_s: message.stats?.total_s ?? computedTotalS,
      };
      if (event.reason === 'step_limit' && event.message) {
        parts.push({
          kind: 'notice',
          id: `${message.id}-n-limit`,
          text: event.message,
        });
      }
      message = {
        ...message,
        parts,
        truncated: Boolean(event.truncated || message.truncated),
        stats,
        isStreaming: false,
      };
      return {
        message,
        chatId,
        chatTitle,
        runId,
        autoRun,
        done: true,
        doneReason: event.reason,
      };
    }

    case 'raw_done': {
      if (done) return state;
      const live = message.liveMetrics;
      const totalS = live ? Math.round(((nowMs - live.startedAtMs) / 1000) * 100) / 100 : undefined;
      const stats: MessageStats = {
        ...(message.stats ?? {}),
        tokens: message.stats?.tokens ?? live?.tokenCount,
        tok_per_sec: message.stats?.tok_per_sec ?? live?.tokensPerSec,
        ttft_s:
          message.stats?.ttft_s ??
          (live?.ttftMs !== null && live?.ttftMs !== undefined
            ? Math.round((live.ttftMs / 1000) * 100) / 100
            : undefined),
        total_s: message.stats?.total_s ?? totalS,
      };
      message = {
        ...message,
        stats,
        isStreaming: false,
      };
      return { message, chatId, chatTitle, runId, autoRun, done: true, doneReason: 'stop' };
    }
  }
}

export function formatStatsBadge(stats?: MessageStats): string | null {
  if (!stats) return null;
  const parts: string[] = [];
  const tps = stats.tokens_per_sec ?? stats.tok_per_sec;
  const toks = stats.completion_tokens ?? stats.tokens;
  const ttftMs =
    stats.first_token_ms !== undefined && stats.first_token_ms !== null
      ? stats.first_token_ms
      : stats.ttft_s !== undefined && stats.ttft_s !== null
        ? Math.round(stats.ttft_s * 1000)
        : null;

  if (typeof tps === 'number' && tps > 0) {
    parts.push(`${tps.toFixed(1)} tok/s`);
  }
  if (ttftMs !== null && Number.isFinite(ttftMs)) {
    parts.push(ttftMs >= 1000 ? `TTFT ${(ttftMs / 1000).toFixed(2)}s` : `TTFT ${Math.round(ttftMs)}ms`);
  }
  if (typeof toks === 'number' && toks > 0) {
    parts.push(`${toks} tok`);
  }
  return parts.length > 0 ? parts.join(' · ') : null;
}

export function formatLiveMetricsBadge(metrics?: LiveStreamMetrics | null): string {
  if (!metrics) return 'Streaming…';
  if (metrics.firstTokenAtMs === null) {
    return 'Waiting for first token…';
  }
  const bits: string[] = [];
  if (metrics.tokensPerSec > 0) {
    bits.push(`${metrics.tokensPerSec.toFixed(1)} tok/s`);
  }
  if (metrics.ttftMs !== null) {
    bits.push(
      metrics.ttftMs >= 1000
        ? `TTFT ${(metrics.ttftMs / 1000).toFixed(2)}s`
        : `TTFT ${Math.round(metrics.ttftMs)}ms`,
    );
  }
  bits.push(`${metrics.tokenCount} tok`);
  return bits.join(' · ');
}

/** The three numbers a stats line prints, already resolved and null when absent. */
export interface StatsLineParts {
  tokPerSec: number | null;
  ttftMs: number | null;
  tokens: number | null;
}

/** A finished turn's numbers, read from whichever spelling the server persisted. */
export function statsLineParts(stats?: MessageStats): StatsLineParts {
  if (!stats) return { tokPerSec: null, ttftMs: null, tokens: null };
  const tps = stats.tokens_per_sec ?? stats.tok_per_sec;
  const toks = stats.completion_tokens ?? stats.tokens;
  const ttftMs =
    stats.first_token_ms !== undefined && stats.first_token_ms !== null
      ? stats.first_token_ms
      : stats.ttft_s !== undefined && stats.ttft_s !== null
        ? Math.round(stats.ttft_s * 1000)
        : null;
  return {
    tokPerSec: typeof tps === 'number' && tps > 0 ? tps : null,
    ttftMs: ttftMs !== null && Number.isFinite(ttftMs) ? ttftMs : null,
    tokens: typeof toks === 'number' && toks > 0 ? toks : null,
  };
}

/** The same three numbers for a turn that is still arriving. */
export function liveStatsLineParts(metrics?: LiveStreamMetrics | null): StatsLineParts {
  if (!metrics) return { tokPerSec: null, ttftMs: null, tokens: null };
  return {
    tokPerSec: metrics.tokensPerSec > 0 ? metrics.tokensPerSec : null,
    ttftMs: metrics.firstTokenAtMs === null ? null : metrics.ttftMs,
    tokens: metrics.tokenCount > 0 ? metrics.tokenCount : null,
  };
}

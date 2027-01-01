import type { MessageStats, ToolApproval } from './types.ts';
import { normalizeFinalToolStatus, normalizeToolApproval } from './toolState.ts';

export type DoneReason = 'stop' | 'step_limit' | 'aborted' | 'error';

export type NormalizedStreamEvent =
  | { kind: 'chat'; id: string; title?: string; autoRun?: boolean; runId?: string }
  | { kind: 'token'; text: string; step?: number }
  | {
      kind: 'tool_request';
      id: string;
      command: string;
      cwd?: string;
      why?: string;
      autoRun?: boolean;
      expiresAt?: number;
      root?: boolean;
      step?: number;
      protocolViolation?: string;
    }
  | { kind: 'tool_status'; id: string; status: 'running'; approval?: ToolApproval }
  | {
      kind: 'tool_result';
      id: string;
      command?: string;
      cwd?: string;
      why?: string;
      status: 'ok' | 'error' | 'denied' | 'stopped';
      exitCode: number | null;
      output: string;
      approval?: ToolApproval;
      root?: boolean;
      protocolViolation?: string;
    }
  | { kind: 'notice'; text: string }
  | { kind: 'chat_updated'; chatId?: string; autoRun?: boolean; title?: string }
  | {
      kind: 'step_done';
      step?: number;
      hasCommand?: boolean;
      content?: string;
      stats?: MessageStats;
    }
  | {
      kind: 'done';
      reason: DoneReason;
      truncated: boolean;
      steps?: number;
      completionTokens?: number;
      tokensPerSec?: number;
      firstTokenMs?: number;
      message?: string;
    }
  | { kind: 'error'; error: string; detail?: string }
  | { kind: 'raw_done' };

function mapDoneReason(raw: unknown): DoneReason {
  const s = typeof raw === 'string' ? raw.trim().toLowerCase() : '';
  if (s === 'stop' || s === 'completed') return 'stop';
  if (s === 'step_limit') return 'step_limit';
  if (s === 'aborted' || s === 'stopped' || s === 'decision_timeout') return 'aborted';
  if (s === 'error') return 'error';
  return 'stop';
}

function asOptionalString(v: unknown): string | undefined {
  return typeof v === 'string' && v.length > 0 ? v : undefined;
}

function asOptionalNumber(v: unknown): number | undefined {
  return typeof v === 'number' && Number.isFinite(v) ? v : undefined;
}

/**
 * Normalizes one parsed JSON SSE payload into our canonical v2 event union.
 * Supports Contract v2 (`chat`, `token`, `tool_request`, `tool_result`, `notice`, `done`)
 * as well as v1 proxy frames (`choices[].delta.content`, `agent_start`, `delta`,
 * `command_request`, `command_status`, `command_result`, `chat_updated`, `step_done`,
 * `agent_done`, `agent_error`).
 */
export function normalizeSsePayload(obj: unknown): NormalizedStreamEvent | null {
  if (!obj || typeof obj !== 'object') return null;
  const rec = obj as Record<string, unknown>;
  const type = typeof rec.type === 'string' ? rec.type : '';

  // Contract v2: chat metadata event
  if (type === 'chat') {
    const id = asOptionalString(rec.id) ?? asOptionalString(rec.chat_id);
    if (!id) return null;
    return {
      kind: 'chat',
      id,
      title: asOptionalString(rec.title),
      autoRun: typeof rec.auto_run === 'boolean' ? rec.auto_run : undefined,
      runId: asOptionalString(rec.run_id),
    };
  }

  // Contract v2: token delta
  if (type === 'token') {
    const text = typeof rec.text === 'string' ? rec.text : '';
    if (!text) return null;
    return { kind: 'token', text, step: asOptionalNumber(rec.step) };
  }

  // Contract v2: tool_request (and v1: command_request)
  if (type === 'tool_request' || type === 'command_request') {
    const id = asOptionalString(rec.id) ?? `tool-${Date.now()}`;
    const command = typeof rec.command === 'string' ? rec.command : '';
    return {
      kind: 'tool_request',
      id,
      command,
      cwd: asOptionalString(rec.cwd),
      why: asOptionalString(rec.why) ?? asOptionalString(rec.reason),
      autoRun: typeof rec.auto_run === 'boolean' ? rec.auto_run : undefined,
      expiresAt: asOptionalNumber(rec.expires_at_ms),
      root: typeof rec.root === 'boolean' ? rec.root : undefined,
      step: asOptionalNumber(rec.step),
      protocolViolation: asOptionalString(rec.protocol_violation),
    };
  }

  // v1 / transitional: tool_status / command_status
  if (type === 'tool_status' || type === 'command_status') {
    const id = asOptionalString(rec.id);
    if (!id) return null;
    return {
      kind: 'tool_status',
      id,
      status: 'running',
      approval: normalizeToolApproval(rec.approval),
    };
  }

  // Contract v2: tool_result (and v1: command_result)
  if (type === 'tool_result' || type === 'command_result') {
    const id = asOptionalString(rec.id) ?? `tool-${Date.now()}`;
    const exitCode =
      typeof rec.exit_code === 'number' && Number.isInteger(rec.exit_code)
        ? rec.exit_code
        : null;
    return {
      kind: 'tool_result',
      id,
      command: typeof rec.command === 'string' ? rec.command : undefined,
      cwd: asOptionalString(rec.cwd),
      why: asOptionalString(rec.why) ?? asOptionalString(rec.reason),
      status: normalizeFinalToolStatus(rec.status),
      exitCode,
      output: typeof rec.output === 'string' ? rec.output : '',
      approval: normalizeToolApproval(rec.approval),
      root: typeof rec.root === 'boolean' ? rec.root : undefined,
      protocolViolation: asOptionalString(rec.protocol_violation),
    };
  }

  // Contract v2: quiet non-fatal protocol notice
  if (type === 'notice') {
    const text = asOptionalString(rec.text) ?? asOptionalString(rec.message);
    if (!text) return null;
    return { kind: 'notice', text };
  }

  // Contract v2: done
  if (type === 'done') {
    const reason = mapDoneReason(rec.reason);
    const truncated =
      typeof rec.truncated === 'boolean'
        ? rec.truncated
        : reason === 'aborted' || reason === 'step_limit';
    return {
      kind: 'done',
      reason,
      truncated,
      steps: asOptionalNumber(rec.steps),
      completionTokens: asOptionalNumber(rec.completion_tokens),
      tokensPerSec: asOptionalNumber(rec.tokens_per_sec),
      firstTokenMs: asOptionalNumber(rec.first_token_ms),
      message: asOptionalString(rec.message),
    };
  }

  // v1 compatibility events
  if (type === 'agent_start') {
    const id = asOptionalString(rec.chat_id) ?? asOptionalString(rec.id);
    if (!id) return null;
    return {
      kind: 'chat',
      id,
      autoRun: typeof rec.auto_run === 'boolean' ? rec.auto_run : undefined,
      runId: asOptionalString(rec.run_id),
    };
  }

  if (type === 'delta') {
    const text =
      typeof rec.content === 'string'
        ? rec.content
        : typeof rec.text === 'string'
          ? rec.text
          : '';
    if (!text) return null;
    return { kind: 'token', text, step: asOptionalNumber(rec.step) };
  }

  if (type === 'chat_updated') {
    return {
      kind: 'chat_updated',
      chatId: asOptionalString(rec.chat_id) ?? asOptionalString(rec.id),
      autoRun: typeof rec.auto_run === 'boolean' ? rec.auto_run : undefined,
      title: asOptionalString(rec.title),
    };
  }

  if (type === 'step_done') {
    return {
      kind: 'step_done',
      step: asOptionalNumber(rec.step),
      hasCommand: typeof rec.has_command === 'boolean' ? rec.has_command : undefined,
      content: typeof rec.content === 'string' ? rec.content : undefined,
      stats:
        rec.stats && typeof rec.stats === 'object'
          ? (rec.stats as MessageStats)
          : undefined,
    };
  }

  if (type === 'agent_done') {
    const reason = mapDoneReason(rec.reason);
    const truncated = reason === 'aborted' || reason === 'step_limit';
    return {
      kind: 'done',
      reason,
      truncated,
      steps: asOptionalNumber(rec.steps),
      message: asOptionalString(rec.message),
    };
  }

  if (type === 'agent_error' || type === 'error') {
    const err = asOptionalString(rec.error) ?? asOptionalString(rec.message) ?? 'Stream error';
    return { kind: 'error', error: err, detail: asOptionalString(rec.detail) };
  }

  // v1 non-agent OpenAI SSE chunk format: {"choices": [{"delta": {"content": "..."}}]}
  if (Array.isArray(rec.choices) && rec.choices.length > 0) {
    const first = rec.choices[0] as Record<string, unknown> | undefined;
    const delta = first?.delta as Record<string, unknown> | undefined;
    const content = typeof delta?.content === 'string' ? delta.content : '';
    if (content) {
      return { kind: 'token', text: content };
    }
  }

  return null;
}

/**
 * Incremental SSE line-buffered parser safe across arbitrary chunk boundaries.
 */
export class SseLineParser {
  private buffer = '';

  feed(chunk: string): NormalizedStreamEvent[] {
    this.buffer += chunk;
    const out: NormalizedStreamEvent[] = [];
    let newlineIdx = this.buffer.indexOf('\n');
    while (newlineIdx !== -1) {
      const rawLine = this.buffer.slice(0, newlineIdx).replace(/\r$/, '');
      this.buffer = this.buffer.slice(newlineIdx + 1);
      const parsed = this.parseLine(rawLine);
      if (parsed) out.push(parsed);
      newlineIdx = this.buffer.indexOf('\n');
    }
    return out;
  }

  flush(): NormalizedStreamEvent[] {
    if (!this.buffer.trim()) {
      this.buffer = '';
      return [];
    }
    const line = this.buffer.replace(/\r$/, '');
    this.buffer = '';
    const parsed = this.parseLine(line);
    return parsed ? [parsed] : [];
  }

  private parseLine(line: string): NormalizedStreamEvent | null {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith(':')) return null;
    if (!trimmed.startsWith('data:')) return null;
    const payload = trimmed.slice(5).trim();
    if (!payload) return null;
    if (payload === '[DONE]') {
      return { kind: 'raw_done' };
    }
    try {
      const parsed = JSON.parse(payload);
      return normalizeSsePayload(parsed);
    } catch {
      return null;
    }
  }
}

import type {
  ChatRecord,
  ChatSummary,
  ModelsResponse,
  StatusResponse,
  StreamChatRequest,
  ToolDecision,
} from './types.ts';
import { normalizeSsePayload, SseLineParser, type NormalizedStreamEvent } from './sse.ts';

// Only the Android host inserts this meta element into its private copy of the page.
// A browser or an older host continues to use the original stream protocol.
const session = typeof document === 'undefined'
  ? undefined : document.querySelector<HTMLMetaElement>('meta[name="omdroid-runs-v1"]')?.content;
export const persistentRuns = Boolean(session);

export class ApiError extends Error {
  status: number;
  detail?: string;

  constructor(status: number, message: string, detail?: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.detail = detail;
  }
}

async function readJsonSafe(resp: Response): Promise<Record<string, unknown>> {
  try {
    const data = await resp.json();
    return data && typeof data === 'object' ? (data as Record<string, unknown>) : {};
  } catch {
    return {};
  }
}

async function requestJson<T>(url: string, init?: RequestInit): Promise<T> {
  const resp = await fetch(url, {
    ...init,
    redirect: 'error',
    headers: {
      ...(session ? { 'X-Omdroid-Session': session } : {}),
      ...(init?.body ? { 'content-type': 'application/json' } : {}),
      ...(init?.headers ?? {}),
    },
  });
  // A truncated 2xx body is a transport failure, including on the initial start.
  if (resp.ok) return await resp.json() as T;
  const data = await readJsonSafe(resp);
  const msg = typeof data.error === 'string' && data.error ? data.error : `HTTP ${resp.status}`;
  const detail = typeof data.detail === 'string' ? data.detail : undefined;
  throw new ApiError(resp.status, msg, detail);
}

export function fetchStatus(): Promise<StatusResponse> {
  return requestJson<StatusResponse>('/api/status');
}

export function fetchModels(): Promise<ModelsResponse> {
  return requestJson<ModelsResponse>('/api/models');
}

export async function listChats(): Promise<ChatSummary[]> {
  const res = await requestJson<{ chats?: ChatSummary[] }>('/api/chats');
  return Array.isArray(res.chats) ? res.chats : [];
}

export function getChat(chatId: string): Promise<ChatRecord> {
  return requestJson<ChatRecord>(`/api/chats/${encodeURIComponent(chatId)}`);
}

export function createChat(
  body: Partial<Pick<ChatRecord, 'title' | 'system' | 'temperature' | 'max_tokens' | 'seed' | 'model'>> = {},
): Promise<ChatRecord> {
  return requestJson<ChatRecord>('/api/chats', {
    method: 'POST',
    body: JSON.stringify(body),
  });
}

export function patchChat(
  chatId: string,
  patch: Partial<
    Pick<
      ChatRecord,
      'title' | 'system' | 'temperature' | 'max_tokens' | 'seed' | 'model' | 'auto_run'
    >
  >,
): Promise<ChatRecord> {
  return requestJson<ChatRecord>(`/api/chats/${encodeURIComponent(chatId)}`, {
    method: 'PATCH',
    body: JSON.stringify(patch),
  });
}

export function deleteChat(chatId: string): Promise<{ deleted: string }> {
  return requestJson<{ deleted: string }>(`/api/chats/${encodeURIComponent(chatId)}`, {
    method: 'DELETE',
  });
}

export function submitAgentDecision(
  id: string,
  decision: ToolDecision,
  runId?: string,
): Promise<{ id: string; decision: ToolDecision; chat_id?: string; status?: string }> {
  if (persistentRuns && !runId) throw new Error('This run is no longer active.');
  return requestJson(persistentRuns ? `/api/v1/runs/${runId}/decision` : '/api/agent/decision', {
    method: 'POST',
    body: JSON.stringify({ id, decision }),
  });
}

export async function stopAgentRun(opts: { run_id?: string; chat_id?: string }): Promise<void> {
  if (persistentRuns) {
    if (!opts.run_id) throw new Error('No active run.');
    await requestJson(`/api/v1/runs/${opts.run_id}/stop`, { method: 'POST', body: '{}' });
    return;
  }
  if (!opts.run_id && !opts.chat_id) return;
  try {
    await fetch('/api/agent/stop', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(opts),
    });
  } catch {
    // Best-effort process-group stop; aborting the stream also triggers disconnect handling.
  }
}

/**
 * Ask the guest to prefill the agent system prefix on startup.
 *
 * Agent mode is always on and starts with a long, byte-stable system prompt. Firing this on load
 * moves the prefill cost ahead of the user's first message. Best effort: never blocks the composer.
 */
export function warmAgentPrefix(): void {
  try {
    void requestJson('/api/agent/warm', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({}),
    }).catch(() => undefined);
  } catch {
    // no proxy, no warm-up
  }
}

export interface StreamTurnCallbacks {
  onReset?: () => void;
  onHeaders?: (info: { chatId?: string; runId?: string }) => void;
  onEvent: (event: NormalizedStreamEvent) => void;
}

interface RunPage {
  run_id: string;
  chat_id: string;
  cursor: number;
  state: string;
  reset: boolean;
  events: Array<{ seq: number }>;
}

// Retry a lost response with the original request ID or cursor. Decisions are
// deliberately outside this loop. A transport error never submits consent.
async function retryTransport<T>(signal: AbortSignal, send: () => Promise<T>): Promise<T> {
  for (let attempt = 0; ; attempt++) {
    if (signal.aborted) throw new DOMException('Detached', 'AbortError');
    try {
      return await send();
    } catch (err) {
      if (signal.aborted || err instanceof ApiError || attempt >= 4) throw err;
      await new Promise((resolve) => setTimeout(resolve, 250 * 2 ** attempt));
    }
  }
}

export async function followRun(
  payload: StreamChatRequest,
  signal: AbortSignal,
  callbacks: StreamTurnCallbacks,
  resumeId?: string,
): Promise<void> {
  if (!payload.chat_id) throw new Error('Select a conversation first.');
  let runId = resumeId;
  if (!runId) {
    const request_id = Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) =>
      b.toString(16).padStart(2, '0'),
    ).join('');
    const body = JSON.stringify({ ...payload, request_id });
    const started = await retryTransport(signal, () =>
      requestJson<{ run_id: string }>('/api/v1/runs', { method: 'POST', body, signal }),
    );
    runId = started.run_id;
  }
  if (signal.aborted) throw new DOMException('Detached', 'AbortError');
  callbacks.onHeaders?.({ chatId: payload.chat_id, runId });
  let cursor = -1;
  for (;;) {
    const url: string = `/api/v1/runs/${runId}?after=${cursor}`;
    const page: RunPage = await retryTransport<RunPage>(signal, () => requestJson<RunPage>(url, { signal }));
    if (signal.aborted) throw new DOMException('Detached', 'AbortError');
    if (page.run_id !== runId || page.chat_id !== payload.chat_id) {
      throw new Error('Unexpected agent response.');
    }
    if (page.reset) callbacks.onReset?.();
    for (const item of page.events) {
      if (!page.reset && item.seq <= cursor) continue;
      const event = normalizeSsePayload(item);
      if (event) callbacks.onEvent(event);
    }
    cursor = page.cursor;
    if (page.state !== 'active') return;
  }
}

export async function streamChatTurn(
  payload: StreamChatRequest,
  signal: AbortSignal,
  callbacks: StreamTurnCallbacks,
): Promise<void> {
  const resp = await fetch('/api/chat/stream', {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      accept: 'text/event-stream',
    },
    body: JSON.stringify(payload),
    signal,
  });

  if (!resp.ok) {
    const data = await readJsonSafe(resp);
    const msg =
      typeof data.error === 'string' && data.error
        ? data.error
        : `HTTP ${resp.status}`;
    const detail = typeof data.detail === 'string' ? data.detail : undefined;
    throw new ApiError(resp.status, msg, detail);
  }

  const headerChatId = resp.headers.get('x-chat-id') ?? undefined;
  const headerRunId = resp.headers.get('x-agent-run-id') ?? undefined;
  if (headerChatId || headerRunId) {
    callbacks.onHeaders?.({ chatId: headerChatId, runId: headerRunId });
  }

  if (!resp.body) {
    const text = await resp.text();
    const parser = new SseLineParser();
    for (const ev of [...parser.feed(text), ...parser.flush()]) {
      callbacks.onEvent(ev);
    }
    return;
  }

  const reader = resp.body.getReader();
  const decoder = new TextDecoder();
  const parser = new SseLineParser();

  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      const chunk = decoder.decode(value, { stream: true });
      for (const ev of parser.feed(chunk)) {
        callbacks.onEvent(ev);
      }
    }
    const tail = decoder.decode();
    if (tail) {
      for (const ev of parser.feed(tail)) {
        callbacks.onEvent(ev);
      }
    }
    for (const ev of parser.flush()) {
      callbacks.onEvent(ev);
    }
  } finally {
    try {
      reader.releaseLock();
    } catch {
      // Ignore already released reader.
    }
  }
}

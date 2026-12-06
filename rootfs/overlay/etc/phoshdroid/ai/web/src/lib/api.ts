import type {
  ChatRecord,
  ChatSummary,
  ModelsResponse,
  StatusResponse,
  StreamChatRequest,
  ToolDecision,
  UiPrefs,
} from './types.ts';
import { SseLineParser, type NormalizedStreamEvent } from './sse.ts';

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
    headers: {
      ...(init?.body ? { 'content-type': 'application/json' } : {}),
      ...(init?.headers ?? {}),
    },
  });
  const data = await readJsonSafe(resp);
  if (!resp.ok) {
    const msg =
      typeof data.error === 'string' && data.error
        ? data.error
        : `HTTP ${resp.status}`;
    const detail = typeof data.detail === 'string' ? data.detail : undefined;
    throw new ApiError(resp.status, msg, detail);
  }
  return data as T;
}

export function fetchStatus(): Promise<StatusResponse> {
  return requestJson<StatusResponse>('/api/status');
}

export function fetchModels(): Promise<ModelsResponse> {
  return requestJson<ModelsResponse>('/api/models');
}

export async function fetchPrefs(): Promise<UiPrefs> {
  try {
    return await requestJson<UiPrefs>('/api/prefs');
  } catch {
    return { agent_intro_seen: false };
  }
}

export async function updatePrefs(patch: Partial<UiPrefs>): Promise<UiPrefs> {
  try {
    return await requestJson<UiPrefs>('/api/prefs', {
      method: 'POST',
      body: JSON.stringify(patch),
    });
  } catch {
    return { agent_intro_seen: Boolean(patch.agent_intro_seen) };
  }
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
): Promise<{ id: string; decision: ToolDecision; chat_id?: string; status?: string }> {
  return requestJson('/api/agent/decision', {
    method: 'POST',
    body: JSON.stringify({ id, decision }),
  });
}

export async function stopAgentRun(opts: { run_id?: string; chat_id?: string }): Promise<void> {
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
 * Ask the guest to prefill the agent-mode system prefix.
 *
 * Agent mode starts with a long, byte-stable system prompt. Flipping the toggle on throws the
 * engine's cached prefix away, so the next agent turn would pay that whole prefill before its
 * first token (tens of seconds on this device). Firing this when the toggle flips moves the cost
 * into the time between enabling the mode and pressing send. Best effort: never blocks the composer.
 */
export function warmAgentPrefix(): void {
  try {
    void fetch('/api/agent/warm', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({}),
    }).catch(() => undefined);
  } catch {
    // no proxy, no warm-up
  }
}

export interface StreamTurnCallbacks {
  onHeaders?: (info: { chatId?: string; runId?: string }) => void;
  onEvent: (event: NormalizedStreamEvent) => void;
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

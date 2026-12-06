import React, { createContext, useContext, useEffect, useRef, useState } from 'react';
import {
  ActionBarPrimitive,
  AuiIf,
  ComposerPrimitive,
  MessagePrimitive,
  ThreadPrimitive,
  useAui,
  useAuiState,
  type DataMessagePartProps,
  type TextMessagePartProps,
  type ToolCallMessagePartProps,
} from '@assistant-ui/react';
import {
  AlertTriangle,
  Check,
  Copy,
  Pencil,
  RotateCw,
  Volume2,
  VolumeX,
} from 'lucide-react';
import type { ToolCardState, ToolDecision, UiMessage } from '../lib/types.ts';
import { formatMessageClock } from '../lib/ascii.ts';
import { liveStatsLineParts, statsLineParts, type StatsLineParts } from '../lib/timeline.ts';
import { normalizeToolApproval, normalizeToolStatus } from '../lib/toolState.ts';
import { markVoicePrompt, type VoiceUiState } from '../lib/voice.ts';
import { AsciiSpinner, AsciiWordmark, Rule, Sparkline } from './Ascii.tsx';
import { MarkdownRenderer } from './MarkdownRenderer.tsx';
import { NoticeNote } from './NoticeNote.tsx';
import { ToolCard } from './ToolCard.tsx';

export interface ThreadCallbacksContextValue {
  toolsById: ReadonlyMap<string, ToolCardState>;
  uiMessagesById: ReadonlyMap<string, UiMessage>;
  /** Recent finished turns' tok/s in timeline order, for the stats sparkline. */
  statsSeries: ReadonlyArray<{ id: string; tokPerSec: number }>;
  /** The row that just arrived: it gets one 300ms highlight sweep. */
  freshMessageId: string | null;
  onToolDecision: (toolId: string, decision: ToolDecision) => void;
  /** Regenerates the last answer — the Retry on a failed turn and the header's retry path. */
  onRetryLast: () => void;
}

export const ThreadCallbacksContext = createContext<ThreadCallbacksContextValue>({
  toolsById: new Map(),
  uiMessagesById: new Map(),
  statsSeries: [],
  freshMessageId: null,
  onToolDecision: () => {},
  onRetryLast: () => {},
});

/** The composer client behind ComposerPrimitive, for the voice transcript writes. */
type ComposerApi = {
  setText(text: string): void;
  send(): void;
  getState(): unknown;
};

function composerApi(aui: ReturnType<typeof useAui>): ComposerApi | null {
  try {
    return aui.thread.composer() as unknown as ComposerApi;
  } catch {
    return null;
  }
}

const MarkdownTextPart: React.FC<TextMessagePartProps> = ({ text }) => {
  return <MarkdownRenderer text={text} />;
};

/** A user turn prints its prompt glyph in front of the text, the way a shell echoes a command. */
const UserTextPart: React.FC<TextMessagePartProps> = ({ text }) => {
  return (
    <div className="msg-user-text">
      <span className="msg-user-prompt" aria-hidden="true">
        &gt;&nbsp;
      </span>
      <span>{text}</span>
    </div>
  );
};

const NoticeDataPart: React.FC<DataMessagePartProps> = ({ data }) => {
  const payload = data as { text?: string } | null | undefined;
  const text = typeof payload?.text === 'string' ? payload.text : '';
  return <NoticeNote text={text} />;
};

const ShellToolPart: React.FC<ToolCallMessagePartProps> = ({
  toolCallId,
  args,
  result,
}) => {
  const { toolsById, onToolDecision } = useContext(ThreadCallbacksContext);
  const liveCard = toolsById.get(toolCallId);

  const fallbackArgs = (args && typeof args === 'object' ? args : {}) as Record<string, unknown>;
  const fallbackResult = (result && typeof result === 'object' ? result : {}) as Record<
    string,
    unknown
  >;

  const card: ToolCardState = liveCard ?? {
    id: toolCallId,
    command: String(fallbackArgs.command ?? ''),
    cwd: typeof fallbackArgs.cwd === 'string' ? fallbackArgs.cwd : undefined,
    why:
      typeof fallbackArgs.why === 'string'
        ? fallbackArgs.why
        : typeof fallbackArgs.reason === 'string'
          ? fallbackArgs.reason
          : undefined,
    status: normalizeToolStatus(fallbackResult.status ?? 'pending'),
    exitCode: typeof fallbackResult.exitCode === 'number' ? fallbackResult.exitCode : null,
    output: typeof fallbackResult.output === 'string' ? fallbackResult.output : '',
    approval: normalizeToolApproval(fallbackResult.approval),
  };

  return <ToolCard card={card} onDecision={onToolDecision} />;
};

const EmptyAssistantPart: React.FC = () => {
  const msgId = useAuiState((s) => s.message.id);
  const { uiMessagesById } = useContext(ThreadCallbacksContext);
  const uiMsg = uiMessagesById.get(msgId);
  if (uiMsg?.isStreaming && (!uiMsg.parts || uiMsg.parts.length === 0)) {
    return (
      <div className="first-token-indicator" role="status" aria-live="polite">
        <AsciiSpinner />
        <span>Waiting for first token…</span>
      </div>
    );
  }
  return null;
};

function ttftLabel(ms: number): string {
  return ms >= 1000 ? `${(ms / 1000).toFixed(2)}s` : `${Math.round(ms)}ms`;
}

/** `tok/s ▁▂▃▅ 9.2 · ttft 1.55s · 10 tok` — every number comes from the turn's own stats. */
const StatsLine: React.FC<{ parts: StatsLineParts; series: number[] }> = ({ parts, series }) => {
  const bits: React.ReactNode[] = [];
  if (parts.tokPerSec !== null) {
    bits.push(
      <span key="tps">
        tok/s <Sparkline values={series} /> {parts.tokPerSec.toFixed(1)}
      </span>,
    );
  }
  if (parts.ttftMs !== null) {
    bits.push(<span key="ttft">ttft {ttftLabel(parts.ttftMs)}</span>);
  }
  if (parts.tokens !== null) {
    bits.push(<span key="tokens">{parts.tokens} tok</span>);
  }
  if (bits.length === 0) return null;
  return (
    <span className="meta-stats">
      {bits.map((bit, index) => (
        <React.Fragment key={index}>
          {index > 0 && (
            <span className="meta-sep" aria-hidden="true">
              {' '}
              ·{' '}
            </span>
          )}
          {bit}
        </React.Fragment>
      ))}
    </span>
  );
};

/** The live line while a turn is arriving: same numbers, same shape, plus the spinner. */
function liveStatsText(parts: StatsLineParts): string {
  const bits: string[] = [];
  if (parts.tokPerSec !== null) bits.push(`tok/s ${parts.tokPerSec.toFixed(1)}`);
  if (parts.ttftMs !== null) bits.push(`ttft ${ttftLabel(parts.ttftMs)}`);
  if (parts.tokens !== null) bits.push(`${parts.tokens} tok`);
  return bits.length > 0 ? bits.join(' · ') : 'Waiting for first token…';
}

const UserMessage: React.FC = () => {
  const msgId = useAuiState((s) => s.message.id);
  const { uiMessagesById, freshMessageId } = useContext(ThreadCallbacksContext);
  const stamp = formatMessageClock(uiMessagesById.get(msgId)?.createdAt);

  return (
    <MessagePrimitive.Root
      className={`msg-row msg-row--user${freshMessageId === msgId ? ' msg-row--fresh' : ''}`}
    >
      <div className="msg-bubble msg-bubble--user">
        <MessagePrimitive.Parts components={{ Text: UserTextPart }} />
      </div>
      <div className="msg-footer">
        {stamp && <span className="msg-time">[{stamp}]</span>}
        <ActionBarPrimitive.Root className="msg-actions msg-actions--user" hideWhenRunning>
          <ActionBarPrimitive.Copy className="action-btn" aria-label="Copy message" title="Copy">
            <AuiIf condition={(s) => s.message.isCopied}>
              <Check size={13} aria-hidden="true" />
            </AuiIf>
            <AuiIf condition={(s) => !s.message.isCopied}>
              <Copy size={13} aria-hidden="true" />
            </AuiIf>
          </ActionBarPrimitive.Copy>
          <ActionBarPrimitive.Edit className="action-btn" aria-label="Edit message" title="Edit and resend">
            <Pencil size={13} aria-hidden="true" />
          </ActionBarPrimitive.Edit>
        </ActionBarPrimitive.Root>
      </div>
    </MessagePrimitive.Root>
  );
};

const EditComposer: React.FC = () => {
  return (
    <MessagePrimitive.Root className="msg-row msg-row--user">
      <ComposerPrimitive.Root className="edit-composer">
        <ComposerPrimitive.Input
          className="edit-composer__input"
          aria-label="Edit your message"
          autoFocus
        />
        <div className="edit-composer__actions">
          <ComposerPrimitive.Cancel className="btn btn--outline btn--xs">
            Cancel
          </ComposerPrimitive.Cancel>
          <ComposerPrimitive.Send className="btn btn--primary btn--xs">
            Save &amp; Send
          </ComposerPrimitive.Send>
        </div>
      </ComposerPrimitive.Root>
    </MessagePrimitive.Root>
  );
};

const AssistantMessage: React.FC = () => {
  const msgId = useAuiState((s) => s.message.id);
  const isLast = useAuiState((s) => s.message.isLast);
  const { uiMessagesById, statsSeries, freshMessageId, onRetryLast } =
    useContext(ThreadCallbacksContext);
  const uiMsg = uiMessagesById.get(msgId);

  const isStreaming = Boolean(uiMsg?.isStreaming);
  const truncated = Boolean(uiMsg?.truncated);
  const parts = uiMsg?.parts ?? [];
  const hasAnyParts = parts.length > 0;
  const hasTool = parts.some((p) => p.kind === 'tool');
  const hasPendingTool = parts.some((p) => p.kind === 'tool' && p.tool.status === 'pending');
  const hasRunningTool = parts.some((p) => p.kind === 'tool' && p.tool.status === 'running');
  const liveLabel = isStreaming
    ? hasPendingTool
      ? 'Awaiting tool approval…'
      : hasRunningTool
        ? 'Running shell command…'
        : liveStatsText(liveStatsLineParts(uiMsg?.liveMetrics))
    : null;

  const stamp = formatMessageClock(uiMsg?.createdAt);

  // The sparkline runs over this turn and the recent ones before it; one glyph per measured turn.
  const seriesIndex = statsSeries.findIndex((entry) => entry.id === msgId);
  const series =
    seriesIndex >= 0
      ? statsSeries.slice(Math.max(0, seriesIndex - 7), seriesIndex + 1).map((entry) => entry.tokPerSec)
      : [];

  return (
    <MessagePrimitive.Root
      className={`msg-row msg-row--assistant${freshMessageId === msgId ? ' msg-row--fresh' : ''}`}
    >
      <div className="msg-block">
        <div className="msg-head">
          <span className="msg-head__corner" aria-hidden="true">
            ├─
          </span>
          <span className="msg-tag">[{hasTool ? 'agent' : 'model'}]</span>
          {stamp && <span className="msg-time">[{stamp}]</span>}
          <Rule className="msg-head__rule" />
          <span className="msg-head__tail" aria-hidden="true">
            ─
          </span>
        </div>

        <div className={`msg-frame${isStreaming ? ' msg-frame--streaming' : ''}`}>
          <pre className="msg-rail" aria-hidden="true">
            {'│\n'.repeat(240)}
          </pre>
          <div
            className={`msg-bubble msg-bubble--assistant${isStreaming ? ' msg-bubble--streaming' : ''}`}
          >
            <MessagePrimitive.Parts
              components={{
                Text: MarkdownTextPart,
                Empty: EmptyAssistantPart,
                data: {
                  by_name: {
                    notice: NoticeDataPart,
                  },
                  Fallback: NoticeDataPart,
                },
                tools: {
                  Override: ShellToolPart,
                },
              }}
            />
            {uiMsg?.errorText && (
              <div className="msg-error" role="alert">
                <AlertTriangle size={14} aria-hidden="true" />
                <span className="msg-error__text">{uiMsg.errorText}</span>
                {isLast && (
                  <button
                    type="button"
                    className="btn btn--outline btn--xs msg-error__retry"
                    onClick={onRetryLast}
                  >
                    <RotateCw size={12} aria-hidden="true" />
                    <span>Retry</span>
                  </button>
                )}
              </div>
            )}
          </div>
        </div>

        <div className="msg-footer">
          <div className="msg-meta">
            {isStreaming && hasAnyParts && liveLabel && (
              <span className="meta-live" role="status" aria-live="polite">
                <AsciiSpinner />
                <span>{liveLabel}</span>
              </span>
            )}
            {truncated && (
              <span className="badge-truncated" title="Generation stopped before completion">
                TRUNCATED
              </span>
            )}
            {!isStreaming && uiMsg?.stats && (
              <StatsLine parts={statsLineParts(uiMsg.stats)} series={series} />
            )}
          </div>

          <ActionBarPrimitive.Root className="msg-actions msg-actions--assistant" hideWhenRunning>
            <ActionBarPrimitive.Copy
              className="action-btn"
              aria-label="Copy reply"
              title="Copy"
            >
              <AuiIf condition={(s) => s.message.isCopied}>
                <Check size={13} aria-hidden="true" />
              </AuiIf>
              <AuiIf condition={(s) => !s.message.isCopied}>
                <Copy size={13} aria-hidden="true" />
              </AuiIf>
            </ActionBarPrimitive.Copy>
            {isLast && (
              <ActionBarPrimitive.Reload
                className="action-btn"
                aria-label="Regenerate reply"
                title="Regenerate"
              >
                <RotateCw size={13} aria-hidden="true" />
              </ActionBarPrimitive.Reload>
            )}
          </ActionBarPrimitive.Root>
        </div>
      </div>
    </MessagePrimitive.Root>
  );
};

/** True while the thread viewport is scrolled to (near) the bottom. */
function useAtBottom(): boolean {
  const [atBottom, setAtBottom] = useState(true);
  useEffect(() => {
    const el = document.querySelector('.thread-viewport');
    if (!el) return;
    const update = () => {
      const gap = el.scrollHeight - el.scrollTop - el.clientHeight;
      setAtBottom(gap < 48);
    };
    update();
    el.addEventListener('scroll', update, { passive: true });
    const observer =
      typeof MutationObserver === 'undefined'
        ? null
        : new MutationObserver(() => update());
    observer?.observe(el, { childList: true, subtree: true, characterData: true });
    return () => {
      el.removeEventListener('scroll', update);
      observer?.disconnect();
    };
  }, []);
  return atBottom;
}

interface VoiceToggleProps {
  prefs: { sendOnFinal: boolean; handsFree: boolean };
  disabled: boolean;
  onToggle: (key: 'sendOnFinal' | 'handsFree') => void;
}

/** The two voice preferences that need a control rather than a sentence in a dialog. */
const VoicePanel: React.FC<VoiceToggleProps & { panelRef: React.Ref<HTMLDivElement> }> = ({
  prefs,
  disabled,
  onToggle,
  panelRef,
}) => (
  <div className="voice-panel" role="group" aria-label="Voice options" ref={panelRef}>
    <button
      type="button"
      role="switch"
      aria-checked={prefs.sendOnFinal}
      className="voice-option"
      disabled={disabled}
      onClick={() => onToggle('sendOnFinal')}
    >
      <span className="voice-option__text">
        <span className="voice-option__label">Send on final</span>
        <span className="voice-option__sub">Send the moment you stop talking</span>
      </span>
      <span
        className={`voice-switch${prefs.sendOnFinal ? ' voice-switch--on' : ''}`}
        aria-hidden="true"
      />
    </button>
    <button
      type="button"
      role="switch"
      aria-checked={prefs.handsFree}
      className="voice-option"
      disabled={disabled}
      onClick={() => onToggle('handsFree')}
    >
      <span className="voice-option__text">
        <span className="voice-option__label">Hands-free</span>
        <span className="voice-option__sub">Listen again after each spoken reply</span>
      </span>
      <span
        className={`voice-switch${prefs.handsFree ? ' voice-switch--on' : ''}`}
        aria-hidden="true"
      />
    </button>
  </div>
);

interface ChatThreadProps {
  agentMode: boolean;
  isStreaming: boolean;
  engineOnline: boolean;
  bannerError: string | null;
  bootstrapping: boolean;
  hasInstalledModel: boolean | null;
  onDismissError: () => void;
  onRetryError: () => void;
  onToggleAgentMode: () => void;
  onStop: () => void;
  onNewChat: () => void;
  voiceAvailable: boolean;
  voice: VoiceUiState;
  voicePrefs: { sendOnFinal: boolean; handsFree: boolean };
  onToggleListening: () => void;
  onStopSpeaking: () => void;
  onToggleVoicePref: (key: 'sendOnFinal' | 'handsFree') => void;
  onDismissVoiceError: () => void;
}

export const ChatThread: React.FC<ChatThreadProps> = ({
  agentMode,
  isStreaming,
  engineOnline,
  bannerError,
  bootstrapping,
  hasInstalledModel,
  onDismissError,
  onRetryError,
  onToggleAgentMode,
  onStop,
  onNewChat,
  voiceAvailable,
  voice,
  voicePrefs,
  onToggleListening,
  onStopSpeaking,
  onToggleVoicePref,
  onDismissVoiceError,
}) => {
  const aui = useAui();
  const atBottom = useAtBottom();

  // The voice preferences open as a panel inside the composer box: a popover there would cover the
  // very transcript the user is checking.
  const [voiceMenuOpen, setVoiceMenuOpen] = useState(false);
  const voiceMenuRef = useRef<HTMLDivElement | null>(null);
  const voiceBtnRef = useRef<HTMLButtonElement | null>(null);

  useEffect(() => {
    if (!voiceMenuOpen) return;
    const onDown = (event: MouseEvent) => {
      const target = event.target as Node;
      if (voiceMenuRef.current?.contains(target) || voiceBtnRef.current?.contains(target)) return;
      setVoiceMenuOpen(false);
    };
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setVoiceMenuOpen(false);
    };
    document.addEventListener('mousedown', onDown);
    window.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('mousedown', onDown);
      window.removeEventListener('keydown', onKey);
    };
  }, [voiceMenuOpen]);

  useEffect(() => {
    if (isStreaming) setVoiceMenuOpen(false);
  }, [isStreaming]);

  // The transcript writes straight into the composer: base text (whatever was there when the mic
  // opened) plus the live partial, then the committed final on top of it.
  const voiceBaseRef = useRef('');
  const lastWrittenRef = useRef<string | null>(null);
  const listeningRef = useRef(false);
  const committedSeqRef = useRef(0);

  useEffect(() => {
    if (voice.listening && !listeningRef.current) {
      const api = composerApi(aui);
      const state = api?.getState() as { text?: string } | undefined;
      const existing = typeof state?.text === 'string' ? state.text.trim() : '';
      voiceBaseRef.current = existing ? `${existing} ` : '';
      lastWrittenRef.current = null;
    }
    listeningRef.current = voice.listening;
  }, [aui, voice.listening]);

  useEffect(() => {
    if (!voice.listening) return;
    const api = composerApi(aui);
    if (!api) return;
    const next = voiceBaseRef.current + voice.partial;
    if (next === lastWrittenRef.current) return;
    lastWrittenRef.current = next;
    api.setText(next);
  }, [aui, voice.listening, voice.partial]);

  const sendOnFinal = voicePrefs.sendOnFinal;
  useEffect(() => {
    const final = voice.final;
    if (!final || final.seq === committedSeqRef.current) return;
    committedSeqRef.current = final.seq;
    const api = composerApi(aui);
    const committed = `${voiceBaseRef.current}${final.text}`.trimStart();
    if (sendOnFinal) {
      voiceBaseRef.current = '';
      lastWrittenRef.current = null;
      markVoicePrompt();
      window.setTimeout(() => {
        composerApi(aui)?.send();
      }, 0);
      return;
    }
    voiceBaseRef.current = `${committed} `;
    lastWrittenRef.current = voiceBaseRef.current;
    api?.setText(voiceBaseRef.current);
  }, [aui, sendOnFinal, voice.final]);

  const voiceStrip = voice.error
    ? {
        kind: 'error' as const,
        icon: <AlertTriangle size={13} aria-hidden="true" />,
        text: voice.error,
      }
    : voice.listening
      ? { kind: 'listening' as const, icon: <span className="voice-dot" aria-hidden="true" />, text: 'Listening…' }
      : voice.speaking
        ? {
            kind: 'speaking' as const,
            icon: <Volume2 size={13} aria-hidden="true" />,
            text: voicePrefs.handsFree
              ? 'Reading the answer aloud · the mic reopens after it'
              : 'Reading the answer aloud',
          }
        : null;

  return (
    <ThreadPrimitive.Root className="thread-root">
      {bannerError && (
        <div className="error-banner" role="alert">
          <div className="error-banner__content">
            <AlertTriangle size={15} aria-hidden="true" />
            <span>{bannerError}</span>
          </div>
          <div className="error-banner__actions">
            <button type="button" className="btn btn--outline btn--xs" onClick={onRetryError}>
              Retry
            </button>
            <button type="button" className="btn btn--ghost btn--xs" onClick={onDismissError}>
              Dismiss
            </button>
          </div>
        </div>
      )}

      <ThreadPrimitive.Viewport className="thread-viewport">
        <div className="thread-column">
          <ThreadPrimitive.Empty>
            <div className="welcome-card">
              <AsciiWordmark />
              <h2>Console ready</h2>
              {hasInstalledModel === false ? (
                <p className="welcome-card__blocked">
                  No model is installed yet. Open the Omdroid Agent control panel, install a model
                  there, and this screen reconnects on its own. Nothing here leaves the phone.
                </p>
              ) : (
                <p>
                  Private, on-device chat running over loopback. Conversations stay on this phone
                  with no external network required.
                </p>
              )}
              {hasInstalledModel !== false && bootstrapping && (
                <p className="welcome-card__warming" role="status" aria-live="polite">
                  <AsciiSpinner />
                  <span>
                    Starting the local engine — the first reply can take half a minute on a cold
                    start.
                  </span>
                </p>
              )}
              {hasInstalledModel !== false && !engineOnline && !bootstrapping && (
                <p className="welcome-card__offline">
                  Local inference engine is not reachable yet — you can browse or edit saved chats
                  while it starts.
                </p>
              )}
              {hasInstalledModel !== false && (
                <div className="welcome-suggestions">
                  <ThreadPrimitive.Suggestion
                    className="suggestion-chip"
                    prompt="Give me a concise checklist for debugging Linux shell scripts."
                    send
                  >
                    Shell debugging checklist
                  </ThreadPrimitive.Suggestion>
                  <ThreadPrimitive.Suggestion
                    className="suggestion-chip"
                    prompt="Write a small Python function to parse ISO timestamps and format relative times."
                    send
                  >
                    Python timestamp helper
                  </ThreadPrimitive.Suggestion>
                  {agentMode && (
                    <ThreadPrimitive.Suggestion
                      className="suggestion-chip suggestion-chip--agent"
                      prompt="Check free disk space and Linux kernel version on this machine."
                      send
                    >
                      Check disk space &amp; kernel
                    </ThreadPrimitive.Suggestion>
                  )}
                </div>
              )}
              <div className="welcome-card__shortcuts">
                <span>
                  <kbd>Enter</kbd> sends · <kbd>Esc</kbd> stops a reply
                </span>
                <span>
                  <kbd>Ctrl K</kbd> searches chats · <kbd>Ctrl Shift O</kbd> starts a new one
                </span>
                <button type="button" className="welcome-card__new" onClick={onNewChat}>
                  [ start a new chat ]
                </button>
              </div>
            </div>
          </ThreadPrimitive.Empty>

          <ThreadPrimitive.Messages
            components={{
              UserMessage,
              EditComposer,
              AssistantMessage,
            }}
          />
        </div>
      </ThreadPrimitive.Viewport>

      <div className="scroll-bottom-wrap">
        <ThreadPrimitive.ScrollToBottom
          className="scroll-bottom-btn"
          aria-label="Scroll to bottom"
        >
          <span aria-hidden="true">▼</span>
          {isStreaming && !atBottom && <span className="scroll-bottom-dot" aria-hidden="true" />}
        </ThreadPrimitive.ScrollToBottom>
        {isStreaming && !atBottom && <span className="scroll-bottom-hint">NEW</span>}
      </div>

      <div className="composer-dock">
        <ComposerPrimitive.Root className="composer-box">
          {voiceStrip && (
            <div
              className={`voice-strip${voiceStrip.kind === 'error' ? ' voice-strip--error' : ''}${
                voiceStrip.kind === 'speaking' ? ' voice-strip--speaking' : ''
              }`}
              role="status"
              aria-live="polite"
            >
              {voiceStrip.icon}
              <span className="voice-strip__text">{voiceStrip.text}</span>
              {voiceStrip.kind === 'error' && (
                <button type="button" className="link-btn" onClick={onDismissVoiceError}>
                  Dismiss
                </button>
              )}
            </div>
          )}
          {voiceMenuOpen && voiceAvailable && (
            <VoicePanel
              prefs={voicePrefs}
              disabled={isStreaming}
              onToggle={onToggleVoicePref}
              panelRef={voiceMenuRef}
            />
          )}
          <div className="composer-line">
            <span className="composer-prompt" aria-hidden="true">
              &gt;
            </span>
            <ComposerPrimitive.Input
              className="composer-input"
              placeholder={
                voice.listening
                  ? 'Speak now…'
                  : agentMode
                    ? 'Ask the agent…'
                    : 'Message Omdroid Agent…'
              }
              rows={1}
              maxRows={6}
              submitMode="enter"
              unstable_insertNewlineOnTouchEnter
              aria-label="Message input"
            />
          </div>

          <div className="composer-bar">
            <button
              type="button"
              id="agent-mode-toggle"
              role="switch"
              aria-checked={agentMode}
              className={`agent-pill${agentMode ? ' agent-pill--on' : ''}`}
              onClick={onToggleAgentMode}
              disabled={isStreaming}
              title="Toggle shell tool execution mode"
            >
              <span aria-hidden="true">[AGENT:</span>
              <span className="agent-pill__state">{agentMode ? 'ON' : 'OFF'}</span>
              <span aria-hidden="true">]</span>
            </button>

            <div className="composer-bar__right">
              {voiceAvailable && (
                <>
                  {voice.speaking && (
                    <button
                      type="button"
                      className="icon-btn voice-btn voice-btn--speaking"
                      onClick={onStopSpeaking}
                      aria-label="Stop speaking"
                      title="Stop speaking"
                    >
                      <VolumeX size={16} aria-hidden="true" />
                    </button>
                  )}
                  <button
                    type="button"
                    className={`icon-btn voice-btn${voice.listening ? ' voice-btn--live' : ''}`}
                    onClick={onToggleListening}
                    disabled={isStreaming}
                    aria-pressed={voice.listening}
                    aria-label={voice.listening ? 'Stop voice input' : 'Start voice input'}
                    title={
                      voice.listening
                        ? 'Stop listening'
                        : voicePrefs.handsFree
                          ? 'Speak to Omdroid Agent · hands-free on'
                          : 'Speak to Omdroid Agent'
                    }
                  >
                    <span aria-hidden="true">{voice.listening ? '■' : '◉'}</span>
                  </button>
                  <button
                    type="button"
                    ref={voiceBtnRef}
                    className="icon-btn voice-menu-btn"
                    aria-expanded={voiceMenuOpen}
                    aria-label="Voice options"
                    title="Voice options"
                    onClick={() => setVoiceMenuOpen((prev) => !prev)}
                  >
                    <span aria-hidden="true">▴</span>
                  </button>
                </>
              )}

              <AuiIf condition={(s) => !s.thread.isRunning}>
                <ComposerPrimitive.Send
                  className="send-btn"
                  aria-label="Send message"
                >
                  <span aria-hidden="true">[SEND</span>
                  <span className="send-btn__key" aria-hidden="true">
                    ⏎
                  </span>
                  <span aria-hidden="true">]</span>
                </ComposerPrimitive.Send>
              </AuiIf>
              <AuiIf condition={(s) => s.thread.isRunning}>
                <button
                  type="button"
                  className="stop-btn"
                  aria-label="Stop generation"
                  onClick={onStop}
                >
                  <span aria-hidden="true">[STOP ■]</span>
                </button>
              </AuiIf>
            </div>
          </div>
        </ComposerPrimitive.Root>
      </div>
    </ThreadPrimitive.Root>
  );
};

import React, { createContext, useContext } from 'react';
import {
  ActionBarPrimitive,
  AuiIf,
  ComposerPrimitive,
  MessagePrimitive,
  ThreadPrimitive,
  useAuiState,
  type DataMessagePartProps,
  type TextMessagePartProps,
  type ToolCallMessagePartProps,
} from '@assistant-ui/react';
import {
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  Check,
  Copy,
  Pencil,
  RotateCw,
  Square,
  Terminal,
} from 'lucide-react';
import type { ToolCardState, ToolDecision, UiMessage } from '../lib/types.ts';
import { formatLiveMetricsBadge, formatStatsBadge } from '../lib/timeline.ts';
import { normalizeToolApproval, normalizeToolStatus } from '../lib/toolState.ts';
import { MarkdownRenderer } from './MarkdownRenderer.tsx';
import { NoticeNote } from './NoticeNote.tsx';
import { ToolCard } from './ToolCard.tsx';

export interface ThreadCallbacksContextValue {
  toolsById: ReadonlyMap<string, ToolCardState>;
  uiMessagesById: ReadonlyMap<string, UiMessage>;
  onToolDecision: (toolId: string, decision: ToolDecision) => void;
}

export const ThreadCallbacksContext = createContext<ThreadCallbacksContextValue>({
  toolsById: new Map(),
  uiMessagesById: new Map(),
  onToolDecision: () => {},
});

const MarkdownTextPart: React.FC<TextMessagePartProps> = ({ text }) => {
  return <MarkdownRenderer text={text} />;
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
        <span className="pulse-dot" aria-hidden="true" />
        <span>Waiting for first token…</span>
      </div>
    );
  }
  return null;
};

const UserMessage: React.FC = () => {
  return (
    <MessagePrimitive.Root className="msg-row msg-row--user">
      <div className="msg-bubble msg-bubble--user">
        <MessagePrimitive.Parts />
      </div>
      <ActionBarPrimitive.Root
        className="msg-actions msg-actions--user"
        hideWhenRunning
      >
        <ActionBarPrimitive.Copy className="action-btn" aria-label="Copy message" title="Copy">
          <AuiIf condition={(s) => s.message.isCopied}>
            <Check size={13} aria-hidden="true" />
          </AuiIf>
          <AuiIf condition={(s) => !s.message.isCopied}>
            <Copy size={13} aria-hidden="true" />
          </AuiIf>
        </ActionBarPrimitive.Copy>
        <ActionBarPrimitive.Edit className="action-btn" aria-label="Edit message" title="Edit">
          <Pencil size={13} aria-hidden="true" />
        </ActionBarPrimitive.Edit>
      </ActionBarPrimitive.Root>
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
  const { uiMessagesById } = useContext(ThreadCallbacksContext);
  const uiMsg = uiMessagesById.get(msgId);

  const isStreaming = Boolean(uiMsg?.isStreaming);
  const truncated = Boolean(uiMsg?.truncated);
  const statsLabel = !isStreaming ? formatStatsBadge(uiMsg?.stats) : null;
  const parts = uiMsg?.parts ?? [];
  const hasAnyParts = parts.length > 0;
  const hasPendingTool = parts.some((p) => p.kind === 'tool' && p.tool.status === 'pending');
  const hasRunningTool = parts.some((p) => p.kind === 'tool' && p.tool.status === 'running');
  const liveLabel = isStreaming
    ? hasPendingTool
      ? 'Awaiting tool approval…'
      : hasRunningTool
        ? 'Running shell command…'
        : formatLiveMetricsBadge(uiMsg?.liveMetrics)
    : null;

  return (
    <MessagePrimitive.Root className="msg-row msg-row--assistant">
      <div className={`msg-bubble msg-bubble--assistant${isStreaming ? ' msg-bubble--streaming' : ''}`}>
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
            <span>{uiMsg.errorText}</span>
          </div>
        )}
      </div>

      <div className="msg-footer">
        <div className="msg-meta">
          {isStreaming && hasAnyParts && liveLabel && (
            <span className="meta-live" role="status" aria-live="polite">
              <span className="pulse-dot" aria-hidden="true" />
              <span>{liveLabel}</span>
            </span>
          )}
          {truncated && (
            <span className="badge-truncated" title="Generation stopped before completion">
              Truncated
            </span>
          )}
          {!isStreaming && statsLabel && <span className="meta-stats">{statsLabel}</span>}
        </div>

        <ActionBarPrimitive.Root
          className="msg-actions msg-actions--assistant"
          hideWhenRunning
        >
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
    </MessagePrimitive.Root>
  );
};

interface ChatThreadProps {
  agentMode: boolean;
  isStreaming: boolean;
  engineOnline: boolean;
  bannerError: string | null;
  onDismissError: () => void;
  onToggleAgentMode: () => void;
}

export const ChatThread: React.FC<ChatThreadProps> = ({
  agentMode,
  isStreaming,
  engineOnline,
  bannerError,
  onDismissError,
  onToggleAgentMode,
}) => {
  return (
    <ThreadPrimitive.Root className="thread-root">
      {bannerError && (
        <div className="error-banner" role="alert">
          <div className="error-banner__content">
            <AlertTriangle size={15} aria-hidden="true" />
            <span>{bannerError}</span>
          </div>
          <button
            type="button"
            className="btn btn--ghost btn--xs"
            onClick={onDismissError}
          >
            Dismiss
          </button>
        </div>
      )}

      <ThreadPrimitive.Viewport className="thread-viewport">
        <div className="thread-column">
          <ThreadPrimitive.Empty>
            <div className="welcome-card">
              <div className="welcome-card__mark" aria-hidden="true">
                <svg width="36" height="36" viewBox="0 0 24 24" fill="none">
                  <defs>
                    <linearGradient
                      id="welcome-grad"
                      x1="0"
                      y1="0"
                      x2="24"
                      y2="24"
                      gradientUnits="userSpaceOnUse"
                    >
                      <stop offset="0%" stopColor="#4C5BF5" />
                      <stop offset="100%" stopColor="#E85D9E" />
                    </linearGradient>
                  </defs>
                  <rect width="24" height="24" rx="7" fill="url(#welcome-grad)" />
                  <path
                    d="M7 12.2L10.3 8.5L13.7 12.2L17 8.5M7 15.8H17"
                    stroke="#FFFFFF"
                    strokeWidth="2"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                  />
                </svg>
              </div>
              <h2>Omdroid Agent</h2>
              <p>
                Private, on-device chat running over loopback. Conversations stay on this phone
                with no external network required.
              </p>
              {!engineOnline && (
                <p className="welcome-card__offline">
                  Local inference engine is not reachable yet — you can browse or edit saved chats
                  while it starts.
                </p>
              )}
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
          <ArrowDown size={16} aria-hidden="true" />
        </ThreadPrimitive.ScrollToBottom>
      </div>

      <div className="composer-dock">
        <ComposerPrimitive.Root className="composer-box">
          <ComposerPrimitive.Input
            className="composer-input"
            placeholder={
              agentMode
                ? 'Ask Omdroid Agent (shell commands ask for approval)…'
                : 'Message Omdroid Agent…'
            }
            rows={1}
            maxRows={6}
            submitMode="enter"
            unstable_insertNewlineOnTouchEnter
            aria-label="Message input"
          />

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
              <Terminal size={14} aria-hidden="true" />
              <span>Agent</span>
              <span className="agent-pill__state">{agentMode ? 'ON' : 'OFF'}</span>
            </button>

            <div className="composer-bar__right">
              <AuiIf condition={(s) => !s.thread.isRunning}>
                <ComposerPrimitive.Send
                  className="send-btn"
                  aria-label="Send message"
                >
                  <ArrowUp size={17} aria-hidden="true" />
                  <span>Send</span>
                </ComposerPrimitive.Send>
              </AuiIf>
              <AuiIf condition={(s) => s.thread.isRunning}>
                <ComposerPrimitive.Cancel
                  className="stop-btn"
                  aria-label="Stop generation"
                >
                  <Square size={14} aria-hidden="true" />
                  <span>Stop</span>
                </ComposerPrimitive.Cancel>
              </AuiIf>
            </div>
          </div>
        </ComposerPrimitive.Root>
      </div>
    </ThreadPrimitive.Root>
  );
};

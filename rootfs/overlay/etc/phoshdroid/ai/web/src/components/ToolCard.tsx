import React, { useEffect, useState } from 'react';
import {
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Clock,
  Copy,
  Loader2,
  ShieldAlert,
  Square,
  Terminal,
  XCircle,
  Zap,
} from 'lucide-react';
import type { ToolCardState, ToolDecision } from '../lib/types.ts';
import {
  formatApprovalLabel,
  formatOutputSummary,
  formatToolStatusLabel,
} from '../lib/toolState.ts';
import { copyToClipboard } from '../lib/export.ts';

interface ToolCardProps {
  card: ToolCardState;
  onDecision: (toolId: string, decision: ToolDecision) => void;
}

function renderStatusIcon(status: ToolCardState['status']) {
  switch (status) {
    case 'pending':
      return <Clock size={12} aria-hidden="true" />;
    case 'running':
      return <Loader2 size={12} className="spin" aria-hidden="true" />;
    case 'ok':
      return <CheckCircle2 size={12} aria-hidden="true" />;
    case 'error':
      return <XCircle size={12} aria-hidden="true" />;
    case 'denied':
      return <ShieldAlert size={12} aria-hidden="true" />;
    case 'stopped':
      return <Square size={11} aria-hidden="true" />;
  }
}

export const ToolCard: React.FC<ToolCardProps> = ({ card, onDecision }) => {
  const lineCount = card.output ? card.output.split('\n').length : 0;
  const isRoot = card.root === true;
  const [expanded, setExpanded] = useState<boolean>(
    () => Boolean(card.output) && (card.status === 'error' || card.status === 'denied' || lineCount <= 6),
  );
  const [copiedCmd, setCopiedCmd] = useState(false);

  useEffect(() => {
    if (card.output && (card.status === 'error' || card.status === 'denied')) {
      setExpanded(true);
    }
  }, [card.output, card.status]);

  const statusLabel = formatToolStatusLabel(card);
  const approvalLabel = formatApprovalLabel(card.approval);
  const hasOutputSection =
    card.status === 'ok' ||
    card.status === 'error' ||
    card.status === 'denied' ||
    card.status === 'stopped' ||
    Boolean(card.output);

  const handleCopyCommand = async () => {
    const ok = await copyToClipboard(card.command);
    if (ok) {
      setCopiedCmd(true);
      window.setTimeout(() => setCopiedCmd(false), 1500);
    }
  };

  return (
    <section
      className={`tool-card tool-card--${card.status}${isRoot ? ' tool-card--root' : ''}`}
      data-tool-id={card.id}
      data-tool-status={card.status}
      data-tool-root={isRoot ? 'true' : undefined}
      aria-label={`Shell tool${isRoot ? ' (root)' : ''}: ${statusLabel}`}
    >
      <div className="tool-card__head">
        <div className="tool-card__title">
          <Terminal size={14} className="tool-card__icon" aria-hidden="true" />
          <span className="tool-card__name">Shell</span>
          {isRoot && (
            <span className="tool-chip tool-chip--root" title="Runs as fake root through the guest sudo helper">
              <ShieldAlert size={10} aria-hidden="true" />
              <span>root</span>
            </span>
          )}
          {card.cwd && (
            <span className="tool-card__cwd" title={card.cwd}>
              {card.cwd}
            </span>
          )}
        </div>
        <div className="tool-card__chips">
          {approvalLabel && card.status !== 'pending' && (
            <span
              className={`tool-chip tool-chip--approval${card.approval === 'auto' ? ' tool-chip--auto' : ''}`}
            >
              {card.approval === 'auto' && <Zap size={10} aria-hidden="true" />}
              {approvalLabel}
            </span>
          )}
          <span className={`tool-chip tool-chip--${card.status}`}>
            {renderStatusIcon(card.status)}
            <span>{statusLabel}</span>
          </span>
        </div>
      </div>

      {card.why && (
        <div className="tool-card__why">
          <span className="tool-card__why-label">Why:</span> {card.why}
        </div>
      )}

      <div className="tool-card__cmd-wrap">
        <pre className="tool-card__cmd">
          <code>{card.command}</code>
        </pre>
        <button
          type="button"
          className="tool-card__copy"
          onClick={handleCopyCommand}
          aria-label="Copy command"
          title="Copy command"
        >
          {copiedCmd ? <Check size={13} aria-hidden="true" /> : <Copy size={13} aria-hidden="true" />}
        </button>
      </div>

      {isRoot && (
        <div className="tool-card__root-banner" role="note">
          <ShieldAlert size={13} aria-hidden="true" />
          <span className="tool-card__root-banner-text">
            {card.status === 'pending' ? 'Wants to run as root' : 'Root command'}
          </span>
          <span className="tool-card__root-via">via the guest sudo helper</span>
        </div>
      )}

      {card.protocolViolation && (
        <div className="tool-card__note" role="note">
          Protocol note: {card.protocolViolation.replace(/_/g, ' ')}
        </div>
      )}

      {card.status === 'pending' && (
        <div className="tool-card__actions">
          <button
            type="button"
            className="btn btn--primary"
            disabled={card.deciding || card.decisionExpired}
            onClick={() => onDecision(card.id, 'approve')}
          >
            Approve
          </button>
          <button
            type="button"
            className="btn btn--danger-outline"
            disabled={card.deciding || card.decisionExpired}
            onClick={() => onDecision(card.id, 'deny')}
          >
            Deny
          </button>
          {isRoot ? (
            <span className="tool-card__root-why">Root commands always ask; auto-run is not available.</span>
          ) : (
            <button
              type="button"
              className="btn btn--accent-outline"
              disabled={card.deciding || card.decisionExpired}
              onClick={() => onDecision(card.id, 'auto')}
            >
              <Zap size={13} aria-hidden="true" />
              <span>Auto-run this chat</span>
            </button>
          )}
          {card.deciding && <span className="tool-card__deciding">Sending decision…</span>}
        </div>
      )}

      {card.decisionError && (
        <div className="tool-card__err" role="alert">
          {card.decisionError}
        </div>
      )}

      {hasOutputSection && (
        <div className="tool-card__output-section">
          <button
            type="button"
            className="tool-card__output-toggle"
            aria-expanded={expanded}
            onClick={() => setExpanded((prev) => !prev)}
          >
            {expanded ? (
              <ChevronDown size={14} aria-hidden="true" />
            ) : (
              <ChevronRight size={14} aria-hidden="true" />
            )}
            <span>Output</span>
            <span className="tool-card__output-summary">{formatOutputSummary(card.output)}</span>
          </button>
          {expanded && (
            <pre className="tool-card__output-pre">
              <code>{card.output || '(no output)'}</code>
            </pre>
          )}
        </div>
      )}
    </section>
  );
};

import React, { useEffect, useState } from 'react';
import { Zap } from 'lucide-react';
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
      <div className="tool-card__line">
        <span className="tool-card__cmd">{card.command}</span>
        <span className="tool-card__meta">
          {isRoot && <span>root</span>}
          {approvalLabel && card.status !== 'pending' && <span>{approvalLabel}</span>}
          <span className="tool-card__meta-status">{statusLabel}</span>
          <button
            type="button"
            className="tool-card__copy"
            onClick={handleCopyCommand}
            aria-label="Copy command"
            title="Copy command"
          >
            {copiedCmd ? 'copied' : 'copy'}
          </button>
        </span>
      </div>

      {card.cwd && (
        <div className="tool-card__cwd-line" title={card.cwd}>
          {card.cwd}
        </div>
      )}

      {card.why && (
        <div className="tool-card__why">
          <span className="tool-card__why-label">why:</span> {card.why}
        </div>
      )}

      {isRoot && (
        <div className="tool-card__root-banner" role="note">
          <span>{card.status === 'pending' ? 'wants to run as root' : 'root command'}</span>
          <span className="tool-card__root-via">via the guest sudo helper</span>
        </div>
      )}

      {card.protocolViolation && (
        <div className="tool-card__note" role="note">
          protocol note: {card.protocolViolation.replace(/_/g, ' ')}
        </div>
      )}

      {card.status === 'pending' && card.expiresAt && (
        <div className="tool-card__note">
          Approval expires at <time dateTime={new Date(card.expiresAt).toISOString()}>
            {new Date(card.expiresAt).toLocaleTimeString()}
          </time>
        </div>
      )}

      {card.status === 'pending' && (
        <div className="tool-card__actions">
          <button
            type="button"
            className="btn btn--primary btn--xs"
            disabled={card.deciding || card.decisionExpired}
            onClick={() => onDecision(card.id, 'approve')}
          >
            Approve
          </button>
          <button
            type="button"
            className="btn btn--danger btn--xs"
            disabled={card.deciding || card.decisionExpired}
            onClick={() => onDecision(card.id, 'deny')}
          >
            Deny
          </button>
          {isRoot ? (
            <span className="tool-card__root-why">
              root commands always ask; auto-run is not available.
            </span>
          ) : (
            <button
              type="button"
              className="btn btn--ghost btn--xs"
              disabled={card.deciding || card.decisionExpired}
              onClick={() => onDecision(card.id, 'auto')}
            >
              <Zap size={12} aria-hidden="true" />
              <span>auto-run this chat</span>
            </button>
          )}
          {card.deciding && <span className="tool-card__deciding">sending decision…</span>}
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
            <span className="tool-card__output-glyph" aria-hidden="true">
              {expanded ? '▾' : '▸'}
            </span>
            <span>output</span>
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

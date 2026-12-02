import React, { useEffect } from 'react';
import { ShieldCheck, Terminal, X } from 'lucide-react';

interface AgentIntroDialogProps {
  open: boolean;
  onCancel: () => void;
  onConfirm: () => void;
}

export const AgentIntroDialog: React.FC<AgentIntroDialogProps> = ({
  open,
  onCancel,
  onConfirm,
}) => {
  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onCancel();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, onCancel]);

  if (!open) return null;

  return (
    <div
      className="dialog-backdrop"
      role="presentation"
      onClick={(e) => {
        if (e.target === e.currentTarget) onCancel();
      }}
    >
      <div
        className="dialog-sheet dialog-sheet--compact"
        role="dialog"
        aria-modal="true"
        aria-labelledby="agent-intro-title"
      >
        <div className="dialog-head">
          <div className="dialog-head__title">
            <Terminal size={18} className="accent-icon" aria-hidden="true" />
            <h2 id="agent-intro-title">Enable Agent Mode?</h2>
          </div>
          <button
            type="button"
            className="icon-btn"
            onClick={onCancel}
            aria-label="Close"
          >
            <X size={18} aria-hidden="true" />
          </button>
        </div>

        <div className="dialog-body">
          <p className="intro-lead">
            Agent Mode lets the local model propose shell commands inside the unprivileged{' '}
            <code>omarchy</code> Linux environment on this device.
          </p>
          <ul className="intro-list">
            <li>
              <ShieldCheck size={15} aria-hidden="true" />
              <span>
                <strong>Ask before running:</strong> Every command pauses for your approval
                (Approve, Deny, or opt into Auto-run for that single chat).
              </span>
            </li>
            <li>
              <ShieldCheck size={15} aria-hidden="true" />
              <span>
                <strong>Built-in safety caps:</strong> Up to 6 steps per turn, 60 s per command,
                8 KB output cap, and <code>sudo</code> / <code>/etc/phoshdroid</code> blocked.
              </span>
            </li>
            <li>
              <ShieldCheck size={15} aria-hidden="true" />
              <span>
                <strong>Stop anytime:</strong> Tapping Stop halts generation and terminates any
                running command process group.
              </span>
            </li>
          </ul>
          <div className="dialog-foot dialog-foot--end">
            <button type="button" className="btn btn--outline" onClick={onCancel}>
              Cancel
            </button>
            <button type="button" className="btn btn--primary" onClick={onConfirm}>
              Enable Agent Mode
            </button>
          </div>
        </div>
      </div>
    </div>
  );
};

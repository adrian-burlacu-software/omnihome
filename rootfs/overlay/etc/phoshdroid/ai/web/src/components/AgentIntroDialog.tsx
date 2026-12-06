import React, { useEffect } from 'react';
import { ShieldCheck } from 'lucide-react';
import { DialogFrame } from './Ascii.tsx';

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
    <DialogFrame
      title="AGENT MODE"
      titleId="agent-intro-title"
      closeLabel="Close"
      onClose={onCancel}
      compact
    >
      <div className="dialog-body">
        <p className="intro-lead">
          Agent mode lets the local model propose shell commands inside the unprivileged{' '}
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
            Enable agent mode
          </button>
        </div>
      </div>
    </DialogFrame>
  );
};

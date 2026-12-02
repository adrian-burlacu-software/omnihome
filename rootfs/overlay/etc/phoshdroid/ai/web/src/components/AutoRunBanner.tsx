import React from 'react';
import { Zap } from 'lucide-react';

interface AutoRunBannerProps {
  visible: boolean;
  busy: boolean;
  onDisable: () => void;
}

export const AutoRunBanner: React.FC<AutoRunBannerProps> = ({
  visible,
  busy,
  onDisable,
}) => {
  if (!visible) return null;

  return (
    <div className="autorun-banner" role="status">
      <div className="autorun-banner__text">
        <Zap size={15} aria-hidden="true" />
        <span>
          <strong>Auto-run enabled</strong> for this chat — shell commands execute without asking.
        </span>
      </div>
      <button
        type="button"
        className="btn btn--danger-outline btn--xs"
        disabled={busy}
        onClick={onDisable}
      >
        {busy ? 'Turning off…' : 'Turn off auto-run'}
      </button>
    </div>
  );
};

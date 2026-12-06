import React from 'react';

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
        <span>auto-run on</span>
        <span>shell commands execute without asking.</span>
      </div>
      <button
        type="button"
        className="btn btn--ghost btn--xs"
        disabled={busy}
        onClick={onDisable}
      >
        {busy ? 'turning off…' : 'turn off'}
      </button>
    </div>
  );
};

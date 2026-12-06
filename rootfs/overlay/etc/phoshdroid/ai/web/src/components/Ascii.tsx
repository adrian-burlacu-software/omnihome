import React, { useEffect, useState } from 'react';
import { ASCII_RAMP, BLOCK_RAMP, sparklineGlyphs } from '../lib/ascii.ts';

/**
 * A horizontal rule drawn from repeated box-drawing glyphs: real text, clipped to the width its
 * flex row gives it, so it fills any layout without measuring anything.
 */
export const Rule: React.FC<{ glyph?: string; className?: string }> = ({ glyph = '─', className }) => (
  <span className={className ? `rule ${className}` : 'rule'} aria-hidden="true">
    {glyph.repeat(220)}
  </span>
);

const SPIN_FRAMES = ['|', '/', '-', '\\'];

/** The terminal spinner, `[|] [/] [-] [\]`, for anything that is still arriving. */
export const AsciiSpinner: React.FC<{ className?: string }> = ({ className }) => {
  const [frame, setFrame] = useState(0);
  useEffect(() => {
    const timer = window.setInterval(() => {
      setFrame((n) => (n + 1) % SPIN_FRAMES.length);
    }, 130);
    return () => window.clearInterval(timer);
  }, []);
  return (
    <span className={className ? `ascii-spinner ${className}` : 'ascii-spinner'} aria-hidden="true">
      [{SPIN_FRAMES[frame]}]
    </span>
  );
};

// One probe for the session: a monospace font gives a block glyph the same advance as a letter.
// If the platform resolves it elsewhere, the sparkline falls back to pure ASCII rather than tofu.
let blockGlyphsRender: boolean | null = null;
function supportsBlockGlyphs(): boolean {
  if (blockGlyphsRender !== null) return blockGlyphsRender;
  try {
    const ctx = document.createElement('canvas').getContext('2d');
    if (!ctx) {
      blockGlyphsRender = false;
      return blockGlyphsRender;
    }
    ctx.font = '16px monospace';
    const block = ctx.measureText('█').width;
    const letter = ctx.measureText('i').width;
    blockGlyphsRender = block > 0 && Math.abs(block - letter) < 0.75;
  } catch {
    blockGlyphsRender = false;
  }
  return blockGlyphsRender;
}

/** Recent turns' tok/s as one glyph per turn, scaled to their own range. */
export const Sparkline: React.FC<{ values: number[]; className?: string }> = ({ values, className }) => {
  if (values.length < 2) return null;
  const glyphs = sparklineGlyphs(values, supportsBlockGlyphs() ? BLOCK_RAMP : ASCII_RAMP);
  if (!glyphs) return null;
  return (
    <span className={className ? `sparkline ${className}` : 'sparkline'} aria-hidden="true">
      {glyphs}
    </span>
  );
};

/** The empty state's wordmark: block letters, drawn as text at the size the frame shows. */
const WORDMARK = [
  '████ █   █ ███  ████ ████ █ ███ ',
  '█  █ ██ ██ █  █ █  █ █  █ █ █  █',
  '█  █ █ █ █ █  █ ████ █  █ █ █  █',
  '█  █ █   █ █  █ █ █  █  █ █ █  █',
  '████ █   █ ███  █  █ ████ █ ███ ',
].join('\n');

export const AsciiWordmark: React.FC = () => (
  <pre className="ascii-wordmark" aria-hidden="true">
    {WORDMARK}
  </pre>
);

interface DialogFrameProps {
  title: string;
  titleId: string;
  closeLabel: string;
  onClose: () => void;
  compact?: boolean;
  children: React.ReactNode;
}

/**
 * A dialog drawn as a box: `┌─ TITLE ─...─ [x] ┐` over the sheet and `└─...─┘` under it, with the
 * sheet's own left and right rules completing the frame. The backdrop owns click-to-close.
 */
export const DialogFrame: React.FC<DialogFrameProps> = ({
  title,
  titleId,
  closeLabel,
  onClose,
  compact,
  children,
}) => (
  <div
    className="dialog-backdrop"
    role="presentation"
    onClick={(event) => {
      if (event.target === event.currentTarget) onClose();
    }}
  >
    <div className={compact ? 'dialog-frame dialog-frame--compact' : 'dialog-frame'}>
      <div className="dialog-bar">
        <span className="frame-glyph" aria-hidden="true">
          ┌─
        </span>
        <h2 id={titleId} className="dialog-bar__title">
          {title}
        </h2>
        <Rule />
        <button
          type="button"
          className="icon-btn icon-btn--bare"
          onClick={onClose}
          aria-label={closeLabel}
        >
          <span aria-hidden="true">×</span>
        </button>
        <span className="frame-glyph" aria-hidden="true">
          ┐
        </span>
      </div>
      <div className="dialog-sheet" role="dialog" aria-modal="true" aria-labelledby={titleId}>
        {children}
      </div>
      <div className="dialog-bar dialog-bar--bottom" aria-hidden="true">
        <span className="frame-glyph">└</span>
        <Rule />
        <span className="frame-glyph">┘</span>
      </div>
    </div>
  </div>
);

import React from 'react';
import {
  ASCII_RAMP,
  BLOCK_RAMP,
  HALFTONE_FPS,
  HALFTONE_LIGHT,
  HALFTONE_STEP,
  halftoneFigure,
  sparklineGlyphs,
} from '../lib/ascii.ts';
import { sphereMotionAllowed } from '../lib/motion.ts';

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

/**
 * The empty state's figure: a slowly turning character sphere. One fixed character grid, one lit
 * dot product per cell, one `textContent` write per drawn frame — 8 fps, no rAF loop, no canvas,
 * no layout. The phase is an integer frame counter times a fixed step, so the same frame always
 * prints the same figure. Reduced motion, or a hidden page, freezes it at rest.
 */
export const HalftoneFigure: React.FC = () => {
  const [frame, setFrame] = React.useState(0);
  const [reduced, setReduced] = React.useState(false);
  const [hidden, setHidden] = React.useState(false);

  React.useEffect(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return;
    const query = window.matchMedia('(prefers-reduced-motion: reduce)');
    const update = () => setReduced(query.matches);
    update();
    query.addEventListener?.('change', update);
    return () => query.removeEventListener?.('change', update);
  }, []);

  React.useEffect(() => {
    const update = () => setHidden(document.hidden);
    update();
    document.addEventListener('visibilitychange', update);
    return () => document.removeEventListener('visibilitychange', update);
  }, []);

  // Reduced motion renders the rest frame, not whatever phase the page happened to be on, so a
  // screenshot of the empty state is the same figure every run.
  React.useEffect(() => {
    if (reduced) setFrame(0);
  }, [reduced]);

  React.useEffect(() => {
    if (!sphereMotionAllowed(reduced, hidden)) return;
    const timer = window.setInterval(() => setFrame((n) => n + 1), 1000 / HALFTONE_FPS);
    return () => window.clearInterval(timer);
  }, [reduced, hidden]);

  const text = React.useMemo(
    () => halftoneFigure(30, 50, 0.14, HALFTONE_LIGHT, frame * HALFTONE_STEP),
    [frame],
  );

  return (
    <pre className="halftone" aria-hidden="true">
      {text}
    </pre>
  );
};

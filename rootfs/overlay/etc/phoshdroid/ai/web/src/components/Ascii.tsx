import React from 'react';
import {
  ASCII_RAMP,
  BLOCK_RAMP,
  HALFTONE_FPS,
  HALFTONE_LIGHT,
  HALFTONE_STEP,
  WORKING_FPS,
  halftoneFigure,
  sparklineGlyphs,
  workingFigure,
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

  // A phone cannot hold the full 30×50 plate without pushing the starters off screen, so the grid
  // steps down with the viewport: 20×34 on a short phone, 15×28 on a very short one. The glyph size
  // stays the same, so the sphere stays legible instead of being switched off.
  const [grid, setGrid] = React.useState<'full' | 'compact' | 'tiny'>('full');

  React.useEffect(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return;
    const short = window.matchMedia('(max-height: 720px) and (max-width: 819px)');
    const shorter = window.matchMedia('(max-height: 660px) and (max-width: 819px)');
    const update = () => setGrid(shorter.matches ? 'tiny' : short.matches ? 'compact' : 'full');
    update();
    short.addEventListener?.('change', update);
    shorter.addEventListener?.('change', update);
    return () => {
      short.removeEventListener?.('change', update);
      shorter.removeEventListener?.('change', update);
    };
  }, []);

  const rows = grid === 'tiny' ? 15 : grid === 'compact' ? 20 : 34;
  const cols = grid === 'tiny' ? 28 : grid === 'compact' ? 34 : 50;

  const text = React.useMemo(
    () => halftoneFigure(rows, cols, 0.14, HALFTONE_LIGHT, frame * HALFTONE_STEP),
    [frame, rows, cols],
  );

  return (
    <pre className="halftone" aria-hidden="true">
      {text}
    </pre>
  );
};

/**
 * Miniature 3×13 ASCII working ribbon shown while the agent is working before final answer text
 * starts. Same motion budget as HalftoneFigure: 8 fps, direct textContent writes only (no layout,
 * no rAF, no WebGL/filters), pauses when document.hidden, and freezes byte-identically on frame 0
 * under prefers-reduced-motion: reduce.
 */
export const WorkingFigure: React.FC = () => {
  const preRef = React.useRef<HTMLPreElement | null>(null);
  const frameRef = React.useRef(0);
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

  React.useEffect(() => {
    if (reduced) {
      frameRef.current = 0;
      if (preRef.current) {
        preRef.current.textContent = workingFigure(0);
      }
    }
  }, [reduced]);

  React.useEffect(() => {
    if (!sphereMotionAllowed(reduced, hidden)) return;
    const timer = window.setInterval(() => {
      frameRef.current += 1;
      if (preRef.current) {
        preRef.current.textContent = workingFigure(frameRef.current);
      }
    }, 1000 / WORKING_FPS);
    return () => window.clearInterval(timer);
  }, [reduced, hidden]);

  return (
    <pre ref={preRef} className="work-mask__art" aria-hidden="true">
      {workingFigure(0)}
    </pre>
  );
};

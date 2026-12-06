import React from 'react';
import { ASCII_RAMP, BLOCK_RAMP, halftoneFigure, sparklineGlyphs } from '../lib/ascii.ts';

// Drawn once from a fixed shape: the figure is deterministic, never re-randomised at render.
const HALFTONE = halftoneFigure(30, 50);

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

/** The empty state's figure: a printed halftone sphere, generated once from a fixed shape. */
export const HalftoneFigure: React.FC = () => (
  <pre className="halftone" aria-hidden="true">
    {HALFTONE}
  </pre>
);

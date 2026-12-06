/**
 * Pure helpers behind the editorial skin: the block-element sparkline, the deterministic ASCII
 * halftone figure, the chat-row index and the clock stamps.
 *
 * No React, no DOM: verify/drive.mjs imports this module directly under Node's type stripping.
 */

/** Block-element ramp: eight heights, the default because the bundled mono carries all of them. */
export const BLOCK_RAMP = ['\u2581', '\u2582', '\u2583', '\u2584', '\u2585', '\u2586', '\u2587', '\u2588'];

/** Pure-ASCII fallback ramp, used when the platform cannot resolve a block glyph. */
export const ASCII_RAMP = ['_', '-', '=', '+', '*', '#', '@', '%'];

/** The character-density ramp a halftone figure prints with. */
export const HALFTONE_RAMP = ' .:-=+*#%@';

/**
 * One glyph per measurement, scaled to the series' own range so a small or flat run still reads.
 * Values that are not finite and positive are dropped: a sparkline never invents a bar.
 */
export function sparklineGlyphs(values: number[], ramp: readonly string[] = BLOCK_RAMP): string {
  const clean = values.filter((value) => Number.isFinite(value) && value > 0);
  if (clean.length === 0 || ramp.length < 2) return '';
  const lo = Math.min(...clean);
  const hi = Math.max(...clean);
  const last = ramp.length - 1;
  return clean
    .map((value) => {
      if (hi === lo) return ramp[Math.floor(last / 2)];
      const index = Math.round(((value - lo) / (hi - lo)) * last);
      return ramp[Math.max(0, Math.min(last, index))];
    })
    .join('');
}

/**
 * A printed halftone sphere: a fixed lit shape sampled onto a character-density ramp. Pure and
 * deterministic — the same call always prints the same figure, so a screenshot is comparable
 * between runs. Cells are 0.6:1, so `cols = rows * 1.67` gives a circle rather than an ellipse.
 */
export function halftoneFigure(
  rows = 30,
  cols = 50,
  ambient = 0.14,
  light: readonly [number, number, number] = [-0.42, -0.5, 0.76],
): string {
  const [rawX, rawY, rawZ] = light;
  const len = Math.hypot(rawX, rawY, rawZ) || 1;
  const lx = rawX / len;
  const ly = rawY / len;
  const lz = rawZ / len;
  const out: string[] = [];
  for (let j = 0; j < rows; j += 1) {
    let line = '';
    for (let i = 0; i < cols; i += 1) {
      const x = (i - (cols - 1) / 2) / ((cols - 1) / 2);
      // 0.985 keeps the top and bottom rows inside the disc, so no row prints blank.
      const y = ((j - (rows - 1) / 2) / ((rows - 1) / 2)) * 0.985;
      const d2 = x * x + y * y;
      if (d2 > 1) {
        line += ' ';
        continue;
      }
      const z = Math.sqrt(Math.max(0, 1 - d2));
      const lambert = Math.max(0, x * lx + y * ly + z * lz);
      const shade = Math.max(ambient + (1 - ambient) * lambert, 0.05);
      const index = Math.min(HALFTONE_RAMP.length - 1, Math.floor(shade * HALFTONE_RAMP.length));
      line += HALFTONE_RAMP[index];
    }
    out.push(line.replace(/\s+$/, ''));
  }
  return out.join('\n');
}

/** The fixed-width index a chat row prints: `01`, `02`, … */
export function rowLabel(index: number): string {
  return String(index + 1).padStart(2, '0');
}

const two = (n: number): string => String(n).padStart(2, '0');

function asDate(when: Date | string | number | undefined | null): Date | null {
  if (when === undefined || when === null || when === '') return null;
  const date = when instanceof Date ? when : new Date(when);
  return Number.isNaN(date.getTime()) ? null : date;
}

/** Header clock: `21:04`. Local wall time, 24-hour. */
export function formatClock(when: Date | string | number = new Date()): string {
  const date = asDate(when);
  if (!date) return '';
  return `${two(date.getHours())}:${two(date.getMinutes())}`;
}

/** Turn stamp: `21:04:12`. Empty when the record carries no usable time. */
export function formatMessageClock(when: Date | string | number | undefined | null): string {
  const date = asDate(when);
  if (!date) return '';
  return `${two(date.getHours())}:${two(date.getMinutes())}:${two(date.getSeconds())}`;
}

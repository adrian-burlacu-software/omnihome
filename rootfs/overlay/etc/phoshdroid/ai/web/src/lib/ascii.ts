/**
 * Pure helpers for the ASCII chrome: a sparkline that maps real measurements onto ramp glyphs,
 * and the wall-clock stamps the header and message rows print.
 *
 * Kept free of React and the DOM so verify/drive.mjs can import them under Node's type stripping.
 */

/** Block-element ramp: eight heights, the default because the bundled mono carries all of them. */
export const BLOCK_RAMP = ['\u2581', '\u2582', '\u2583', '\u2584', '\u2585', '\u2586', '\u2587', '\u2588'];

/** Pure-ASCII fallback ramp, used when the platform cannot resolve a block glyph. */
export const ASCII_RAMP = ['_', '-', '=', '+', '*', '#', '@', '%'];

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
 * The tree branch a chat row prints: `├─` for every row, `└─` closing the list. One rule for the
 * whole column, so every row starts at the same x and the active row is marked only by its `▸`.
 */
export function chatGutter(index: number, total: number): string {
  return index >= total - 1 ? '└─' : '├─';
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

/** Message stamp: `21:04:12`. Empty when the record carries no usable time. */
export function formatMessageClock(when: Date | string | number | undefined | null): string {
  const date = asDate(when);
  if (!date) return '';
  return `${two(date.getHours())}:${two(date.getMinutes())}:${two(date.getSeconds())}`;
}

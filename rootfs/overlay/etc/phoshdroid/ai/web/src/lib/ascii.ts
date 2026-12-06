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

/** The lamp of the halftone sphere: upper-left, a little toward the viewer. */
export const HALFTONE_LIGHT: readonly [number, number, number] = [-0.42, -0.5, 0.76];

/** The motion budget: 8 drawn frames a second, one turn of the sphere every 18 seconds. */
export const HALFTONE_FPS = 8;
export const HALFTONE_TURN_SECONDS = 18;
export const HALFTONE_STEP = (Math.PI * 2) / (HALFTONE_FPS * HALFTONE_TURN_SECONDS);

/** The globe's graticule: one line every 30° of longitude and latitude. */
const GRATICULE = Math.PI / 6;

/**
 * The empty state's figure: a fixed 30x50 character grid carrying a lit sphere with a graticule.
 * The light term is a dot product against a fixed lamp; the graticule is read in object space, so
 * passing a `phase` turns the sphere and moves the meridians. Pure and deterministic — the same
 * `(phase)` always prints the same frame, and no draw depends on the clock or on Math.random.
 * Cells are 0.6:1, so `cols = rows * 1.67` gives a circle rather than an ellipse.
 */
export function halftoneFigure(
  rows = 30,
  cols = 50,
  ambient = 0.14,
  light: readonly [number, number, number] = HALFTONE_LIGHT,
  phase = 0,
): string {
  const [rawX, rawY, rawZ] = light;
  const len = Math.hypot(rawX, rawY, rawZ) || 1;
  const lx = rawX / len;
  const ly = rawY / len;
  const lz = rawZ / len;
  const cos = Math.cos(phase);
  const sin = Math.sin(phase);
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
      // Limb darkening: grazing light at the rim reads as a sphere rather than a disc.
      let shade = (ambient + (1 - ambient) * lambert) * (0.72 + 0.28 * z);
      // Un-rotate the surface point about the sphere's axis to read its own longitude. Latitude is
      // the view-space y, which a rotation about Y leaves alone.
      const lon = Math.atan2(x * cos - z * sin, x * sin + z * cos);
      const lat = Math.asin(Math.max(-1, Math.min(1, y)));
      const onMeridian = Math.abs(lon / GRATICULE - Math.round(lon / GRATICULE)) < 0.085;
      const onParallel = Math.abs(lat / GRATICULE - Math.round(lat / GRATICULE)) < 0.075;
      // Meridians carry the turn, so they sit a step above the (fixed) parallels.
      if (onMeridian) shade = 0.56 + shade * 0.44;
      else if (onParallel) shade = 0.44 + shade * 0.56;
      const level = Math.max(0.05, Math.min(1, shade));
      const index = Math.min(HALFTONE_RAMP.length - 1, Math.floor(level * HALFTONE_RAMP.length));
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

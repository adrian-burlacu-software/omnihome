// A stored choice wins; with nothing stored the page follows the system, so the chat matches the
// panel's own appearance choice instead of forcing paper at night. The settings sheet offers the
// two explicit choices, and `auto` keeps the system followed deliberately.

export type Theme = 'paper' | 'night';
export type ThemeChoice = Theme | 'auto';

export const THEME_KEY = 'omdroid.ui.theme';
export const DEFAULT_THEME_CHOICE: ThemeChoice = 'auto';

/** A stored paper/night choice wins; unset, `auto` or an unknown value follows the phone. */
export function resolveTheme(stored: string | null | undefined, prefersDark: boolean): Theme {
  if (stored === 'night' || stored === 'paper') return stored;
  // 'auto' — and anything unset or unrecognised — follows the phone, matching the boot script in
  // index.html so the first paint and React agree (a dark system never flashes paper, and never
  // gets repainted light a moment later).
  return prefersDark ? 'night' : 'paper';
}

export function readThemeChoice(): ThemeChoice {
  try {
    const raw = window.localStorage.getItem(THEME_KEY);
    if (raw === 'night' || raw === 'paper' || raw === 'auto') return raw;
  } catch {
    // DOM storage is disabled in the Android WebView; the default still applies.
  }
  return DEFAULT_THEME_CHOICE;
}

export function writeThemeChoice(choice: ThemeChoice): void {
  try {
    window.localStorage.setItem(THEME_KEY, choice);
  } catch {
    // DOM storage is disabled in the Android WebView; the choice holds for this session.
  }
}

export function applyTheme(theme: Theme): void {
  if (typeof document === 'undefined') return;
  document.documentElement.setAttribute('data-theme', theme);
}

export function prefersDarkScheme(): boolean {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return false;
  return window.matchMedia('(prefers-color-scheme: dark)').matches;
}

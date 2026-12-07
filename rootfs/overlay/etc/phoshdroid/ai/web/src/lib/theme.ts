// The palette is an explicit preference, not an echo of the system theme: paper ships by default,
// because a phone in system dark mode must not turn the app charcoal. `auto` stays available for
// anyone who wants the system to decide; the settings sheet offers the two explicit choices.

export type Theme = 'paper' | 'night';
export type ThemeChoice = Theme | 'auto';

export const THEME_KEY = 'omdroid.ui.theme';
export const DEFAULT_THEME_CHOICE: ThemeChoice = 'paper';

/** A stored choice wins; a missing or unknown value is paper; only `auto` consults the system. */
export function resolveTheme(stored: string | null | undefined, prefersDark: boolean): Theme {
  if (stored === 'night' || stored === 'paper') return stored;
  if (stored === 'auto') return prefersDark ? 'night' : 'paper';
  return 'paper';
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

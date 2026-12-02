const SIDEBAR_OPEN_KEY = 'omdroid.ui.sidebarOpen';

/**
 * UI-only preference store for sidebar open state.
 * Chat content is never stored in localStorage; the local server owns all chats.
 * Wrapped in try/catch because Android WebView runs with domStorageEnabled = false.
 */
export function readSidebarPref(fallback: boolean): boolean {
  try {
    const raw = window.localStorage.getItem(SIDEBAR_OPEN_KEY);
    if (raw === 'true') return true;
    if (raw === 'false') return false;
  } catch {
    // DOM storage unavailable in WebView.
  }
  return fallback;
}

export function writeSidebarPref(open: boolean): void {
  try {
    window.localStorage.setItem(SIDEBAR_OPEN_KEY, open ? 'true' : 'false');
  } catch {
    // DOM storage unavailable in WebView.
  }
}

const SIDEBAR_OPEN_KEY = 'omdroid.ui.sidebarOpen';
const SEND_ON_FINAL_KEY = 'omdroid.ui.voice.sendOnFinal';
const HANDS_FREE_KEY = 'omdroid.ui.voice.handsFree';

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

export interface VoicePrefs {
  /** A finished transcript is sent without pressing Send (voice-first back and forth). */
  sendOnFinal: boolean;
  /** Reopen the mic by itself once a spoken reply has finished. */
  handsFree: boolean;
}

export const DEFAULT_VOICE_PREFS: VoicePrefs = { sendOnFinal: true, handsFree: false };

function readBoolPref(key: string, fallback: boolean): boolean {
  try {
    const raw = window.localStorage.getItem(key);
    if (raw === 'true') return true;
    if (raw === 'false') return false;
  } catch {
    // DOM storage unavailable in WebView.
  }
  return fallback;
}

function writeBoolPref(key: string, value: boolean): void {
  try {
    window.localStorage.setItem(key, value ? 'true' : 'false');
  } catch {
    // DOM storage unavailable in WebView.
  }
}

export function readVoicePrefs(): VoicePrefs {
  return {
    sendOnFinal: readBoolPref(SEND_ON_FINAL_KEY, DEFAULT_VOICE_PREFS.sendOnFinal),
    handsFree: readBoolPref(HANDS_FREE_KEY, DEFAULT_VOICE_PREFS.handsFree),
  };
}

export function writeVoicePrefs(prefs: VoicePrefs): void {
  writeBoolPref(SEND_ON_FINAL_KEY, prefs.sendOnFinal);
  writeBoolPref(HANDS_FREE_KEY, prefs.handsFree);
}

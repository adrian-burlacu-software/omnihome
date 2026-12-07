// When the page runs inside the Omdroid app, the native panel paints its own masthead (OMDROID,
// AGENT · time, the session block), so the page must not print a second one. The host exposes the
// voice bridge as `window.OmdroidVoice` — the same signal the mic controls use — and a plain
// WebView can also ask for the embedded chrome with `?embed=1`.

/**
 * Pure resolver, so the harness can pin both signals without a browser. An explicit `embed` flag
 * always wins — `embed=1` hides the page masthead, `embed=0` keeps it even when a bridge exists —
 * and with no flag the bridge decides, so a browser tab with no host still keeps its masthead.
 */
export function isEmbedded(search: string, hasBridge: boolean): boolean {
  if (/[?&]embed=(1|true)(?:&|$)/.test(search)) return true;
  if (/[?&]embed=(0|false)(?:&|$)/.test(search)) return false;
  return hasBridge;
}

export function detectEmbedded(): boolean {
  if (typeof window === 'undefined') return false;
  const bridge = Boolean((window as { OmdroidVoice?: unknown }).OmdroidVoice);
  return isEmbedded(window.location.search, bridge);
}

/**
 * Marks <html data-embed="0|1"> before the first render, so the stylesheet can drop the host's
 * status-bar inset on an embedded page (`:root[data-embed='1']` zeroes `--inset-top`) without
 * branching any layout in React. Returns the resolved flag for callers that need it.
 */
export function markEmbeddedRoot(): boolean {
  const embedded = detectEmbedded();
  if (typeof document !== 'undefined') {
    document.documentElement.setAttribute('data-embed', embedded ? '1' : '0');
  }
  return embedded;
}

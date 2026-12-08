// The motion budget for the agent chat. One place decides whether anything may move: the WebView
// shares the phone's GPU with llama.cpp while it answers, so motion is compositor-only and the
// reduced-motion preference always wins.

/** The sphere turns only when the page is visible and motion is welcome. */
export function sphereMotionAllowed(reducedMotion: boolean, hidden: boolean): boolean {
  return !reducedMotion && !hidden;
}

/** True when the platform asks for the static rendering. Never throws without matchMedia. */
export function prefersReducedMotion(): boolean {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return false;
  return window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

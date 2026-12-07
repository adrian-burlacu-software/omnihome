/**
 * Pure state machine for the narrow-viewport drawer edge-swipe gesture.
 *
 * Opening: a horizontal drag starting within DRAWER_EDGE_ZONE_PX of the viewport's left edge
 * that travels at least DRAWER_TRAVEL_THRESHOLD_PX rightward with |dx| / |dy| >= DRAWER_HORIZONTAL_RATIO.
 * Closing: the mirror drag (leftward) on an open drawer or its backdrop.
 *
 * Movement under DRAWER_COMMIT_DISTANCE_PX stays in the armed deadzone so taps and small jitter
 * never hijack a click or scroll. Once travel reaches DRAWER_COMMIT_DISTANCE_PX, any vertical or
 * wrong-direction move cancels immediately so vertical scrolling and horizontal code/table scroll
 * stay unobstructed.
 */

export const DRAWER_EDGE_ZONE_PX = 24;
export const DRAWER_COMMIT_DISTANCE_PX = 8;
export const DRAWER_TRAVEL_THRESHOLD_PX = 40;
export const DRAWER_HORIZONTAL_RATIO = 1.2;

export type DrawerGestureMode = 'open' | 'close';
export type DrawerGesturePhase = 'armed' | 'dragging' | 'cancelled';

export interface DrawerGestureState {
  pointerId: number;
  mode: DrawerGestureMode;
  phase: DrawerGesturePhase;
  startX: number;
  startY: number;
  lastX: number;
  lastY: number;
}

export interface BeginDrawerGestureInput {
  pointerId: number;
  startX: number;
  startY: number;
  isNarrow: boolean;
  drawerOpen: boolean;
  modalOpen: boolean;
  inHorizontalScroller: boolean;
  inEditableTarget: boolean;
  inDrawerOrScrim: boolean;
}

export function isHorizontalRatioMet(dx: number, dy: number): boolean {
  const absX = Math.abs(dx);
  const absY = Math.abs(dy);
  if (absX === 0) return false;
  return absX >= absY * DRAWER_HORIZONTAL_RATIO;
}

export function beginDrawerGesture(input: BeginDrawerGestureInput): DrawerGestureState | null {
  if (!input.isNarrow || input.modalOpen || input.inEditableTarget) {
    return null;
  }
  if (!input.drawerOpen) {
    if (
      input.startX < 0 ||
      input.startX > DRAWER_EDGE_ZONE_PX ||
      input.inHorizontalScroller
    ) {
      return null;
    }
    return {
      pointerId: input.pointerId,
      mode: 'open',
      phase: 'armed',
      startX: input.startX,
      startY: input.startY,
      lastX: input.startX,
      lastY: input.startY,
    };
  }
  if (!input.inDrawerOrScrim) {
    return null;
  }
  return {
    pointerId: input.pointerId,
    mode: 'close',
    phase: 'armed',
    startX: input.startX,
    startY: input.startY,
    lastX: input.startX,
    lastY: input.startY,
  };
}

export function updateDrawerGesture(
  state: DrawerGestureState,
  x: number,
  y: number,
): DrawerGestureState {
  if (state.phase === 'cancelled') {
    return state;
  }
  const dx = x - state.startX;
  const dy = y - state.startY;
  if (state.phase === 'armed') {
    const distance = Math.hypot(dx, dy);
    if (distance < DRAWER_COMMIT_DISTANCE_PX) {
      return { ...state, lastX: x, lastY: y };
    }
    const rightDirection = state.mode === 'open' ? dx > 0 : dx < 0;
    if (!rightDirection || !isHorizontalRatioMet(dx, dy)) {
      return { ...state, phase: 'cancelled', lastX: x, lastY: y };
    }
    return { ...state, phase: 'dragging', lastX: x, lastY: y };
  }
  return { ...state, lastX: x, lastY: y };
}

export interface DrawerGestureOutcome {
  /** Settled state: always cleanly open or closed, never half-open. */
  nextOpen: boolean;
  /** True when the gesture committed past the deadzone as a horizontal drag. */
  committed: boolean;
}

export function finishDrawerGesture(
  state: DrawerGestureState,
  x: number,
  y: number,
): DrawerGestureOutcome {
  const restingOpen = state.mode === 'close';
  const settled = updateDrawerGesture(state, x, y);
  if (settled.phase !== 'dragging') {
    return { nextOpen: restingOpen, committed: false };
  }
  const dx = x - state.startX;
  const dy = y - state.startY;
  const travel = state.mode === 'open' ? dx : -dx;
  const passed = travel >= DRAWER_TRAVEL_THRESHOLD_PX && isHorizontalRatioMet(dx, dy);
  const nextOpen = state.mode === 'open' ? passed : !passed;
  return { nextOpen, committed: true };
}

/**
 * Returns the drawer's translateX offset in px during an active drag (`-drawerWidthPx..0`),
 * or null when not actively dragging.
 */
export function drawerDragOffsetPx(
  state: DrawerGestureState | null,
  drawerWidthPx: number,
): number | null {
  if (!state || state.phase !== 'dragging' || drawerWidthPx <= 0) {
    return null;
  }
  const dx = state.lastX - state.startX;
  if (state.mode === 'open') {
    return Math.max(-drawerWidthPx, Math.min(0, -drawerWidthPx + dx));
  }
  return Math.max(-drawerWidthPx, Math.min(0, dx));
}

/** 0 when fully closed, 1 when fully open. Used for backdrop scrim opacity while dragging. */
export function drawerDragProgress(offsetPx: number, drawerWidthPx: number): number {
  if (drawerWidthPx <= 0) return 0;
  return Math.max(0, Math.min(1, 1 + offsetPx / drawerWidthPx));
}

/**
 * True when the event target sits inside a horizontally scrollable container (e.g. a wide code
 * block or table) that actually overflows horizontally, so edge swipes never steal its scroll.
 */
export function isInsideHorizontalScroller(target: EventTarget | null): boolean {
  if (typeof Element === 'undefined' || !(target instanceof Element)) return false;
  let el: Element | null = target;
  while (el && el !== document.body && el !== document.documentElement) {
    if (el.scrollWidth > el.clientWidth + 1) {
      const style = window.getComputedStyle(el);
      const ox = style.overflowX;
      if (ox === 'auto' || ox === 'scroll') {
        return true;
      }
    }
    el = el.parentElement;
  }
  return false;
}

export function isInsideEditableTarget(target: EventTarget | null): boolean {
  if (typeof Element === 'undefined' || !(target instanceof Element)) return false;
  return (
    target.closest('input, textarea, select, [contenteditable="true"], [contenteditable=""]') !==
    null
  );
}

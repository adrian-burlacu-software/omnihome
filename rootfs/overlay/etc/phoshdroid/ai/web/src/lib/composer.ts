/**
 * Pure state descriptors and WCAG 2.x contrast helpers for the composer.
 *
 * No React, no DOM: verify/drive.mjs imports this module directly under Node's type stripping so
 * the control labels, non-colour states and contrast ratios are tested without a browser.
 */

export const MIN_CONTROL_PX = 44;
export const MIN_FIELD_PADDING_PX = 12;
export const MIN_TEXT_CONTRAST = 4.5;
export const MIN_UI_CONTRAST = 3;

export type MicStateKind = 'idle' | 'listening' | 'streaming';

export interface MicControlDescriptor {
  state: MicStateKind;
  label: string;
  glyph: string;
}

/** The mic button names its own state in text and glyph so greyscale never loses it. */
export function micControlState(listening: boolean, streaming: boolean): MicControlDescriptor {
  if (streaming) return { state: 'streaming', label: '…', glyph: '' };
  if (listening) return { state: 'listening', label: 'mic', glyph: '■' };
  return { state: 'idle', label: 'mic', glyph: '' };
}

export interface AgentControlDescriptor {
  label: string;
  glyph: '●' | '○';
  checked: boolean;
}

export function agentControlState(on: boolean): AgentControlDescriptor {
  return { label: 'agent', glyph: on ? '●' : '○', checked: on };
}

export interface VoiceMenuDescriptor {
  label: string;
  glyph: '▴' | '▾';
  expanded: boolean;
}

/** Voice options trigger names itself in tracked caps and flips its glyph when open. */
export function voiceMenuControlState(open: boolean): VoiceMenuDescriptor {
  return { label: 'voice', glyph: open ? '▾' : '▴', expanded: open };
}

export type PrimaryActionState = 'disabled' | 'ready' | 'sent' | 'streaming';

export function primaryActionState(
  canSend: boolean,
  streaming: boolean,
  justSent: boolean,
): PrimaryActionState {
  if (streaming) return 'streaming';
  if (justSent) return 'sent';
  return canSend ? 'ready' : 'disabled';
}

export type Rgb = readonly [number, number, number];
export type Rgba = readonly [number, number, number, number];

export function parseColor(input: string): Rgba | null {
  const s = input.trim().toLowerCase();
  const hex = s.match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/);
  if (hex) {
    const raw = hex[1];
    if (raw.length === 3) {
      return [
        parseInt(raw[0] + raw[0], 16),
        parseInt(raw[1] + raw[1], 16),
        parseInt(raw[2] + raw[2], 16),
        1,
      ];
    }
    return [
      parseInt(raw.slice(0, 2), 16),
      parseInt(raw.slice(2, 4), 16),
      parseInt(raw.slice(4, 6), 16),
      1,
    ];
  }
  const rgb = s.match(
    /^rgba?\(\s*(\d+(?:\.\d+)?)\s*[,\s]\s*(\d+(?:\.\d+)?)\s*[,\s]\s*(\d+(?:\.\d+)?)(?:\s*[,/]\s*(\d+(?:\.\d+)?))?\s*\)$/,
  );
  if (rgb) {
    const a = rgb[4] === undefined ? 1 : Number(rgb[4]);
    return [Number(rgb[1]), Number(rgb[2]), Number(rgb[3]), Math.max(0, Math.min(1, a))];
  }
  return null;
}

export function compositeOver(fg: Rgba, bg: Rgb): Rgb {
  const a = fg[3];
  return [
    fg[0] * a + bg[0] * (1 - a),
    fg[1] * a + bg[1] * (1 - a),
    fg[2] * a + bg[2] * (1 - a),
  ];
}

export function relativeLuminance(rgb: Rgb): number {
  const linear = (channel: number): number => {
    const v = channel / 255;
    return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
  };
  return 0.2126 * linear(rgb[0]) + 0.7152 * linear(rgb[1]) + 0.0722 * linear(rgb[2]);
}

/** WCAG 2.x contrast ratio for two CSS colours, compositing a translucent foreground over bg. */
export function contrastRatio(foreground: string, background: string): number {
  const fg = parseColor(foreground);
  const bg = parseColor(background);
  if (!fg || !bg) return 0;
  const baseBg: Rgb = [bg[0], bg[1], bg[2]];
  const flatFg = compositeOver(fg, baseBg);
  const l1 = relativeLuminance(flatFg);
  const l2 = relativeLuminance(baseBg);
  return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
}

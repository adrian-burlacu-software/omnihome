import type { ChatRecord } from './types.ts';
import { formatStatsBadge } from './timeline.ts';

export function slugifyFilename(title: string): string {
  const cleaned = title
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 48);
  return cleaned || 'chat';
}

export function buildMarkdownExport(chat: ChatRecord): string {
  const lines: string[] = [];
  lines.push(`# ${chat.title || 'New chat'}`);
  lines.push('');
  const meta: string[] = [];
  if (chat.model) meta.push(`Model: \`${chat.model}\``);
  meta.push(`Temperature: \`${chat.temperature}\``);
  meta.push(`Max tokens: \`${chat.max_tokens}\``);
  if (chat.seed !== null && chat.seed !== undefined) meta.push(`Seed: \`${chat.seed}\``);
  if (chat.auto_run) meta.push('Auto-run: `on`');
  lines.push(meta.join(' · '));
  if (chat.system && chat.system.trim()) {
    lines.push('');
    lines.push('## System');
    lines.push('');
    lines.push(chat.system.trim());
  }

  for (const msg of chat.messages) {
    const kind = msg.type ?? ('role' in msg ? msg.role : '');
    lines.push('');
    if (kind === 'user') {
      lines.push('## User');
      lines.push('');
      lines.push(String((msg as { content?: string }).content ?? ''));
    } else if (kind === 'tool') {
      const t = msg as {
        status?: string;
        command?: string;
        output?: string;
        exit_code?: number | null;
        why?: string;
        reason?: string;
        approval?: string;
      };
      const status = t.status || 'ok';
      const extra: string[] = [];
      if (t.exit_code !== null && t.exit_code !== undefined) extra.push(`exit ${t.exit_code}`);
      if (t.approval) extra.push(t.approval);
      const suffix = extra.length ? ` — ${extra.join(', ')}` : '';
      lines.push(`## Tool (${status}${suffix})`);
      lines.push('');
      const why = t.why ?? t.reason;
      if (why) {
        lines.push(`> ${why}`);
        lines.push('');
      }
      lines.push('```sh');
      lines.push(String(t.command ?? ''));
      lines.push('```');
      if (t.output) {
        lines.push('');
        lines.push('```text');
        lines.push(String(t.output));
        lines.push('```');
      }
    } else if (kind === 'notice') {
      const n = msg as { text?: string; content?: string };
      lines.push(`> Note: ${String(n.text ?? n.content ?? '')}`);
    } else if (kind === 'assistant') {
      const a = msg as {
        content?: string;
        truncated?: boolean;
        stats?: ChatRecord['messages'][number] extends infer _ ? Record<string, unknown> : never;
      };
      lines.push(a.truncated ? '## Assistant (truncated)' : '## Assistant');
      lines.push('');
      lines.push(String(a.content ?? ''));
      const statsStr = formatStatsBadge(a.stats as never);
      if (statsStr) {
        lines.push('');
        lines.push(`_${statsStr}_`);
      }
    }
  }

  lines.push('');
  return lines.join('\n');
}

export function buildJsonExport(chat: ChatRecord): string {
  return JSON.stringify(chat, null, 2) + '\n';
}

export function triggerFileDownload(filename: string, content: string, mimeType: string): void {
  const blob = new Blob([content], { type: mimeType });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.rel = 'noopener';
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export async function copyToClipboard(text: string): Promise<boolean> {
  if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text);
      return true;
    } catch {
      // Fall through to execCommand fallback for restricted WebViews.
    }
  }
  try {
    const ta = document.createElement('textarea');
    ta.value = text;
    ta.setAttribute('readonly', '');
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    ta.style.pointerEvents = 'none';
    document.body.appendChild(ta);
    ta.select();
    const ok = document.execCommand('copy');
    document.body.removeChild(ta);
    return ok;
  } catch {
    return false;
  }
}

export function isSafeHref(raw?: string): boolean {
  if (!raw) return false;
  const trimmed = raw.trim();
  if (!trimmed) return false;
  if (trimmed.startsWith('#') || trimmed.startsWith('/')) return true;
  try {
    const parsed = new URL(trimmed, 'http://127.0.0.1');
    return (
      parsed.protocol === 'http:' ||
      parsed.protocol === 'https:' ||
      parsed.protocol === 'mailto:'
    );
  } catch {
    return false;
  }
}

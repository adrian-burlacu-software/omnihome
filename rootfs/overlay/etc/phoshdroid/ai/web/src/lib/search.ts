import type { ChatSummary } from './types.ts';

/**
 * Sidebar filter. Pure, so verify/drive.mjs asserts it rather than a screenshot guessing.
 * Every whitespace-separated term must appear in the title, case-insensitively.
 */
export function filterChats(chats: ChatSummary[], query: string): ChatSummary[] {
  const needle = query.trim().toLowerCase();
  if (!needle) return chats;
  const terms = needle.split(/\s+/);
  return chats.filter((chat) => {
    const title = String(chat.title ?? '').toLowerCase();
    return terms.every((term) => title.includes(term));
  });
}

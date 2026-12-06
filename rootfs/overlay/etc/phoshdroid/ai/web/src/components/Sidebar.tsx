import React, { useEffect, useRef, useState } from 'react';
import { Check, MessageSquarePlus, Pencil, Search, Trash2, X, Zap } from 'lucide-react';
import type { ChatSummary } from '../lib/types.ts';
import { filterChats } from '../lib/search.ts';

interface SidebarProps {
  open: boolean;
  isNarrow: boolean;
  chats: ChatSummary[];
  activeChatId: string | null;
  /** A turn is streaming: starting a chat or switching one stops it, never races it. */
  streaming: boolean;
  query: string;
  onQueryChange: (query: string) => void;
  onClose: () => void;
  onNewChat: () => void;
  onSelectChat: (chatId: string) => void;
  onRenameChat: (chatId: string, newTitle: string) => Promise<void>;
  onDeleteChat: (chatId: string) => Promise<void>;
}

function formatShortTime(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return '';
  const now = new Date();
  const sameDay =
    date.getFullYear() === now.getFullYear() &&
    date.getMonth() === now.getMonth() &&
    date.getDate() === now.getDate();
  if (sameDay) {
    return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
  }
  return date.toLocaleDateString([], { month: 'short', day: 'numeric' });
}

export const Sidebar: React.FC<SidebarProps> = ({
  open,
  isNarrow,
  chats,
  activeChatId,
  streaming,
  query,
  onQueryChange,
  onClose,
  onNewChat,
  onSelectChat,
  onRenameChat,
  onDeleteChat,
}) => {
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editTitle, setEditTitle] = useState('');
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const visibleChats = filterChats(chats, query);

  useEffect(() => {
    if (editingId && inputRef.current) {
      inputRef.current.focus();
      inputRef.current.select();
    }
  }, [editingId]);

  useEffect(() => {
    if (!open || !isNarrow) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [open, isNarrow, onClose]);

  const startEdit = (chat: ChatSummary) => {
    setConfirmDeleteId(null);
    setEditingId(chat.id);
    setEditTitle(chat.title);
  };

  const commitEdit = async (chatId: string) => {
    const trimmed = editTitle.trim();
    if (!trimmed) {
      setEditingId(null);
      return;
    }
    setBusyId(chatId);
    try {
      await onRenameChat(chatId, trimmed);
    } finally {
      setBusyId(null);
      setEditingId(null);
    }
  };

  const commitDelete = async (chatId: string) => {
    setBusyId(chatId);
    try {
      await onDeleteChat(chatId);
    } finally {
      setBusyId(null);
      setConfirmDeleteId(null);
    }
  };

  return (
    <>
      {isNarrow && open && (
        <div
          className="scrim"
          onClick={onClose}
          aria-hidden="true"
        />
      )}
      <aside
        className={`sidebar${open ? ' sidebar--open' : ' sidebar--closed'}${isNarrow ? ' sidebar--drawer' : ''}`}
        aria-label="Conversations"
        aria-hidden={isNarrow ? !open : undefined}
      >
        <div className="sidebar__brand">
          <div className="brand-lockup">
            <svg
              className="brand-mark"
              width="24"
              height="24"
              viewBox="0 0 24 24"
              fill="none"
              aria-hidden="true"
            >
              <defs>
                <linearGradient id="omdroid-grad" x1="0" y1="0" x2="24" y2="24" gradientUnits="userSpaceOnUse">
                  <stop offset="0%" stopColor="#4C5BF5" />
                  <stop offset="100%" stopColor="#E85D9E" />
                </linearGradient>
              </defs>
              <rect width="24" height="24" rx="7" fill="url(#omdroid-grad)" />
              <path
                d="M7 12.2L10.3 8.5L13.7 12.2L17 8.5M7 15.8H17"
                stroke="#FFFFFF"
                strokeWidth="2"
                strokeLinecap="round"
                strokeLinejoin="round"
              />
            </svg>
            <div className="brand-copy">
              <span className="brand-name">Omdroid Agent</span>
              <span className="brand-sub">Local offline chat</span>
            </div>
          </div>
          {isNarrow && (
            <button
              type="button"
              className="icon-btn"
              onClick={onClose}
              aria-label="Close sidebar"
            >
              <X size={18} aria-hidden="true" />
            </button>
          )}
        </div>

        <div className="sidebar__new-wrap">
          <button
            type="button"
            className="btn btn--primary sidebar__new-btn"
            onClick={() => {
              onNewChat();
              if (isNarrow) onClose();
            }}
          >
            <MessageSquarePlus size={16} aria-hidden="true" />
            <span>New chat</span>
          </button>
          {streaming && (
            <p className="sidebar__new-hint" role="note">
              Stops the reply in progress
            </p>
          )}
        </div>

        <div className="sidebar__search">
          <Search size={14} className="sidebar__search-icon" aria-hidden="true" />
          <input
            id="chat-search"
            type="search"
            className="sidebar__search-input"
            value={query}
            placeholder="Search chats"
            aria-label="Search conversations"
            onChange={(e) => onQueryChange(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Escape') onQueryChange('');
            }}
          />
          {query && (
            <button
              type="button"
              className="sidebar__search-clear"
              aria-label="Clear search"
              onClick={() => onQueryChange('')}
            >
              <X size={13} aria-hidden="true" />
            </button>
          )}
        </div>

        <div className="sidebar__list" role="list">
          {visibleChats.length === 0 ? (
            <div className="sidebar__empty">
              {chats.length === 0
                ? 'No conversations yet. Start a new chat to begin.'
                : `No chats match “${query.trim()}”.`}
            </div>
          ) : (
            visibleChats.map((chat) => {
              const isActive = chat.id === activeChatId;
              const isEditing = editingId === chat.id;
              const isConfirming = confirmDeleteId === chat.id;
              const isBusy = busyId === chat.id;

              return (
                <div
                  key={chat.id}
                  role="listitem"
                  className={`chat-row${isActive ? ' chat-row--active' : ''}`}
                >
                  {isEditing ? (
                    <form
                      className="chat-row__edit"
                      onSubmit={(e) => {
                        e.preventDefault();
                        void commitEdit(chat.id);
                      }}
                    >
                      <input
                        ref={inputRef}
                        type="text"
                        className="chat-row__input"
                        value={editTitle}
                        maxLength={120}
                        aria-label="Rename chat"
                        onChange={(e) => setEditTitle(e.target.value)}
                        onKeyDown={(e) => {
                          if (e.key === 'Escape') {
                            setEditingId(null);
                          }
                        }}
                      />
                      <button
                        type="submit"
                        className="icon-btn icon-btn--sm"
                        disabled={isBusy}
                        aria-label="Save title"
                      >
                        <Check size={14} aria-hidden="true" />
                      </button>
                      <button
                        type="button"
                        className="icon-btn icon-btn--sm"
                        onClick={() => setEditingId(null)}
                        aria-label="Cancel rename"
                      >
                        <X size={14} aria-hidden="true" />
                      </button>
                    </form>
                  ) : isConfirming ? (
                    <div className="chat-row__confirm">
                      <span className="chat-row__confirm-label">Delete this chat?</span>
                      <button
                        type="button"
                        className="btn btn--danger btn--xs"
                        disabled={isBusy}
                        onClick={() => void commitDelete(chat.id)}
                      >
                        Delete
                      </button>
                      <button
                        type="button"
                        className="btn btn--ghost btn--xs"
                        onClick={() => setConfirmDeleteId(null)}
                      >
                        Cancel
                      </button>
                    </div>
                  ) : (
                    <div className="chat-row__main">
                      <button
                        type="button"
                        className="chat-row__select"
                        aria-current={isActive ? 'page' : undefined}
                        onClick={() => {
                          onSelectChat(chat.id);
                          if (isNarrow) onClose();
                        }}
                      >
                        <span className="chat-row__title">{chat.title || 'New chat'}</span>
                        <span className="chat-row__meta">
                          {chat.auto_run && (
                            <span className="chat-row__auto" title="Auto-run enabled">
                              <Zap size={10} aria-hidden="true" />
                              Auto
                            </span>
                          )}
                          <span>{formatShortTime(chat.updated)}</span>
                        </span>
                      </button>
                      <div className="chat-row__actions">
                        <button
                          type="button"
                          className="icon-btn icon-btn--sm"
                          onClick={() => startEdit(chat)}
                          aria-label={`Rename ${chat.title || 'chat'}`}
                          title="Rename"
                        >
                          <Pencil size={13} aria-hidden="true" />
                        </button>
                        <button
                          type="button"
                          className="icon-btn icon-btn--sm icon-btn--danger"
                          onClick={() => {
                            setEditingId(null);
                            setConfirmDeleteId(chat.id);
                          }}
                          aria-label={`Delete ${chat.title || 'chat'}`}
                          title="Delete"
                        >
                          <Trash2 size={13} aria-hidden="true" />
                        </button>
                      </div>
                    </div>
                  )}
                </div>
              );
            })
          )}
        </div>

        <div className="sidebar__foot">
          Loopback only · Saved on this device
        </div>
      </aside>
    </>
  );
};

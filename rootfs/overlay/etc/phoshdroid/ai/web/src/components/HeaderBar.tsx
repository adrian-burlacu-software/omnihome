import React, { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { Copy, FileJson, FileText } from 'lucide-react';
import type { EngineState, ModelsResponse } from '../lib/types.ts';
import { formatClock } from '../lib/ascii.ts';
import { detectEmbedded } from '../lib/embed.ts';

interface HeaderBarProps {
  chatTitle: string;
  sidebarOpen: boolean;
  hasActiveChat: boolean;
  hasCustomSettings: boolean;
  isStreaming: boolean;
  modelsData: ModelsResponse | null;
  engineModel: string | null;
  engineState: EngineState;
  selectedModel: string;
  onToggleSidebar: () => void;
  onSelectModel: (modelId: string) => void;
  onOpenSettings: () => void;
  onExportMarkdown: () => void;
  onExportJson: () => void;
  onCopyMarkdown: () => Promise<boolean>;
  onCopyJson: () => Promise<boolean>;
}

/**
 * The masthead. The title row carries the three-hairline sidebar icon on the left and `more` on
 * the right. Everything the row used to show — the model picker, the per-chat settings and the
 * export menu — lives in the `more` sheet, so the row stays quiet on small screens.
 */
export const HeaderBar: React.FC<HeaderBarProps> = ({
  chatTitle,
  sidebarOpen,
  hasActiveChat,
  hasCustomSettings,
  isStreaming,
  modelsData,
  engineModel,
  engineState,
  selectedModel,
  onToggleSidebar,
  onSelectModel,
  onOpenSettings,
  onExportMarkdown,
  onExportJson,
  onCopyMarkdown,
  onCopyJson,
}) => {
  // One masthead on the device: the native panel owns the brand and the clock.
  const embedded = detectEmbedded();
  const [moreOpen, setMoreOpen] = useState(false);
  const [exportOpen, setExportOpen] = useState(false);
  const [copiedKind, setCopiedKind] = useState<'md' | 'json' | null>(null);
  const [clock, setClock] = useState<string>(() => formatClock(new Date()));

  useEffect(() => {
    const timer = window.setInterval(() => setClock(formatClock(new Date())), 20000);
    return () => window.clearInterval(timer);
  }, []);

  useEffect(() => {
    if (!moreOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setMoreOpen(false);
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [moreOpen]);

  // Android's WebView drops blob downloads unless the host app installs a DownloadListener,
  // so the menu also offers the same exports through the clipboard.
  const copyAs = async (kind: 'md' | 'json') => {
    const ok = await (kind === 'md' ? onCopyMarkdown() : onCopyJson());
    if (!ok) return;
    setCopiedKind(kind);
    window.setTimeout(() => {
      setCopiedKind(null);
      setExportOpen(false);
    }, 900);
  };

  const catalogue = modelsData?.models ?? [];
  const activeEngineModel = modelsData?.active_model ?? engineModel;
  const knownIds = new Set(catalogue.map((m) => m.id));
  const extraActive =
    activeEngineModel && !knownIds.has(activeEngineModel) ? activeEngineModel : null;

  // The engine is resident for the session, so the honest states are: the model is loading, its
  // prefix cache is warm, or it was released after an idle period and the next message reloads it.
  const statusText =
    engineState === 'warm'
      ? activeEngineModel
        ? `warm · ${activeEngineModel}`
        : 'warm'
      : engineState === 'loading'
        ? 'loading model…'
        : engineState === 'cold'
          ? 'cold · first reply takes ~30 s'
          : 'engine offline';
  const dotClass =
    engineState === 'warm'
      ? 'status-dot--on'
      : engineState === 'cold'
        ? 'status-dot--cold'
        : 'status-dot--off';

  return (
    <header className={`topbar${embedded ? ' topbar--embedded' : ''}`}>
      {!embedded && (
        <div className="topbar__mast">
          <span className="topbar__brand">OMDROID</span>
          <span className="topbar__clock">{clock}</span>
        </div>
      )}

      <div className="topbar__row">
        <div className="topbar__left">
          <button
            type="button"
            className={`chats-btn${sidebarOpen ? ' chats-btn--open' : ''}`}
            onClick={onToggleSidebar}
            aria-label="Toggle conversations sidebar"
            aria-expanded={sidebarOpen}
            title="Conversations"
          >
            <span className="chats-icon" aria-hidden="true">
              <span className="chats-icon__bar chats-icon__bar--top" />
              <span className="chats-icon__bar chats-icon__bar--mid" />
              <span className="chats-icon__bar chats-icon__bar--bot" />
            </span>
          </button>
          <div className="topbar__titles">
            <h1 className="topbar__title">{chatTitle || 'Omdroid Agent'}</h1>
            <div className="topbar__status">
              <span className={`status-dot ${dotClass}`} aria-hidden="true" />
              <span>{statusText}</span>
            </div>
          </div>
        </div>

        <button
          type="button"
          className="more-btn"
          onClick={() => setMoreOpen(true)}
          aria-label="More actions"
          aria-haspopup="dialog"
          aria-expanded={moreOpen}
          title="More"
        >
          more
        </button>
      </div>

      {moreOpen &&
        createPortal(
        <div
          className="dialog-backdrop"
          role="presentation"
          onClick={(e) => {
            if (e.target === e.currentTarget) setMoreOpen(false);
          }}
        >
          <div
            className="dialog-sheet more-sheet"
            role="dialog"
            aria-modal="true"
            aria-labelledby="more-dialog-title"
          >
            <div className="dialog-head">
              <h2 id="more-dialog-title">More</h2>
              <button
                type="button"
                className="icon-btn"
                onClick={() => setMoreOpen(false)}
                aria-label="Close more"
              >
                <span aria-hidden="true">×</span>
              </button>
            </div>

            <div className="dialog-body">
              <div className="more-row">
                <label className="field__label" htmlFor="model-picker">
                  model
                </label>
                <select
                  id="model-picker"
                  className="model-select model-select--sheet"
                  value={selectedModel}
                  disabled={isStreaming}
                  aria-label="Select model"
                  onChange={(e) => onSelectModel(e.target.value)}
                >
                  {catalogue.length === 0 && !extraActive && (
                    <option value={selectedModel || ''}>
                      {selectedModel || 'Default local model'}
                    </option>
                  )}
                  {extraActive && <option value={extraActive}>● {extraActive} (Active)</option>}
                  {catalogue.map((m) => (
                    <option key={m.id} value={m.id}>
                      {m.installed ? `● ${m.name}` : `○ ${m.name} (not installed)`}
                    </option>
                  ))}
                </select>
              </div>

              <div className="dlg-sep" aria-hidden="true" />

              <div className="more-row">
                <span className="field__label">settings</span>
                <button
                  type="button"
                  className="more-link"
                  aria-label="Chat settings"
                  onClick={() => {
                    setMoreOpen(false);
                    onOpenSettings();
                  }}
                >
                  <span>per-chat settings</span>
                  {hasCustomSettings && <span className="badge-dot" aria-hidden="true" />}
                </button>
              </div>

              <div className="dlg-sep" aria-hidden="true" />

              <div className="more-row">
                <span className="field__label">export</span>
                <button
                  type="button"
                  className="more-link"
                  aria-label="Export chat"
                  aria-expanded={exportOpen}
                  aria-haspopup="menu"
                  disabled={!hasActiveChat}
                  onClick={() => setExportOpen((prev) => !prev)}
                >
                  <span>markdown · json · clipboard</span>
                </button>
              </div>

              {exportOpen && (
                <div className="export-popover export-popover--sheet" role="menu">
                  <button
                    type="button"
                    role="menuitem"
                    className="export-popover__item"
                    onClick={() => {
                      setExportOpen(false);
                      onExportMarkdown();
                    }}
                  >
                    <FileText size={14} aria-hidden="true" />
                    <span>export markdown (.md)</span>
                  </button>
                  <button
                    type="button"
                    role="menuitem"
                    className="export-popover__item"
                    onClick={() => {
                      setExportOpen(false);
                      onExportJson();
                    }}
                  >
                    <FileJson size={14} aria-hidden="true" />
                    <span>export json (.json)</span>
                  </button>
                  <div className="export-popover__sep" role="separator" />
                  <button
                    type="button"
                    role="menuitem"
                    className="export-popover__item"
                    onClick={() => void copyAs('md')}
                  >
                    <Copy size={14} aria-hidden="true" />
                    <span>{copiedKind === 'md' ? 'copied markdown' : 'copy as markdown'}</span>
                  </button>
                  <button
                    type="button"
                    role="menuitem"
                    className="export-popover__item"
                    onClick={() => void copyAs('json')}
                  >
                    <Copy size={14} aria-hidden="true" />
                    <span>{copiedKind === 'json' ? 'copied json' : 'copy as json'}</span>
                  </button>
                </div>
              )}
            </div>

            <div className="dialog-foot">
              <span className="dialog-foot__hint">the session stays on this phone</span>
              <div className="dialog-foot__right">
                <button type="button" className="btn btn--outline" onClick={() => setMoreOpen(false)}>
                  close
                </button>
              </div>
            </div>
          </div>
        </div>,
          document.body,
        )}
    </header>
  );
};

import React, { useEffect, useRef, useState } from 'react';
import { Copy, Download, FileJson, FileText, PanelLeft, SlidersHorizontal } from 'lucide-react';
import type { EngineState, ModelsResponse } from '../lib/types.ts';
import { formatClock } from '../lib/ascii.ts';
import { Rule } from './Ascii.tsx';

interface HeaderBarProps {
  chatTitle: string;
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

export const HeaderBar: React.FC<HeaderBarProps> = ({
  chatTitle,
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
  const [exportOpen, setExportOpen] = useState(false);
  const [copiedKind, setCopiedKind] = useState<'md' | 'json' | null>(null);
  const [clock, setClock] = useState<string>(() => formatClock(new Date()));

  // The lid's clock is the phone's own wall time, refreshed while the screen is up.
  useEffect(() => {
    const timer = window.setInterval(() => setClock(formatClock(new Date())), 20000);
    return () => window.clearInterval(timer);
  }, []);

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
  const menuRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    if (!exportOpen) return;
    const handleOutside = (e: MouseEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) {
        setExportOpen(false);
      }
    };
    const handleKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setExportOpen(false);
    };
    document.addEventListener('mousedown', handleOutside);
    window.addEventListener('keydown', handleKey);
    return () => {
      document.removeEventListener('mousedown', handleOutside);
      window.removeEventListener('keydown', handleKey);
    };
  }, [exportOpen]);

  const catalogue = modelsData?.models ?? [];
  const activeEngineModel = modelsData?.active_model ?? engineModel;
  const knownIds = new Set(catalogue.map((m) => m.id));
  const extraActive =
    activeEngineModel && !knownIds.has(activeEngineModel) ? activeEngineModel : null;

  // The engine is resident for the session, so the honest states are: the model is loading, its
  // prefix cache is warm, or it was released after an idle period and the next message reloads it
  // (a cold prefill measured ~30 s on the device, a warm one ~0.4 s).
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
  const statusGlyph = engineState === 'warm' ? '●' : engineState === 'cold' ? '◐' : '○';

  return (
    <header className="topbar">
      <div className="topbar__frame" aria-hidden="true">
        <span className="frame-glyph">╭─</span>
        <span className="topbar__brand">OMDROID AGENT</span>
        <Rule />
        <span className="topbar__clock">{clock}</span>
        <span className="frame-glyph">╮</span>
      </div>

      <div className="topbar__row">
        <div className="topbar__left">
          <button
            type="button"
            className="icon-btn"
            onClick={onToggleSidebar}
            aria-label="Toggle conversations sidebar"
            title="Conversations"
          >
            <PanelLeft size={18} aria-hidden="true" />
          </button>
          <div className="topbar__titles">
            <h1 className="topbar__title">{chatTitle || 'Omdroid Agent'}</h1>
            <div className="topbar__status">
              <span className={`status-dot ${dotClass}`} aria-hidden="true">
                {statusGlyph}
              </span>
              <span>{statusText}</span>
            </div>
          </div>
        </div>

        <div className="topbar__controls">
          <label className="sr-only" htmlFor="model-picker">
            Model
          </label>
          <select
            id="model-picker"
            className="model-select"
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
            {extraActive && (
              <option value={extraActive}>● {extraActive} (Active)</option>
            )}
            {catalogue.map((m) => (
              // Short label for installed models so the closed picker fits a phone header.
              <option key={m.id} value={m.id}>
                {m.installed ? `● ${m.name}` : `○ ${m.name} (not installed)`}
              </option>
            ))}
          </select>

          <button
            type="button"
            className={`tool-btn${hasCustomSettings ? ' tool-btn--active' : ''}`}
            onClick={onOpenSettings}
            aria-label="Chat settings"
            title="Per-chat settings"
          >
            <SlidersHorizontal size={15} aria-hidden="true" />
            <span className="tool-btn__label">SETTINGS</span>
            {hasCustomSettings && <span className="badge-dot" aria-hidden="true" />}
          </button>

          <div className="export-menu-wrap" ref={menuRef}>
            <button
              type="button"
              className="tool-btn"
              disabled={!hasActiveChat}
              aria-expanded={exportOpen}
              aria-haspopup="menu"
              aria-label="Export chat"
              onClick={() => setExportOpen((prev) => !prev)}
            >
              <Download size={15} aria-hidden="true" />
              <span className="tool-btn__label">EXPORT</span>
            </button>
            {exportOpen && (
              <div className="export-popover" role="menu">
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
        </div>
      </div>
    </header>
  );
};

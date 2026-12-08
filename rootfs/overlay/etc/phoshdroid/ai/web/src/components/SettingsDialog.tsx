import React, { useEffect, useState } from 'react';
import { DEFAULT_CHAT_SETTINGS, type ChatSettings } from '../lib/types.ts';
import type { Theme } from '../lib/theme.ts';

interface SettingsDialogProps {
  open: boolean;
  theme: Theme;
  onThemeChange: (theme: Theme) => void;
  settings: ChatSettings;
  contextLength: number | null;
  saving: boolean;
  onClose: () => void;
  onSave: (next: ChatSettings) => Promise<void>;
}

export const SettingsDialog: React.FC<SettingsDialogProps> = ({
  open,
  theme,
  onThemeChange,
  settings,
  contextLength,
  saving,
  onClose,
  onSave,
}) => {
  const [system, setSystem] = useState(settings.system);
  const [temperature, setTemperature] = useState(String(settings.temperature));
  const [maxTokens, setMaxTokens] = useState(String(settings.max_tokens));
  const [seedText, setSeedText] = useState(settings.seed === null ? '' : String(settings.seed));
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!open) return;
    setSystem(settings.system);
    setTemperature(String(settings.temperature));
    setMaxTokens(String(settings.max_tokens));
    setSeedText(settings.seed === null ? '' : String(settings.seed));
    setError(null);
  }, [open, settings]);

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, onClose]);

  if (!open) return null;

  const tempNum = Math.min(2, Math.max(0, Number(temperature) || 0));

  const handleReset = () => {
    setSystem(DEFAULT_CHAT_SETTINGS.system);
    setTemperature(String(DEFAULT_CHAT_SETTINGS.temperature));
    setMaxTokens(String(DEFAULT_CHAT_SETTINGS.max_tokens));
    setSeedText('');
    setError(null);
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    const parsedTemp = Number(temperature);
    if (!Number.isFinite(parsedTemp) || parsedTemp < 0 || parsedTemp > 2) {
      setError('Temperature must be between 0.0 and 2.0.');
      return;
    }
    const parsedMax = Number.parseInt(maxTokens, 10);
    if (!Number.isFinite(parsedMax) || parsedMax < 1 || parsedMax > 4096) {
      setError('Max tokens must be an integer between 1 and 4096.');
      return;
    }
    let parsedSeed: number | null = null;
    if (seedText.trim() !== '') {
      const n = Number.parseInt(seedText.trim(), 10);
      if (!Number.isFinite(n)) {
        setError('Seed must be an integer or left blank.');
        return;
      }
      parsedSeed = n;
    }

    setError(null);
    await onSave({
      system,
      temperature: Math.round(parsedTemp * 1000) / 1000,
      max_tokens: parsedMax,
      seed: parsedSeed,
    });
  };

  return (
    <div
      className="dialog-backdrop"
      role="presentation"
      onClick={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <div
        className="dialog-sheet"
        role="dialog"
        aria-modal="true"
        aria-labelledby="settings-dialog-title"
      >
        <div className="dialog-head">
          <h2 id="settings-dialog-title">Settings</h2>
          <button
            type="button"
            className="icon-btn"
            onClick={onClose}
            aria-label="Close settings"
          >
            <span aria-hidden="true">×</span>
          </button>
        </div>

        <form className="dialog-body" onSubmit={(e) => void handleSubmit(e)}>
          <div className="field">
            <span className="field__label" id="theme-field-label">
              theme
            </span>
            <div className="theme-switch" role="group" aria-labelledby="theme-field-label">
              <button
                type="button"
                className="theme-option"
                data-theme-option="paper"
                aria-pressed={theme === 'paper'}
                onClick={() => onThemeChange('paper')}
              >
                <span className="theme-option__dot" aria-hidden="true" />
                <span>paper</span>
              </button>
              <button
                type="button"
                className="theme-option"
                data-theme-option="night"
                aria-pressed={theme === 'night'}
                onClick={() => onThemeChange('night')}
              >
                <span className="theme-option__dot" aria-hidden="true" />
                <span>night</span>
              </button>
            </div>
          </div>

          <div className="dlg-sep" aria-hidden="true" />

          <div className="field">
            <label htmlFor="chat-system-prompt">system prompt</label>
            <textarea
              id="chat-system-prompt"
              rows={4}
              placeholder="Optional instructions prepended to this conversation…"
              value={system}
              onChange={(e) => setSystem(e.target.value)}
            />
          </div>

          <div className="dlg-sep" aria-hidden="true" />

          <div className="field">
            <div className="field__label-row">
              <label htmlFor="chat-temperature">temperature</label>
              <span className="field__hint">{tempNum.toFixed(2)}</span>
            </div>
            <div className="range-pair">
              <input
                type="range"
                min={0}
                max={2}
                step={0.05}
                value={tempNum}
                aria-label="Temperature slider"
                onChange={(e) => setTemperature(e.target.value)}
              />
              <input
                id="chat-temperature"
                type="number"
                min={0}
                max={2}
                step={0.05}
                value={temperature}
                onChange={(e) => setTemperature(e.target.value)}
              />
            </div>
          </div>

          <div className="dlg-sep" aria-hidden="true" />

          <div className="field-grid">
            <div className="field">
              <label htmlFor="chat-max-tokens">max tokens</label>
              <input
                id="chat-max-tokens"
                type="number"
                min={1}
                max={4096}
                step={1}
                value={maxTokens}
                onChange={(e) => setMaxTokens(e.target.value)}
              />
              {contextLength && (
                <span className="field__sub">engine context: {contextLength} tokens</span>
              )}
            </div>

            <div className="field">
              <label htmlFor="chat-seed">seed</label>
              <input
                id="chat-seed"
                type="number"
                step={1}
                placeholder="random"
                value={seedText}
                onChange={(e) => setSeedText(e.target.value)}
              />
              <span className="field__sub">blank for random sampling</span>
            </div>
          </div>

          {error && (
            <div className="inline-alert" role="alert">
              {error}
            </div>
          )}

          <div className="dlg-sep" aria-hidden="true" />

          <div className="dialog-foot">
            <button type="button" className="btn btn--ghost" onClick={handleReset} disabled={saving}>
              <span>reset</span>
            </button>
            <div className="dialog-foot__right">
              <button type="button" className="btn btn--outline" onClick={onClose} disabled={saving}>
                Cancel
              </button>
              <button type="submit" className="btn btn--primary" disabled={saving}>
                {saving ? 'saving…' : 'Save'}
              </button>
            </div>
          </div>
        </form>
      </div>
    </div>
  );
};

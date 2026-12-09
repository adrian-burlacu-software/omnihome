import React from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './App.tsx';
import { markEmbeddedRoot } from './lib/embed.ts';
import './styles.css';

const rootEl = document.getElementById('root');
if (!rootEl) {
  throw new Error('Missing #root mount element');
}

// Before the first paint: an embedded page lives under the native masthead, which owns the
// status-bar inset, so the stylesheet must not reserve that band a second time.
markEmbeddedRoot();

createRoot(rootEl).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
);

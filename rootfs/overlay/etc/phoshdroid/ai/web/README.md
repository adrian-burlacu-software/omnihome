# Omdroid Agent Local Chat Frontend

Offline static chat frontend for Omdroid Agent, served over loopback (`127.0.0.1:8081`) by
`rootfs/overlay/etc/phoshdroid/ai/qwen-demo-server.py`.

## Committed stack & versions

- `@assistant-ui/react`: `0.15.38` (MIT) — `useExternalStoreRuntime` + `AssistantRuntimeProvider`, `ThreadPrimitive`, `MessagePrimitive`, `ComposerPrimitive`, `ActionBarPrimitive`
- `react` / `react-dom`: `19.x` (MIT)
- `react-markdown` + `remark-gfm`: pure React Markdown rendering without `dangerouslySetInnerHTML`
- `lucide-react`: inline tree-shaken SVG icons (zero external icon fonts or CDNs)
- `vite` + `typescript`: static bundle built with `vite build --base=/`

No login, account, telemetry, remote font, CDN, or service worker machinery is included.
Chat history is owned exclusively by the local proxy (`/api/chats`); only the desktop
sidebar open state may use `localStorage` (guarded for Android WebView's `domStorageEnabled = false`).

## How to rebuild

Run inside `rootfs/overlay/etc/phoshdroid/ai/web/`:

```bash
npm ci
npm run typecheck
npm run build
```

`npm run build` cleans stale files in `assets/` and runs `vite build --base=/`, writing
`index.html` and `assets/*` directly into `rootfs/overlay/etc/phoshdroid/ai/web/`.
Commit the rebuilt `index.html`, `assets/*`, and `package-lock.json` (never commit `node_modules/`).

## Local dev preview against the proxy

```bash
# Terminal 1: start the local proxy
python3 ../qwen-demo-server.py --port 8081 --engine http://127.0.0.1:8080

# Terminal 2: start Vite dev server (proxies /api to 127.0.0.1:8081)
npm run dev
```

## APK & rootfs packaging

Both `app/build.gradle.kts` (`syncGuestOverlay`) and `rootfs/package-omarchy-rootfs.sh`
exclude `node_modules/` and build-time sources (`src/`, `scripts/`, `package*.json`,
`tsconfig.json`, `vite.config.ts`), shipping only `index.html`, `assets/*`, and `README.md`
into `/etc/phoshdroid/ai/web/` on device.

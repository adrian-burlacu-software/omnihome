// Run with: node docs/omarchy/tools/test-store-model.cjs
'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const model = {};
vm.createContext(model);
const file = path.resolve(
  __dirname,
  '../../../rootfs/overlay/etc/phoshdroid/omamobile/plugins/omdroid.store/StoreModel.js',
);
const source = fs.readFileSync(file, 'utf8').replace(/^\.pragma library\s*$/m, '');
vm.runInContext(source, model);

// Tabs
assert.equal(model.TABS.length, 6);
assert.deepEqual(
  Array.from(model.TABS, t => t.id),
  ['discover', 'browse', 'webapps', 'installed', 'updates', 'aur'],
);

// Protected packages
for (const pkg of ['omdroid-graphics-runtime', 'hyprland', 'aquamarine', 'quickshell', 'cage', 'mesa', 'pacman', 'glibc']) {
  assert.equal(model.isProtectedPackage(pkg), true, `${pkg} should be protected`);
  assert.equal(model.isProtectedPackage(pkg.toUpperCase()), true);
}
for (const pkg of ['firefox', 'neovim', 'btop', '']) {
  assert.equal(model.isProtectedPackage(pkg), false, `${pkg} should not be protected`);
}

// Byte formatting
assert.equal(model.formatBytes(0), '');
assert.equal(model.formatBytes(-5), '');
assert.equal(model.formatBytes(512), '512 B');
assert.equal(model.formatBytes(1536), '1.5 KB');
assert.equal(model.formatBytes(15 * 1024), '15 KB');
assert.equal(model.formatBytes(2.5 * 1024 * 1024), '2.5 MB');
assert.equal(model.formatBytes(1.25 * 1024 * 1024 * 1024), '1.3 GB');

// Source labels
assert.equal(model.sourceLabel({ kind: 'webapp' }), 'Web App');
assert.equal(model.sourceLabel({ repo: 'omarchy' }), 'Omarchy');
assert.equal(model.sourceLabel({ repo: 'extra' }), 'Arch ARM');
assert.equal(model.sourceLabel({ repo: 'core' }), 'Arch Core');
assert.equal(model.sourceLabel({ repo: 'aur' }), 'AUR (Build)');
assert.equal(model.sourceLabel({}), 'Package');

// CTA state transitions
assert.deepEqual(JSON.parse(JSON.stringify(model.ctaState({ id: 'firefox', installed: false }, null))), {
  action: 'install', label: 'Install', busy: false,
});
assert.deepEqual(JSON.parse(JSON.stringify(model.ctaState({ id: 'firefox', installed: true, desktopId: 'firefox' }, null))), {
  action: 'open', label: 'Open', busy: false,
});
assert.deepEqual(JSON.parse(JSON.stringify(model.ctaState({ id: 'ripgrep', installed: true, desktopId: '' }, null))), {
  action: 'installed', label: 'Installed', busy: false,
});
assert.deepEqual(JSON.parse(JSON.stringify(model.ctaState({ id: 'firefox', installed: true, hasUpdate: true, desktopId: 'firefox' }, null))), {
  action: 'update', label: 'Update', busy: false,
});
assert.deepEqual(JSON.parse(JSON.stringify(model.ctaState({ id: 'webapp:x', kind: 'webapp', installed: false }, null))), {
  action: 'webapp-install', label: 'Add', busy: false,
});
assert.deepEqual(
  JSON.parse(JSON.stringify(model.ctaState(
    { id: 'firefox', installed: false },
    { running: true, targetId: 'firefox', verbLabel: 'Installing…' },
  ))),
  { action: 'busy', label: 'Installing…', busy: true },
);

// Filtering & ranking
const sample = [
  { id: 'mpv', name: 'MPV', summary: 'Minimalist video player', category: 'media', featured: true },
  { id: 'vlc', name: 'VLC Media Player', summary: 'Multi-platform media player', category: 'media', featured: false },
  { id: 'firefox', name: 'Firefox', summary: 'Fast web browser', category: 'browsers', featured: true, installed: true },
  { id: 'btop', name: 'btop', summary: 'System monitor for video and cpu', category: 'utilities', featured: false },
];
assert.deepEqual(
  Array.from(model.filterItems(sample, { query: 'mpv' }), i => i.id),
  ['mpv'],
);
assert.deepEqual(
  Array.from(model.filterItems(sample, { query: 'video' }), i => i.id),
  ['mpv', 'btop'],
);
assert.deepEqual(
  Array.from(model.filterItems(sample, { category: 'media' }), i => i.id),
  ['mpv', 'vlc'],
);
assert.deepEqual(
  Array.from(model.filterItems(sample, { query: '', category: 'all' }), i => i.id),
  ['firefox', 'mpv', 'vlc', 'btop'],
);

// Web App validation
const okWa = model.validateWebApp('Fastmail', 'app.fastmail.com', 'mail-client');
assert.equal(okWa.ok, true);
assert.equal(okWa.name, 'Fastmail');
assert.equal(okWa.url, 'https://app.fastmail.com');
assert.equal(okWa.icon, 'mail-client');

for (const bad of [
  ['', 'https://example.com', ''],
  ['../evil', 'https://example.com', ''],
  ['a/b', 'https://example.com', ''],
  ['x'.repeat(81), 'https://example.com', ''],
  ['Bad\nName', 'https://example.com', ''],
  ['Good', '', ''],
  ['Good', 'https://bad url.com', ''],
  ['Good', 'https://example.com', 'bad icon'],
]) {
  assert.equal(model.validateWebApp(bad[0], bad[1], bad[2]).ok, false, `expected invalid: ${JSON.stringify(bad)}`);
}

// Streaming task state & log cap
let task = model.startTask('install', 'firefox', 'Firefox');
assert.equal(task.running, true);
assert.equal(task.verbLabel, 'Installing…');

task = model.applyStreamEvent(task, model.parseNdjsonLine('{"type":"phase","phase":"Downloading…","progress":40}'));
assert.equal(task.phase, 'Downloading…');
assert.equal(task.progress, 40);

task = model.applyStreamEvent(task, model.parseNdjsonLine('plain stdout fallback line'));
assert.equal(task.logs.length, 1);
assert.equal(task.logs[0], 'plain stdout fallback line');

for (let i = 0; i < 250; i++) {
  task = model.applyStreamEvent(task, { type: 'log', line: `line-${i}` });
}
assert.equal(task.logs.length, 200);
assert.equal(task.logs[task.logs.length - 1], 'line-249');

task = model.applyStreamEvent(task, { type: 'done', message: 'Installed firefox', desktopId: 'firefox' });
assert.equal(task.running, false);
assert.equal(task.ok, true);
assert.equal(task.progress, 100);
assert.equal(task.desktopId, 'firefox');

let errTask = model.startTask('remove', 'hyprland', 'Hyprland');
errTask = model.applyStreamEvent(errTask, { type: 'error', message: 'Protected package' });
assert.equal(errTask.running, false);
assert.equal(errTask.ok, false);
assert.equal(errTask.error, 'Protected package');

// Responsive grid columns
assert.equal(model.gridColumns(380), 1);
assert.equal(model.gridColumns(619), 1);
assert.equal(model.gridColumns(620), 2);
assert.equal(model.gridColumns(980), 2);
assert.equal(model.gridColumns(1060), 3);

console.log('Omdroid App Store model checks passed');

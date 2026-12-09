// Run with node docs/omarchy/tools/test-switcher-recents.cjs.
const assert = require('node:assert/strict');
const path = require('node:path');
const m = require(path.resolve(__dirname, '../../../rootfs/overlay/etc/phoshdroid/omamobile/plugins/omamobile.switcher/SwitcherModel.js'));

// The host's file.
const file = JSON.stringify({version: 1, updated: 9, granted: true, apps: [
  {id: 'org.mozilla.firefox-1', name: 'Firefox', icon: '/home/omarchy/.local/share/omnihome/android-icons/org.mozilla.firefox-1.png', lastUsed: 5000},
  {id: '../bad', name: 'x', icon: '/x', lastUsed: 1},
  {id: 'com.whatsapp-2', name: '', icon: 'relative.png', lastUsed: 3000},
  {id: 'com.whatsapp-2', name: 'dup', icon: '', lastUsed: 2000},
  {id: 'no-time', name: 'x', icon: '', lastUsed: 'soon'},
]});
const parsed = m.parseAndroidRecents(file);
assert.equal(parsed.granted, true);
assert.deepEqual(parsed.apps.map(a => a.id), ['org.mozilla.firefox-1', 'com.whatsapp-2']);
assert.equal(parsed.apps[0].icon, 'file:///home/omarchy/.local/share/omnihome/android-icons/org.mozilla.firefox-1.png');
assert.equal(parsed.apps[1].name, 'com.whatsapp-2');
assert.equal(parsed.apps[1].icon, '');
assert.equal(parsed.apps[0].android, true);
assert.deepEqual(m.parseAndroidRecents('nope'), {granted: null, apps: []});
assert.deepEqual(m.parseAndroidRecents('{"version":2,"granted":true}'), {granted: null, apps: []});
assert.equal(m.parseAndroidRecents('{"version":1,"granted":false,"apps":[]}').granted, false);

// Merged by time: a window active at 4000 sits between Firefox (5000) and WhatsApp (3000); windows
// not seen active since the shell started (at 1000) come after, in the compositor's order.
const term = {title: 'term'}, files = {title: 'files'}, editor = {title: 'editor'};
const times = new Map([[term, 4000]]);
const merged = m.mergeRecents([editor, term, files], w => times.get(w), parsed.apps, 1000, []);
assert.deepEqual(merged.map(x => x.title || x.id), ['org.mozilla.firefox-1', 'term', 'com.whatsapp-2', 'editor', 'files']);
// A card flicked away goes at once, before the host rewrites the file.
assert.deepEqual(m.mergeRecents([], () => 0, parsed.apps, 0, ['com.whatsapp-2']).map(x => x.id), ['org.mozilla.firefox-1']);

// The same card in a rebuilt list.
const again = m.parseAndroidRecents(file).apps;
assert.equal(m.indexOfItem(again, parsed.apps[1]), 1);
assert.equal(m.indexOfItem([editor, term], term), 1);
assert.equal(m.indexOfItem([editor], {title: 'term'}), -1);
assert.equal(m.indexOfItem([editor], null), -1);
console.log('switcher recents: ok');

// The desktop's launch log, the fallback list.
const entries = {'org.mozilla.firefox-1': {name: 'Firefox (Android)'}, 'com.work-9': {name: 'Mail (Android, Work)'}};
const log = 'org.mozilla.firefox-1 1000\ncom.work-9 3000\ngone-app 4000\nbad line\n../x 5000\norg.mozilla.firefox-1 2000\n';
const launched = m.parseLaunchLog(log, id => entries[id] || null, '/icons');
assert.deepEqual(launched.map(a => [a.id, a.name, a.lastUsed]), [['com.work-9', 'Mail', 3000], ['org.mozilla.firefox-1', 'Firefox', 2000]]);
assert.equal(launched[1].icon, 'file:///icons/org.mozilla.firefox-1.png');
assert.deepEqual(m.parseLaunchLog('', () => null, '/i'), []);
console.log('switcher launch log: ok');

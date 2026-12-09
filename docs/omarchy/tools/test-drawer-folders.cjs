// Run with node docs/omarchy/tools/test-drawer-folders.cjs.
const assert = require('node:assert/strict');
const path = require('node:path');
const m = require(path.resolve(__dirname, '../../../rootfs/overlay/etc/phoshdroid/omamobile/plugins/omamobile.launcher/FolderModel.js'));

// Reading: junk is an empty state; duplicate apps and ids are dropped; nextId stays ahead.
assert.deepEqual(m.parse('nope'), m.empty());
assert.deepEqual(m.parse('{"version":2,"folders":[]}'), m.empty());
const s0 = m.parse(JSON.stringify({version: 1, nextId: 1, folders: [
  {id: 'f4', name: '  Work\n', apps: ['a', 'b', 'a']},
  {id: 'f4', name: 'dup', apps: []},
  {id: 'x', name: 'bad id', apps: []},
  {id: 'f2', name: '', apps: ['b', 'c']},
]}));
assert.deepEqual(s0.folders, [{id: 'f4', name: 'Work', apps: ['a', 'b']}, {id: 'f2', name: 'Folder', apps: ['c']}]);
assert.equal(s0.nextId, 5);
assert.deepEqual(m.parse(m.serialize(s0)), s0);

// Arranging: folders first with their installed apps, then loose apps.
const entries = ['a', 'b', 'c', 'd'].map(id => ({id}));
const rows = m.arrange(s0, entries, e => e.id);
assert.deepEqual(rows.map(r => r.kind === 'folder' ? r.name + ':' + r.apps.map(e => e.id).join('') : r.entry.id), ['Work:ab', 'Folder:c', 'd']);
assert.deepEqual(m.arrange(m.parse(JSON.stringify({version: 1, folders: [{id: 'f1', name: 'Gone', apps: ['zz']}]})), entries, e => e.id)
  .map(r => r.kind), ['folder', 'app', 'app', 'app', 'app']);

// Editing moves an app out of any other folder; nothing is changed in place.
const c = m.create(s0, 'New', ['a', 'd']);
assert.equal(c.id, 'f5');
assert.deepEqual(m.find(c.state, 'f4').apps, ['b']);
assert.deepEqual(m.find(c.state, 'f5').apps, ['a', 'd']);
assert.deepEqual(m.find(s0, 'f4').apps, ['a', 'b']);
assert.equal(m.folderOf(c.state, 'd'), 'f5');
assert.equal(m.folderOf(c.state, 'zz'), '');
const added = m.add(c.state, 'f2', ['b']);
assert.deepEqual(m.find(added, 'f2').apps, ['c', 'b']);
assert.deepEqual(m.find(added, 'f4').apps, []);
assert.equal(m.add(c.state, 'f99', ['b']), c.state);
// The picker's Done keeps the old order for apps that stay, new ones after.
const set = m.setApps(added, 'f2', ['b', 'a', 'c']);
assert.deepEqual(m.find(set, 'f2').apps, ['c', 'b', 'a']);
assert.deepEqual(m.find(set, 'f5').apps, ['d']);
assert.deepEqual(m.find(m.remove(set, 'f2', 'c'), 'f2').apps, ['b', 'a']);
assert.equal(m.find(m.rename(set, 'f2', 'Games'), 'f2').name, 'Games');
assert.equal(m.find(m.rename(set, 'f2', 'x'.repeat(99)), 'f2').name.length, 40);
assert.equal(m.find(m.drop(set, 'f2'), 'f2'), null);
assert.equal(m.isAndroid('omnihome-android-com.x-1'), true);
assert.equal(m.isAndroid('foot'), false);
console.log('drawer folders: ok');

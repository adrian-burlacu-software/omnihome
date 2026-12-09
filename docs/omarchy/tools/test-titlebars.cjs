// Run with node docs/omarchy/tools/test-titlebars.cjs.
const assert = require('node:assert/strict');
const path = require('node:path');
const m = require(path.resolve(__dirname, '../../../rootfs/overlay/etc/phoshdroid/omamobile/plugins/omnihome.windows/TitlebarModel.js'));

const screen = {w: 540, h: 1058};
const ws = id => ({id, name: String(id)});
const clients = [
  {address: '0xa', at: [0, 28], size: [540, 971], floating: false, workspace: ws(1), title: 'Foot', class: 'foot', mapped: true},
  {address: '0xb', at: [40, 300], size: [400, 500], floating: true, workspace: ws(1), title: 'Dialog', class: 'zenity'},
  {address: '0xc', at: [0, 0], size: [540, 1058], fullscreen: 2, workspace: ws(1)},
  {address: '0xd', at: [0, 28], size: [540, 971], workspace: ws(2)},
  {address: '0xe', at: [0, 28], size: [540, 971], hidden: true, workspace: ws(1)},
  {address: '0xf', at: [0, 0], size: [0, 0], workspace: ws(1)},
];
assert.deepEqual(m.windowsOn(clients, 1).map(w => w.address), ['0xa', '0xb']);
assert.equal(m.windowsOn(clients, 1)[1].floating, true);
assert.equal(m.windowsOn(clients, 1)[0].appId, 'foot');

// The work area is what a lone tiled window fills; otherwise the screen less the strip and reserved edges.
assert.deepEqual(m.workArea(clients, screen, 28, [0, 0, 0, 0]), {x: 0, y: 28, w: 540, h: 971});
assert.deepEqual(m.workArea([], screen, 28, [0, 0, 0, 59]), {x: 0, y: 28, w: 540, h: 971});

// Handles sit in the strip above a window, or inside one at the very top.
assert.deepEqual(m.handleRect({x: 0, y: 28, w: 540, h: 971}, 28, 120, 48, false), {x: 210, y: 0, w: 120, h: 28});
assert.deepEqual(m.handleRect({x: 0, y: 28, w: 540, h: 971}, 28, 120, 48, true), {x: 0, y: 0, w: 540, h: 48});
assert.deepEqual(m.handleRect({x: 10, y: 5, w: 80, h: 50}, 28, 120, 48, false), {x: 10, y: 5, w: 80, h: 28});

// Dragging keeps a reachable part of the window on screen, and below the strip.
const start = {x: 40, y: 300, w: 400, h: 500};
assert.deepEqual(m.dragPos(start, 10, -20, screen, 28), {x: 50, y: 280});
assert.deepEqual(m.dragPos(start, -2000, -2000, screen, 28), {x: 64 - 400, y: 28});
assert.deepEqual(m.dragPos(start, 2000, 2000, screen, 28), {x: 540 - 64, y: 1058 - 64});

// Letting go at an edge snaps.
assert.equal(m.snapTarget(270, 10, screen), 'top');
assert.equal(m.snapTarget(5, 500, screen), 'left');
assert.equal(m.snapTarget(535, 500, screen), 'right');
assert.equal(m.snapTarget(270, 500, screen), '');
const area = {x: 0, y: 28, w: 540, h: 971};
assert.deepEqual(m.snapRect('left', area), {x: 0, y: 28, w: 270, h: 971});
assert.deepEqual(m.snapRect('right', area), {x: 270, y: 28, w: 270, h: 971});
assert.equal(m.snapRect('', area), null);

// A tiled window pulled loose floats under the finger, inside the work area.
const f = m.floatRect(area, 270, 14, 28);
assert.equal(f.w, 464); assert.equal(f.h, 680);
assert.equal(f.x, 38); assert.equal(f.y, 28);
assert.equal(m.floatRect(area, 0, 900, 28).x, 0);
assert.equal(m.floatRect(area, 270, 900, 28).y, 28 + 971 - 680);
assert.deepEqual(m.fullscreenOn(clients, 1), ['0xc']);
assert.deepEqual(m.fullscreenOn(clients, 2), []);
assert.equal(m.noWindow(''), true);
assert.equal(m.noWindow(','), true);
assert.equal(m.noWindow('5b3c1a40'), false);
assert.equal(m.recordHasField('1 0 13\n'), true);
assert.equal(m.recordHasField('1'), true);
assert.equal(m.recordHasField('0\n'), false);
assert.equal(m.recordHasField(''), false);
assert.equal(m.recordHasField('10 0'), false);
assert.ok(m.NO_KEYBOARD_LAYERS.includes('omarchy-menu'));
assert.deepEqual(m.withLayer([], 'omarchy-menu', true), ['omarchy-menu']);
assert.deepEqual(m.withLayer(['omarchy-menu'], 'omarchy-menu', true), ['omarchy-menu']);
assert.deepEqual(m.withLayer(['omarchy-menu'], 'omarchy-menu', false), []);
assert.deepEqual(m.withLayer(undefined, 'omarchy-menu', false), []);
console.log('titlebars: ok');

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const html = fs.readFileSync(path.join(__dirname, '../main/assets/control.html'), 'utf8');
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];
const elements = new Map();

function element(id) {
  if (!elements.has(id)) {
    const classes = new Set();
    elements.set(id, {
      checked: false,
      disabled: false,
      textContent: '',
      className: '',
      dataset: {},
      setAttribute(name, value) { this[name] = value; },
      focus() { page.document.activeElement = this; },
      listeners: {},
      addEventListener(name, fn) { this.listeners[name] = fn; },
      scrollTop: 0,
      clientHeight: 100,
      scrollHeight: 500,
      classList: {
        toggle(name, value) { value ? classes.add(name) : classes.delete(name); },
        contains(name) { return classes.has(name); },
      },
    });
  }
  return elements.get(id);
}

const documentListeners = {};
const page = vm.createContext({
  document: {
    getElementById: element,
    activeElement: null,
    documentElement: { dataset: {} },
    addEventListener(name, fn) { documentListeners[name] = fn; },
  },
});
vm.runInContext(script, page);

// D-pad scrolling of the log: scroll while there is room, release the key at either end.
{
  const log = element('log');
  const press = (keyCode) => { let prevented = false; log.listeners.keydown({ keyCode, preventDefault() { prevented = true; } }); return prevented; };
  assert.equal(press(38), false, 'up at the top leaves the key for focus movement');
  assert.equal(press(40), true);
  assert.equal(log.scrollTop, 60);
  assert.equal(press(38), true);
  assert.equal(log.scrollTop, 0);
  log.scrollTop = 400;
  assert.equal(press(40), false, 'down at the bottom leaves the key for focus movement');
  assert.equal(press(13), false, 'other keys are ignored');
  log.scrollTop = 0;
}

// With nothing focused, a state change must give the Start/Stop button D-pad focus; an existing focus is kept.
page.onServerStateChanged(false, false);
assert.equal(page.document.activeElement, element('btnServer'));
page.document.activeElement = element('toggleSd');
page.onServerStateChanged(true, false);
assert.equal(page.document.activeElement, element('toggleSd'));
page.document.activeElement = null;
page.onServerStateChanged(false, true);
assert.equal(page.document.activeElement, null);

for (const running of [false, true]) {
  for (const busy of [false, true]) {
    for (const storage of [false, true]) {
      page.onStorageStateChanged(storage, storage ? '/storage/emulated/0' : '/storage/emulated/0/Download');
      page.onServerStateChanged(running, busy);
      assert.equal(element('toggleSd').checked, storage);
      assert.equal(element('toggleSd').disabled, running || busy);
      assert.equal(element('btnFolder').disabled, running || busy || storage);
      assert.equal(element('btnServer').disabled, busy);
      assert.equal(element('btnServer').textContent, running ? 'Stop' : 'Start');
      assert.equal(element('pathValue').textContent, storage ? '/storage/emulated/0' : '/storage/emulated/0/Download');
      assert.equal(element('btnFolder')['aria-label'], 'Change shared folder: ' + element('pathValue').textContent);
      assert.equal(element('statusText').textContent, busy ? (running ? 'Stopping...' : 'Starting...') : running ? 'Running on :3006' : 'Stopped');
    }
  }
}

for (const storage of [false, true]) {
  page.onStorageStateChanged(storage, storage ? '/storage/emulated/0' : '/storage/emulated/0/Download');
  page.onServerStateChanged(true, false);
  page.onServerStateChanged(false, false);
  assert.equal(element('toggleSd').checked, storage);
  assert.equal(element('toggleSd').disabled, false);
  assert.equal(element('btnFolder').disabled, storage);
  assert.equal(element('btnServer').textContent, 'Start');
}

page.onStorageStateChanged(false, null);
assert.equal(element('pathValue').textContent, 'Choose a folder');
assert.equal(element('btnFolder')['aria-label'], 'Choose a shared folder');
assert.equal(element('btnFolder').disabled, false);

page.onStorageStateChanged(false, '/storage/emulated/0/Download', 'Choose a folder on internal storage.');
assert.equal(element('storageNote').textContent, 'Choose a folder on internal storage.');
assert.equal(element('pathValue').textContent, '/storage/emulated/0/Download');
page.onStorageStateChanged(false, '/storage/emulated/0/Download', null);
assert.equal(element('storageNote').textContent, '');
page.onStorageStateChanged(false, null, null, false);
assert.equal(element('btnFolder').hidden, false);
assert.equal(element('btnFolder').disabled, true);
assert.equal(element('pathValue').textContent, 'No folder selected');
page.onStorageStateChanged(false, null, null, true);
assert.equal(element('btnFolder').hidden, false);
assert.equal(element('btnFolder').disabled, false);

const actions = [];
page.Android = {
  openFolderPicker() { actions.push('folder'); },
  onToggleSd(checked) { actions.push(checked); },
};
page.onServerStateChanged(false, false);
page.onStorageStateChanged(false, null, null, true);
page.openFolderPicker();
page.onStorageStateChanged(false, null, null, true);
assert.equal(element('pathValue').textContent, 'Choose a folder');
page.onStorageStateChanged(false, '/storage/emulated/0/Download/QH', null, true);
page.openFolderPicker();
page.onStorageStateChanged(false, '/storage/emulated/0/Download/QH', null, true);
assert.equal(element('pathValue').textContent, '/storage/emulated/0/Download/QH');
page.onToggleSd(true);
page.onStorageStateChanged(true, '/storage/emulated/0', null, true);
assert.equal(element('toggleSd').checked, true);
assert.equal(element('btnFolder').disabled, true);
page.onToggleSd(false);
page.onStorageStateChanged(false, null, null, true);
assert.equal(element('pathValue').textContent, 'Choose a folder');
assert.deepEqual(actions, ['folder', 'folder', true, false]);
page.onServerStateChanged(true, false);
page.onStorageStateChanged(false, '/storage/emulated/0/<folder>');
assert.equal(element('pathValue').textContent, '/storage/emulated/0/<folder>');
assert.equal(element('btnFolder').disabled, true);

// Back key: handled by the page only when a key (D-pad) moved focus into the log; touch keeps the normal Back.
{
  const calls = [];
  page.Android = { setBackToControls(on) { calls.push(on); } };
  const log = element('log');
  const input = () => page.document.documentElement.dataset.input;
  assert.equal(input(), 'keys', 'without a touch screen (a TV box) the focus highlight is on from the start');
  documentListeners.touchstart();
  assert.equal(input(), 'touch', 'a tap switches the highlight off');
  documentListeners.keydown();
  assert.equal(input(), 'keys', 'a key switches it back on');
  documentListeners.touchstart();
  documentListeners.focusin({ target: log });
  documentListeners.keydown();
  documentListeners.focusin({ target: log });
  documentListeners.focusin({ target: element('btnServer') });
  documentListeners.touchstart();
  documentListeners.focusin({ target: log });
  assert.deepEqual(calls, [false, true, false, false]);
  element('btnServer').disabled = true;
  page.focusServerButton();
  assert.equal(calls.at(-1), false, 'a disabled Start/Stop cannot take focus, so Back must exit normally');
  element('btnServer').disabled = false;
  page.focusServerButton();
  assert.equal(page.document.activeElement, element('btnServer'));

  const entries = [];
  page.onLogEntry = (text) => entries.push(text);
  page.onLogHistory(['first', 'second']);
  assert.deepEqual(entries, ['first', 'second']);
}

// A device with a touch screen (asked from the app) starts in touch mode and takes no initial focus.
{
  const documentElement = { dataset: {} };
  const phone = vm.createContext({
    Android: { hasTouchScreen: () => true },
    document: { getElementById: element, activeElement: null, documentElement, addEventListener() {} },
  });
  vm.runInContext(script, phone);
  page.document.activeElement = null;
  phone.onServerStateChanged(false, false);
  assert.equal(documentElement.dataset.input, 'touch');
  assert.equal(page.document.activeElement, null, 'no automatic focus on a phone');
}

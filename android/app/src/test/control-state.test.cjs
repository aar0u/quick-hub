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
      classList: {
        toggle(name, value) { value ? classes.add(name) : classes.delete(name); },
        contains(name) { return classes.has(name); },
      },
    });
  }
  return elements.get(id);
}

const page = vm.createContext({ document: { getElementById: element } });
vm.runInContext(script, page);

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
      assert.equal(element('pathLabel').textContent, storage ? 'SD Card' : 'Shared folder');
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

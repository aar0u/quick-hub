'use strict';

import assert from 'node:assert/strict';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { after, before, test } from 'node:test';

// Requests must not read or write outside the shared folder. SharedFolderTest.kt in backend-kotlin has the same cases.
const temp = fs.mkdtempSync(path.join(os.tmpdir(), 'quick-hub-'));
const share = path.join(temp, 'share');
const outsideDirs = ['..', '../', 'sub/../..', '../share-other', '../new', 'a\0'];
let server;

before(async () => {
  fs.mkdirSync(path.join(share, 'sub'), { recursive: true });
  fs.writeFileSync(path.join(share, 'sub/inside.txt'), 'inside');
  fs.writeFileSync(path.join(temp, 'secret.txt'), 'SECRET');
  // Shares the prefix of the shared folder's name.
  fs.mkdirSync(path.join(temp, 'share-other'));
  fs.writeFileSync(path.join(temp, 'share-other/secret.txt'), 'SECRET');

  // config.js reads the shared folder from the command line when it is first imported.
  process.argv[2] = share;
  const { app } = await import('../src/app.js');
  server = app.listen(0, '127.0.0.1');
  await new Promise((resolve) => server.once('listening', resolve));
});

after(() => {
  server.closeAllConnections();
  server.close();
  fs.rmSync(temp, { recursive: true });
});

// Not fetch(), which resolves ".." in the URL before sending it.
function request(urlPath, { headers, body } = {}) {
  return new Promise((resolve, reject) => {
    const options = { host: '127.0.0.1', port: server.address().port, path: urlPath, headers, method: body ? 'POST' : 'GET' };
    const req = http.request(options, async (res) => {
      let text = '';
      for await (const chunk of res) text += chunk;
      resolve({ status: res.statusCode, text });
    });
    req.on('error', reject);
    req.end(body);
  });
}

const post = (urlPath, fields) =>
  request(urlPath, { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(fields) });

const upload = async (dirname, filename) => {
  const headers = {
    'X-File-Metadata': encodeURIComponent(JSON.stringify({ dirname, filename, overwrite: true })),
    'Content-Type': 'multipart/form-data; boundary=BB',
  };
  const body = '--BB\r\nContent-Disposition: form-data; name="files"; filename="x"\r\n\r\nuploaded\r\n--BB--\r\n';
  return (await request('/file/add', { headers, body })).status;
};

const outsideFiles = () =>
  fs
    .readdirSync(temp, { recursive: true })
    .filter((name) => name.split(path.sep)[0] !== 'share' && fs.statSync(path.join(temp, name)).isFile())
    .map((name) => [name, fs.readFileSync(path.join(temp, name), 'utf8')]);

test('list and check reject folders outside', async () => {
  for (const dirname of outsideDirs) {
    assert.equal((await post('/file/list', { dirname })).status, 400, `list ${dirname}`);
    const check = await post('/file/check', { dirname, filename: 'secret.txt' });
    assert.equal(check.status, 400, `check ${dirname}`);
    assert.doesNotMatch(check.text, /already exists/, `check ${dirname}`);
  }
  assert.doesNotMatch((await post('/file/check', { filename: '../secret.txt' })).text, /already exists/);
  // An absolute path stays below the shared folder instead of replacing it.
  assert.doesNotMatch((await post('/file/list', { dirname: temp })).text, /secret/);
});

test('upload writes nothing outside', async () => {
  const filesBefore = outsideFiles();
  for (const dirname of outsideDirs) {
    assert.equal(await upload(dirname, 'secret.txt'), 400, `upload ${dirname}`);
  }
  assert.equal(await upload('', '..'), 400);
  assert.equal(await upload('', '../base-name.txt'), 200);
  assert.ok(fs.existsSync(path.join(share, 'base-name.txt')));
  assert.deepEqual(outsideFiles(), filesBefore);
});

test('get serves nothing outside', async () => {
  const paths = ['../secret.txt', '%2e%2e/secret.txt', '..%2fsecret.txt', 'sub/../../secret.txt', '..%5csecret.txt'];
  const urls = paths.flatMap((name) => [`/file/${name}`, `/${name}`, `/js/../${name}`]);
  for (const url of [...urls, `/file/${temp}/secret.txt`]) {
    const { status, text } = await request(url);
    assert.equal(status, 404, url);
    assert.doesNotMatch(text, /SECRET/, url);
  }
});

test('overwriting keeps permissions and symlinks', { skip: process.platform === 'win32' }, async () => {
  const real = path.join(share, 'sub/private.txt');
  const link = path.join(share, 'link.txt');
  fs.writeFileSync(real, 'old');
  fs.chmodSync(real, 0o600);
  fs.symlinkSync('sub/private.txt', link);

  assert.equal(await upload('', 'link.txt'), 200);
  assert.ok(fs.lstatSync(link).isSymbolicLink());
  assert.equal(fs.readFileSync(real, 'utf8'), 'uploaded');
  assert.equal(fs.statSync(real).mode & 0o777, 0o600);
});

test('paths inside still work', async () => {
  assert.match((await post('/file/list', { dirname: 'sub' })).text, /inside\.txt/);
  assert.deepEqual(await request('/file/sub/inside.txt'), { status: 200, text: 'inside' });
  assert.equal(await upload('sub/new', '..dots.txt'), 200);
  assert.ok(fs.existsSync(path.join(share, 'sub/new/..dots.txt')));
});

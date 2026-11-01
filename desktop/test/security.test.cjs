const {test} = require('node:test');
const assert = require('node:assert/strict');
const {pathToFileURL} = require('node:url');
const path = require('node:path');
const {isWorkbench, isSplash, withDesktopToken} = require('../src/security.cjs');

test('native bridge trusts only exact workbench origin and entry document', () => {
    const origin = 'http://127.0.0.1:12345';
    assert.ok(isWorkbench(`${origin}/?host=desktop`, origin));
    assert.ok(isWorkbench(`${origin}/index.html#/admin`, origin));
    for (const url of ['http://127.0.0.1:12346/', 'http://localhost:12345/', `${origin}/api/files/read`, 'https://example.com/', 'about:blank', 'not a URL']) assert.equal(isWorkbench(url, origin), false);
    assert.equal(isWorkbench(`${origin}/`, undefined), false);
    const splash = path.resolve(__dirname, '../src/splash.html');
    assert.ok(isSplash(pathToFileURL(splash).href, splash));
    assert.equal(isSplash(pathToFileURL(`${splash}.other`).href, splash), false);
});

test('process token is limited to owned requests, strips forged headers on other origins', () => {
    const origin = 'http://127.0.0.1:12345';
    const request = {url: `${origin}/api/health`, requestHeaders: {'X-Desktop-Token': 'forged', 'x-desktop-token': 'forged', Accept: 'application/json'}, webContentsId: 7};
    assert.deepEqual(withDesktopToken(request, origin, 'secret', 7), {Accept: 'application/json', 'X-Desktop-Token': 'secret'});
    for (const untrusted of [{...request, url: 'https://example.com/'}, {...request, webContentsId: -1}]) assert.deepEqual(withDesktopToken(untrusted, origin, 'secret', 7), {Accept: 'application/json'});
    assert.equal(request.requestHeaders['X-Desktop-Token'], 'forged');
});

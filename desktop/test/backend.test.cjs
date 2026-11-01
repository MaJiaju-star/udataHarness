const {test} = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const {once} = require('node:events');
const {availablePort, health, Backend} = require('../src/backend.cjs');

test('health verifies protocol, application identity and process token', async t => {
    const server = http.createServer((request, response) => {
        if (request.headers['x-desktop-token'] !== 'test-token') { response.writeHead(401); response.end('{}'); return; }
        response.end(JSON.stringify({data: {name: 'UData Harness', protocolVersion: 1}}));
    });
    server.listen(0, '127.0.0.1'); await once(server, 'listening');
    t.after(() => server.close());
    const port = server.address().port;
    await health(`http://127.0.0.1:${port}`, 'test-token');
    await assert.rejects(health(`http://127.0.0.1:${port}`, 'wrong-token'));
    await assert.rejects(availablePort(port), /被占用/);
});

test('unrelated HTTP service is not accepted as the bundled backend', async t => {
    const server = http.createServer((_request, response) => response.end('{"data":{"name":"Other app","protocolVersion":1}}'));
    server.listen(0, '127.0.0.1'); await once(server, 'listening'); t.after(() => server.close());
    await assert.rejects(health(`http://127.0.0.1:${server.address().port}`, 'anything'), /Unexpected backend/);
});

test('missing packaged runtime fails before starting a process', async () => {
    const backend = new Backend({resources: 'missing-resources', userData: 'unused'});
    await assert.rejects(backend.start(), /缺少内置 Java/);
    await backend.stop();
    assert.equal(backend.child, null);
});

const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const {execFile} = require('node:child_process');
const {once} = require('node:events');
const {Backend, health} = require('../src/backend.cjs');

function fixture(t) {
    const userData = fs.mkdtempSync(path.join(os.tmpdir(), 'udata-runtime-test-'));
    const backend = new Backend({resources: path.resolve(__dirname, '../resources'), userData, timeout: 30000});
    t.after(() => backend.stop());
    return backend;
}

test('bundled Java binds loopback, requires credential and exits with its owner', async t => {
    const backend = fixture(t);
    const {origin, port} = await backend.start();
    await health(origin, backend.token);
    const status = await new Promise((resolve, reject) => http.get(`${origin}/api/health`, response => {response.resume(); resolve(response.statusCode);}).on('error', reject));
    assert.equal(status, 401);
    if (process.platform === 'win32') {
        const output = await new Promise((resolve, reject) => execFile('netstat.exe', ['-ano', '-p', 'tcp'], {windowsHide: true}, (error, stdout) => error ? reject(error) : resolve(stdout)));
        const listeners = output.split(/\r?\n/).map(line => line.trim().split(/\s+/)).filter(parts => parts[3] === 'LISTENING' && Number(parts[4]) === backend.child.pid);
        assert.ok(listeners.some(parts => parts[1] === `127.0.0.1:${port}`));
        assert.ok(listeners.every(parts => parts[1].startsWith('127.0.0.1:')), 'No public listener');
    }
    await backend.stop();
    assert.notEqual(backend.child.exitCode, null);
    await assert.rejects(health(origin, backend.token));
});

test('desktop parent pipe EOF exits Java even without an explicit stop command', async t => {
    const backend = fixture(t);
    await backend.start();
    const exited = once(backend.child, 'exit');
    backend.child.stdin.end();
    let timer;
    try {
        const result = await Promise.race([exited, new Promise((_resolve, reject) => {timer = setTimeout(() => reject(new Error('Parent EOF did not stop Java')), 15000);})]);
        assert.equal(result[0], 0);
    } finally { clearTimeout(timer); }
});

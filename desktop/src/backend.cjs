const {spawn} = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');
const net = require('node:net');
const http = require('node:http');
const {randomBytes} = require('node:crypto');
const {EventEmitter} = require('node:events');

function health(origin, token) {
    return new Promise((resolve, reject) => {
        const request = http.get(`${origin}/api/health`, {headers: {'X-Desktop-Token': token}, timeout: 1500}, response => {
            let body = '';
            response.on('data', chunk => { if (body.length < 32768) body += chunk; });
            response.on('end', () => {
                try {
                    const result = JSON.parse(body);
                    if (response.statusCode !== 200 || result.data?.name !== 'UData Harness' || result.data?.protocolVersion !== 1) throw new Error('Unexpected backend');
                    resolve();
                } catch (error) { reject(error); }
            });
        });
        request.on('timeout', () => request.destroy(new Error('Health check timeout')));
        request.on('error', reject);
    });
}

function availablePort(preferred = 0) {
    return new Promise((resolve, reject) => {
        const server = net.createServer();
        server.once('error', () => reject(new Error(`本地端口 ${preferred} 被占用，请关闭占用程序后重试。`)));
        server.listen(preferred, '127.0.0.1', () => {
            const port = server.address().port;
            server.close(() => resolve(port));
        });
    });
}

class Backend extends EventEmitter {
    constructor({resources, userData, preferredPort = 0, timeout = 60000}) {
        super();
        Object.assign(this, {resources, userData, preferredPort, timeout});
        this.token = randomBytes(32).toString('hex');
        this.child = null;
        this.stopping = false;
    }
    async start() {
        const java = path.join(this.resources, 'runtime', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
        const jar = path.join(this.resources, 'backend', 'udata-harness.jar');
        if (!fs.existsSync(java) || !fs.existsSync(jar)) throw new Error('缺少内置 Java 或后端文件。请运行 npm run prepare:resources，或重新安装应用。');
        const port = await availablePort(this.preferredPort);
        this.origin = `http://127.0.0.1:${port}`;
        const working = path.join(this.userData, 'service');
        fs.mkdirSync(working, {recursive: true});
        const logs = path.join(this.userData, 'logs');
        fs.mkdirSync(logs, {recursive: true});
        this.logPath = path.join(logs, 'backend.log');
        if (fs.existsSync(this.logPath) && fs.statSync(this.logPath).size > 5 * 1024 * 1024) fs.renameSync(this.logPath, `${this.logPath}.previous`);
        this.log = fs.createWriteStream(this.logPath, {flags: 'a'});
        // No token in command line, URL, renderer or log.
        const commandShell = process.env.SOLON_AI_CLI_SHELL || (process.platform === 'win32' ? 'powershell' : 'bash');
        this.child = spawn(java, ['-Xms64m', '-Xmx512m', '-XX:ParallelGCThreads=2', '-Dfile.encoding=UTF-8', `-Dsolon.ai.cli.shell=${commandShell}`, '-jar', jar,
            `--server.host=127.0.0.1`, `--server.port=${port}`, `--agent.data-dir=${path.join(this.userData, 'data')}`,
            `--agent.workspace=${path.join(this.userData, 'workspace')}`], {
            cwd: working, windowsHide: true, detached: process.platform !== 'win32',
            env: {...process.env, UDATA_DESKTOP_TOKEN: this.token}, stdio: ['pipe', 'pipe', 'pipe']
        });
        let failure;
        this.child.on('error', error => { failure = error; });
        const redact = chunk => this.log?.write(chunk.toString().split(this.token).join('[redacted]'));
        this.child.stdout.on('data', redact);
        this.child.stderr.on('data', redact);
        this.child.once('exit', (code, signal) => {
            failure = new Error(`本地服务已退出（${code ?? signal}）。请查看日志后重试。`);
            this.log?.end();
            if (!this.stopping) this.emit('crash', failure);
        });
        const deadline = Date.now() + this.timeout;
        while (Date.now() < deadline) {
            if (failure) throw failure;
            if (this.stopping) throw new Error('启动已取消');
            try { await health(this.origin, this.token); return {origin: this.origin, port}; }
            catch { await new Promise(resolve => setTimeout(resolve, 300)); }
        }
        await this.stop();
        throw new Error('本地服务启动超时，请查看日志并重试。');
    }
    async stop() {
        this.stopping = true;
        const child = this.child;
        if (!child || child.exitCode !== null || !child.pid) return;
        // Terminate the owned process tree so MCP/LSP/shell children do not remain.
        await new Promise(resolve => {
            const timer = setTimeout(resolve, 8000);
            const finish = () => { clearTimeout(timer); resolve(); };
            child.once('exit', finish);
            if (process.platform === 'win32') {
                const killer = spawn('taskkill.exe', ['/PID', String(child.pid), '/T', '/F'], {windowsHide: true, stdio: 'ignore'});
                killer.on('error', () => { child.kill(); finish(); });
            } else {
                try { process.kill(-child.pid, 'SIGTERM'); } catch { finish(); }
            }
        });
        this.log?.end();
    }
}
module.exports = {Backend, availablePort, health};

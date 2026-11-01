// Explicit smoke mode only. Uses a local fake model, never a real API account.
const http = require('node:http');
const {once} = require('node:events');

module.exports = async webContents => {
    const stub = http.createServer((request, response) => {
        request.resume();
        request.on('end', () => {
            response.writeHead(200, {'Content-Type': 'text/event-stream'});
            for (const chunk of [
                {choices: [{index: 0, delta: {role: 'assistant', content: 'DESKTOP_STREAM_OK'}, finish_reason: null}]},
                {choices: [{index: 0, delta: {}, finish_reason: 'stop'}], usage: {prompt_tokens: 10, completion_tokens: 3, total_tokens: 13}}
            ]) response.write(`data: ${JSON.stringify({id: 'desktop-smoke', object: 'chat.completion.chunk', model: 'desktop-smoke', ...chunk})}\n\n`);
            response.end('data: [DONE]\n\n');
        });
    });
    stub.listen(0, '127.0.0.1'); await once(stub, 'listening');
    try {
        const url = `http://127.0.0.1:${stub.address().port}/v1/chat/completions`;
        return await webContents.executeJavaScript(`(async () => {
            const user = 'smoke-' + Date.now();
            const api = async (url, options = {}) => {
                const response = await fetch(url, {...options, headers: {'Content-Type': 'application/json', 'X-User-Id': user, ...options.headers}, signal: AbortSignal.timeout(20000)});
                const body = await response.json();
                if (!response.ok || body.code >= 400) throw new Error('Smoke API failed: ' + url + ' ' + JSON.stringify(body));
                return body.data;
            };
            const catalog = await api('/api/models', {method: 'POST', body: JSON.stringify({label: 'Smoke fixture', provider: 'openai', model: 'desktop-smoke', apiUrl: ${JSON.stringify(url)}, contextLength: 128000, enabled: true})});
            const model = catalog.models[0].id;
            const session = await api('/api/sessions', {method: 'POST', headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: new URLSearchParams({title: 'Desktop stream smoke', model})});
            const response = await fetch('/api/chat/stream', {method: 'POST', headers: {'Content-Type': 'application/json', 'X-User-Id': user}, body: JSON.stringify({sessionId: session.sessionId, prompt: 'Reply with the smoke result.'}), signal: AbortSignal.timeout(20000)});
            const stream = await response.text();
            if (!response.ok || !stream.includes('DESKTOP_STREAM_OK') || stream.includes('"type":"error"')) throw new Error('Desktop SSE smoke failed: ' + stream.slice(-1500));
            return {ok: true, session: Boolean(session.sessionId)};
        })()`);
    } finally { stub.closeAllConnections(); await new Promise(resolve => stub.close(resolve)); }
};

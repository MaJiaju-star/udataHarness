const path = require('node:path');
const {fileURLToPath} = require('node:url');

function isWorkbench(url, origin) {
    try { const parsed = new URL(url); return Boolean(origin) && parsed.origin === origin && ['/', '/index.html'].includes(parsed.pathname); }
    catch { return false; }
}
function isSplash(url, splashPath) {
    try { return new URL(url).protocol === 'file:' && path.resolve(fileURLToPath(url)) === path.resolve(splashPath); }
    catch { return false; }
}
function withDesktopToken(details, origin, token, webContentsId) {
    const headers = {...details.requestHeaders};
    for (const key of Object.keys(headers)) if (key.toLowerCase() === 'x-desktop-token') delete headers[key];
    if (origin && new URL(details.url).origin === origin && details.webContentsId === webContentsId) headers['X-Desktop-Token'] = token;
    return headers;
}
module.exports = {isWorkbench, isSplash, withDesktopToken};

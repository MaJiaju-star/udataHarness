const {app, BrowserWindow, Menu, Tray, nativeImage, nativeTheme, ipcMain, dialog, shell, Notification, screen} = require('electron');
const fs = require('node:fs');
const path = require('node:path');
const {execFile} = require('node:child_process');
const {Backend} = require('./backend.cjs');
const {isWorkbench, isSplash, withDesktopToken} = require('./security.cjs');

const smoke = process.env.UDATA_DESKTOP_SMOKE === '1';
if (smoke) app.setPath('userData', process.env.UDATA_DESKTOP_SMOKE_DATA || path.join(app.getPath('temp'), 'udata-desktop-smoke'));
const splashPath = path.join(__dirname, 'splash.html');
let window, tray, backend, origin, quitting = false, starting = false, quitPending = false;
let state = {};
const stateFile = () => path.join(app.getPath('userData'), 'desktop-state.json');

function saveState() {
    const temp = `${stateFile()}.tmp`;
    fs.writeFileSync(temp, JSON.stringify(state));
    fs.renameSync(temp, stateFile());
}
function icon() {
    const size = 32, pixels = Buffer.alloc(size * size * 4);
    for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) {
        const i = (y * size + x) * 4;
        const letter = ((x >= 8 && x <= 11) || (x >= 20 && x <= 23)) && y >= 7 && y <= 21 || y >= 21 && y <= 24 && x >= 10 && x <= 21;
        pixels[i] = letter ? 240 : 145; pixels[i + 1] = letter ? 255 : 144; pixels[i + 2] = letter ? 248 : 17; pixels[i + 3] = 255;
    }
    return nativeImage.createFromBitmap(pixels, {width: size, height: size});
}
function showWindow() { if (window.isMinimized()) window.restore(); window.show(); window.focus(); }
function action(value) { showWindow(); if (isWorkbench(window.webContents.getURL(), origin)) window.webContents.send('desktop:action', value); }
function guard(event, allowSplash = false) {
    const frame = event.senderFrame;
    if (event.sender !== window.webContents || frame !== window.webContents.mainFrame ||
        !(isWorkbench(frame.url, origin) || allowSplash && isSplash(frame.url, splashPath))) throw new Error('Untrusted desktop request');
}
async function openLogs() {
    const logs = path.join(app.getPath('userData'), 'logs');
    fs.mkdirSync(logs, {recursive: true});
    const error = await shell.openPath(logs);
    if (error) throw new Error(error);
}
function probe(command, args) {
    return new Promise(resolve => execFile(command, args, {windowsHide: true, timeout: 5000, maxBuffer: 16384}, (error, stdout, stderr) => {
        resolve({available: !error, version: !error ? (stdout || stderr).trim().split(/\r?\n/)[0].slice(0, 160) : '未检测到，可按项目需要安装'});
    }));
}
async function diagnostics() {
    const tools = await Promise.all([
        probe('git', ['--version']), probe('node', ['--version']), probe('python', ['--version']),
        probe(process.platform === 'win32' ? 'powershell.exe' : 'sh', process.platform === 'win32' ? ['-NoProfile', '-Command', '$PSVersionTable.PSVersion.ToString()'] : ['-c', 'echo sh'])
    ]);
    return {appVersion: app.getVersion(), java: '随应用内置', tools: Object.fromEntries(['Git', 'Node.js', 'Python', 'Shell'].map((name, i) => [name, tools[i]]))};
}
async function fail(error) {
    if (quitting || window.isDestroyed()) return;
    if (isWorkbench(window.webContents.getURL(), origin)) {
        // Keep editor buffers and conversation state alive while the service recovers.
        window.webContents.send('desktop:status', {error: true, message: error.message});
        if (!smoke) showWindow();
        return;
    }
    origin = undefined;
    await window.loadFile(splashPath);
    window.webContents.send('desktop:status', {error: true, message: error.message});
    if (!smoke) showWindow();
}
async function boot() {
    if (starting || quitting) return;
    starting = true;
    try {
        if (backend) await backend.stop();
        const resources = app.isPackaged ? process.resourcesPath : path.join(__dirname, '..', 'resources');
        backend = new Backend({resources, userData: app.getPath('userData'), preferredPort: state.port || 0});
        backend.on('crash', error => { if (!starting) fail(error).catch(console.error); });
        const result = await backend.start();
        if (quitting) return;
        origin = result.origin;
        state.port = result.port; saveState();
        if (!isWorkbench(window.webContents.getURL(), origin)) await window.loadURL(`${origin}/?host=desktop&userId=local`);
        window.webContents.send('desktop:status', {ready: true, message: '本地服务已就绪'});
        if (smoke) await runSmoke();
    } catch (error) {
        if (backend) await backend.stop();
        if (smoke) { console.error(error); await finishSmoke(1); }
        else await fail(error);
    } finally { starting = false; }
}
async function requestQuit() {
    if (quitPending || quitting) return;
    quitPending = true;
    try {
        const result = await dialog.showMessageBox(window, {type: 'question', title: '退出 UData Harness',
            message: '退出将停止本机任务和定时调度，未保存的编辑会丢失。', detail: '若希望任务继续运行，请关闭窗口，应用将保留在系统托盘。',
            buttons: ['继续运行', '退出应用'], defaultId: 0, cancelId: 0});
        if (result.response !== 1) return;
        quitting = true;
        await backend?.stop(); app.quit();
    } finally { quitPending = false; }
}
async function finishSmoke(code) { quitting = true; await backend?.stop(); app.exit(code); }
async function runSmoke() {
    const result = await window.webContents.executeJavaScript(`(async () => {
        const response = await fetch('/api/health');
        const health = await response.json();
        const models = await (await fetch('/api/models', {headers: {'X-User-Id': 'local'}})).json();
        const meta = await (await fetch('/api/meta', {headers: {'X-User-Id': 'local'}})).json();
        const diagnostics = await window.udataDesktop.diagnostics();
        return {health, models, meta, diagnostics, bridge: !!window.udataDesktop, node: typeof require};
    })()`);
    const status = await new Promise((resolve, reject) => require('node:http').get(`${origin}/api/health`, response => {response.resume(); resolve(response.statusCode);}).on('error', reject));
    if (status !== 401 || result.health.data?.protocolVersion !== 1 || result.node !== 'undefined' || !result.bridge || result.models.data?.models?.length !== 0 || !result.meta.data) throw new Error(`Desktop smoke failed: ${JSON.stringify(result)}`);
    const stream = await require('./smoke.cjs')(window.webContents);
    await new Promise(resolve => setTimeout(resolve, 1000));
    const chrome = await require('./chrome-smoke.cjs')(window, app.getPath('userData'));
    const screenshot = await window.webContents.capturePage();
    fs.writeFileSync(path.join(app.getPath('userData'), 'desktop-smoke.png'), screenshot.toPNG());
    fs.writeFileSync(path.join(app.getPath('userData'), 'smoke-result.json'), JSON.stringify({ok: true, unauthorizedStatus: status, bridge: result.bridge, node: result.node, models: result.models.data.models.length, meta: Boolean(result.meta.data), stream, chrome}));
    console.log('DESKTOP_SMOKE_OK', JSON.stringify({unauthorizedStatus: status, bridge: result.bridge, node: result.node, models: result.models.data.models.length, meta: Boolean(result.meta.data), stream, diagnostics: result.diagnostics}));
    await finishSmoke(0);
}

if (!app.requestSingleInstanceLock()) { app.quit(); }
else {
    app.on('second-instance', () => { if (window) showWindow(); });
    app.on('before-quit', event => { if (!quitting) { event.preventDefault(); requestQuit().catch(console.error); } });
    app.whenReady().then(async () => {
        app.setAppUserModelId('com.udata.harness.desktop');
        fs.mkdirSync(app.getPath('userData'), {recursive: true});
        try { state = JSON.parse(fs.readFileSync(stateFile(), 'utf8')); } catch { state = {}; }
        const area = screen.getPrimaryDisplay().workAreaSize;
        window = new BrowserWindow({width: Math.min(state.width || 1400, area.width), height: Math.min(state.height || 900, area.height),
            minWidth: 900, minHeight: 600, show: !smoke, backgroundColor: '#10151d', title: 'UData Harness', icon: icon(),
            titleBarStyle: 'hidden', titleBarOverlay: {color: '#10151d', symbolColor: '#e4e8f0', height: 40},
            webPreferences: {preload: path.join(__dirname, 'preload.cjs'), nodeIntegration: false, contextIsolation: true, sandbox: true,
                partition: 'persist:udata-desktop', webviewTag: false, backgroundThrottling: false}});
        window.webContents.session.setPermissionRequestHandler((_contents, _permission, callback) => callback(false));
        window.webContents.session.setPermissionCheckHandler(() => false);
        window.webContents.session.webRequest.onBeforeSendHeaders({urls: ['http://*/*', 'https://*/*']}, (details, callback) => {
            const mainFrame = details.frame && details.frame === window.webContents.mainFrame;
            callback({requestHeaders: withDesktopToken({...details, webContentsId: mainFrame ? details.webContentsId : -1}, origin, backend?.token, window.webContents.id)});
        });
        window.webContents.setWindowOpenHandler(({url}) => {
            // External URLs need an explicit native prompt; never expose the bridge in another window.
            if (/^https?:\/\//i.test(url)) dialog.showMessageBox(window, {message: '在系统浏览器中打开链接？', detail: url.slice(0, 500), buttons: ['取消', '打开'], defaultId: 0, cancelId: 0})
                .then(result => { if (result.response === 1) shell.openExternal(url); }).catch(console.error);
            return {action: 'deny'};
        });
        window.webContents.on('will-navigate', (event, url) => { if (!isWorkbench(url, origin)) event.preventDefault(); });
        window.webContents.on('will-redirect', event => event.preventDefault());
        window.on('close', event => { if (!quitting) { event.preventDefault(); window.hide(); } });
        window.on('resize', () => { if (!window.isMaximized() && !window.isMinimized()) { const bounds = window.getBounds(); state.width = bounds.width; state.height = bounds.height; saveState(); } });
        const menu = [
            {label: '项目', submenu: [{label: '打开项目…', accelerator: 'CmdOrCtrl+O', click: () => action('open-project')}, {label: '设置', accelerator: 'CmdOrCtrl+,', click: () => action('settings')}, {type: 'separator'}, {label: '退出', accelerator: 'Alt+F4', click: () => requestQuit()}]},
            {label: '编辑', submenu: [{role: 'undo', label: '撤销'}, {role: 'redo', label: '重做'}, {type: 'separator'}, {role: 'cut', label: '剪切'}, {role: 'copy', label: '复制'}, {role: 'paste', label: '粘贴'}, {role: 'selectAll', label: '全选'}]},
            {label: '视图', submenu: [{role: 'resetZoom', label: '实际大小'}, {role: 'zoomIn', label: '放大'}, {role: 'zoomOut', label: '缩小'}, {role: 'togglefullscreen', label: '全屏', accelerator: 'F11'}]},
            {label: '帮助', submenu: [{label: '环境检查', click: () => action('setup')}, {label: '打开日志目录', click: () => openLogs()}, {label: '关于', click: () => dialog.showMessageBox(window, {message: `UData Harness ${app.getVersion()}`, detail: '本地 AI 编码工作台\n关闭窗口后保持托盘运行；退出应用后停止后台调度。'})}]}
        ];
        const applicationMenu = Menu.buildFromTemplate(menu);
        Menu.setApplicationMenu(applicationMenu);
        // Keep native menu commands and accelerators, render the menu triggers in React.
        window.setAutoHideMenuBar(false);
        window.setMenuBarVisibility(false);
        let altPressedAlone = false;
        window.webContents.on('before-input-event', (event, input) => {
            // Route menu-focus keys to the integrated bar, never reveal a second native row.
            if (input.key === 'Alt') {
                event.preventDefault();
                if (input.type === 'keyDown') altPressedAlone = true;
                else if (input.type === 'keyUp' && altPressedAlone) {
                    altPressedAlone = false; window.webContents.send('desktop:action', 'focus-menu');
                }
                return;
            }
            if (input.type === 'keyDown') {
                altPressedAlone = false;
                if (input.key === 'F10' && !input.shift && !input.control && !input.meta && !input.alt) {
                    event.preventDefault(); window.webContents.send('desktop:action', 'focus-menu');
                }
            }
        });
        ipcMain.handle('desktop:show-menu', (event, index, position) => {
            guard(event);
            if (!Number.isInteger(index) || index < 0 || index >= applicationMenu.items.length ||
                !position || !Number.isFinite(position.x) || !Number.isFinite(position.y)) throw new Error('Invalid menu request');
            const zoom = window.webContents.getZoomFactor(), bounds = window.getContentBounds();
            const x = Math.max(0, Math.min(Math.round(position.x * zoom), bounds.width - 1));
            const y = Math.max(0, Math.min(Math.round(position.y * zoom), bounds.height - 1));
            return new Promise(resolve => applicationMenu.items[index].submenu.popup({window, x, y,
                sourceType: position.keyboard ? 'keyboard' : 'mouse', callback: () => resolve(true)}));
        });
        ipcMain.handle('desktop:chrome-theme', (event, mode, source = mode) => {
            guard(event);
            if (!['light', 'dark'].includes(mode)) throw new Error('Invalid chrome theme');
            if (!['system', 'light', 'dark'].includes(source)) throw new Error('Invalid theme source');
            nativeTheme.themeSource = source;
            window.setTitleBarOverlay({height: 40, color: mode === 'dark' ? '#272b30' : '#eceff1',
                symbolColor: mode === 'dark' ? '#f0f3f2' : '#202124'});
        });
        tray = new Tray(icon()); tray.setToolTip('UData Harness · 本地编码工作台');
        tray.setContextMenu(Menu.buildFromTemplate([{label: '打开工作台', click: showWindow}, {label: '打开日志', click: () => openLogs()}, {type: 'separator'}, {label: '退出', click: () => requestQuit()}]));
        tray.on('double-click', showWindow);
        ipcMain.handle('desktop:choose-directory', async event => { guard(event); const result = await dialog.showOpenDialog(window, {title: '打开项目目录', properties: ['openDirectory']}); return result.canceled ? null : result.filePaths[0]; });
        ipcMain.handle('desktop:open-logs', event => { guard(event, true); return openLogs(); });
        ipcMain.handle('desktop:retry', event => { guard(event, true); return boot(); });
        ipcMain.handle('desktop:diagnostics', event => { guard(event); return diagnostics(); });
        let lastNotification = 0;
        ipcMain.handle('desktop:notify', (event, message) => {
            guard(event);
            if (typeof message !== 'string' || Date.now() - lastNotification < 3000 || window.isFocused() && window.isVisible() || !Notification.isSupported()) return;
            lastNotification = Date.now();
            const notification = new Notification({title: 'UData Harness', body: message.slice(0, 180), icon: icon()});
            notification.on('click', showWindow); notification.show();
        });
        await window.loadFile(splashPath);
        if (state.maximized) window.maximize();
        window.on('maximize', () => { state.maximized = true; saveState(); });
        window.on('unmaximize', () => { state.maximized = false; saveState(); });
        await boot();
    }).catch(async error => { console.error(error); quitting = true; await backend?.stop(); app.exit(1); });
}

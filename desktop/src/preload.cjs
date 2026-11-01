const {contextBridge, ipcRenderer} = require('electron');

contextBridge.exposeInMainWorld('udataDesktop', Object.freeze({
    platform: process.platform,
    showMenu: (index, position) => ipcRenderer.invoke('desktop:show-menu', index, position),
    setChromeTheme: (mode, source) => ipcRenderer.invoke('desktop:chrome-theme', mode, source),
    chooseDirectory: () => ipcRenderer.invoke('desktop:choose-directory'),
    openLogs: () => ipcRenderer.invoke('desktop:open-logs'),
    retry: () => ipcRenderer.invoke('desktop:retry'),
    diagnostics: () => ipcRenderer.invoke('desktop:diagnostics'),
    notify: message => ipcRenderer.invoke('desktop:notify', String(message).slice(0, 180)),
    onAction: callback => {
        const listener = (_event, action) => callback(action);
        ipcRenderer.on('desktop:action', listener);
        return () => ipcRenderer.removeListener('desktop:action', listener);
    },
    onStatus: callback => {
        const listener = (_event, value) => callback(value);
        ipcRenderer.on('desktop:status', listener);
        return () => ipcRenderer.removeListener('desktop:status', listener);
    }
}));

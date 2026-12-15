'use strict';

// Мост между изолированным renderer и main-процессом. Renderer не получает
// прямого доступа к Node.js, файловой системе или ключу шифрования.

const { contextBridge, ipcRenderer } = require('electron');

function invoke(channel, ...args) {
    return ipcRenderer.invoke(channel, ...args);
}

contextBridge.exposeInMainWorld('vault', {
    getState: () => invoke('vault:state'),
    validatePassword: (password) => invoke('vault:validate-password', password),
    create: (password) => invoke('vault:create', password),
    unlock: (password) => invoke('vault:unlock', password),
    lock: () => invoke('vault:lock'),
    loadEntries: () => invoke('vault:entries'),
    insertEntry: (entry) => invoke('vault:insert', entry),
    updateEntry: (id, entry) => invoke('vault:update', id, entry),
    deleteEntry: (id) => invoke('vault:delete', id),
    deleteCorrupted: (ids) => invoke('vault:delete-corrupted', ids),
    changeMasterPassword: (currentPassword, newPassword) => invoke(
        'vault:change-password', currentPassword, newPassword),
    checkHibp: (password) => invoke('vault:hibp', password),
    copyPassword: (text) => invoke('vault:copy', text),
    clearClipboard: () => invoke('vault:clear-clipboard'),
    getSettings: () => invoke('settings:get'),
    setTheme: (light) => invoke('settings:set-theme', light),
    touch: () => invoke('activity:touch'),
    closeConfirmed: () => ipcRenderer.send('app:close-confirmed'),
    onLocked: (callback) => ipcRenderer.on('vault:locked', () => callback()),
    onCloseRequested: (callback) => ipcRenderer.on('app:close-requested', () => callback())
});

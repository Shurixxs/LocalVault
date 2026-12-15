'use strict';

// Главный процесс Electron: окно, IPC, автоблокировка и связь UI с хранилищем.
// Ключ и расшифрованные записи живут в main-процессе; renderer получает только
// данные, необходимые для отображения, и не имеет доступа к Node.js.

const { app, BrowserWindow, dialog, ipcMain, Menu, session } = require('electron');
const path = require('node:path');
const fs = require('node:fs');
const os = require('node:os');

const { VaultDatabase } = require('./database');
const { Settings } = require('./settings');
const { SecurityLogger } = require('./security-log');
const PasswordPolicy = require('../shared/password-policy');
const hibp = require('./hibp');
const clipboardService = require('./clipboard');

const APP_NAME = 'LocalVault';
const AUTH_SIZE = { width: 460, height: 540 };
const MAIN_SIZE = { width: 1040, height: 640 };
const MIN_AUTH_SIZE = { width: 420, height: 500 };
const MIN_MAIN_SIZE = { width: 880, height: 560 };
const IDLE_TIMEOUT_MS = 5 * 60 * 1000;
const IDLE_CHECK_INTERVAL_MS = 15 * 1000;
const MAX_LOCKOUT_SECONDS = 30;

let mainWindow = null;
let database = null;
let settings = null;
let securityLogger = null;
let dbPath = null;
let authMode = 'unlock';
let failedAttempts = 0;
let lockoutUntil = 0;
let lastActivity = Date.now();
let idleTimer = null;
let forceClose = false;

function resolveDbPath() {
    const argument = process.argv.find((value) => value.startsWith('--db='));
    if (argument) {
        return path.resolve(argument.slice('--db='.length));
    }
    if (process.env.LOCALVAULT_DB && process.env.LOCALVAULT_DB.trim()) {
        return path.resolve(process.env.LOCALVAULT_DB.trim());
    }
    return path.join(os.homedir(), '.localvault', 'vault.db');
}

function errorMessage(error) {
    if (error === null || error === undefined) {
        return 'Неизвестная ошибка';
    }
    const message = error.message ? String(error.message) : '';
    return message.trim().length > 0 ? message : (error.name || 'Неизвестная ошибка');
}

function isTrustedSender(event) {
    try {
        const url = event.senderFrame ? event.senderFrame.url : '';
        return typeof url === 'string'
            && url.startsWith('file://')
            && url.includes('/src/renderer/index.html');
    } catch (error) {
        return false;
    }
}

function safeHandle(channel, handler) {
    ipcMain.handle(channel, async (event, ...args) => {
        if (!isTrustedSender(event)) {
            return { ok: false, error: 'Доступ запрещён' };
        }
        try {
            return await handler(...args);
        } catch (error) {
            return { ok: false, error: errorMessage(error) };
        }
    });
}

function setAuthWindowMode(initialized) {
    authMode = initialized ? 'unlock' : 'create';
    if (!mainWindow) {
        return;
    }
    mainWindow.setResizable(false);
    mainWindow.setMinimumSize(MIN_AUTH_SIZE.width, MIN_AUTH_SIZE.height);
    mainWindow.setSize(AUTH_SIZE.width, AUTH_SIZE.height);
    mainWindow.center();
    mainWindow.setTitle(authMode === 'create'
        ? 'LocalVault — создание хранилища'
        : 'LocalVault — вход');
}

function setMainWindowMode() {
    if (!mainWindow) {
        return;
    }
    mainWindow.setResizable(true);
    mainWindow.setMinimumSize(MIN_MAIN_SIZE.width, MIN_MAIN_SIZE.height);
    mainWindow.setSize(MAIN_SIZE.width, MAIN_SIZE.height);
    mainWindow.center();
    mainWindow.setTitle(APP_NAME);
}

function createWindow() {
    const window = new BrowserWindow({
        width: AUTH_SIZE.width,
        height: AUTH_SIZE.height,
        minWidth: MIN_AUTH_SIZE.width,
        minHeight: MIN_AUTH_SIZE.height,
        resizable: false,
        backgroundColor: '#1e1e1e',
        show: false,
        title: authMode === 'create' ? 'LocalVault — создание хранилища' : 'LocalVault — вход',
        icon: path.join(__dirname, '..', 'renderer', 'assets', 'app_icon.png'),
        autoHideMenuBar: true,
        webPreferences: {
            preload: path.join(__dirname, '..', 'preload.js'),
            contextIsolation: true,
            nodeIntegration: false,
            sandbox: true,
            spellcheck: false,
            devTools: !app.isPackaged
        }
    });

    mainWindow = window;
    window.removeMenu();
    window.on('page-title-updated', (event) => event.preventDefault());
    window.once('ready-to-show', () => window.show());
    window.on('close', (event) => {
        if (forceClose) {
            return;
        }
        event.preventDefault();
        window.webContents.send('app:close-requested');
    });
    window.on('closed', () => {
        mainWindow = null;
    });
    window.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
    window.webContents.on('will-navigate', (event) => event.preventDefault());
    window.webContents.on('render-process-gone', () => {
        forceClose = true;
        lockVault('crash');
        window.close();
    });

    window.loadFile(path.join(__dirname, '..', 'renderer', 'index.html'));
}

function lockVault(reason = 'manual') {
    if (!database || !database.isUnlocked()) {
        return false;
    }
    database.lock();
    clipboardService.clearNow();
    lastActivity = Date.now();
    setAuthWindowMode(true);
    if (mainWindow) {
        mainWindow.webContents.send('vault:locked', { reason });
    }
    return true;
}

function startIdleMonitor() {
    idleTimer = setInterval(() => {
        if (database && database.isUnlocked()
                && Date.now() - lastActivity >= IDLE_TIMEOUT_MS) {
            lockVault('idle');
        }
    }, IDLE_CHECK_INTERVAL_MS);
}

function registerFailedAttempt() {
    failedAttempts++;
    const seconds = Math.min(
        MAX_LOCKOUT_SECONDS,
        2 ** Math.min(failedAttempts - 1, 5));
    lockoutUntil = Date.now() + seconds * 1000;
    return seconds;
}

function registerIpc() {
    const requireUnlocked = () => {
        if (!database || !database.isUnlocked()) {
            throw new Error('Хранилище заблокировано');
        }
    };

    safeHandle('vault:state', () => {
        const initialized = database.isInitialized();
        return {
            ok: true,
            initialized,
            unlocked: database.isUnlocked(),
            authMode: initialized ? 'unlock' : 'create',
            dbPath,
            settings: settings.toJSON(),
            walWarning: database.walDetected
                ? 'Рядом с vault.db найден непустой vault.db-wal. '
                  + 'Закройте приложение, использующее базу: незавершённый WAL не читается.'
                : null
        };
    });

    safeHandle('vault:validate-password', (password) => ({
        ok: true,
        error: PasswordPolicy.validate(typeof password === 'string' ? password : '')
    }));

    safeHandle('vault:create', async (rawPassword) => {
        const password = typeof rawPassword === 'string' ? rawPassword : '';
        try {
            await database.createVault(password);
        } catch (error) {
            securityLogger.failure('Ошибка создания хранилища: ' + errorMessage(error));
            throw error;
        }
        failedAttempts = 0;
        lockoutUntil = 0;
        lastActivity = Date.now();
        securityLogger.success('Создано новое локальное хранилище');
        setMainWindowMode();
        return { ok: true };
    });

    safeHandle('vault:unlock', async (rawPassword) => {
        const now = Date.now();
        if (now < lockoutUntil) {
            const waitSeconds = Math.max(1, Math.ceil((lockoutUntil - now) / 1000));
            return {
                ok: false,
                error: 'Неверный мастер-пароль. Следующая попытка через '
                    + waitSeconds + ' с.',
                retryAfter: waitSeconds
            };
        }
        if (typeof rawPassword !== 'string' || rawPassword.length === 0) {
            securityLogger.failure('Пустой мастер-пароль при входе');
            return { ok: false, error: 'Введите мастер-пароль.' };
        }

        let unlocked;
        try {
            unlocked = await database.unlock(rawPassword);
        } catch (error) {
            securityLogger.failure('Ошибка входа: ' + errorMessage(error));
            throw error;
        }
        if (!unlocked) {
            securityLogger.failure('Неверный мастер-пароль');
            const seconds = registerFailedAttempt();
            return {
                ok: false,
                error: 'Неверный мастер-пароль. Следующая попытка через ' + seconds + ' с.',
                retryAfter: seconds
            };
        }

        failedAttempts = 0;
        lockoutUntil = 0;
        lastActivity = Date.now();
        securityLogger.success('Успешный вход в хранилище');
        setMainWindowMode();
        return { ok: true };
    });

    safeHandle('vault:lock', () => {
        lockVault('manual');
        return { ok: true };
    });

    safeHandle('vault:entries', () => {
        requireUnlocked();
        const result = database.loadEntriesWithReport();
        return { ok: true, entries: result.entries, corrupted: result.corrupted };
    });

    safeHandle('vault:insert', (entry) => {
        requireUnlocked();
        const id = database.insertEntry(entry);
        return { ok: true, id };
    });

    safeHandle('vault:update', (id, entry) => {
        requireUnlocked();
        if (!Number.isInteger(id) || id <= 0) {
            throw new Error('Некорректный идентификатор записи');
        }
        return { ok: true, updated: database.updateEntry(id, entry) };
    });

    safeHandle('vault:delete', (id) => {
        requireUnlocked();
        if (!Number.isInteger(id) || id <= 0) {
            throw new Error('Некорректный идентификатор записи');
        }
        return { ok: true, deleted: database.deleteEntry(id) };
    });

    safeHandle('vault:delete-corrupted', (ids) => {
        requireUnlocked();
        if (!Array.isArray(ids) || ids.some((id) => !Number.isInteger(id) || id <= 0)) {
            throw new Error('Некорректный список записей');
        }
        const deleted = database.deleteEntries(ids);
        if (deleted > 0) {
            securityLogger.failure('Удалены повреждённые записи: ' + deleted);
        }
        return { ok: true, deleted };
    });

    safeHandle('vault:change-password', async (currentPassword, newPassword) => {
        requireUnlocked();
        try {
            await database.changeMasterPassword(
                typeof currentPassword === 'string' ? currentPassword : '',
                typeof newPassword === 'string' ? newPassword : '');
        } catch (error) {
            securityLogger.failure('Не удалось сменить мастер-пароль: ' + errorMessage(error));
            throw error;
        }
        securityLogger.success('Мастер-пароль изменён, записи перешифрованы');
        return { ok: true };
    });

    safeHandle('vault:hibp', async (password) => {
        const count = await hibp.countLeaks(password);
        return { ok: true, count };
    });

    safeHandle('vault:copy', (text) => {
        clipboardService.copy(text);
        return { ok: true };
    });

    safeHandle('vault:clear-clipboard', () => {
        clipboardService.clearNow();
        return { ok: true };
    });

    safeHandle('settings:get', () => ({ ok: true, settings: settings.toJSON() }));

    safeHandle('settings:set-theme', (light) => {
        settings.setLightTheme(Boolean(light));
        return { ok: true, settings: settings.toJSON() };
    });

    safeHandle('activity:touch', () => {
        lastActivity = Date.now();
        return { ok: true };
    });

    ipcMain.on('app:close-confirmed', (event) => {
        if (!isTrustedSender(event)) {
            return;
        }
        forceClose = true;
        if (mainWindow) {
            mainWindow.close();
        }
    });
}

async function start() {
    dbPath = resolveDbPath();
    database = await VaultDatabase.open(dbPath);
    const directory = path.dirname(dbPath);
    settings = new Settings(path.join(directory, 'settings.json'));
    securityLogger = new SecurityLogger(path.join(directory, 'security.log'));
    authMode = database.isInitialized() ? 'unlock' : 'create';

    Menu.setApplicationMenu(null);
    session.defaultSession.setPermissionRequestHandler((webContents, permission, callback) => {
        callback(false);
    });

    registerIpc();
    createWindow();
    startIdleMonitor();
}

function cleanup() {
    if (idleTimer) {
        clearInterval(idleTimer);
        idleTimer = null;
    }
    try {
        clipboardService.clearNow();
    } catch (error) {
        // При выходе буфер уже может быть недоступен.
    }
    if (database) {
        database.close();
        database = null;
    }
}

const gotSingleInstanceLock = app.requestSingleInstanceLock();
if (!gotSingleInstanceLock) {
    app.quit();
} else {
    app.on('second-instance', () => {
        if (mainWindow) {
            if (mainWindow.isMinimized()) {
                mainWindow.restore();
            }
            mainWindow.focus();
        }
    });

    app.whenReady().then(start).catch((error) => {
        dialog.showErrorBox(
            APP_NAME,
            'Не удалось запустить приложение: ' + errorMessage(error));
        app.quit();
    });

    app.on('window-all-closed', () => {
        app.quit();
    });

    app.on('before-quit', () => {
        cleanup();
    });
}

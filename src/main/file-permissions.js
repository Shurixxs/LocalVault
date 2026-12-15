'use strict';

// Ограничивает доступ к каталогу и файлам хранилища: POSIX 700/600 и Windows ACL
// только для текущего пользователя. Ошибки не должны ломать работу приложения.

const fs = require('node:fs');
const { execFileSync } = require('node:child_process');

const IS_WINDOWS = process.platform === 'win32';
let cachedSid;
let cachedSidLoaded = false;

function restrictDirectory(targetPath) {
    restrict(targetPath, true);
}

function restrictFile(targetPath) {
    restrict(targetPath, false);
}

function restrict(targetPath, directory) {
    if (!targetPath || !fs.existsSync(targetPath)) {
        return;
    }
    if (IS_WINDOWS) {
        restrictWindowsAcl(targetPath, directory);
        return;
    }
    try {
        fs.chmodSync(targetPath, directory ? 0o700 : 0o600);
    } catch (error) {
        // Файловая система без POSIX-атрибутов (например, FAT).
        if (error.code !== 'ENOTSUP' && error.code !== 'EOPNOTSUPP') {
            console.warn('[LocalVault] Не удалось ограничить права доступа:', targetPath, error.message);
        }
    }
}

function currentUserSid() {
    if (cachedSidLoaded) {
        return cachedSid;
    }
    cachedSidLoaded = true;
    try {
        const output = execFileSync('whoami', ['/user', '/fo', 'csv', '/nh'], {
            encoding: 'utf8',
            windowsHide: true,
            timeout: 5000
        });
        const match = output.match(/"(S-\d-(?:\d+-)+\d+)"/);
        cachedSid = match ? match[1] : null;
    } catch (error) {
        cachedSid = null;
    }
    return cachedSid;
}

function runIcacls(args) {
    execFileSync('icacls', args, {
        windowsHide: true,
        stdio: 'ignore',
        timeout: 10000
    });
}

function restrictWindowsAcl(targetPath, directory) {
    const sid = currentUserSid();
    if (!sid) {
        return;
    }
    const grant = '*' + sid + ':' + (directory ? '(OI)(CI)F' : 'F');
    try {
        // Сначала выдаём явные права владельцу, потом убираем наследование:
        // так пользователь не останется без доступа при сбое между вызовами.
        runIcacls([targetPath, '/grant:r', grant]);
        runIcacls([targetPath, '/inheritance:r']);
    } catch (error) {
        console.warn('[LocalVault] Не удалось ограничить Windows ACL:', targetPath, error.message);
    }
}

module.exports = {
    restrictDirectory,
    restrictFile
};

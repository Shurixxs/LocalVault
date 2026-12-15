'use strict';

// Журнал событий входа рядом с vault.db. Пароли, ключи и содержимое записей не пишутся.
// Формат времени — ISO-8601 с локальным смещением; ротация: 1 МБ × 3 архива.

const fs = require('node:fs');
const path = require('node:path');
const { restrictFile } = require('./file-permissions');

const MAX_LOG_BYTES = 1_048_576;
const ARCHIVE_COUNT = 3;

function pad(value) {
    return String(value).padStart(2, '0');
}

function formatTimestamp(date = new Date()) {
    const offsetMinutes = -date.getTimezoneOffset();
    const sign = offsetMinutes >= 0 ? '+' : '-';
    const absolute = Math.abs(offsetMinutes);
    return date.getFullYear()
        + '-' + pad(date.getMonth() + 1)
        + '-' + pad(date.getDate())
        + 'T' + pad(date.getHours())
        + ':' + pad(date.getMinutes())
        + ':' + pad(date.getSeconds())
        + sign + pad(Math.floor(absolute / 60)) + ':' + pad(absolute % 60);
}

function sanitize(details) {
    return details === null || details === undefined
        ? ''
        : String(details).replace(/[\r\n]+/g, ' ').trim();
}

class SecurityLogger {
    constructor(logFile) {
        this.logFile = path.resolve(logFile);
    }

    success(details) {
        this.write('SUCCESS', details);
    }

    failure(details) {
        this.write('FAILED', details);
    }

    write(status, details) {
        const line = '[' + formatTimestamp() + '] [' + status + '] ' + sanitize(details) + '\n';
        try {
            const parent = path.dirname(this.logFile);
            fs.mkdirSync(parent, { recursive: true });
            this.rotateIfNeeded();
            fs.appendFileSync(this.logFile, line, { encoding: 'utf8', mode: 0o600 });
            restrictFile(this.logFile);
        } catch (error) {
            // Недоступный журнал не должен блокировать вход в приложение.
            console.warn('[LocalVault] Не удалось записать security.log:', error.message);
        }
    }

    rotateIfNeeded() {
        if (!fs.existsSync(this.logFile) || fs.statSync(this.logFile).size < MAX_LOG_BYTES) {
            return;
        }
        for (let index = ARCHIVE_COUNT - 1; index >= 1; index--) {
            const source = this.archive(index);
            if (fs.existsSync(source)) {
                const destination = this.archive(index + 1);
                if (fs.existsSync(destination)) {
                    fs.rmSync(destination, { force: true });
                }
                fs.renameSync(source, destination);
            }
        }
        if (fs.existsSync(this.archive(1))) {
            fs.rmSync(this.archive(1), { force: true });
        }
        fs.renameSync(this.logFile, this.archive(1));
    }

    archive(index) {
        return this.logFile + '.' + index;
    }
}

module.exports = {
    SecurityLogger,
    formatTimestamp,
    MAX_LOG_BYTES,
    ARCHIVE_COUNT
};

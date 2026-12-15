'use strict';

// Копирует пароль в системный буфер и очищает его, если там всё ещё лежит наше значение.

const { clipboard } = require('electron');

let clearTimer = null;
let lastCopied = null;

function copy(text, delayMs = 30_000) {
    if (typeof text !== 'string' || text.length === 0) {
        throw new Error('Нечего копировать');
    }
    clipboard.writeText(text);
    lastCopied = text;
    if (clearTimer) {
        clearTimeout(clearTimer);
    }
    clearTimer = setTimeout(() => {
        clearIfMatches();
        clearTimer = null;
    }, delayMs);
}

function clearIfMatches() {
    if (lastCopied !== null && clipboard.readText() === lastCopied) {
        clipboard.clear();
    }
    lastCopied = null;
}

function clearNow() {
    if (clearTimer) {
        clearTimeout(clearTimer);
        clearTimer = null;
    }
    if (lastCopied !== null) {
        clearIfMatches();
    }
}

module.exports = {
    copy,
    clearNow,
    CLIPBOARD_CLEAR_DELAY_MS: 30_000
};

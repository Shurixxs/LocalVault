'use strict';

// PBKDF2-HMAC-SHA256 + AES-256-GCM. Формат payload: IV(12) || ciphertext || tag(16).
// Параметры и AAD соответствуют формату хранилища LocalVault.

const crypto = require('node:crypto');
const { promisify } = require('node:util');

const pbkdf2Async = promisify(crypto.pbkdf2);

const SALT_LENGTH = 16;
const ITERATIONS = 600_000;
const KEY_BITS = 256;
const KEY_BYTES = KEY_BITS / 8;
const GCM_IV_LENGTH = 12;
const GCM_TAG_LENGTH = 16;
const MIN_GENERATED_LENGTH = 12;
const MAX_GENERATED_LENGTH = 32;

const LOWER = 'abcdefghijkmnopqrstuvwxyz';
const UPPER = 'ABCDEFGHJKLMNPQRSTUVWXYZ';
const DIGITS = '23456789';
const SYMBOLS = '!@#$%^&*()-_=+[]{};:,.?/';
const ALL = LOWER + UPPER + DIGITS + SYMBOLS;

class CryptoError extends Error {
    constructor(message, cause) {
        super(message);
        this.name = 'CryptoError';
        if (cause) {
            this.cause = cause;
        }
    }
}

function randomBytes(length) {
    if (!Number.isInteger(length) || length <= 0) {
        throw new IllegalArgumentException('Длина массива должна быть целой и положительной');
    }
    return crypto.randomBytes(length);
}

class IllegalArgumentException extends RangeError {
    constructor(message) {
        super(message);
        this.name = 'IllegalArgumentException';
    }
}

function normalizePassword(password) {
    if (Buffer.isBuffer(password)) {
        return password;
    }
    if (typeof password === 'string') {
        return Buffer.from(password, 'utf8');
    }
    throw new IllegalArgumentException('Мастер-пароль должен быть строкой');
}

async function deriveKey(masterPassword, salt, iterations = ITERATIONS) {
    const passwordBuffer = normalizePassword(masterPassword);
    const owned = !Buffer.isBuffer(masterPassword);
    try {
        if (passwordBuffer.length === 0) {
            throw new IllegalArgumentException('Мастер-пароль не может быть пустым');
        }
        if (!Buffer.isBuffer(salt) || salt.length < SALT_LENGTH) {
            throw new IllegalArgumentException('Соль должна быть не короче ' + SALT_LENGTH + ' байт');
        }
        if (!Number.isInteger(iterations) || iterations <= 0) {
            throw new IllegalArgumentException('Число итераций должно быть положительным');
        }
        return await pbkdf2Async(passwordBuffer, salt, iterations, KEY_BYTES, 'sha256');
    } finally {
        if (owned) {
            passwordBuffer.fill(0);
        }
    }
}

function encrypt(plainText, key, context) {
    if (plainText === null || plainText === undefined) {
        throw new IllegalArgumentException('Нельзя зашифровать null');
    }
    if (!Buffer.isBuffer(key) || key.length !== KEY_BYTES) {
        throw new IllegalArgumentException('Ключ должен быть 256-битным');
    }

    try {
        const iv = crypto.randomBytes(GCM_IV_LENGTH);
        const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
        if (context) {
            cipher.setAAD(Buffer.from(String(context), 'utf8'));
        }
        const encrypted = Buffer.concat([
            cipher.update(Buffer.from(String(plainText), 'utf8')),
            cipher.final()
        ]);
        const tag = cipher.getAuthTag();
        return Buffer.concat([iv, encrypted, tag]);
    } catch (error) {
        throw new CryptoError('Ошибка шифрования данных', error);
    }
}

function decrypt(payload, key, context) {
    if (!Buffer.isBuffer(payload) || payload.length < GCM_IV_LENGTH + GCM_TAG_LENGTH) {
        throw new CryptoError('Повреждённые или слишком короткие данные');
    }
    if (!Buffer.isBuffer(key) || key.length !== KEY_BYTES) {
        throw new IllegalArgumentException('Ключ должен быть 256-битным');
    }

    try {
        const iv = payload.subarray(0, GCM_IV_LENGTH);
        const tag = payload.subarray(payload.length - GCM_TAG_LENGTH);
        const cipherText = payload.subarray(GCM_IV_LENGTH, payload.length - GCM_TAG_LENGTH);

        const decipher = crypto.createDecipheriv('aes-256-gcm', key, iv);
        decipher.setAuthTag(tag);
        if (context) {
            decipher.setAAD(Buffer.from(String(context), 'utf8'));
        }
        const plain = Buffer.concat([decipher.update(cipherText), decipher.final()]);
        return plain.toString('utf8');
    } catch (error) {
        throw new CryptoError('Не удалось расшифровать данные: неверный ключ или повреждение', error);
    }
}

// Генерирует пароль с символами всех классов.
function generatePassword(length) {
    if (!Number.isInteger(length) || length < MIN_GENERATED_LENGTH || length > MAX_GENERATED_LENGTH) {
        throw new IllegalArgumentException(
            'Длина пароля должна быть от ' + MIN_GENERATED_LENGTH
            + ' до ' + MAX_GENERATED_LENGTH + ' символов');
    }

    const chars = new Array(length);
    chars[0] = pick(LOWER);
    chars[1] = pick(UPPER);
    chars[2] = pick(DIGITS);
    chars[3] = pick(SYMBOLS);
    for (let i = 4; i < length; i++) {
        chars[i] = pick(ALL);
    }

    // Перемешивание Фишера — Йетса.
    for (let i = length - 1; i > 0; i--) {
        const j = crypto.randomInt(i + 1);
        const tmp = chars[i];
        chars[i] = chars[j];
        chars[j] = tmp;
    }
    return chars.join('');
}

// Сравнение за постоянное время: сначала хешируем, чтобы не зависеть от длины.
function constantTimeEquals(first, second) {
    if (first === null || first === undefined || second === null || second === undefined) {
        return false;
    }
    const firstHash = crypto.createHash('sha256').update(String(first), 'utf8').digest();
    const secondHash = crypto.createHash('sha256').update(String(second), 'utf8').digest();
    return crypto.timingSafeEqual(firstHash, secondHash);
}

function pick(alphabet) {
    return alphabet[crypto.randomInt(alphabet.length)];
}

function wipe(buffer) {
    if (Buffer.isBuffer(buffer)) {
        buffer.fill(0);
    }
}

module.exports = {
    SALT_LENGTH,
    ITERATIONS,
    KEY_BITS,
    KEY_BYTES,
    GCM_IV_LENGTH,
    GCM_TAG_LENGTH,
    MIN_GENERATED_LENGTH,
    MAX_GENERATED_LENGTH,
    CryptoError,
    IllegalArgumentException,
    randomBytes,
    deriveKey,
    encrypt,
    decrypt,
    generatePassword,
    constantTimeEquals,
    wipe
};

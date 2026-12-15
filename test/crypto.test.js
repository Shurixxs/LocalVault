'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const Crypto = require('../src/main/crypto');

const FAST_ITERATIONS = 1000;

test('AES-GCM round trip with AAD context', () => {
    const key = Crypto.randomBytes(32);
    const payload = Crypto.encrypt('secret', key, 'localvault.entry.password.v2:uuid-1');
    assert.equal(
        Crypto.decrypt(payload, key, 'localvault.entry.password.v2:uuid-1'),
        'secret');
});

test('different AAD context fails authentication', () => {
    const key = Crypto.randomBytes(32);
    const payload = Crypto.encrypt('secret', key, 'localvault.entry.password.v2:uuid-1');
    assert.throws(
        () => Crypto.decrypt(payload, key, 'localvault.entry.password.v2:uuid-2'),
        Crypto.CryptoError);
});

test('tampered payload fails authentication', () => {
    const key = Crypto.randomBytes(32);
    const payload = Crypto.encrypt('secret', key, 'context');
    payload[payload.length - 1] ^= 0x01;
    assert.throws(() => Crypto.decrypt(payload, key, 'context'), Crypto.CryptoError);
});

test('short payload is rejected', () => {
    const key = Crypto.randomBytes(32);
    assert.throws(
        () => Crypto.decrypt(Buffer.alloc(4), key, 'context'),
        Crypto.CryptoError);
});

test('key derivation is deterministic and produces 256-bit key', async () => {
    const salt = Crypto.randomBytes(Crypto.SALT_LENGTH);
    const first = await Crypto.deriveKey('same-password', salt, FAST_ITERATIONS);
    const second = await Crypto.deriveKey('same-password', salt, FAST_ITERATIONS);
    assert.deepEqual(first, second);
    assert.equal(first.length, Crypto.KEY_BYTES);
});

test('generated password contains all character classes', () => {
    const password = Crypto.generatePassword(32);
    assert.equal(password.length, 32);
    assert.match(password, /[a-z]/);
    assert.match(password, /[A-Z]/);
    assert.match(password, /[0-9]/);
    assert.match(password, /[^A-Za-z0-9]/);
    assert.notEqual(password, Crypto.generatePassword(32));
});

test('generated password length is validated', () => {
    assert.throws(
        () => Crypto.generatePassword(Crypto.MIN_GENERATED_LENGTH - 1),
        Crypto.IllegalArgumentException);
    assert.throws(
        () => Crypto.generatePassword(Crypto.MAX_GENERATED_LENGTH + 1),
        Crypto.IllegalArgumentException);
});

test('constant-time comparison handles equal and different values', () => {
    assert.equal(Crypto.constantTimeEquals('same', 'same'), true);
    assert.equal(Crypto.constantTimeEquals('same', 'diff'), false);
    assert.equal(Crypto.constantTimeEquals('same', 'longer-value'), false);
    assert.equal(Crypto.constantTimeEquals(null, 'value'), false);
});

test('plaintext is UTF-8', () => {
    const key = Crypto.randomBytes(32);
    const value = 'Пароль-Юникод-🔐';
    const payload = Crypto.encrypt(value, key, 'context');
    assert.equal(Crypto.decrypt(payload, key, 'context'), value);
});

// Вектор получен Java-версией CryptoUtils.deriveKey/encrypt:
// salt = 00 01 02 ... 0f, iterations = 600000, PBKDF2WithHmacSHA256.
test('derives the same key as the Java implementation', async () => {
    const salt = Buffer.from(Array.from({ length: 16 }, (_, index) => index));
    const key = await Crypto.deriveKey(
        'Correct-Horse-Battery-Staple-2026',
        salt,
        Crypto.ITERATIONS);
    assert.equal(key.toString('base64'), 'QRIgiEVIcDv73Ow7uN0boyeiZwB0DwAgLTFG1qq3tus=');
});

test('decrypts a payload produced by the Java implementation', async () => {
    const salt = Buffer.from(Array.from({ length: 16 }, (_, index) => index));
    const key = await Crypto.deriveKey(
        'Correct-Horse-Battery-Staple-2026',
        salt,
        Crypto.ITERATIONS);
    const payload = Buffer.from(
        'FsFkt/MdNxEc5kA2xd0s9kkYGWXwdPvjs5XfRim/XwQAlX0SMPDLbbQSU2r/vX7WTkM=',
        'base64');
    const context = 'localvault.entry.password.v2:11111111-2222-3333-4444-555555555555';
    assert.equal(Crypto.decrypt(payload, key, context), 'Java-compatible secret');
});

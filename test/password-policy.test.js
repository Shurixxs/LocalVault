'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const PasswordPolicy = require('../src/shared/password-policy');

test('accepts long passphrase', () => {
    assert.equal(PasswordPolicy.validate('Correct-Horse-Battery-Staple-2026!'), null);
});

test('rejects too short password', () => {
    assert.notEqual(PasswordPolicy.validate('Short1!'), null);
});

test('rejects null and empty values', () => {
    assert.notEqual(PasswordPolicy.validate(null), null);
    assert.notEqual(PasswordPolicy.validate(''), null);
    assert.notEqual(PasswordPolicy.validate(undefined), null);
});

test('rejects common passwords case-insensitively', () => {
    assert.equal(PasswordPolicy.isAcceptable('Administrator'), false);
    assert.equal(PasswordPolicy.isAcceptable('ADMINISTRATOR'), false);
    assert.equal(PasswordPolicy.isAcceptable('password123'), false);
});

test('rejects repeated and sequential values', () => {
    assert.equal(PasswordPolicy.isAcceptable('aaaaaaaaaaaa'), false);
    assert.equal(PasswordPolicy.isAcceptable('abcdefghijkl'), false);
    assert.equal(PasswordPolicy.isAcceptable('lkjihgfedcba'), false);
    assert.equal(PasswordPolicy.isAcceptable('abcabcabcabc'), false);
});

test('rejects overly long value', () => {
    assert.notEqual(PasswordPolicy.validate('x'.repeat(PasswordPolicy.MAX_LENGTH + 1)), null);
});

test('minimum is at least twelve characters', () => {
    assert.ok(PasswordPolicy.MIN_LENGTH >= 12);
});

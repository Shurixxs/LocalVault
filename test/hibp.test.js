'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const hibp = require('../src/main/hibp');

test('SHA-1 matches known vector', () => {
    assert.equal(
        hibp.sha1Hex('password'),
        '5BAA61E4C9B93F3F0682250B6CF8331B7EE68FD8');
});

test('counts matching suffix case-insensitively', () => {
    const suffix = '0018A45C4D1DEF81644B54AB7F969B88D65';
    const body = '0018a45c4d1def81644b54ab7f969b88d65:3\r\n'
        + '0018A45C4D1DEF81644B54AB7F969B88D65:0\r\n'
        + 'FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF:7\r\n';
    assert.equal(hibp.countLeaksInBody(body, suffix), 3);
});

test('ignores padding and malformed lines', () => {
    const body = 'ABCDEF:2\n'
        + 'not-a-line\n'
        + 'ABCDEF:not-a-number\n'
        + 'ABCDEF:0\n'
        + 'ABCDEF:5\n';
    assert.equal(hibp.countLeaksInBody(body, 'ABCDEF'), 7);
});

test('empty body means no leaks', () => {
    assert.equal(hibp.countLeaksInBody('', 'ABCDEF'), 0);
    assert.equal(hibp.countLeaksInBody(null, 'ABCDEF'), 0);
});

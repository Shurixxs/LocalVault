'use strict';

// Have I Been Pwned через k-anonymity: наружу уходят только 5 символов SHA-1.

const crypto = require('node:crypto');

const RANGE_ENDPOINT = 'https://api.pwnedpasswords.com/range/';
const REQUEST_TIMEOUT_MS = 15_000;

function sha1Hex(value) {
    return crypto.createHash('sha1').update(String(value), 'utf8').digest('hex').toUpperCase();
}

function countLeaksInBody(body, suffix) {
    if (!body) {
        return 0;
    }
    let total = 0;
    const expected = String(suffix).toUpperCase();
    for (const rawLine of body.split(/\r?\n/)) {
        const line = rawLine.trim();
        const colon = line.indexOf(':');
        if (colon <= 0) {
            continue;
        }
        if (line.slice(0, colon).trim().toUpperCase() !== expected) {
            continue;
        }
        const count = Number.parseInt(line.slice(colon + 1).trim(), 10);
        if (Number.isSafeInteger(count) && count > 0 && Number.isSafeInteger(total + count)) {
            total += count;
        }
    }
    return total;
}

async function countLeaks(password) {
    if (typeof password !== 'string' || password.length === 0) {
        throw new Error('Пароль не задан');
    }
    const hash = sha1Hex(password);
    const prefix = hash.slice(0, 5);
    const suffix = hash.slice(5);

    const response = await fetch(RANGE_ENDPOINT + prefix, {
        method: 'GET',
        headers: {
            'Add-Padding': 'true',
            'User-Agent': 'LocalVault/2.0'
        },
        signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS)
    });
    if (!response.ok) {
        throw new Error('HTTP ' + response.status);
    }
    return countLeaksInBody(await response.text(), suffix);
}

module.exports = {
    sha1Hex,
    countLeaksInBody,
    countLeaks,
    RANGE_ENDPOINT
};

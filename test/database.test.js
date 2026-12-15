'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const initSqlJs = require('sql.js');

const Crypto = require('../src/main/crypto');
const {
    VaultDatabase,
    DEFAULT_CATEGORY,
    VERIFIER_PLAIN,
    AAD_VERIFIER,
    AAD_TITLE,
    LEGACY_AAD_TITLE,
    LEGACY_AAD_LOGIN,
    LEGACY_AAD_PASSWORD
} = require('../src/main/database');

const PASSWORD = 'Correct-Horse-Battery-Staple-2026!';
const NEW_PASSWORD = 'Another-Very-Long-Passphrase-2026!';
const WRONG_PASSWORD = 'Definitely-Not-The-Password-2026!';
const WASM_PATH = path.join(path.dirname(require.resolve('sql.js')), 'sql-wasm.wasm');

function tempDir(t) {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'localvault-test-'));
    t.after(() => {
        fs.rmSync(dir, { recursive: true, force: true });
    });
    return dir;
}

async function openRaw(dbPath) {
    const SQL = await initSqlJs({ locateFile: () => WASM_PATH });
    return new SQL.Database(fs.readFileSync(dbPath));
}

function saveRaw(database, dbPath) {
    fs.writeFileSync(dbPath, Buffer.from(database.export()));
    database.close();
}

test('create, unlock and CRUD', async (t) => {
    const dbPath = path.join(tempDir(t), 'vault.db');
    const first = await VaultDatabase.open(dbPath);
    assert.equal(first.isInitialized(), false);
    await assert.rejects(() => first.createVault('short'), /не короче/);

    await first.createVault(PASSWORD);
    assert.equal(first.isInitialized(), true);
    assert.equal(first.isUnlocked(), true);

    const id = first.insertEntry({
        title: 'GitHub',
        login: 'alice',
        password: 's3cret',
        category: 'Работа'
    });
    assert.ok(id > 0);

    let entries = first.loadEntriesWithReport().entries;
    assert.equal(entries.length, 1);
    assert.equal(entries[0].title, 'GitHub');
    assert.equal(entries[0].category, 'Работа');

    assert.equal(first.updateEntry(id, {
        title: 'GitHub',
        login: 'alice2',
        password: 's3cret2',
        category: 'Личное'
    }), true);
    entries = first.loadEntriesWithReport().entries;
    assert.equal(entries[0].login, 'alice2');
    assert.equal(entries[0].password, 's3cret2');
    assert.equal(entries[0].category, 'Личное');

    assert.equal(first.deleteEntry(id), true);
    assert.equal(first.loadEntriesWithReport().entries.length, 0);
    first.close();

    const second = await VaultDatabase.open(dbPath);
    assert.equal(await second.unlock(WRONG_PASSWORD), false);
    assert.equal(await second.unlock(PASSWORD), true);
    assert.equal(second.loadEntriesWithReport().entries.length, 0);
    second.close();
});

test('ciphertext is bound to record UUID', async (t) => {
    const dbPath = path.join(tempDir(t), 'vault.db');
    let firstId;
    let secondId;

    const database = await VaultDatabase.open(dbPath);
    await database.createVault(PASSWORD);
    firstId = database.insertEntry({
        title: 'First', login: 'first@example.com', password: 'first-password'
    });
    secondId = database.insertEntry({
        title: 'Second', login: 'second@example.com', password: 'second-password'
    });
    database.close();

    const raw = await openRaw(dbPath);
    raw.run(
        'UPDATE entries SET title_enc = '
        + '(SELECT title_enc FROM entries WHERE id = ?) WHERE id = ?',
        [secondId, firstId]);
    saveRaw(raw, dbPath);

    const reopened = await VaultDatabase.open(dbPath);
    assert.equal(await reopened.unlock(PASSWORD), true);
    const result = reopened.loadEntriesWithReport();
    assert.equal(result.entries.length, 1);
    assert.equal(result.corrupted.length, 1);
    assert.equal(result.corrupted[0].id, firstId);
    reopened.close();
});

test('corrupted entry does not break other entries', async (t) => {
    const dbPath = path.join(tempDir(t), 'vault.db');
    let corruptedId;
    let healthyId;

    const database = await VaultDatabase.open(dbPath);
    await database.createVault(PASSWORD);
    corruptedId = database.insertEntry({
        title: 'Broken', login: 'broken@example.com', password: 'broken-password'
    });
    healthyId = database.insertEntry({
        title: 'Healthy', login: 'healthy@example.com', password: 'healthy-password'
    });
    database.close();

    const raw = await openRaw(dbPath);
    raw.run('UPDATE entries SET password_enc = ? WHERE id = ?',
        [Buffer.from([0]), corruptedId]);
    saveRaw(raw, dbPath);

    const reopened = await VaultDatabase.open(dbPath);
    assert.equal(await reopened.unlock(PASSWORD), true);
    const result = reopened.loadEntriesWithReport();
    assert.equal(result.entries.length, 1);
    assert.equal(result.entries[0].id, healthyId);
    assert.equal(result.corrupted.length, 1);
    assert.equal(result.corrupted[0].id, corruptedId);

    assert.equal(reopened.deleteEntries([corruptedId]), 1);
    assert.equal(reopened.loadEntriesWithReport().entries.length, 1);
    reopened.close();
});

test('change master password re-encrypts all entries', async (t) => {
    const dbPath = path.join(tempDir(t), 'vault.db');
    const database = await VaultDatabase.open(dbPath);
    await database.createVault(PASSWORD);
    database.insertEntry({
        title: 'Mail', login: 'user@example.com', password: 'mail-password', category: 'Почта'
    });

    await assert.rejects(
        () => database.changeMasterPassword(WRONG_PASSWORD, NEW_PASSWORD),
        /Неверный текущий мастер-пароль/);
    await database.changeMasterPassword(PASSWORD, NEW_PASSWORD);

    const entry = database.loadEntriesWithReport().entries[0];
    assert.equal(entry.title, 'Mail');
    assert.equal(entry.password, 'mail-password');
    database.close();

    const reopened = await VaultDatabase.open(dbPath);
    assert.equal(await reopened.unlock(PASSWORD), false);
    assert.equal(await reopened.unlock(NEW_PASSWORD), true);
    assert.equal(reopened.loadEntriesWithReport().entries[0].title, 'Mail');
    reopened.close();
});

test('migrates legacy database to record UUID AAD', async (t) => {
    const dbPath = path.join(tempDir(t), 'legacy.db');
    const iterations = 100_000;
    const salt = Crypto.randomBytes(Crypto.SALT_LENGTH);
    const legacyKey = await Crypto.deriveKey(PASSWORD, salt, iterations);

    const SQL = await initSqlJs({ locateFile: () => WASM_PATH });
    const raw = new SQL.Database();
    raw.run(`CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)`);
    raw.run(`
        CREATE TABLE entries (
            id           INTEGER PRIMARY KEY AUTOINCREMENT,
            title_enc    BLOB NOT NULL,
            login_enc    BLOB NOT NULL,
            password_enc BLOB NOT NULL,
            created_at   TEXT NOT NULL,
            updated_at   TEXT NOT NULL
        )
    `);
    raw.run('INSERT INTO meta (key, value) VALUES (?, ?)', ['salt', salt.toString('base64')]);
    raw.run('INSERT INTO meta (key, value) VALUES (?, ?)', ['iterations', String(iterations)]);
    raw.run('INSERT INTO meta (key, value) VALUES (?, ?)', [
        'verifier',
        Crypto.encrypt(VERIFIER_PLAIN, legacyKey, AAD_VERIFIER).toString('base64')
    ]);
    raw.run('INSERT INTO meta (key, value) VALUES (?, ?)', ['schema_version', '1']);

    const now = new Date().toISOString();
    raw.run(`
        INSERT INTO entries
            (title_enc, login_enc, password_enc, created_at, updated_at)
        VALUES (?, ?, ?, ?, ?)
    `, [
        Crypto.encrypt('Legacy', legacyKey, LEGACY_AAD_TITLE),
        Crypto.encrypt('legacy@example.com', legacyKey, LEGACY_AAD_LOGIN),
        Crypto.encrypt('legacy-password', legacyKey, LEGACY_AAD_PASSWORD),
        now,
        now
    ]);
    fs.writeFileSync(dbPath, Buffer.from(raw.export()));
    raw.close();

    const database = await VaultDatabase.open(dbPath);
    assert.equal(await database.unlock(PASSWORD), true);
    const result = database.loadEntriesWithReport();
    assert.equal(result.entries.length, 1);
    assert.equal(result.corrupted.length, 0);
    assert.equal(result.entries[0].title, 'Legacy');
    assert.equal(result.entries[0].login, 'legacy@example.com');
    assert.equal(result.entries[0].password, 'legacy-password');
    assert.equal(result.entries[0].category, DEFAULT_CATEGORY);
    database.close();

    const check = await openRaw(dbPath);
    const statement = check.prepare('SELECT record_uuid, title_enc FROM entries');
    assert.equal(statement.step(), true);
    const row = statement.getAsObject();
    statement.free();
    const uuid = String(row.record_uuid);
    assert.ok(uuid.length > 0);
    const title = Crypto.decrypt(
        Buffer.from(row.title_enc),
        legacyKey,
        AAD_TITLE + ':' + uuid);
    assert.equal(title, 'Legacy');
    check.close();
});

test('rejects out-of-range iteration count', async (t) => {
    const dbPath = path.join(tempDir(t), 'vault.db');
    const database = await VaultDatabase.open(dbPath);
    await database.createVault(PASSWORD);
    database.close();

    const raw = await openRaw(dbPath);
    raw.run("UPDATE meta SET value = '1' WHERE key = 'iterations'");
    saveRaw(raw, dbPath);

    const reopened = await VaultDatabase.open(dbPath);
    await assert.rejects(
        () => reopened.unlock(PASSWORD),
        /недопустимое число итераций/);
    reopened.close();
});

test('lock wipes the key and blocks CRUD', async (t) => {
    const dbPath = path.join(tempDir(t), 'vault.db');
    const database = await VaultDatabase.open(dbPath);
    await database.createVault(PASSWORD);
    assert.equal(database.isUnlocked(), true);
    database.lock();
    assert.equal(database.isUnlocked(), false);
    assert.throws(() => database.loadEntriesWithReport(), /заблокировано/);
    assert.equal(await database.unlock(PASSWORD), true);
    assert.equal(database.isUnlocked(), true);
    database.close();
});

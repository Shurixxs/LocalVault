'use strict';

// SQLite-хранилище (sql.js, WASM). Схема и шифрование совместимы с Java-версией:
// meta(salt, iterations, verifier, schema_version) + entries(record_uuid, *_enc, category).
// В базе только шифротекст; соль, итерации и verifier лежат в meta.

const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const PasswordPolicy = require('../shared/password-policy');
const Crypto = require('./crypto');
const { restrictDirectory, restrictFile } = require('./file-permissions');

const DEFAULT_CATEGORY = 'Без категории';
const BASE_CATEGORIES = Object.freeze([
    DEFAULT_CATEGORY, 'Работа', 'Личное', 'Финансы', 'Почта', 'Соцсети', 'Другое'
]);

const META_SALT = 'salt';
const META_ITERATIONS = 'iterations';
const META_VERIFIER = 'verifier';
const META_SCHEMA_VERSION = 'schema_version';
const CURRENT_SCHEMA_VERSION = 2;

const VERIFIER_PLAIN = 'LOCALVAULT-VERIFIER-V1';
const AAD_VERIFIER = 'localvault.verifier.v1';
const AAD_TITLE = 'localvault.entry.title.v2';
const AAD_LOGIN = 'localvault.entry.login.v2';
const AAD_PASSWORD = 'localvault.entry.password.v2';
const AAD_CATEGORY = 'localvault.entry.category.v2';

// AAD старого формата нужен только для миграции баз 1.0.x.
const LEGACY_AAD_TITLE = 'localvault.entry.title.v1';
const LEGACY_AAD_LOGIN = 'localvault.entry.login.v1';
const LEGACY_AAD_PASSWORD = 'localvault.entry.password.v1';
const LEGACY_AAD_CATEGORY = 'localvault.entry.category.v1';

// Границы итераций: защита от слабого значения или CPU-DoS из БД.
const MIN_ITERATIONS = 100_000;
const MAX_ITERATIONS = 5_000_000;

function normalizeCategory(category) {
    if (category === null || category === undefined) {
        return DEFAULT_CATEGORY;
    }
    const trimmed = String(category).trim();
    return trimmed.length === 0 ? DEFAULT_CATEGORY : trimmed;
}

function aad(base, uuid) {
    return base + ':' + uuid;
}

function toBuffer(value) {
    if (value === null || value === undefined) {
        return null;
    }
    if (Buffer.isBuffer(value)) {
        return Buffer.from(value);
    }
    if (value instanceof Uint8Array) {
        return Buffer.from(value);
    }
    return Buffer.from(String(value), 'utf8');
}

function decodeBase64(text, label) {
    if (typeof text !== 'string') {
        throw new Error('Хранилище повреждено: некорректные метаданные (' + label + ')');
    }
    const normalized = text.trim();
    if (normalized.length === 0 || normalized.length % 4 !== 0
            || !/^[A-Za-z0-9+/]+={0,2}$/.test(normalized)) {
        throw new Error('Хранилище повреждено: некорректные метаданные (' + label + ')');
    }
    return Buffer.from(normalized, 'base64');
}

function parseIterations(text) {
    if (typeof text !== 'string' || !/^\d+$/.test(text.trim())) {
        throw new Error('Хранилище повреждено: неверное число итераций');
    }
    const iterations = Number.parseInt(text.trim(), 10);
    if (!Number.isSafeInteger(iterations)
            || iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
        throw new Error('Хранилище повреждено: недопустимое число итераций');
    }
    return iterations;
}

function defaultLocateFile(file) {
    const candidates = [];
    if (process.resourcesPath) {
        candidates.push(path.join(
            process.resourcesPath, 'app.asar.unpacked', 'node_modules', 'sql.js', 'dist', file));
    }
    candidates.push(path.join(__dirname, '..', '..', 'node_modules', 'sql.js', 'dist', file));
    for (const candidate of candidates) {
        if (fs.existsSync(candidate)) {
            return candidate;
        }
    }
    return require.resolve('sql.js/dist/' + file);
}

class VaultDatabase {
    constructor(dbPath, options = {}) {
        this.dbPath = path.resolve(dbPath);
        this.locateFile = options.locateFile || defaultLocateFile;
        this.db = null;
        this.key = null;
        this.walDetected = false;
    }

    static async open(dbPath, options = {}) {
        const instance = new VaultDatabase(dbPath, options);
        await instance.openInternal();
        return instance;
    }

    async openInternal() {
        const parent = path.dirname(this.dbPath);
        fs.mkdirSync(parent, { recursive: true });
        restrictDirectory(parent);

        const initSqlJs = require('sql.js');
        const SQL = await initSqlJs({ locateFile: this.locateFile });

        let bytes = null;
        if (fs.existsSync(this.dbPath)) {
            bytes = fs.readFileSync(this.dbPath);
        }
        try {
            this.db = bytes && bytes.length > 0
                ? new SQL.Database(new Uint8Array(bytes))
                : new SQL.Database();
        } catch (error) {
            throw new Error('Не удалось открыть базу данных: файл повреждён или не является SQLite');
        }

        const walPath = this.dbPath + '-wal';
        if (fs.existsSync(walPath) && fs.statSync(walPath).size > 0) {
            this.walDetected = true;
        }

        this.db.run('PRAGMA foreign_keys = ON');
        this.createSchema();
        if (!fs.existsSync(this.dbPath)) {
            this.persist();
        }
        restrictFile(this.dbPath);
    }

    createSchema() {
        this.db.run(`
            CREATE TABLE IF NOT EXISTS meta (
                key   TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )
        `);
        this.db.run(`
            CREATE TABLE IF NOT EXISTS entries (
                id           INTEGER PRIMARY KEY AUTOINCREMENT,
                record_uuid  TEXT,
                title_enc    BLOB NOT NULL,
                login_enc    BLOB NOT NULL,
                password_enc BLOB NOT NULL,
                category     BLOB,
                created_at   TEXT NOT NULL,
                updated_at   TEXT NOT NULL
            )
        `);
        if (!this.hasColumn('category')) {
            this.db.run('ALTER TABLE entries ADD COLUMN category BLOB');
        }
        if (!this.hasColumn('record_uuid')) {
            this.db.run('ALTER TABLE entries ADD COLUMN record_uuid TEXT');
        }
        this.db.run(`
            CREATE UNIQUE INDEX IF NOT EXISTS idx_entries_record_uuid
            ON entries(record_uuid)
        `);
    }

    hasColumn(column) {
        const result = this.db.exec('PRAGMA table_info(entries)');
        if (result.length === 0) {
            return false;
        }
        const nameIndex = result[0].columns.indexOf('name');
        return result[0].values.some(
            (row) => String(row[nameIndex]).toLowerCase() === column.toLowerCase());
    }

    readMeta(metaKey) {
        const statement = this.db.prepare('SELECT value FROM meta WHERE key = ?');
        try {
            statement.bind([metaKey]);
            if (statement.step()) {
                return statement.getAsObject().value;
            }
            return null;
        } finally {
            statement.free();
        }
    }

    writeMeta(metaKey, value) {
        this.db.run(
            'INSERT INTO meta (key, value) VALUES (?, ?) '
            + 'ON CONFLICT(key) DO UPDATE SET value = excluded.value',
            [metaKey, value]);
    }

    isInitialized() {
        return this.readMeta(META_SALT) !== null;
    }

    isUnlocked() {
        return this.key !== null;
    }

    async createVault(masterPassword) {
        if (this.isInitialized()) {
            throw new Error('Хранилище уже создано');
        }
        const policyError = PasswordPolicy.validate(masterPassword);
        if (policyError !== null) {
            throw new Error(policyError);
        }

        const salt = Crypto.randomBytes(Crypto.SALT_LENGTH);
        const key = await Crypto.deriveKey(masterPassword, salt, Crypto.ITERATIONS);
        try {
            const verifier = Crypto.encrypt(VERIFIER_PLAIN, key, AAD_VERIFIER);
            this.transaction(() => {
                this.writeMeta(META_SALT, salt.toString('base64'));
                this.writeMeta(META_ITERATIONS, String(Crypto.ITERATIONS));
                this.writeMeta(META_VERIFIER, verifier.toString('base64'));
                this.writeMeta(META_SCHEMA_VERSION, String(CURRENT_SCHEMA_VERSION));
            });
            this.persist();
            this.setKey(key);
        } catch (error) {
            Crypto.wipe(key);
            throw error;
        }
    }

    async unlock(masterPassword) {
        const { iterations, salt, verifier } = this.readKdfMeta();
        const candidate = await Crypto.deriveKey(masterPassword, salt, iterations);
        let verified = false;
        try {
            const check = Crypto.decrypt(verifier, candidate, AAD_VERIFIER);
            verified = Crypto.constantTimeEquals(VERIFIER_PLAIN, check);
        } catch (error) {
            if (error instanceof Crypto.CryptoError) {
                verified = false;
            } else {
                Crypto.wipe(candidate);
                throw error;
            }
        }
        if (!verified) {
            Crypto.wipe(candidate);
            return false;
        }

        this.setKey(candidate);
        try {
            if (this.migrateRecordUuids()) {
                this.persist();
            }
        } catch (error) {
            this.lock();
            throw error;
        }
        return true;
    }

    readKdfMeta() {
        const saltBase64 = this.readMeta(META_SALT);
        const iterationsText = this.readMeta(META_ITERATIONS);
        const verifierBase64 = this.readMeta(META_VERIFIER);
        if (saltBase64 === null || iterationsText === null || verifierBase64 === null) {
            throw new Error('Хранилище повреждено: отсутствуют метаданные');
        }
        const iterations = parseIterations(iterationsText);
        const salt = decodeBase64(saltBase64, 'salt');
        const verifier = decodeBase64(verifierBase64, 'verifier');
        if (salt.length < Crypto.SALT_LENGTH) {
            throw new Error('Хранилище повреждено: слишком короткая соль');
        }
        return { iterations, salt, verifier };
    }

    migrateRecordUuids() {
        const currentKey = this.requireKey();
        const rows = this.readRows(`
            SELECT id, record_uuid, title_enc, login_enc, password_enc, category
              FROM entries
             WHERE record_uuid IS NULL OR TRIM(record_uuid) = ''
        `);
        if (rows.length === 0
                && this.readMeta(META_SCHEMA_VERSION) === String(CURRENT_SCHEMA_VERSION)) {
            return false;
        }

        this.transaction(() => {
            for (const row of rows) {
                let title;
                let login;
                let password;
                let category;
                try {
                    title = Crypto.decrypt(row.titleEnc, currentKey, LEGACY_AAD_TITLE);
                    login = Crypto.decrypt(row.loginEnc, currentKey, LEGACY_AAD_LOGIN);
                    password = Crypto.decrypt(row.passwordEnc, currentKey, LEGACY_AAD_PASSWORD);
                    category = (row.categoryEnc === null || row.categoryEnc.length === 0)
                        ? DEFAULT_CATEGORY
                        : Crypto.decrypt(row.categoryEnc, currentKey, LEGACY_AAD_CATEGORY);
                } catch (error) {
                    if (error instanceof Crypto.CryptoError) {
                        console.warn('[LocalVault] Запись ' + row.id
                            + ' не мигрирована: повреждённый шифротекст');
                        continue;
                    }
                    throw error;
                }

                const uuid = crypto.randomUUID();
                this.db.run(`
                    UPDATE entries
                       SET record_uuid = ?, title_enc = ?, login_enc = ?,
                           password_enc = ?, category = ?
                     WHERE id = ?
                `, [
                    uuid,
                    Crypto.encrypt(title, currentKey, aad(AAD_TITLE, uuid)),
                    Crypto.encrypt(login, currentKey, aad(AAD_LOGIN, uuid)),
                    Crypto.encrypt(password, currentKey, aad(AAD_PASSWORD, uuid)),
                    Crypto.encrypt(category, currentKey, aad(AAD_CATEGORY, uuid)),
                    row.id
                ]);
            }
            this.writeMeta(META_SCHEMA_VERSION, String(CURRENT_SCHEMA_VERSION));
        });
        return true;
    }

    loadEntriesWithReport() {
        const currentKey = this.requireKey();
        const rows = this.readRows(`
            SELECT id, record_uuid, title_enc, login_enc, password_enc, category
              FROM entries
        `);
        const entries = [];
        const corrupted = [];

        for (const row of rows) {
            try {
                const title = this.decryptField(
                    row.titleEnc, currentKey, row.recordUuid, AAD_TITLE, LEGACY_AAD_TITLE);
                const login = this.decryptField(
                    row.loginEnc, currentKey, row.recordUuid, AAD_LOGIN, LEGACY_AAD_LOGIN);
                const password = this.decryptField(
                    row.passwordEnc, currentKey, row.recordUuid, AAD_PASSWORD, LEGACY_AAD_PASSWORD);
                const category = (row.categoryEnc === null || row.categoryEnc.length === 0)
                    ? DEFAULT_CATEGORY
                    : this.decryptField(
                        row.categoryEnc, currentKey, row.recordUuid,
                        AAD_CATEGORY, LEGACY_AAD_CATEGORY);
                entries.push({
                    id: row.id,
                    title,
                    login,
                    password,
                    category: normalizeCategory(category)
                });
            } catch (error) {
                if (error instanceof Crypto.CryptoError) {
                    corrupted.push({ id: row.id, reason: error.message });
                } else {
                    throw error;
                }
            }
        }

        entries.sort((first, second) => {
            const left = first.title.toLowerCase();
            const right = second.title.toLowerCase();
            return left < right ? -1 : left > right ? 1 : 0;
        });
        return { entries, corrupted };
    }

    insertEntry(entry) {
        const currentKey = this.requireKey();
        const { title, login, password, category } = validateEntry(entry);
        const uuid = crypto.randomUUID();
        const now = new Date().toISOString();
        const normalizedCategory = normalizeCategory(category);

        this.db.run(`
            INSERT INTO entries
                (record_uuid, title_enc, login_enc, password_enc, category, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
        `, [
            uuid,
            Crypto.encrypt(title, currentKey, aad(AAD_TITLE, uuid)),
            Crypto.encrypt(login, currentKey, aad(AAD_LOGIN, uuid)),
            Crypto.encrypt(password, currentKey, aad(AAD_PASSWORD, uuid)),
            Crypto.encrypt(normalizedCategory, currentKey, aad(AAD_CATEGORY, uuid)),
            now,
            now
        ]);
        const result = this.db.exec('SELECT last_insert_rowid() AS id');
        const id = Number(result[0].values[0][0]);
        this.persist();
        return id;
    }

    updateEntry(id, entry) {
        const currentKey = this.requireKey();
        const { title, login, password, category } = validateEntry(entry);
        let uuid = this.findRecordUuid(id);
        if (uuid === null || uuid === undefined || String(uuid).trim() === '') {
            uuid = crypto.randomUUID();
        }
        const normalizedCategory = normalizeCategory(category);
        this.db.run(`
            UPDATE entries
               SET record_uuid = ?, title_enc = ?, login_enc = ?, password_enc = ?,
                   category = ?, updated_at = ?
             WHERE id = ?
        `, [
            uuid,
            Crypto.encrypt(title, currentKey, aad(AAD_TITLE, uuid)),
            Crypto.encrypt(login, currentKey, aad(AAD_LOGIN, uuid)),
            Crypto.encrypt(password, currentKey, aad(AAD_PASSWORD, uuid)),
            Crypto.encrypt(normalizedCategory, currentKey, aad(AAD_CATEGORY, uuid)),
            new Date().toISOString(),
            id
        ]);
        const modified = this.db.getRowsModified() === 1;
        this.persist();
        return modified;
    }

    deleteEntry(id) {
        this.requireKey();
        this.db.run('DELETE FROM entries WHERE id = ?', [id]);
        const modified = this.db.getRowsModified() === 1;
        this.persist();
        return modified;
    }

    deleteEntries(ids) {
        this.requireKey();
        let deleted = 0;
        this.transaction(() => {
            for (const id of ids) {
                this.db.run('DELETE FROM entries WHERE id = ?', [id]);
                deleted += this.db.getRowsModified();
            }
        });
        this.persist();
        return deleted;
    }

    async changeMasterPassword(currentPassword, newPassword) {
        if (typeof currentPassword !== 'string' || currentPassword.length === 0) {
            throw new Error('Введите текущий мастер-пароль.');
        }
        const policyError = PasswordPolicy.validate(newPassword);
        if (policyError !== null) {
            throw new Error(policyError);
        }

        const { iterations, salt, verifier } = this.readKdfMeta();
        const currentKey = await Crypto.deriveKey(currentPassword, salt, iterations);
        try {
            let verified = false;
            try {
                const check = Crypto.decrypt(verifier, currentKey, AAD_VERIFIER);
                verified = Crypto.constantTimeEquals(VERIFIER_PLAIN, check);
            } catch (error) {
                if (!(error instanceof Crypto.CryptoError)) {
                    throw error;
                }
            }
            if (!verified) {
                throw new Error('Неверный текущий мастер-пароль.');
            }

            const newSalt = Crypto.randomBytes(Crypto.SALT_LENGTH);
            const newKey = await Crypto.deriveKey(newPassword, newSalt, Crypto.ITERATIONS);
            try {
                const newVerifier = Crypto.encrypt(VERIFIER_PLAIN, newKey, AAD_VERIFIER);
                const rows = this.readRows(`
                    SELECT id, record_uuid, title_enc, login_enc, password_enc, category
                      FROM entries
                `);

                this.transaction(() => {
                    for (const row of rows) {
                        let uuid = row.recordUuid;
                        if (uuid === null || uuid === undefined || String(uuid).trim() === '') {
                            uuid = crypto.randomUUID();
                        }
                        const title = this.decryptField(
                            row.titleEnc, currentKey, row.recordUuid, AAD_TITLE, LEGACY_AAD_TITLE);
                        const login = this.decryptField(
                            row.loginEnc, currentKey, row.recordUuid, AAD_LOGIN, LEGACY_AAD_LOGIN);
                        const password = this.decryptField(
                            row.passwordEnc, currentKey, row.recordUuid,
                            AAD_PASSWORD, LEGACY_AAD_PASSWORD);
                        const category = (row.categoryEnc === null || row.categoryEnc.length === 0)
                            ? DEFAULT_CATEGORY
                            : this.decryptField(
                                row.categoryEnc, currentKey, row.recordUuid,
                                AAD_CATEGORY, LEGACY_AAD_CATEGORY);

                        this.db.run(`
                            UPDATE entries
                               SET record_uuid = ?, title_enc = ?, login_enc = ?,
                                   password_enc = ?, category = ?
                             WHERE id = ?
                        `, [
                            uuid,
                            Crypto.encrypt(title, newKey, aad(AAD_TITLE, uuid)),
                            Crypto.encrypt(login, newKey, aad(AAD_LOGIN, uuid)),
                            Crypto.encrypt(password, newKey, aad(AAD_PASSWORD, uuid)),
                            Crypto.encrypt(category, newKey, aad(AAD_CATEGORY, uuid)),
                            row.id
                        ]);
                    }

                    this.writeMeta(META_SALT, newSalt.toString('base64'));
                    this.writeMeta(META_ITERATIONS, String(Crypto.ITERATIONS));
                    this.writeMeta(META_VERIFIER, newVerifier.toString('base64'));
                    this.writeMeta(META_SCHEMA_VERSION, String(CURRENT_SCHEMA_VERSION));
                });

                this.persist();
                this.setKey(newKey);
            } catch (error) {
                Crypto.wipe(newKey);
                throw error;
            }
        } finally {
            Crypto.wipe(currentKey);
        }
    }

    lock() {
        if (this.key) {
            Crypto.wipe(this.key);
            this.key = null;
        }
    }

    close() {
        this.lock();
        if (this.db) {
            try {
                this.db.close();
            } catch (error) {
                // При закрытии соединение всё равно освободит ОС.
            } finally {
                this.db = null;
            }
        }
    }

    persist() {
        if (!this.db) {
            return;
        }
        const data = Buffer.from(this.db.export());
        const temp = this.dbPath + '.tmp-' + process.pid;
        fs.writeFileSync(temp, data, { mode: 0o600 });
        try {
            fs.renameSync(temp, this.dbPath);
        } catch (error) {
            try {
                fs.rmSync(temp, { force: true });
            } catch (ignored) {
                // Временный файл останется до следующей очистки.
            }
            throw error;
        }
        restrictFile(this.dbPath);
    }

    findRecordUuid(id) {
        const statement = this.db.prepare('SELECT record_uuid FROM entries WHERE id = ?');
        try {
            statement.bind([id]);
            if (statement.step()) {
                return statement.getAsObject().record_uuid ?? null;
            }
            return null;
        } finally {
            statement.free();
        }
    }

    readRows(sql) {
        const statement = this.db.prepare(sql);
        const rows = [];
        try {
            while (statement.step()) {
                const row = statement.getAsObject();
                rows.push({
                    id: Number(row.id),
                    recordUuid: row.record_uuid === null || row.record_uuid === undefined
                        ? null
                        : String(row.record_uuid),
                    titleEnc: toBuffer(row.title_enc),
                    loginEnc: toBuffer(row.login_enc),
                    passwordEnc: toBuffer(row.password_enc),
                    categoryEnc: toBuffer(row.category)
                });
            }
        } finally {
            statement.free();
        }
        return rows;
    }

    decryptField(payload, key, uuid, currentAad, legacyAad) {
        if (payload === null || payload === undefined || payload.length === 0) {
            throw new Crypto.CryptoError('Повреждённые данные');
        }
        const hasUuid = uuid !== null && uuid !== undefined && String(uuid).trim() !== '';
        const context = hasUuid ? aad(currentAad, uuid) : legacyAad;
        return Crypto.decrypt(payload, key, context);
    }

    requireKey() {
        if (!this.key) {
            throw new Error('Хранилище заблокировано');
        }
        return this.key;
    }

    setKey(key) {
        if (this.key) {
            Crypto.wipe(this.key);
        }
        this.key = key;
    }

    transaction(work) {
        this.db.run('BEGIN');
        try {
            work();
            this.db.run('COMMIT');
        } catch (error) {
            try {
                this.db.run('ROLLBACK');
            } catch (rollbackError) {
                // Исходная ошибка важнее.
            }
            throw error;
        }
    }
}

function validateEntry(entry) {
    if (!entry || typeof entry !== 'object') {
        throw new Error('Некорректная запись');
    }
    if (entry.title === null || entry.title === undefined) {
        throw new Error('Название записи не задано');
    }
    if (entry.password === null || entry.password === undefined) {
        throw new Error('Пароль не может быть пустым');
    }
    return {
        title: String(entry.title),
        login: entry.login === null || entry.login === undefined ? '' : String(entry.login),
        password: String(entry.password),
        category: entry.category
    };
}

module.exports = {
    VaultDatabase,
    DEFAULT_CATEGORY,
    BASE_CATEGORIES,
    MIN_ITERATIONS,
    MAX_ITERATIONS,
    CURRENT_SCHEMA_VERSION,
    VERIFIER_PLAIN,
    AAD_VERIFIER,
    AAD_TITLE,
    AAD_LOGIN,
    AAD_PASSWORD,
    AAD_CATEGORY,
    LEGACY_AAD_TITLE,
    LEGACY_AAD_LOGIN,
    LEGACY_AAD_PASSWORD,
    LEGACY_AAD_CATEGORY,
    normalizeCategory
};

package com.example.vault;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

// SQLite-хранилище записей. В БД только шифротекст; соль, итерации и verifier лежат в meta.
public class DatabaseManager implements AutoCloseable {

    private static final Logger LOGGER = Logger.getLogger(DatabaseManager.class.getName());

    public static final String DEFAULT_CATEGORY = "Без категории";

    private static final String META_SALT = "salt";
    private static final String META_ITERATIONS = "iterations";
    private static final String META_VERIFIER = "verifier";
    private static final String META_SCHEMA_VERSION = "schema_version";
    private static final int CURRENT_SCHEMA_VERSION = 2;

    private static final String VERIFIER_PLAIN = "LOCALVAULT-VERIFIER-V1";
    private static final String AAD_VERIFIER = "localvault.verifier.v1";
    private static final String AAD_TITLE = "localvault.entry.title.v2";
    private static final String AAD_LOGIN = "localvault.entry.login.v2";
    private static final String AAD_PASSWORD = "localvault.entry.password.v2";
    private static final String AAD_CATEGORY = "localvault.entry.category.v2";

    // AAD старого формата нужен только для миграции баз 1.0.x.
    private static final String LEGACY_AAD_TITLE = "localvault.entry.title.v1";
    private static final String LEGACY_AAD_LOGIN = "localvault.entry.login.v1";
    private static final String LEGACY_AAD_PASSWORD = "localvault.entry.password.v1";
    private static final String LEGACY_AAD_CATEGORY = "localvault.entry.category.v1";

    // Границы итераций: защита от слабого значения или CPU-DoS из БД.
    private static final int MIN_ITERATIONS = 100_000;
    private static final int MAX_ITERATIONS = 5_000_000;

    private static final String DEFAULT_DIRECTORY = ".localvault";
    private static final String DEFAULT_FILE = "vault.db";

    private final Path databasePath;
    private Connection connection;
    private volatile SecretKey key;

    // 1. Открывает SQLite-базу и создаёт схему.
    public DatabaseManager(Path databasePath) throws SQLException {
        this.databasePath = databasePath.toAbsolutePath();
        Path parent = this.databasePath.getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
                FilePermissions.restrictDirectory(parent);
            } catch (IOException e) {
                throw new SQLException("Не удалось создать каталог для базы данных: " + parent, e);
            }
        }

        connection = DriverManager.getConnection("jdbc:sqlite:" + this.databasePath);
        FilePermissions.restrictFile(this.databasePath);
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode = WAL");
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA busy_timeout = 5000");
        }
        createSchema();
    }

    // Открывает ~/.localvault/vault.db; путь можно переопределить через -Dlocalvault.db.
    // 2. Открывает базу по умолчанию.
    public static DatabaseManager openDefault() throws SQLException {
        String customPath = System.getProperty("localvault.db");
        Path path = (customPath == null || customPath.isBlank())
                ? Path.of(System.getProperty("user.home"), DEFAULT_DIRECTORY, DEFAULT_FILE)
                : Path.of(customPath);
        return new DatabaseManager(path);
    }

    // 3. Создаёт таблицы meta и entries.
    private void createSchema() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS meta (
                        key   TEXT PRIMARY KEY,
                        value TEXT NOT NULL
                    )
                    """);
            statement.execute("""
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
                    """);
        }
        ensureCategoryColumn();
        ensureRecordUuidColumn();
        ensureRecordUuidIndex();
    }

    // Миграция старых баз: колонка category появилась позже и хранит шифротекст.
    // 4. Добавляет колонку category в старые базы.
    private void ensureCategoryColumn() throws SQLException {
        if (!hasColumn("category")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE entries ADD COLUMN category BLOB");
            }
        }
    }

    // 5. Добавляет колонку record_uuid в старые базы.
    private void ensureRecordUuidColumn() throws SQLException {
        if (!hasColumn("record_uuid")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE entries ADD COLUMN record_uuid TEXT");
            }
        }
    }

    // 6. Создаёт уникальный индекс; NULL-значения разрешены до миграции.
    private void ensureRecordUuidIndex() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE UNIQUE INDEX IF NOT EXISTS idx_entries_record_uuid
                    ON entries(record_uuid)
                    """);
        }
    }

    private boolean hasColumn(String column) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA table_info(entries)")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return true;
                }
            }
        }
        return false;
    }

    // 7. Проверяет, создано ли хранилище.
    public synchronized boolean isInitialized() throws SQLException {
        return readMeta(META_SALT) != null;
    }

    // Создаёт хранилище и сохраняет соль, итерации и verifier.
    // 8. Создаёт хранилище: соль, ключ и verifier.
    public synchronized void createVault(char[] masterPassword) throws SQLException {
        if (isInitialized()) {
            throw new IllegalStateException("Хранилище уже создано");
        }
        String policyError = PasswordPolicy.validate(masterPassword);
        if (policyError != null) {
            throw new IllegalArgumentException(policyError);
        }

        byte[] salt = CryptoUtils.randomBytes(CryptoUtils.SALT_LENGTH);
        SecretKey newKey = CryptoUtils.deriveKey(masterPassword, salt, CryptoUtils.ITERATIONS);
        byte[] verifier = CryptoUtils.encrypt(VERIFIER_PLAIN, newKey, AAD_VERIFIER);

        boolean previousAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            writeMeta(META_SALT, Base64.getEncoder().encodeToString(salt));
            writeMeta(META_ITERATIONS, Integer.toString(CryptoUtils.ITERATIONS));
            writeMeta(META_VERIFIER, Base64.getEncoder().encodeToString(verifier));
            writeMeta(META_SCHEMA_VERSION, Integer.toString(CURRENT_SCHEMA_VERSION));
            connection.commit();
            this.key = newKey;
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(previousAutoCommit);
        }
    }

    // Проверяет мастер-пароль по GCM-тегу verifier.
    // 9. Проверяет мастер-пароль и разблокирует хранилище.
    public synchronized boolean unlock(char[] masterPassword) throws SQLException {
        String saltBase64 = readMeta(META_SALT);
        String iterationsText = readMeta(META_ITERATIONS);
        String verifierBase64 = readMeta(META_VERIFIER);
        if (saltBase64 == null || iterationsText == null || verifierBase64 == null) {
            throw new SQLException("Хранилище повреждено: отсутствуют метаданные");
        }

        final int iterations;
        try {
            iterations = Integer.parseInt(iterationsText);
        } catch (NumberFormatException e) {
            throw new SQLException("Хранилище повреждено: неверное число итераций", e);
        }
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            throw new SQLException("Хранилище повреждено: недопустимое число итераций");
        }

        final byte[] salt;
        final byte[] verifier;
        try {
            salt = Base64.getDecoder().decode(saltBase64);
            verifier = Base64.getDecoder().decode(verifierBase64);
        } catch (IllegalArgumentException e) {
            throw new SQLException("Хранилище повреждено: некорректные метаданные", e);
        }
        if (salt.length < CryptoUtils.SALT_LENGTH) {
            throw new SQLException("Хранилище повреждено: слишком короткая соль");
        }

        SecretKey candidate = CryptoUtils.deriveKey(masterPassword, salt, iterations);
        try {
            String check = CryptoUtils.decrypt(verifier, candidate, AAD_VERIFIER);
            if (!CryptoUtils.constantTimeEquals(VERIFIER_PLAIN, check)) {
                return false;
            }
        } catch (CryptoUtils.CryptoException e) {
            return false;
        }

        this.key = candidate;
        try {
            migrateRecordUuids();
        } catch (SQLException | RuntimeException e) {
            this.key = null;
            throw e;
        }
        return true;
    }

    // 10. Привязывает старые записи к record_uuid и перешифровывает их с AAD v2.
    private void migrateRecordUuids() throws SQLException {
        SecretKey currentKey = requireKey();
        List<LegacyRow> rows = new ArrayList<>();
        String sql = """
                SELECT id, title_enc, login_enc, password_enc, category
                  FROM entries
                 WHERE record_uuid IS NULL OR TRIM(record_uuid) = ''
                """;
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(new LegacyRow(
                        rs.getLong("id"),
                        rs.getBytes("title_enc"),
                        rs.getBytes("login_enc"),
                        rs.getBytes("password_enc"),
                        rs.getBytes("category")));
            }
        }

        boolean previousAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            for (LegacyRow row : rows) {
                final String title;
                final String login;
                final String password;
                final String category;
                try {
                    title = CryptoUtils.decrypt(row.titleEnc(), currentKey, LEGACY_AAD_TITLE);
                    login = CryptoUtils.decrypt(row.loginEnc(), currentKey, LEGACY_AAD_LOGIN);
                    password = CryptoUtils.decrypt(row.passwordEnc(), currentKey, LEGACY_AAD_PASSWORD);
                    category = (row.categoryEnc() == null || row.categoryEnc().length == 0)
                            ? DEFAULT_CATEGORY
                            : CryptoUtils.decrypt(row.categoryEnc(), currentKey, LEGACY_AAD_CATEGORY);
                } catch (CryptoUtils.CryptoException e) {
                    LOGGER.log(Level.WARNING,
                            "Запись " + row.id() + " не мигрирована: повреждённый шифротекст");
                    continue;
                }

                String uuid = UUID.randomUUID().toString();
                try (PreparedStatement update = connection.prepareStatement("""
                        UPDATE entries
                           SET record_uuid = ?, title_enc = ?, login_enc = ?,
                               password_enc = ?, category = ?
                         WHERE id = ?
                        """)) {
                    update.setString(1, uuid);
                    update.setBytes(2, CryptoUtils.encrypt(title, currentKey, aad(AAD_TITLE, uuid)));
                    update.setBytes(3, CryptoUtils.encrypt(login, currentKey, aad(AAD_LOGIN, uuid)));
                    update.setBytes(4, CryptoUtils.encrypt(password, currentKey, aad(AAD_PASSWORD, uuid)));
                    update.setBytes(5, CryptoUtils.encrypt(category, currentKey, aad(AAD_CATEGORY, uuid)));
                    update.setLong(6, row.id());
                    update.executeUpdate();
                }
            }
            writeMeta(META_SCHEMA_VERSION, Integer.toString(CURRENT_SCHEMA_VERSION));
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(previousAutoCommit);
        }
    }

    // 11. Читает и расшифровывает все записи, не прерываясь на повреждённых.
    public synchronized LoadResult loadEntriesWithReport() throws SQLException {
        SecretKey currentKey = requireKey();
        List<Entry> result = new ArrayList<>();
        List<CorruptedEntry> corrupted = new ArrayList<>();

        String sql = """
                SELECT id, record_uuid, title_enc, login_enc, password_enc, category
                  FROM entries
                """;
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                long id = rs.getLong("id");
                String uuid = rs.getString("record_uuid");
                try {
                    String title = decryptField(
                            rs.getBytes("title_enc"), currentKey, uuid, AAD_TITLE, LEGACY_AAD_TITLE);
                    String login = decryptField(
                            rs.getBytes("login_enc"), currentKey, uuid, AAD_LOGIN, LEGACY_AAD_LOGIN);
                    String password = decryptField(
                            rs.getBytes("password_enc"), currentKey, uuid, AAD_PASSWORD, LEGACY_AAD_PASSWORD);
                    byte[] categoryBytes = rs.getBytes("category");
                    String category = (categoryBytes == null || categoryBytes.length == 0)
                            ? DEFAULT_CATEGORY
                            : decryptField(categoryBytes, currentKey, uuid, AAD_CATEGORY, LEGACY_AAD_CATEGORY);
                    result.add(new Entry(id, title, login, password, category));
                } catch (CryptoUtils.CryptoException e) {
                    corrupted.add(new CorruptedEntry(id, e.getMessage()));
                }
            }
        }

        result.sort(Comparator.comparing(Entry::title, String.CASE_INSENSITIVE_ORDER));
        return new LoadResult(List.copyOf(result), List.copyOf(corrupted));
    }

    // 12. Совместимый метод без отчёта о повреждённых записях.
    public synchronized List<Entry> loadEntries() throws SQLException {
        return loadEntriesWithReport().entries();
    }

    // 13. Добавляет запись в категорию по умолчанию.
    public synchronized long insertEntry(String title, String login, String password)
            throws SQLException {
        return insertEntry(title, login, password, DEFAULT_CATEGORY);
    }

    // 14. Добавляет запись с указанной категорией.
    public synchronized long insertEntry(String title, String login, String password, String category)
            throws SQLException {
        SecretKey currentKey = requireKey();
        if (title == null) {
            throw new IllegalArgumentException("Название записи не задано");
        }
        String uuid = UUID.randomUUID().toString();
        String now = Instant.now().toString();
        String normalizedCategory = normalizeCategory(category);

        String sql = """
                INSERT INTO entries
                    (record_uuid, title_enc, login_enc, password_enc, category, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement =
                     connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, uuid);
            statement.setBytes(2, CryptoUtils.encrypt(title, currentKey, aad(AAD_TITLE, uuid)));
            statement.setBytes(3, CryptoUtils.encrypt(
                    login == null ? "" : login, currentKey, aad(AAD_LOGIN, uuid)));
            statement.setBytes(4, CryptoUtils.encrypt(password, currentKey, aad(AAD_PASSWORD, uuid)));
            statement.setBytes(5, CryptoUtils.encrypt(
                    normalizedCategory, currentKey, aad(AAD_CATEGORY, uuid)));
            statement.setString(6, now);
            statement.setString(7, now);
            statement.executeUpdate();

            try (ResultSet generatedKeys = statement.getGeneratedKeys()) {
                if (generatedKeys.next()) {
                    return generatedKeys.getLong(1);
                }
            }
        }
        throw new SQLException("SQLite не вернул идентификатор новой записи");
    }

    // 15. Обновляет запись в категории по умолчанию.
    public synchronized boolean updateEntry(long id, String title, String login, String password)
            throws SQLException {
        return updateEntry(id, title, login, password, DEFAULT_CATEGORY);
    }

    // 16. Обновляет запись с указанной категорией.
    public synchronized boolean updateEntry(long id, String title, String login, String password,
                                            String category) throws SQLException {
        SecretKey currentKey = requireKey();
        if (title == null) {
            throw new IllegalArgumentException("Название записи не задано");
        }
        String uuid = findRecordUuid(id);
        if (uuid == null || uuid.isBlank()) {
            uuid = UUID.randomUUID().toString();
        }
        String normalizedCategory = normalizeCategory(category);

        String sql = """
                UPDATE entries
                   SET record_uuid = ?, title_enc = ?, login_enc = ?, password_enc = ?,
                       category = ?, updated_at = ?
                 WHERE id = ?
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, uuid);
            statement.setBytes(2, CryptoUtils.encrypt(title, currentKey, aad(AAD_TITLE, uuid)));
            statement.setBytes(3, CryptoUtils.encrypt(
                    login == null ? "" : login, currentKey, aad(AAD_LOGIN, uuid)));
            statement.setBytes(4, CryptoUtils.encrypt(password, currentKey, aad(AAD_PASSWORD, uuid)));
            statement.setBytes(5, CryptoUtils.encrypt(
                    normalizedCategory, currentKey, aad(AAD_CATEGORY, uuid)));
            statement.setString(6, Instant.now().toString());
            statement.setLong(7, id);
            return statement.executeUpdate() == 1;
        }
    }

    // 17. Удаляет запись по id.
    public synchronized boolean deleteEntry(long id) throws SQLException {
        requireKey();
        try (PreparedStatement statement =
                     connection.prepareStatement("DELETE FROM entries WHERE id = ?")) {
            statement.setLong(1, id);
            return statement.executeUpdate() == 1;
        }
    }

    // 18. Меняет мастер-пароль и перешифровывает все записи.
    public synchronized void changeMasterPassword(char[] currentPassword, char[] newPassword)
            throws SQLException {
        if (currentPassword == null || currentPassword.length == 0) {
            throw new IllegalArgumentException("Введите текущий мастер-пароль.");
        }
        String policyError = PasswordPolicy.validate(newPassword);
        if (policyError != null) {
            throw new IllegalArgumentException(policyError);
        }

        String saltBase64 = readMeta(META_SALT);
        String iterationsText = readMeta(META_ITERATIONS);
        String verifierBase64 = readMeta(META_VERIFIER);
        if (saltBase64 == null || iterationsText == null || verifierBase64 == null) {
            throw new SQLException("Хранилище повреждено: отсутствуют метаданные");
        }

        final int iterations;
        final byte[] salt;
        final byte[] verifier;
        try {
            iterations = Integer.parseInt(iterationsText);
            salt = Base64.getDecoder().decode(saltBase64);
            verifier = Base64.getDecoder().decode(verifierBase64);
        } catch (IllegalArgumentException e) {
            throw new SQLException("Хранилище повреждено: некорректные метаданные", e);
        }
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            throw new SQLException("Хранилище повреждено: недопустимое число итераций");
        }
        if (salt.length < CryptoUtils.SALT_LENGTH) {
            throw new SQLException("Хранилище повреждено: слишком короткая соль");
        }

        SecretKey currentKey = CryptoUtils.deriveKey(currentPassword, salt, iterations);
        try {
            String check = CryptoUtils.decrypt(verifier, currentKey, AAD_VERIFIER);
            if (!CryptoUtils.constantTimeEquals(VERIFIER_PLAIN, check)) {
                throw new IllegalArgumentException("Неверный текущий мастер-пароль.");
            }
        } catch (CryptoUtils.CryptoException e) {
            throw new IllegalArgumentException("Неверный текущий мастер-пароль.", e);
        }

        byte[] newSalt = CryptoUtils.randomBytes(CryptoUtils.SALT_LENGTH);
        SecretKey newKey = CryptoUtils.deriveKey(newPassword, newSalt, CryptoUtils.ITERATIONS);
        byte[] newVerifier = CryptoUtils.encrypt(VERIFIER_PLAIN, newKey, AAD_VERIFIER);

        List<StoredRow> rows = readAllRows();
        boolean previousAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            for (StoredRow row : rows) {
                String uuid = row.recordUuid();
                if (uuid == null || uuid.isBlank()) {
                    uuid = UUID.randomUUID().toString();
                }
                String title = decryptField(
                        row.titleEnc(), currentKey, row.recordUuid(), AAD_TITLE, LEGACY_AAD_TITLE);
                String login = decryptField(
                        row.loginEnc(), currentKey, row.recordUuid(), AAD_LOGIN, LEGACY_AAD_LOGIN);
                String password = decryptField(
                        row.passwordEnc(), currentKey, row.recordUuid(), AAD_PASSWORD, LEGACY_AAD_PASSWORD);
                String category = (row.categoryEnc() == null || row.categoryEnc().length == 0)
                        ? DEFAULT_CATEGORY
                        : decryptField(
                                row.categoryEnc(), currentKey, row.recordUuid(),
                                AAD_CATEGORY, LEGACY_AAD_CATEGORY);

                try (PreparedStatement update = connection.prepareStatement("""
                        UPDATE entries
                           SET record_uuid = ?, title_enc = ?, login_enc = ?,
                               password_enc = ?, category = ?
                         WHERE id = ?
                        """)) {
                    update.setString(1, uuid);
                    update.setBytes(2, CryptoUtils.encrypt(title, newKey, aad(AAD_TITLE, uuid)));
                    update.setBytes(3, CryptoUtils.encrypt(login, newKey, aad(AAD_LOGIN, uuid)));
                    update.setBytes(4, CryptoUtils.encrypt(password, newKey, aad(AAD_PASSWORD, uuid)));
                    update.setBytes(5, CryptoUtils.encrypt(category, newKey, aad(AAD_CATEGORY, uuid)));
                    update.setLong(6, row.id());
                    update.executeUpdate();
                }
            }

            writeMeta(META_SALT, Base64.getEncoder().encodeToString(newSalt));
            writeMeta(META_ITERATIONS, Integer.toString(CryptoUtils.ITERATIONS));
            writeMeta(META_VERIFIER, Base64.getEncoder().encodeToString(newVerifier));
            writeMeta(META_SCHEMA_VERSION, Integer.toString(CURRENT_SCHEMA_VERSION));
            connection.commit();
            this.key = newKey;
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(previousAutoCommit);
        }
    }

    // 19. Блокирует хранилище, забывая ключ.
    public synchronized void lock() {
        key = null;
    }

    // 20. Возвращает путь к файлу базы.
    public Path getDatabasePath() {
        return databasePath;
    }

    // 21. Возвращает путь к security.log рядом с базой.
    public Path getSecurityLogPath() {
        return databasePath.resolveSibling("security.log");
    }

    // 22. Приводит пустую категорию к значению по умолчанию.
    public static String normalizeCategory(String category) {
        return category == null || category.isBlank()
                ? DEFAULT_CATEGORY
                : category.trim();
    }

    // 23. Возвращает ключ или сообщает, что хранилище заблокировано.
    private synchronized SecretKey requireKey() {
        if (key == null) {
            throw new IllegalStateException("Хранилище заблокировано");
        }
        return key;
    }

    private String findRecordUuid(long id) throws SQLException {
        try (PreparedStatement statement =
                     connection.prepareStatement("SELECT record_uuid FROM entries WHERE id = ?")) {
            statement.setLong(1, id);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getString("record_uuid") : null;
            }
        }
    }

    private List<StoredRow> readAllRows() throws SQLException {
        List<StoredRow> rows = new ArrayList<>();
        String sql = """
                SELECT id, record_uuid, title_enc, login_enc, password_enc, category
                  FROM entries
                """;
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(new StoredRow(
                        rs.getLong("id"),
                        rs.getString("record_uuid"),
                        rs.getBytes("title_enc"),
                        rs.getBytes("login_enc"),
                        rs.getBytes("password_enc"),
                        rs.getBytes("category")));
            }
        }
        return rows;
    }

    private static String decryptField(byte[] payload, SecretKey key, String uuid,
                                       String currentAad, String legacyAad) {
        String context = (uuid == null || uuid.isBlank())
                ? legacyAad
                : aad(currentAad, uuid);
        return CryptoUtils.decrypt(payload, key, context);
    }

    private static String aad(String base, String uuid) {
        return base + ":" + uuid;
    }

    // 24. Читает значение из таблицы meta.
    private String readMeta(String metaKey) throws SQLException {
        try (PreparedStatement statement =
                     connection.prepareStatement("SELECT value FROM meta WHERE key = ?")) {
            statement.setString(1, metaKey);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getString("value") : null;
            }
        }
    }

    // 25. Записывает значение в meta.
    private void writeMeta(String metaKey, String value) throws SQLException {
        String sql = """
                INSERT INTO meta (key, value) VALUES (?, ?)
                ON CONFLICT(key) DO UPDATE SET value = excluded.value
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, metaKey);
            statement.setString(2, value);
            statement.executeUpdate();
        }
    }

    // 26. Забывает ключ и закрывает соединение.
    @Override
    public synchronized void close() {
        key = null;
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // Приложение завершается — соединение всё равно будет закрыто ОС.
            } finally {
                connection = null;
            }
        }
    }

    // Запись в расшифрованном виде; существует только в памяти.
    public record Entry(long id, String title, String login, String password, String category) {

        // 27. Нормализует категорию при создании записи.
        public Entry {
            category = normalizeCategory(category);
        }

        // 28. Возвращает название, чтобы пароль не попал в лог.
        @Override
        public String toString() {
            return title;
        }
    }

    // Результат загрузки: целые записи и строки, которые не удалось расшифровать.
    public record LoadResult(List<Entry> entries, List<CorruptedEntry> corrupted) {
        public LoadResult {
            entries = List.copyOf(entries);
            corrupted = List.copyOf(corrupted);
        }
    }

    public record CorruptedEntry(long id, String reason) {
    }

    private record LegacyRow(long id, byte[] titleEnc, byte[] loginEnc,
                             byte[] passwordEnc, byte[] categoryEnc) {
    }

    private record StoredRow(long id, String recordUuid, byte[] titleEnc, byte[] loginEnc,
                             byte[] passwordEnc, byte[] categoryEnc) {
    }
}

//Функция	Что делает
//1. DatabaseManager(path)	Открывает SQLite-базу и создаёт схему.
//2. openDefault()	Открывает базу по умолчанию.
//3. createSchema()	Создаёт таблицы meta и entries.
//4. ensureCategoryColumn()	Добавляет колонку category в старые базы.
//5. ensureRecordUuidColumn()	Добавляет колонку record_uuid в старые базы.
//6. ensureRecordUuidIndex()	Создаёт уникальный индекс по record_uuid.
//7. isInitialized()	Проверяет, создано ли хранилище.
//8. createVault(masterPassword)	Создаёт хранилище: соль, ключ и verifier.
//9. unlock(masterPassword)	Проверяет мастер-пароль и разблокирует хранилище.
//10. migrateRecordUuids()	Привязывает старые записи к record_uuid и перешифровывает их.
//11. loadEntriesWithReport()	Читает записи и отдельно сообщает о повреждённых.
//12. loadEntries()	Читает и расшифровывает все записи.
//13. insertEntry(title, login, password)	Добавляет запись в категорию по умолчанию.
//14. insertEntry(title, login, password, category)	Добавляет запись с указанной категорией.
//15. updateEntry(id, title, login, password)	Обновляет запись в категории по умолчанию.
//16. updateEntry(id, title, login, password, category)	Обновляет запись с указанной категорией.
//17. deleteEntry(id)	Удаляет запись по id.
//18. changeMasterPassword(current, new)	Меняет мастер-пароль и перешифровывает записи.
//19. lock()	Забывает ключ, оставляя соединение открытым.
//20. getDatabasePath()	Возвращает путь к файлу базы.
//21. getSecurityLogPath()	Возвращает путь к security.log рядом с базой.
//22. normalizeCategory(category)	Приводит пустую категорию к значению по умолчанию.
//23. requireKey()	Возвращает ключ или сообщает, что хранилище заблокировано.
//24. readMeta(key)	Читает значение из таблицы meta.
//25. writeMeta(key, value)	Записывает значение в meta.
//26. close()	Забывает ключ и закрывает соединение.
//27. Entry(...)	Нормализует категорию при создании записи.
//28. Entry.toString()	Возвращает название, чтобы пароль не попал в лог.

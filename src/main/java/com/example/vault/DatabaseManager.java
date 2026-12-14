package com.example.vault;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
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

/**
 * SQLite-хранилище записей.
 *
 * <p>В базе лежат только зашифрованные значения. Соль PBKDF2, число итераций и
 * проверочный блок находятся в таблице {@code meta}. Сам мастер-пароль и
 * производный от него ключ на диск не попадают.</p>
 */
public class DatabaseManager implements AutoCloseable {

    public static final int MIN_MASTER_PASSWORD_LENGTH = 8;
    public static final String DEFAULT_CATEGORY = "Без категории";

    private static final String META_SALT = "salt";
    private static final String META_ITERATIONS = "iterations";
    private static final String META_VERIFIER = "verifier";
    private static final String VERIFIER_PLAIN = "LOCALVAULT-VERIFIER-V1";

    private static final String AAD_VERIFIER = "localvault.verifier.v1";
    private static final String AAD_TITLE = "localvault.entry.title.v1";
    private static final String AAD_LOGIN = "localvault.entry.login.v1";
    private static final String AAD_PASSWORD = "localvault.entry.password.v1";
    private static final String AAD_CATEGORY = "localvault.entry.category.v1";

    // Защита от подмены числа итераций в БД: слишком малое значение ослабляет
    // PBKDF2, слишком большое — позволяет устроить CPU-DoS при разблокировке.
    private static final int MIN_ITERATIONS = 100_000;
    private static final int MAX_ITERATIONS = 5_000_000;

    private static final String DEFAULT_DIRECTORY = ".localvault";
    private static final String DEFAULT_FILE = "vault.db";

    private final Path databasePath;
    private Connection connection;
    private SecretKey key;

    public DatabaseManager(Path databasePath) throws SQLException {
        this.databasePath = databasePath.toAbsolutePath();
        Path parent = this.databasePath.getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
                restrictPermissions(parent, "rwx------");
            } catch (IOException e) {
                throw new SQLException("Не удалось создать каталог для базы данных: " + parent, e);
            }
        }

        connection = DriverManager.getConnection("jdbc:sqlite:" + this.databasePath);
        restrictPermissions(this.databasePath, "rw-------");
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode = WAL");
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA busy_timeout = 5000");
        }
        createSchema();
    }

    /**
     * Открывает стандартную базу в {@code ~/.localvault/vault.db}.
     * Путь можно переопределить системным свойством {@code -Dlocalvault.db=...}.
     */
    public static DatabaseManager openDefault() throws SQLException {
        String customPath = System.getProperty("localvault.db");
        Path path = (customPath == null || customPath.isBlank())
                ? Path.of(System.getProperty("user.home"), DEFAULT_DIRECTORY, DEFAULT_FILE)
                : Path.of(customPath);
        return new DatabaseManager(path);
    }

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
    }

    /**
     * Миграция существующей базы: в старых версиях колонки category не было.
     * Значение хранится зашифрованным, поэтому тип BLOB. Для старых записей
     * category останется NULL и будет показана как «Без категории».
     */
    private void ensureCategoryColumn() throws SQLException {
        boolean present = false;
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA table_info(entries)")) {
            while (rs.next()) {
                if ("category".equalsIgnoreCase(rs.getString("name"))) {
                    present = true;
                    break;
                }
            }
        }

        if (!present) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE entries ADD COLUMN category BLOB");
            }
        }
    }

    public boolean isInitialized() throws SQLException {
        return readMeta(META_SALT) != null;
    }

    /**
     * Создаёт новое хранилище: генерирует соль, выводит ключ и сохраняет
     * проверочный блок. После успешного вызова хранилище разблокировано.
     */
    public void createVault(char[] masterPassword) throws SQLException {
        if (isInitialized()) {
            throw new IllegalStateException("Хранилище уже создано");
        }
        if (masterPassword == null || masterPassword.length < MIN_MASTER_PASSWORD_LENGTH) {
            throw new IllegalArgumentException(
                    "Мастер-пароль должен содержать минимум " + MIN_MASTER_PASSWORD_LENGTH + " символов");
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
            connection.commit();
            this.key = newKey;
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(previousAutoCommit);
        }
    }

    /**
     * Проверяет мастер-пароль и оставляет хранилище разблокированным.
     * Неверный пароль определяется по тегу GCM проверочного блока.
     */
    public boolean unlock(char[] masterPassword) throws SQLException {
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
        return true;
    }

    public List<Entry> loadEntries() throws SQLException {
        SecretKey currentKey = requireKey();
        List<Entry> result = new ArrayList<>();

        String sql = "SELECT id, title_enc, login_enc, password_enc, category FROM entries";
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                byte[] categoryBytes = rs.getBytes("category");
                String category = (categoryBytes == null || categoryBytes.length == 0)
                        ? DEFAULT_CATEGORY
                        : CryptoUtils.decrypt(categoryBytes, currentKey, AAD_CATEGORY);
                result.add(new Entry(
                        rs.getLong("id"),
                        CryptoUtils.decrypt(rs.getBytes("title_enc"), currentKey, AAD_TITLE),
                        CryptoUtils.decrypt(rs.getBytes("login_enc"), currentKey, AAD_LOGIN),
                        CryptoUtils.decrypt(rs.getBytes("password_enc"), currentKey, AAD_PASSWORD),
                        category
                ));
            }
        }

        result.sort(Comparator.comparing(Entry::title, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    public long insertEntry(String title, String login, String password) throws SQLException {
        return insertEntry(title, login, password, DEFAULT_CATEGORY);
    }

    public long insertEntry(String title, String login, String password, String category)
            throws SQLException {
        SecretKey currentKey = requireKey();
        String now = Instant.now().toString();
        String normalizedCategory = normalizeCategory(category);

        String sql = """
                INSERT INTO entries (title_enc, login_enc, password_enc, category, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement =
                     connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            statement.setBytes(1, CryptoUtils.encrypt(title, currentKey, AAD_TITLE));
            statement.setBytes(2, CryptoUtils.encrypt(login == null ? "" : login, currentKey, AAD_LOGIN));
            statement.setBytes(3, CryptoUtils.encrypt(password, currentKey, AAD_PASSWORD));
            statement.setBytes(4, CryptoUtils.encrypt(normalizedCategory, currentKey, AAD_CATEGORY));
            statement.setString(5, now);
            statement.setString(6, now);
            statement.executeUpdate();

            try (ResultSet generatedKeys = statement.getGeneratedKeys()) {
                if (generatedKeys.next()) {
                    return generatedKeys.getLong(1);
                }
            }
        }
        throw new SQLException("SQLite не вернул идентификатор новой записи");
    }

    public boolean updateEntry(long id, String title, String login, String password)
            throws SQLException {
        return updateEntry(id, title, login, password, DEFAULT_CATEGORY);
    }

    public boolean updateEntry(long id, String title, String login, String password,
                               String category) throws SQLException {
        SecretKey currentKey = requireKey();
        String normalizedCategory = normalizeCategory(category);

        String sql = """
                UPDATE entries
                   SET title_enc = ?, login_enc = ?, password_enc = ?, category = ?, updated_at = ?
                 WHERE id = ?
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setBytes(1, CryptoUtils.encrypt(title, currentKey, AAD_TITLE));
            statement.setBytes(2, CryptoUtils.encrypt(login == null ? "" : login, currentKey, AAD_LOGIN));
            statement.setBytes(3, CryptoUtils.encrypt(password, currentKey, AAD_PASSWORD));
            statement.setBytes(4, CryptoUtils.encrypt(normalizedCategory, currentKey, AAD_CATEGORY));
            statement.setString(5, Instant.now().toString());
            statement.setLong(6, id);
            return statement.executeUpdate() == 1;
        }
    }

    public boolean deleteEntry(long id) throws SQLException {
        requireKey();
        try (PreparedStatement statement =
                     connection.prepareStatement("DELETE FROM entries WHERE id = ?")) {
            statement.setLong(1, id);
            return statement.executeUpdate() == 1;
        }
    }

    public Path getDatabasePath() {
        return databasePath;
    }

    /** Журнал аудита лежит рядом с базой, но не внутри неё. */
    public Path getSecurityLogPath() {
        return databasePath.resolveSibling("security.log");
    }

    /** Приводит пустую/пробельную категорию к значению по умолчанию. */
    public static String normalizeCategory(String category) {
        return category == null || category.isBlank()
                ? DEFAULT_CATEGORY
                : category.trim();
    }

    private SecretKey requireKey() {
        if (key == null) {
            throw new IllegalStateException("Хранилище заблокировано");
        }
        return key;
    }

    /**
     * На POSIX-системах ограничивает доступ к каталогу/файлу владельцем.
     * Windows не поддерживает POSIX-атрибуты — вызов молча пропускается.
     */
    private static void restrictPermissions(Path path, String permissions) {
        try {
            if (Files.exists(path)) {
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
            }
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows или ФС без поддержки POSIX.
        }
    }

    private String readMeta(String metaKey) throws SQLException {
        try (PreparedStatement statement =
                     connection.prepareStatement("SELECT value FROM meta WHERE key = ?")) {
            statement.setString(1, metaKey);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getString("value") : null;
            }
        }
    }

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

    @Override
    public void close() {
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

    /**
     * Запись в расшифрованном виде. Существует только в памяти, пока хранилище
     * разблокировано.
     */
    public record Entry(long id, String title, String login, String password, String category) {

        public Entry {
            category = normalizeCategory(category);
        }

        /** Не выводим пароль в логи/To String случайно. */
        @Override
        public String toString() {
            return title;
        }
    }
}

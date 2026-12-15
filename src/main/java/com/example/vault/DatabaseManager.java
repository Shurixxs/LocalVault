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

// SQLite-хранилище записей. В БД только шифротекст; соль, итерации и verifier лежат в таблице meta.
public class DatabaseManager implements AutoCloseable {

    public static final int MIN_PASSWORD_LEN = 8;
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

    // Границы итераций: защита от слабого значения или CPU-DoS из БД.
    private static final int MIN_ITERATIONS = 100_000;
    private static final int MAX_ITERATIONS = 5_000_000;

    private static final String DEFAULT_DIRECTORY = ".localvault";
    private static final String DEFAULT_FILE = "vault.db";

    private final Path databasePath;
    private Connection connection;
    private SecretKey key;

    // 1. Открывает SQLite-базу и создаёт схему.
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

    // Миграция старых баз: колонка category появилась позже и хранит шифротекст.
    // 4. Добавляет колонку category в старые базы.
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

    // 5. Проверяет, создано ли хранилище.
    public boolean isInitialized() throws SQLException {
        return readMeta(META_SALT) != null;
    }

    // Создаёт хранилище и сохраняет соль, итерации и verifier.
    // 6. Создаёт хранилище: соль, ключ и verifier.
    public void createVault(char[] masterPassword) throws SQLException {
        if (isInitialized()) {
            throw new IllegalStateException("Хранилище уже создано");
        }
        if (masterPassword == null || masterPassword.length < MIN_PASSWORD_LEN) {
            throw new IllegalArgumentException(
                    "Мастер-пароль должен содержать минимум " + MIN_PASSWORD_LEN + " символов");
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

    // Проверяет мастер-пароль по GCM-тегу verifier.
    // 7. Проверяет мастер-пароль и разблокирует хранилище.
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

    // 8. Читает и расшифровывает все записи.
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

    // 9. Добавляет запись в категорию по умолчанию.
    public long insertEntry(String title, String login, String password) throws SQLException {
        return insertEntry(title, login, password, DEFAULT_CATEGORY);
    }

    // 10. Добавляет запись с указанной категорией.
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

    // 11. Обновляет запись в категории по умолчанию.
    public boolean updateEntry(long id, String title, String login, String password)
            throws SQLException {
        return updateEntry(id, title, login, password, DEFAULT_CATEGORY);
    }

    // 12. Обновляет запись с указанной категорией.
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

    // 13. Удаляет запись по id.
    public boolean deleteEntry(long id) throws SQLException {
        requireKey();
        try (PreparedStatement statement =
                     connection.prepareStatement("DELETE FROM entries WHERE id = ?")) {
            statement.setLong(1, id);
            return statement.executeUpdate() == 1;
        }
    }

    // 14. Возвращает путь к файлу базы.
    public Path getDatabasePath() {
        return databasePath;
    }

    // 15. Возвращает путь к security.log рядом с базой.
    public Path getSecurityLogPath() {
        return databasePath.resolveSibling("security.log");
    }

    // 16. Приводит пустую категорию к значению по умолчанию.
    public static String normalizeCategory(String category) {
        return category == null || category.isBlank()
                ? DEFAULT_CATEGORY
                : category.trim();
    }

    // 17. Возвращает ключ или сообщает, что хранилище заблокировано.
    private SecretKey requireKey() {
        if (key == null) {
            throw new IllegalStateException("Хранилище заблокировано");
        }
        return key;
    }

    // На POSIX ограничивает доступ владельцем; на Windows молча пропускается.
    // 18. Ограничивает права доступа на POSIX-системах.
    private static void restrictPermissions(Path path, String permissions) {
        try {
            if (Files.exists(path)) {
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
            }
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows или ФС без поддержки POSIX.
        }
    }

    // 19. Читает значение из таблицы meta.
    private String readMeta(String metaKey) throws SQLException {
        try (PreparedStatement statement =
                     connection.prepareStatement("SELECT value FROM meta WHERE key = ?")) {
            statement.setString(1, metaKey);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getString("value") : null;
            }
        }
    }

    // 20. Записывает значение в meta.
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

    // 21. Забывает ключ и закрывает соединение.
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

    // Запись в расшифрованном виде; существует только в памяти.
    public record Entry(long id, String title, String login, String password, String category) {

        // 22. Нормализует категорию при создании записи.
        public Entry {
            category = normalizeCategory(category);
        }

        // 23. Возвращает название, чтобы пароль не попал в лог.
        @Override
        public String toString() {
            return title;
        }
    }
}

//Функция	Что делает
//1. DatabaseManager(path)	Открывает SQLite-базу и создаёт схему.
//2. openDefault()	Открывает базу по умолчанию.
//3. createSchema()	Создаёт таблицы meta и entries.
//4. ensureCategoryColumn()	Добавляет колонку category в старые базы.
//5. isInitialized()	Проверяет, создано ли хранилище.
//6. createVault(masterPassword)	Создаёт хранилище: соль, ключ и verifier.
//7. unlock(masterPassword)	Проверяет мастер-пароль и разблокирует хранилище.
//8. loadEntries()	Читает и расшифровывает все записи.
//9. insertEntry(title, login, password)	Добавляет запись в категорию по умолчанию.
//10. insertEntry(title, login, password, category)	Добавляет запись с указанной категорией.
//11. updateEntry(id, title, login, password)	Обновляет запись в категории по умолчанию.
//12. updateEntry(id, title, login, password, category)	Обновляет запись с указанной категорией.
//13. deleteEntry(id)	Удаляет запись по id.
//14. getDatabasePath()	Возвращает путь к файлу базы.
//15. getSecurityLogPath()	Возвращает путь к security.log рядом с базой.
//16. normalizeCategory(category)	Приводит пустую категорию к значению по умолчанию.
//17. requireKey()	Возвращает ключ или сообщает, что хранилище заблокировано.
//18. restrictPermissions(path, permissions)	Ограничивает права доступа на POSIX-системах.
//19. readMeta(key)	Читает значение из таблицы meta.
//20. writeMeta(key, value)	Записывает значение в meta.
//21. close()	Забывает ключ и закрывает соединение.
//22. Entry(...)	Нормализует категорию при создании записи.
//23. Entry.toString()	Возвращает название, чтобы пароль не попал в лог.

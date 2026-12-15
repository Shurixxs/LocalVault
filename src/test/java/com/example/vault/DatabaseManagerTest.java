package com.example.vault;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.SecretKey;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseManagerTest {

    private static final String PASSWORD = "Correct-Horse-Battery-Staple-2026!";
    private static final String NEW_PASSWORD = "Another-Very-Long-Passphrase-2026!";
    private static final String WRONG_PASSWORD = "Definitely-Not-The-Password-2026!";

    @TempDir
    Path tempDir;

    @Test
    void createUnlockAndCrud() throws Exception {
        Path path = tempDir.resolve("vault.db");

        try (DatabaseManager database = new DatabaseManager(path)) {
            assertFalse(database.isInitialized());
            assertThrows(IllegalArgumentException.class,
                    () -> database.createVault("short".toCharArray()));

            database.createVault(PASSWORD.toCharArray());
            assertTrue(database.isInitialized());

            long id = database.insertEntry("GitHub", "alice", "s3cret", "Работа");
            List<DatabaseManager.Entry> entries = database.loadEntries();
            assertEquals(1, entries.size());
            assertEquals("GitHub", entries.get(0).title());
            assertEquals("Работа", entries.get(0).category());

            assertTrue(database.updateEntry(id, "GitHub", "alice2", "s3cret2", "Личное"));
            DatabaseManager.Entry updated = database.loadEntries().get(0);
            assertEquals("alice2", updated.login());
            assertEquals("s3cret2", updated.password());
            assertEquals("Личное", updated.category());

            assertTrue(database.deleteEntry(id));
            assertTrue(database.loadEntries().isEmpty());
        }

        try (DatabaseManager database = new DatabaseManager(path)) {
            assertFalse(database.unlock(WRONG_PASSWORD.toCharArray()));
            assertTrue(database.unlock(PASSWORD.toCharArray()));
            assertTrue(database.loadEntries().isEmpty());
        }
    }

    @Test
    void ciphertextIsBoundToRecordUuid() throws Exception {
        Path path = tempDir.resolve("vault.db");
        long firstId;
        long secondId;

        try (DatabaseManager database = new DatabaseManager(path)) {
            database.createVault(PASSWORD.toCharArray());
            firstId = database.insertEntry("First", "first@example.com", "first-password");
            secondId = database.insertEntry("Second", "second@example.com", "second-password");
        }

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(
                    "UPDATE entries SET title_enc = (SELECT title_enc FROM entries WHERE id = "
                            + secondId + ") WHERE id = " + firstId);
        }

        try (DatabaseManager database = new DatabaseManager(path)) {
            assertTrue(database.unlock(PASSWORD.toCharArray()));
            DatabaseManager.LoadResult result = database.loadEntriesWithReport();
            assertEquals(1, result.entries().size());
            assertEquals(1, result.corrupted().size());
            assertEquals(firstId, result.corrupted().get(0).id());
        }
    }

    @Test
    void corruptedEntryDoesNotBreakOtherEntries() throws Exception {
        Path path = tempDir.resolve("vault.db");
        long corruptedId;
        long healthyId;

        try (DatabaseManager database = new DatabaseManager(path)) {
            database.createVault(PASSWORD.toCharArray());
            corruptedId = database.insertEntry("Broken", "broken@example.com", "broken-password");
            healthyId = database.insertEntry("Healthy", "healthy@example.com", "healthy-password");
        }

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(
                    "UPDATE entries SET password_enc = X'00' WHERE id = " + corruptedId);
        }

        try (DatabaseManager database = new DatabaseManager(path)) {
            assertTrue(database.unlock(PASSWORD.toCharArray()));
            DatabaseManager.LoadResult result = database.loadEntriesWithReport();
            assertEquals(1, result.entries().size());
            assertEquals(healthyId, result.entries().get(0).id());
            assertEquals(1, result.corrupted().size());
            assertEquals(corruptedId, result.corrupted().get(0).id());

            assertTrue(database.deleteEntry(corruptedId));
            assertEquals(1, database.loadEntries().size());
        }
    }

    @Test
    void changeMasterPasswordReencryptsAllEntries() throws Exception {
        Path path = tempDir.resolve("vault.db");

        try (DatabaseManager database = new DatabaseManager(path)) {
            database.createVault(PASSWORD.toCharArray());
            database.insertEntry("Mail", "user@example.com", "mail-password", "Почта");

            database.changeMasterPassword(
                    PASSWORD.toCharArray(), NEW_PASSWORD.toCharArray());

            DatabaseManager.Entry entry = database.loadEntries().get(0);
            assertEquals("Mail", entry.title());
            assertEquals("mail-password", entry.password());
        }

        try (DatabaseManager database = new DatabaseManager(path)) {
            assertFalse(database.unlock(PASSWORD.toCharArray()));
            assertTrue(database.unlock(NEW_PASSWORD.toCharArray()));
            assertEquals("Mail", database.loadEntries().get(0).title());
        }
    }

    @Test
    void migratesLegacyDatabaseToRecordUuidAad() throws Exception {
        Path path = tempDir.resolve("legacy.db");
        byte[] salt = CryptoUtils.randomBytes(CryptoUtils.SALT_LENGTH);
        SecretKey legacyKey = CryptoUtils.deriveKey(
                PASSWORD.toCharArray(), salt, CryptoUtils.ITERATIONS);

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE meta (
                        key   TEXT PRIMARY KEY,
                        value TEXT NOT NULL
                    )
                    """);
            statement.execute("""
                    CREATE TABLE entries (
                        id           INTEGER PRIMARY KEY AUTOINCREMENT,
                        title_enc    BLOB NOT NULL,
                        login_enc    BLOB NOT NULL,
                        password_enc BLOB NOT NULL,
                        created_at   TEXT NOT NULL,
                        updated_at   TEXT NOT NULL
                    )
                    """);
        }

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path)) {
            try (PreparedStatement meta = connection.prepareStatement(
                    "INSERT INTO meta (key, value) VALUES (?, ?)")) {
                writeMeta(meta, "salt", Base64.getEncoder().encodeToString(salt));
                writeMeta(meta, "iterations", Integer.toString(CryptoUtils.ITERATIONS));
                writeMeta(meta, "verifier", Base64.getEncoder().encodeToString(
                        CryptoUtils.encrypt("LOCALVAULT-VERIFIER-V1", legacyKey,
                                "localvault.verifier.v1")));
                writeMeta(meta, "schema_version", "1");
            }

            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO entries
                        (title_enc, login_enc, password_enc, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?)
                    """)) {
                insert.setBytes(1, CryptoUtils.encrypt(
                        "Legacy", legacyKey, "localvault.entry.title.v1"));
                insert.setBytes(2, CryptoUtils.encrypt(
                        "legacy@example.com", legacyKey, "localvault.entry.login.v1"));
                insert.setBytes(3, CryptoUtils.encrypt(
                        "legacy-password", legacyKey, "localvault.entry.password.v1"));
                insert.setString(4, Instant.now().toString());
                insert.setString(5, Instant.now().toString());
                insert.executeUpdate();
            }
        }

        try (DatabaseManager database = new DatabaseManager(path)) {
            assertTrue(database.unlock(PASSWORD.toCharArray()));
            DatabaseManager.LoadResult result = database.loadEntriesWithReport();
            assertEquals(1, result.entries().size());
            assertEquals(0, result.corrupted().size());
            assertEquals("Legacy", result.entries().get(0).title());
            assertEquals("legacy@example.com", result.entries().get(0).login());
            assertEquals("legacy-password", result.entries().get(0).password());
        }

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(
                     "SELECT record_uuid, title_enc FROM entries")) {
            assertTrue(resultSet.next());
            String uuid = resultSet.getString("record_uuid");
            assertNotNull(uuid);
            assertFalse(uuid.isBlank());
            assertEquals("Legacy", CryptoUtils.decrypt(
                    resultSet.getBytes("title_enc"), legacyKey,
                    "localvault.entry.title.v2:" + uuid));
        }
    }

    @Test
    void rejectsOutOfRangeIterationCount() throws Exception {
        Path path = tempDir.resolve("vault.db");

        try (DatabaseManager database = new DatabaseManager(path)) {
            database.createVault(PASSWORD.toCharArray());
        }

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(
                    "UPDATE meta SET value = '1' WHERE key = 'iterations'");
        }

        try (DatabaseManager database = new DatabaseManager(path)) {
            assertThrows(SQLException.class,
                    () -> database.unlock(PASSWORD.toCharArray()));
        }
    }

    private static void writeMeta(PreparedStatement statement, String key, String value)
            throws SQLException {
        statement.setString(1, key);
        statement.setString(2, value);
        statement.executeUpdate();
    }
}

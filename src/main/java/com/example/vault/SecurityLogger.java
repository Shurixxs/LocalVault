package com.example.vault;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Простой аудит-журнал событий безопасности.
 *
 * <p>Файл {@code security.log} создаётся рядом с {@code vault.db}. В журнал
 * попадают только факты успешного/неуспешного входа и служебные события;
 * мастер-пароль, производный ключ и пароли записей туда не записываются.</p>
 *
 * <p>Запись выполняется через {@link Files#writeString(Path, CharSequence,
 * java.nio.charset.Charset, java.nio.file.OpenOption...)} с
 * {@link StandardOpenOption#APPEND}, поэтому журнал не перезаписывается.</p>
 */
public final class SecurityLogger {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Path logFile;

    public SecurityLogger(Path logFile) {
        this.logFile = logFile.toAbsolutePath();
    }

    public void success(String details) {
        write("SUCCESS", details);
    }

    public void failure(String details) {
        write("FAILED", details);
    }

    private synchronized void write(String status, String details) {
        String safeDetails = details == null ? "" : details
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim();
        String line = "[" + LocalDateTime.now().format(TIMESTAMP) + "] ["
                + status + "] " + safeDetails + System.lineSeparator();

        try {
            Path parent = logFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(
                    logFile,
                    line,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND,
                    StandardOpenOption.WRITE);

            // На POSIX-системах журнал не должен быть доступен другим
            // пользователям. На Windows вызов просто игнорируется.
            try {
                Files.setPosixFilePermissions(
                        logFile, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException | IOException ignored) {
                // Windows / ФС без POSIX-атрибутов.
            }
        } catch (IOException e) {
            // Недоступный журнал не должен блокировать вход в приложение.
            System.err.println("Не удалось записать security.log: " + e.getMessage());
        }
    }
}

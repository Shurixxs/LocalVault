package com.example.vault;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

// Пишет события входа в security.log рядом с vault.db; пароли и ключи не логируются.
public final class SecurityLogger {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Path logFile;

    // 1. Запоминает абсолютный путь к файлу журнала.
    public SecurityLogger(Path logFile) {
        this.logFile = logFile.toAbsolutePath();
    }

    // 2. Записывает успешное событие.
    public void success(String details) {
        write("SUCCESS", details);
    }

    // 3. Записывает неуспешное событие.
    public void failure(String details) {
        write("FAILED", details);
    }

    // 4. Дописывает строку в журнал, очищая переводы строк.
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

//Функция	Что делает
//1. SecurityLogger(logFile)	Запоминает абсолютный путь к файлу журнала.
//2. success(details)	Записывает успешное событие.
//3. failure(details)	Записывает неуспешное событие.
//4. write(status, details)	Дописывает строку в журнал, очищая переводы строк и ставя POSIX-права.

package com.example.vault;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.logging.Level;
import java.util.logging.Logger;

// Пишет события входа в security.log рядом с vault.db; пароли и ключи не логируются.
public final class SecurityLogger {

    private static final Logger LOGGER = Logger.getLogger(SecurityLogger.class.getName());
    private static final Object WRITE_LOCK = new Object();

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");
    private static final long MAX_LOG_BYTES = 1_048_576L;
    private static final int ARCHIVE_COUNT = 3;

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
    private void write(String status, String details) {
        String safeDetails = details == null ? "" : details
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim();
        String line = "[" + OffsetDateTime.now().format(TIMESTAMP) + "] ["
                + status + "] " + safeDetails + System.lineSeparator();

        synchronized (WRITE_LOCK) {
            try {
                Path parent = logFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                rotateIfNeeded();
                byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
                try (FileChannel channel = FileChannel.open(
                        logFile,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.APPEND);
                     FileLock ignored = channel.lock()) {
                    channel.write(ByteBuffer.wrap(bytes));
                }
                FilePermissions.restrictFile(logFile);
            } catch (IOException e) {
                // Недоступный журнал не должен блокировать вход в приложение.
                LOGGER.log(Level.WARNING, "Не удалось записать security.log", e);
            }
        }
    }

    // 5. Ротирует журнал: security.log -> .1 -> .2 -> .3.
    private void rotateIfNeeded() throws IOException {
        if (!Files.exists(logFile) || Files.size(logFile) < MAX_LOG_BYTES) {
            return;
        }
        for (int index = ARCHIVE_COUNT - 1; index >= 1; index--) {
            Path source = archive(index);
            if (Files.exists(source)) {
                Files.move(source, archive(index + 1), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Files.move(logFile, archive(1), StandardCopyOption.REPLACE_EXISTING);
    }

    private Path archive(int index) {
        return logFile.resolveSibling(logFile.getFileName() + "." + index);
    }
}

//Функция	Что делает
//1. SecurityLogger(logFile)	Запоминает абсолютный путь к файлу журнала.
//2. success(details)	Записывает успешное событие.
//3. failure(details)	Записывает неуспешное событие.
//4. write(status, details)	Дописывает строку, очищая переводы строк и ставя права.
//5. rotateIfNeeded()	Ротирует журнал по достижении 1 МБ.

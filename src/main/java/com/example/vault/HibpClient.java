package com.example.vault;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

// Have I Been Pwned через k-anonymity: наружу уходят только 5 символов SHA-1.
public final class HibpClient {

    private static final String RANGE_ENDPOINT = "https://api.pwnedpasswords.com/range/";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final HttpClient httpClient;

    public HibpClient() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /**
     * Возвращает количество вхождений пароля в HIBP.
     * Ноль означает, что пароль не найден в известных утечках.
     */
    public CompletableFuture<Long> countLeaks(String password) {
        if (password == null || password.isEmpty()) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Пароль не задан"));
        }

        String hash = sha1Hex(password);
        String prefix = hash.substring(0, 5);
        String suffix = hash.substring(5);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(RANGE_ENDPOINT + prefix))
                .timeout(REQUEST_TIMEOUT)
                .header("Add-Padding", "true")
                .header("User-Agent", "LocalVault/1.1")
                .GET()
                .build();

        return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(response -> {
                    if (response.statusCode() != 200) {
                        throw new CompletionException(new IllegalStateException(
                                "HTTP " + response.statusCode()));
                    }
                    return countLeaks(response.body(), suffix);
                });
    }

    static String sha1Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 недоступен в этой JVM", e);
        }
    }

    static long countLeaks(String body, String suffix) {
        if (body == null || body.isEmpty()) {
            return 0L;
        }
        long total = 0L;
        for (String line : body.split("\\R")) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            if (!line.substring(0, colon).trim().equalsIgnoreCase(suffix)) {
                continue;
            }
            try {
                total = Math.addExact(total, Long.parseLong(line.substring(colon + 1).trim()));
            } catch (NumberFormatException | ArithmeticException ignored) {
                // Некорректная строка от API не должна ломать проверку.
            }
        }
        return total;
    }

    static String rootCause(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank()
                ? current.getClass().getSimpleName()
                : message;
    }
}

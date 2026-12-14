package com.example.vault;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Криптографические примитивы приложения.
 *
 * <ul>
 *   <li>Ключ: PBKDF2-HMAC-SHA256, 256 бит.</li>
 *   <li>Шифрование: AES-256-GCM, случайный IV на каждое значение.</li>
 *   <li>Формат зашифрованного значения: IV (12 байт) || ciphertext || tag (16 байт).</li>
 * </ul>
 *
 * <p>Контекст ({@code context}) передаётся в GCM как AAD. Благодаря этому
 * зашифрованные поля нельзя незаметно поменять местами: заголовок не
 * расшифруется как пароль и наоборот.</p>
 */
public final class CryptoUtils {

    public static final int SALT_LENGTH = 16;
    public static final int ITERATIONS = 600_000;
    public static final int KEY_BITS = 256;
    public static final int GCM_IV_LENGTH = 12;
    public static final int GCM_TAG_BITS = 128;

    public static final int MIN_GENERATED_LENGTH = 12;
    public static final int MAX_GENERATED_LENGTH = 32;

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private static final SecureRandom RANDOM = new SecureRandom();

    // Похожие символы (l, I, O, 0, 1) исключены, чтобы пароль было проще
    // продиктовать или перенести вручную.
    private static final String LOWER = "abcdefghijkmnopqrstuvwxyz";
    private static final String UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String DIGITS = "23456789";
    private static final String SYMBOLS = "!@#$%^&*()-_=+[]{};:,.?/";
    private static final String ALL = LOWER + UPPER + DIGITS + SYMBOLS;

    private CryptoUtils() {
    }

    public static byte[] randomBytes(int length) {
        if (length <= 0) {
            throw new IllegalArgumentException("Длина массива должна быть положительной");
        }
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    /**
     * Выводит AES-ключ из мастер-пароля. Пароль вызывающая сторона обязана
     * затереть после использования.
     */
    public static SecretKey deriveKey(char[] masterPassword, byte[] salt, int iterations) {
        if (masterPassword == null || masterPassword.length == 0) {
            throw new IllegalArgumentException("Мастер-пароль не может быть пустым");
        }
        if (salt == null || salt.length < SALT_LENGTH) {
            throw new IllegalArgumentException("Соль должна быть не короче " + SALT_LENGTH + " байт");
        }
        if (iterations <= 0) {
            throw new IllegalArgumentException("Число итераций должно быть положительным");
        }

        PBEKeySpec spec = new PBEKeySpec(masterPassword, salt, iterations, KEY_BITS);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] keyBytes = factory.generateSecret(spec).getEncoded();
            return new SecretKeySpec(keyBytes, "AES");
        } catch (GeneralSecurityException e) {
            throw new CryptoException("Не удалось вывести ключ из мастер-пароля", e);
        } finally {
            spec.clearPassword();
        }
    }

    public static byte[] encrypt(String plainText, SecretKey key) {
        return encrypt(plainText, key, null);
    }

    public static byte[] encrypt(String plainText, SecretKey key, String context) {
        if (plainText == null) {
            throw new IllegalArgumentException("Нельзя зашифровать null");
        }
        if (key == null) {
            throw new IllegalArgumentException("Ключ не задан");
        }

        try {
            byte[] iv = randomBytes(GCM_IV_LENGTH);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            if (context != null && !context.isEmpty()) {
                cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            }
            byte[] cipherText = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));

            byte[] payload = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(cipherText, 0, payload, iv.length, cipherText.length);
            return payload;
        } catch (GeneralSecurityException e) {
            throw new CryptoException("Ошибка шифрования данных", e);
        }
    }

    public static String decrypt(byte[] payload, SecretKey key) {
        return decrypt(payload, key, null);
    }

    public static String decrypt(byte[] payload, SecretKey key, String context) {
        if (payload == null || payload.length < GCM_IV_LENGTH + GCM_TAG_BITS / 8) {
            throw new CryptoException("Повреждённые или слишком короткие данные");
        }
        if (key == null) {
            throw new IllegalArgumentException("Ключ не задан");
        }

        try {
            byte[] iv = Arrays.copyOfRange(payload, 0, GCM_IV_LENGTH);
            byte[] cipherText = Arrays.copyOfRange(payload, GCM_IV_LENGTH, payload.length);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            if (context != null && !context.isEmpty()) {
                cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            }
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new CryptoException("Не удалось расшифровать данные: неверный ключ или повреждение", e);
        }
    }

    /**
     * Генерирует пароль заданной длины (12–32). Гарантирует хотя бы по одному
     * символу каждого класса: строчные, заглавные, цифры, спецсимволы.
     */
    public static String generatePassword(int length) {
        if (length < MIN_GENERATED_LENGTH || length > MAX_GENERATED_LENGTH) {
            throw new IllegalArgumentException(
                    "Длина пароля должна быть от " + MIN_GENERATED_LENGTH
                            + " до " + MAX_GENERATED_LENGTH + " символов");
        }

        char[] password = new char[length];
        password[0] = pick(LOWER);
        password[1] = pick(UPPER);
        password[2] = pick(DIGITS);
        password[3] = pick(SYMBOLS);
        for (int i = 4; i < length; i++) {
            password[i] = pick(ALL);
        }

        // Перемешивание Фишера — Йетса на SecureRandom.
        for (int i = length - 1; i > 0; i--) {
            int j = RANDOM.nextInt(i + 1);
            char tmp = password[i];
            password[i] = password[j];
            password[j] = tmp;
        }
        return new String(password);
    }

    public static boolean constantTimeEquals(String first, String second) {
        if (first == null || second == null) {
            return false;
        }
        return MessageDigest.isEqual(
                first.getBytes(StandardCharsets.UTF_8),
                second.getBytes(StandardCharsets.UTF_8));
    }

    private static char pick(String alphabet) {
        return alphabet.charAt(RANDOM.nextInt(alphabet.length()));
    }

    /** Ошибка криптографического слоя. */
    public static class CryptoException extends RuntimeException {

        public CryptoException(String message) {
            super(message);
        }

        public CryptoException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

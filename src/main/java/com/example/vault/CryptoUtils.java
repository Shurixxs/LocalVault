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

// PBKDF2-HMAC-SHA256 + AES-256-GCM. Формат: IV(12) || ciphertext || tag(16); context в AAD.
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

    // Похожие символы (l, I, O, 0, 1) исключены для ручного ввода.
    private static final String LOWER = "abcdefghijkmnopqrstuvwxyz";
    private static final String UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String DIGITS = "23456789";
    private static final String SYMBOLS = "!@#$%^&*()-_=+[]{};:,.?/";
    private static final String ALL = LOWER + UPPER + DIGITS + SYMBOLS;

    // 1. Приватный конструктор: класс только со статическими методами.
    private CryptoUtils() {
    }

    // 2. Возвращает массив случайных байтов заданной длины.
    public static byte[] randomBytes(int length) {
        if (length <= 0) {
            throw new IllegalArgumentException("Длина массива должна быть положительной");
        }
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    // 3. Выводит AES-ключ из мастер-пароля через PBKDF2.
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

    // 4. Шифрует текст без дополнительного контекста.
    public static byte[] encrypt(String plainText, SecretKey key) {
        return encrypt(plainText, key, null);
    }

    // 5. Шифрует текст AES-GCM и добавляет context в AAD.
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

    // 6. Расшифровывает данные без дополнительного контекста.
    public static String decrypt(byte[] payload, SecretKey key) {
        return decrypt(payload, key, null);
    }

    // 7. Расшифровывает данные AES-GCM с проверкой AAD.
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

    // 8. Генерирует пароль с символами всех классов.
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

        // Перемешивание Фишера — Йетса.
        for (int i = length - 1; i > 0; i--) {
            int j = RANDOM.nextInt(i + 1);
            char tmp = password[i];
            password[i] = password[j];
            password[j] = tmp;
        }
        return new String(password);
    }

    // 9. Сравнивает строки за постоянное время.
    public static boolean constantTimeEquals(String first, String second) {
        if (first == null || second == null) {
            return false;
        }
        return MessageDigest.isEqual(
                first.getBytes(StandardCharsets.UTF_8),
                second.getBytes(StandardCharsets.UTF_8));
    }

    // 10. Выбирает случайный символ из алфавита.
    private static char pick(String alphabet) {
        return alphabet.charAt(RANDOM.nextInt(alphabet.length()));
    }

    /** Ошибка криптографического слоя. */
    public static class CryptoException extends RuntimeException {

        // 11. Создаёт исключение с сообщением.
        public CryptoException(String message) {
            super(message);
        }

        // 12. Создаёт исключение с сообщением и причиной.
        public CryptoException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

//Функция	Что делает
//1. CryptoUtils()	Приватный конструктор: класс только со статическими методами.
//2. randomBytes(length)	Возвращает массив случайных байтов заданной длины.
//3. deriveKey(masterPassword, salt, iterations)	Выводит AES-ключ из мастер-пароля через PBKDF2.
//4. encrypt(plainText, key)	Шифрует текст без дополнительного контекста.
//5. encrypt(plainText, key, context)	Шифрует текст AES-GCM и добавляет context в AAD.
//6. decrypt(payload, key)	Расшифровывает данные без дополнительного контекста.
//7. decrypt(payload, key, context)	Расшифровывает данные AES-GCM с проверкой AAD.
//8. generatePassword(length)	Генерирует пароль с символами всех классов и перемешивает его.
//9. constantTimeEquals(first, second)	Сравнивает строки за постоянное время.
//10. pick(alphabet)	Выбирает случайный символ из алфавита.
//11. CryptoException(message)	Создаёт исключение с сообщением.
//12. CryptoException(message, cause)	Создаёт исключение с сообщением и причиной.

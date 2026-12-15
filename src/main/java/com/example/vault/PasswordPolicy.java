package com.example.vault;

import java.util.List;
import java.util.Locale;

// Политика мастер-пароля: длина, частые пароли и простые последовательности.
public final class PasswordPolicy {

    public static final int MIN_LENGTH = 12;
    public static final int MAX_LENGTH = 128;

    // Небольшой встроенный список: полноценный zxcvbn можно добавить позже.
    private static final List<String> COMMON_PASSWORDS = List.of(
            "123456", "1234567", "12345678", "123456789", "1234567890",
            "qwerty", "qwerty123", "qwertyuiop", "qazwsx", "1q2w3e4r",
            "password", "password1", "password123", "passw0rd", "p@ssw0rd",
            "111111", "000000", "123123", "654321", "abc123", "letmein",
            "admin", "administrator", "welcome", "monkey", "dragon",
            "iloveyou", "sunshine", "princess", "football", "baseball",
            "shadow", "superman", "trustno1", "master", "login",
            "localvault", "secret", "changeme", "default"
    );

    private PasswordPolicy() {
    }

    /**
     * Возвращает текст ошибки или {@code null}, если пароль допустим.
     */
    public static String validate(char[] password) {
        if (password == null || password.length == 0) {
            return "Введите мастер-пароль.";
        }
        if (password.length < MIN_LENGTH) {
            return "Мастер-пароль должен быть не короче " + MIN_LENGTH + " символов.";
        }
        if (password.length > MAX_LENGTH) {
            return "Мастер-пароль не должен быть длиннее " + MAX_LENGTH + " символов.";
        }
        if (isCommon(password)) {
            return "Этот пароль слишком распространён. Выберите другой.";
        }
        if (isRepeated(password)) {
            return "Пароль не должен состоять из одного повторяющегося символа.";
        }
        if (isRepeatedPattern(password)) {
            return "Пароль не должен быть повтором короткого шаблона.";
        }
        if (isSimpleSequence(password)) {
            return "Пароль не должен содержать длинную последовательность символов.";
        }
        return null;
    }

    public static boolean isAcceptable(char[] password) {
        return validate(password) == null;
    }

    private static boolean isCommon(char[] password) {
        for (String common : COMMON_PASSWORDS) {
            if (equalsIgnoreCase(password, common)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRepeated(char[] password) {
        char first = Character.toLowerCase(password[0]);
        for (int i = 1; i < password.length; i++) {
            if (Character.toLowerCase(password[i]) != first) {
                return false;
            }
        }
        return true;
    }

    // Отсекает abababab и abcabcabc.
    private static boolean isRepeatedPattern(char[] password) {
        for (int period = 1; period <= 4 && period * 2 <= password.length; period++) {
            boolean repeated = true;
            for (int i = period; i < password.length; i++) {
                if (Character.toLowerCase(password[i])
                        != Character.toLowerCase(password[i - period])) {
                    repeated = false;
                    break;
                }
            }
            if (repeated) {
                return true;
            }
        }
        return false;
    }

    // Отсекает 1234567890, abcdefghijkl и их обратные варианты.
    private static boolean isSimpleSequence(char[] password) {
        if (password.length < 4) {
            return false;
        }
        int ascendingRun = 1;
        int descendingRun = 1;
        for (int i = 1; i < password.length; i++) {
            int previous = Character.toLowerCase(password[i - 1]);
            int current = Character.toLowerCase(password[i]);
            ascendingRun = current == previous + 1 ? ascendingRun + 1 : 1;
            descendingRun = current == previous - 1 ? descendingRun + 1 : 1;
            if (ascendingRun >= 6 || descendingRun >= 6) {
                return true;
            }
        }
        return false;
    }

    private static boolean equalsIgnoreCase(char[] password, String expected) {
        if (password.length != expected.length()) {
            return false;
        }
        for (int i = 0; i < password.length; i++) {
            if (Character.toLowerCase(password[i])
                    != Character.toLowerCase(expected.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    // Для сообщений и тестов; сам пароль не логируется.
    static String describeMinimum() {
        return "не короче " + MIN_LENGTH + " символов";
    }

    static List<String> commonPasswords() {
        return COMMON_PASSWORDS;
    }

    static {
        // Гарантируем, что список не содержит верхнего регистра: сравнение идёт
        // без учёта регистра, но единый вид упрощает поддержку.
        for (String value : COMMON_PASSWORDS) {
            if (!value.equals(value.toLowerCase(Locale.ROOT))) {
                throw new IllegalStateException("Список паролей должен быть в нижнем регистре");
            }
        }
    }
}

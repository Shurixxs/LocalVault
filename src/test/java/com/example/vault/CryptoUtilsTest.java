package com.example.vault;

import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CryptoUtilsTest {

    private static final SecretKey KEY = CryptoUtils.deriveKey(
            "test-master-password".toCharArray(),
            CryptoUtils.randomBytes(CryptoUtils.SALT_LENGTH),
            CryptoUtils.ITERATIONS);

    @Test
    void roundTripWithContext() {
        byte[] payload = CryptoUtils.encrypt("secret", KEY, "entry:1:password");
        assertEquals("secret", CryptoUtils.decrypt(payload, KEY, "entry:1:password"));
    }

    @Test
    void differentContextFailsAuthentication() {
        byte[] payload = CryptoUtils.encrypt("secret", KEY, "entry:1:password");
        assertThrows(CryptoUtils.CryptoException.class,
                () -> CryptoUtils.decrypt(payload, KEY, "entry:2:password"));
    }

    @Test
    void tamperedPayloadFails() {
        byte[] payload = CryptoUtils.encrypt("secret", KEY, "context");
        payload[payload.length - 1] ^= 0x01;
        assertThrows(CryptoUtils.CryptoException.class,
                () -> CryptoUtils.decrypt(payload, KEY, "context"));
    }

    @Test
    void shortPayloadIsRejected() {
        assertThrows(CryptoUtils.CryptoException.class,
                () -> CryptoUtils.decrypt(new byte[4], KEY, "context"));
    }

    @Test
    void keyDerivationIsDeterministic() {
        byte[] salt = CryptoUtils.randomBytes(CryptoUtils.SALT_LENGTH);
        char[] password = "same-password".toCharArray();

        SecretKey first = CryptoUtils.deriveKey(password, salt, 100_000);
        SecretKey second = CryptoUtils.deriveKey(password, salt, 100_000);

        assertArrayEquals(first.getEncoded(), second.getEncoded());
        assertEquals(CryptoUtils.KEY_BITS / 8, first.getEncoded().length);
        Arrays.fill(password, '\0');
    }

    @Test
    void generatedPasswordContainsAllCharacterClasses() {
        String password = CryptoUtils.generatePassword(32);

        assertEquals(32, password.length());
        assertTrue(password.chars().anyMatch(Character::isLowerCase));
        assertTrue(password.chars().anyMatch(Character::isUpperCase));
        assertTrue(password.chars().anyMatch(Character::isDigit));
        assertTrue(password.chars().anyMatch(ch -> !Character.isLetterOrDigit(ch)));
        assertNotEquals(password, CryptoUtils.generatePassword(32));
    }

    @Test
    void generatedPasswordLengthIsValidated() {
        assertThrows(IllegalArgumentException.class,
                () -> CryptoUtils.generatePassword(CryptoUtils.MIN_GENERATED_LENGTH - 1));
        assertThrows(IllegalArgumentException.class,
                () -> CryptoUtils.generatePassword(CryptoUtils.MAX_GENERATED_LENGTH + 1));
    }

    @Test
    void constantTimeEqualsHandlesEqualAndDifferentValues() {
        assertTrue(CryptoUtils.constantTimeEquals("same", "same"));
        assertFalse(CryptoUtils.constantTimeEquals("same", "diff"));
    }

    @Test
    void plaintextIsUtf8() {
        String value = "Пароль-Юникод-🔐";
        byte[] payload = CryptoUtils.encrypt(value, KEY, "context");
        assertEquals(value, CryptoUtils.decrypt(payload, KEY, "context"));
    }
}

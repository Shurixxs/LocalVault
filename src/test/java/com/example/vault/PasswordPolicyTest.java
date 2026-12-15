package com.example.vault;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordPolicyTest {

    @Test
    void acceptsLongPassphrase() {
        assertNull(PasswordPolicy.validate("Correct-Horse-Battery-Staple-2026!".toCharArray()));
    }

    @Test
    void rejectsTooShortPassword() {
        assertNotNull(PasswordPolicy.validate("Short1!".toCharArray()));
    }

    @Test
    void rejectsNullAndEmpty() {
        assertNotNull(PasswordPolicy.validate(null));
        assertNotNull(PasswordPolicy.validate(new char[0]));
    }

    @Test
    void rejectsCommonPasswords() {
        assertFalse(PasswordPolicy.isAcceptable("Administrator".toCharArray()));
        assertFalse(PasswordPolicy.isAcceptable("ADMINISTRATOR".toCharArray()));
    }

    @Test
    void rejectsRepeatedAndSequentialValues() {
        assertFalse(PasswordPolicy.isAcceptable("aaaaaaaaaaaa".toCharArray()));
        assertFalse(PasswordPolicy.isAcceptable("abcdefghijkl".toCharArray()));
        assertFalse(PasswordPolicy.isAcceptable("lkjihgfedcba".toCharArray()));
    }

    @Test
    void rejectsOverlyLongValue() {
        char[] value = new char[PasswordPolicy.MAX_LENGTH + 1];
        java.util.Arrays.fill(value, 'x');
        assertNotNull(PasswordPolicy.validate(value));
    }

    @Test
    void minimumIsAtLeastTwelve() {
        assertTrue(PasswordPolicy.MIN_LENGTH >= 12);
    }
}

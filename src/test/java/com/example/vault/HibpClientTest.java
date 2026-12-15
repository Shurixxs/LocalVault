package com.example.vault;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HibpClientTest {

    @Test
    void sha1MatchesKnownVector() {
        assertEquals("5BAA61E4C9B93F3F0682250B6CF8331B7EE68FD8",
                HibpClient.sha1Hex("password"));
    }

    @Test
    void countsMatchingSuffixCaseInsensitively() {
        String suffix = "0018A45C4D1DEF81644B54AB7F969B88D65";
        String body = "0018A45C4D1DEF81644B54AB7F969B88D65:3\r\n"
                + "0018A45C4D1DEF81644B54AB7F969B88D65:0\r\n"
                + "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF:7\r\n";

        assertEquals(3, HibpClient.countLeaks(body, suffix));
    }

    @Test
    void ignoresPaddingAndMalformedLines() {
        String suffix = "ABCDEF";
        String body = "ABCDEF:2\n"
                + "not-a-line\n"
                + "ABCDEF:not-a-number\n"
                + "ABCDEF:0\n"
                + "ABCDEF:5\n";

        assertEquals(7, HibpClient.countLeaks(body, suffix));
    }

    @Test
    void emptyBodyMeansNoLeaks() {
        assertEquals(0, HibpClient.countLeaks("", "ABCDEF"));
        assertEquals(0, HibpClient.countLeaks(null, "ABCDEF"));
    }

    @Test
    void rootCauseReturnsDeepestMessage() {
        Throwable error = new RuntimeException("outer",
                new IllegalStateException("inner"));
        assertEquals("inner", HibpClient.rootCause(error));
    }

    @Test
    void rootCauseFallsBackToClassSimpleName() {
        Throwable error = new RuntimeException();
        assertTrue(HibpClient.rootCause(error).contains("RuntimeException"));
    }
}

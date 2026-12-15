package com.example.vault;

import javafx.animation.PauseTransition;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.util.Duration;

// Копирует пароль и очищает буфер, если там всё ещё лежит наше значение.
public final class ClipboardService {

    private PauseTransition clearTimer;
    private String lastCopied;

    public void copy(String text, Duration delay) {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("Нечего копировать");
        }

        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
        lastCopied = text;

        if (clearTimer != null) {
            clearTimer.stop();
        }
        clearTimer = new PauseTransition(delay);
        clearTimer.setOnFinished(event -> clearIfMatches(text));
        clearTimer.play();
    }

    public void clearNow() {
        if (clearTimer != null) {
            clearTimer.stop();
            clearTimer = null;
        }
        if (lastCopied != null) {
            clearIfMatches(lastCopied);
            lastCopied = null;
        }
    }

    private void clearIfMatches(String expected) {
        Clipboard clipboard = Clipboard.getSystemClipboard();
        if (clipboard.hasString() && expected.equals(clipboard.getString())) {
            clipboard.clear();
        }
    }
}

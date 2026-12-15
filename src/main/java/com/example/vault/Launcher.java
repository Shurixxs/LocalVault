package com.example.vault;

import javafx.application.Application;

// Обёртка для fat-jar: main не наследует Application из-за classpath-загрузки JavaFX.
public final class Launcher {

    private Launcher() {
    }

    public static void main(String[] args) {
        Application.launch(Main.class, args);
    }
}

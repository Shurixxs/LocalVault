package com.example.vault;

import javafx.application.Application;

/**
 * Точка входа для исполняемого fat-jar.
 *
 * <p>Класс намеренно не наследует {@link Application}: если главный класс
 * extends Application, стандартный launcher Java ищет JavaFX в module-path
 * и завершается ошибкой «JavaFX runtime components are missing», когда
 * JavaFX подключён через classpath внутри одного jar. Этот промежуточный
 * класс запускает приложение обычным вызовом {@link Application#launch}.</p>
 */
public final class Launcher {

    private Launcher() {
    }

    public static void main(String[] args) {
        Application.launch(Main.class, args);
    }
}

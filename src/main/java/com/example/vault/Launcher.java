package com.example.vault;

import javafx.application.Application;

// Обёртка для fat-jar: main не наследует Application из-за classpath-загрузки JavaFX.
public final class Launcher {

    // 1. Приватный конструктор: запрещает создание экземпляра.
    private Launcher() {
    }

    // 2. Запускает JavaFX-приложение через Application.launch.
    public static void main(String[] args) {
        Application.launch(Main.class, args);
    }
}

//Функция	Что делает
//1. Launcher()	Приватный конструктор: запрещает создание экземпляра.
//2. main(args)	Запускает JavaFX-приложение через Application.launch.

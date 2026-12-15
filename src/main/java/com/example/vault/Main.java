package com.example.vault;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.DialogPane;
import javafx.scene.image.Image;
import javafx.scene.text.Font;
import javafx.stage.Stage;

import java.io.InputStream;
import java.sql.SQLException;
import java.util.logging.Level;
import java.util.logging.Logger;

// Точка входа: шрифт, база, окно входа и переход к главному окну.
public class Main extends Application {

    private static final Logger LOGGER = Logger.getLogger(Main.class.getName());

    private static final String FONT_RESOURCE = "/fonts/Hack-Regular.ttf";
    private static final String ICON_RESOURCE = "/images/app_icon.png";
    private static final double BASE_FONT_SIZE = 13.0;

    private static String uiFontFamily = "Consolas";
    private static volatile Image appIcon;

    private DatabaseManager database;

    // 1. Запускает приложение: открывает базу, окно входа и главное окно.
    @Override
    public void start(Stage primaryStage) {
        // Окна сменяют друг друга, поэтому выход контролируем явно.
        Platform.setImplicitExit(false);
        uiFontFamily = loadFontFamily();

        try {
            database = DatabaseManager.openDefault();
            boolean firstRun = !database.isInitialized();

            AuthWindow authWindow = new AuthWindow(database, firstRun);
            authWindow.showAndWait();

            if (!authWindow.isAuthenticated()) {
                Platform.exit();
                return;
            }

            MainWindow mainWindow = new MainWindow(database);
            mainWindow.show();
        } catch (SQLException e) {
            LOGGER.log(Level.SEVERE, "Не удалось открыть базу данных", e);
            showFatalError("Не удалось открыть базу данных", e.getMessage());
            Platform.exit();
        } catch (RuntimeException e) {
            LOGGER.log(Level.SEVERE, "Непредвиденная ошибка при запуске", e);
            showFatalError("Непредвиденная ошибка", e.getMessage());
            Platform.exit();
        } catch (LinkageError e) {
            // В jpackage-runtime может не быть java.net.http; иначе launcher покажет только «Failed to launch JVM».
            LOGGER.log(Level.SEVERE, "Не удалось загрузить компонент приложения", e);
            showFatalError("Не удалось загрузить компонент приложения", e.getMessage());
            Platform.exit();
        }
    }

    // 2. Закрывает базу при выходе.
    @Override
    public void stop() {
        if (database != null) {
            database.close();
        }
    }

    // Подставляет Hack; при отсутствии ресурса остаётся Consolas.
    // 3. Задаёт шрифт интерфейса.
    public static void applyFont(Parent root) {
        root.setStyle("-fx-font-family: \"" + uiFontFamily + "\";");
    }

    // 4. Задаёт шрифт для сцены.
    public static void applyFont(Scene scene) {
        applyFont(scene.getRoot());
    }

    // Ставит иконку приложения на окно.
    // 5. Загружает и кэширует иконку окна.
    public static void setupIcon(Stage stage) {
        if (stage == null) {
            return;
        }

        Image icon = appIcon;
        if (icon == null) {
            synchronized (Main.class) {
                icon = appIcon;
                if (icon == null) {
                    try (InputStream stream = Main.class.getResourceAsStream(ICON_RESOURCE)) {
                        if (stream == null) {
                            LOGGER.warning("Иконка не найдена: " + ICON_RESOURCE);
                            return;
                        }
                        icon = new Image(stream);
                        if (icon.isError()) {
                            LOGGER.warning("Не удалось загрузить иконку: " + ICON_RESOURCE);
                            return;
                        }
                        appIcon = icon;
                    } catch (Exception e) {
                        LOGGER.log(Level.WARNING, "Ошибка загрузки иконки", e);
                        return;
                    }
                }
            }
        }

        if (icon != null && !stage.getIcons().contains(icon)) {
            stage.getIcons().add(icon);
        }
    }

    // 6. Загружает Hack или возвращает Consolas.
    private static String loadFontFamily() {
        try (InputStream stream = Main.class.getResourceAsStream(FONT_RESOURCE)) {
            if (stream == null) {
                LOGGER.warning("Шрифт не найден: " + FONT_RESOURCE + ". Используется Consolas.");
                return "Consolas";
            }

            Font font = Font.loadFont(stream, BASE_FONT_SIZE);
            if (font == null) {
                LOGGER.warning("Не удалось разобрать " + FONT_RESOURCE + ". Используется Consolas.");
                return "Consolas";
            }
            return font.getFamily();
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Ошибка загрузки шрифта. Используется Consolas.", e);
            return "Consolas";
        }
    }

    // 7. Показывает окно с фатальной ошибкой.
    private static void showFatalError(String header, String details) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle("LocalVault");
        alert.setHeaderText(header);
        alert.setContentText(details == null || details.isBlank()
                ? "Подробности отсутствуют."
                : details);
        alert.setGraphic(null);

        DialogPane pane = alert.getDialogPane();
        try {
            pane.getStylesheets().add(new AppSettings().stylesheetUrl());
            pane.getStyleClass().add("dialog-pane");
            applyFont(pane);
        } catch (RuntimeException e) {
            // Ошибка оформления не должна скрывать исходную проблему.
            LOGGER.log(Level.WARNING, "Не удалось применить стили к окну ошибки", e);
        }
        alert.showAndWait();
    }

    // 8. Запускает JavaFX-приложение (удобно для IDE; fat-jar использует Launcher).
    public static void main(String[] args) {
        launch(args);
    }
}

//Функция	Что делает
//1. start(primaryStage)	Запускает приложение: открывает базу, окно входа и главное окно.
//2. stop()	Закрывает базу при выходе.
//3. applyFont(root)	Задаёт шрифт интерфейса.
//4. applyFont(scene)	Задаёт шрифт для сцены.
//5. setupIcon(stage)	Загружает и кэширует иконку окна.
//6. loadFontFamily()	Загружает Hack или возвращает Consolas.
//7. showFatalError(header, details)	Показывает окно с фатальной ошибкой.
//8. main(args)	Запускает JavaFX-приложение.

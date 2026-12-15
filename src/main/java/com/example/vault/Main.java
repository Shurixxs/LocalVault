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
import java.util.Objects;
import java.util.prefs.Preferences;

// Точка входа: шрифт, база, окно входа и переход к главному окну.
public class Main extends Application {

    private static final String FONT_RESOURCE = "/fonts/Hack-Regular.ttf";
    private static final String ICON_RESOURCE = "/images/app_icon.png";
    private static final String DARK_STYLESHEET = "/styles/app.css";
    private static final String LIGHT_STYLESHEET = "/styles/app-light.css";
    private static final String THEME_PREFERENCE = "lightTheme";
    private static final double BASE_FONT_SIZE = 13.0;

    private static final Preferences PREFERENCES =
            Preferences.userNodeForPackage(Main.class);

    private static String uiFontFamily = "Consolas";
    private static Image appIcon;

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
            e.printStackTrace();
            showFatalError("Не удалось открыть базу данных", e.getMessage());
            Platform.exit();
        } catch (RuntimeException e) {
            e.printStackTrace();
            showFatalError("Непредвиденная ошибка", e.getMessage());
            Platform.exit();
        } catch (LinkageError e) {
            // В jpackage-runtime может не быть java.net.http; иначе launcher покажет только «Failed to launch JVM».
            e.printStackTrace();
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
                            System.err.println("Иконка не найдена: " + ICON_RESOURCE);
                            return;
                        }
                        icon = new Image(stream);
                        if (icon.isError()) {
                            System.err.println("Не удалось загрузить иконку: " + ICON_RESOURCE);
                            return;
                        }
                        appIcon = icon;
                    } catch (Exception e) {
                        System.err.println("Ошибка загрузки иконки: " + e.getMessage());
                        return;
                    }
                }
            }
        }

        if (icon != null && !stage.getIcons().contains(icon)) {
            stage.getIcons().add(icon);
        }
    }

    // 6. Читает выбранную тему из настроек.
    public static boolean isLightTheme() {
        return PREFERENCES.getBoolean(THEME_PREFERENCE, false);
    }

    // 7. Сохраняет выбранную тему.
    public static void setLightTheme(boolean light) {
        PREFERENCES.putBoolean(THEME_PREFERENCE, light);
        try {
            PREFERENCES.flush();
        } catch (Exception e) {
            // Настройки — не критичная часть приложения.
            System.err.println("Не удалось сохранить настройки темы: " + e.getMessage());
        }
    }

    // 8. Возвращает URL тёмной темы.
    public static String darkStylesheetUrl() {
        return Objects.requireNonNull(
                Main.class.getResource(DARK_STYLESHEET),
                "Не найден ресурс " + DARK_STYLESHEET).toExternalForm();
    }

    // 9. Возвращает URL светлой темы.
    public static String lightStylesheetUrl() {
        return Objects.requireNonNull(
                Main.class.getResource(LIGHT_STYLESHEET),
                "Не найден ресурс " + LIGHT_STYLESHEET).toExternalForm();
    }

    // 10. Выбирает тему по настройкам.
    public static String stylesheetUrl() {
        return isLightTheme() ? lightStylesheetUrl() : darkStylesheetUrl();
    }

    // 11. Загружает Hack или возвращает Consolas.
    private static String loadFontFamily() {
        try (InputStream stream = Main.class.getResourceAsStream(FONT_RESOURCE)) {
            if (stream == null) {
                System.err.println("Шрифт не найден: " + FONT_RESOURCE + ". Используется Consolas.");
                return "Consolas";
            }

            Font font = Font.loadFont(stream, BASE_FONT_SIZE);
            if (font == null) {
                System.err.println("Не удалось разобрать " + FONT_RESOURCE + ". Используется Consolas.");
                return "Consolas";
            }
            return font.getFamily();
        } catch (Exception e) {
            System.err.println("Ошибка загрузки шрифта: " + e.getMessage() + ". Используется Consolas.");
            return "Consolas";
        }
    }

    // 12. Показывает окно с фатальной ошибкой.
    private static void showFatalError(String header, String details) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle("LocalVault");
        alert.setHeaderText(header);
        alert.setContentText(details == null || details.isBlank()
                ? "Подробности отсутствуют."
                : details);
        alert.setGraphic(null);

        DialogPane pane = alert.getDialogPane();
        pane.getStylesheets().add(stylesheetUrl());
        pane.getStyleClass().add("dialog-pane");
        applyFont(pane);
        alert.showAndWait();
    }

    // 13. Запускает JavaFX-приложение.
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
//6. isLightTheme()	Читает выбранную тему из настроек.
//7. setLightTheme(light)	Сохраняет выбранную тему.
//8. darkStylesheetUrl()	Возвращает URL тёмной темы.
//9. lightStylesheetUrl()	Возвращает URL светлой темы.
//10. stylesheetUrl()	Выбирает тему по настройкам.
//11. loadFontFamily()	Загружает Hack или возвращает Consolas.
//12. showFatalError(header, details)	Показывает окно с фатальной ошибкой.
//13. main(args)	Запускает JavaFX-приложение.

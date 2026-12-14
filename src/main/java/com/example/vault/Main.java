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

/**
 * Точка входа. Загружает шрифт, открывает базу и показывает окно
 * аутентификации; после успешного входа переключается на главное окно.
 */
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
            // Например, в jpackage-runtime не включён модуль java.net.http.
            // Без этого catch launcher показывает только «Failed to launch JVM».
            e.printStackTrace();
            showFatalError("Не удалось загрузить компонент приложения", e.getMessage());
            Platform.exit();
        }
    }

    @Override
    public void stop() {
        if (database != null) {
            database.close();
        }
    }

    /**
     * Подставляет загруженное семейство шрифта. Если Hack не найден в
     * ресурсах, интерфейс останется моноширинным (Consolas), а не «поплывёт»
     * на системном шрифте по умолчанию.
     */
    public static void applyFont(Parent root) {
        root.setStyle("-fx-font-family: \"" + uiFontFamily + "\";");
    }

    public static void applyFont(Scene scene) {
        applyFont(scene.getRoot());
    }

    /**
     * Ставит иконку приложения на переданное окно. Метод вызывается из
     * конструкторов всех Stage, чтобы иконка была одинаковой у окна входа,
     * главного окна и будущих диалогов, созданных как самостоятельные Stage.
     */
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

    /** Текущая тема: сохранённый выбор пользователя. */
    public static boolean isLightTheme() {
        return PREFERENCES.getBoolean(THEME_PREFERENCE, false);
    }

    /** Сохраняет выбор темы в настройках пользователя. */
    public static void setLightTheme(boolean light) {
        PREFERENCES.putBoolean(THEME_PREFERENCE, light);
        try {
            PREFERENCES.flush();
        } catch (Exception e) {
            // Настройки — не критичная часть приложения.
            System.err.println("Не удалось сохранить настройки темы: " + e.getMessage());
        }
    }

    public static String darkStylesheetUrl() {
        return Objects.requireNonNull(
                Main.class.getResource(DARK_STYLESHEET),
                "Не найден ресурс " + DARK_STYLESHEET).toExternalForm();
    }

    public static String lightStylesheetUrl() {
        return Objects.requireNonNull(
                Main.class.getResource(LIGHT_STYLESHEET),
                "Не найден ресурс " + LIGHT_STYLESHEET).toExternalForm();
    }

    /** Стили для диалогов и окон с учётом сохранённой темы. */
    public static String stylesheetUrl() {
        return isLightTheme() ? lightStylesheetUrl() : darkStylesheetUrl();
    }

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

    public static void main(String[] args) {
        launch(args);
    }
}

package com.example.vault;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

import java.sql.SQLException;
import java.util.Arrays;

// Окно входа: создание мастер-пароля при первом запуске или разблокировка хранилища.
public class AuthWindow extends Stage {

    private static final String[] WEAK_PASSWORDS = {"123456", "qwerty"};

    private final DatabaseManager database;
    private final boolean firstRun;
    private final SecurityLogger securityLogger;

    private final PasswordField passwordField = new PasswordField();
    private final PasswordField confirmField = new PasswordField();
    private final Label errorLabel = new Label();
    private final Button submitButton = new Button();

    private boolean authenticated;

    // 1. Создаёт окно входа и настраивает сцену.
    public AuthWindow(DatabaseManager database, boolean firstRun) {
        this.database = database;
        this.firstRun = firstRun;
        this.securityLogger = new SecurityLogger(database.getSecurityLogPath());

        setTitle(firstRun ? "LocalVault — создание хранилища" : "LocalVault — вход");
        setResizable(false);
        Main.setupIcon(this);

        Scene scene = new Scene(buildContent());
        scene.getStylesheets().add(Main.stylesheetUrl());
        Main.applyFont(scene);
        scene.addEventFilter(KeyEvent.KEY_PRESSED, this::handleKeyPressed);
        setScene(scene);

        sizeToScene();
        centerOnScreen();
        setOnShown(event -> passwordField.requestFocus());
    }

    // 2. Собирает содержимое окна.
    private VBox buildContent() {
        VBox root = new VBox();
        root.getStyleClass().add("auth-root");
        root.setPadding(new Insets(28, 34, 24, 34));
        root.setPrefWidth(440);

        Label brandLabel = new Label("LOCALVAULT");
        brandLabel.getStyleClass().add("app-name");
        HBox brand = new HBox(8, Icons.icon(Icons.LOCK, 18), brandLabel);
        brand.setAlignment(Pos.CENTER_LEFT);

        Label title = new Label(firstRun ? "Создание хранилища" : "Вход в хранилище");
        title.getStyleClass().add("auth-title");
        VBox.setMargin(title, new Insets(26, 0, 0, 0));

        Label subtitle = new Label(firstRun
                ? "Придумайте мастер-пароль (минимум 8 символов; 123456 и qwerty запрещены). "
                  + "Восстановить его невозможно: на диске хранится только ключ, выведенный из пароля."
                : "Введите мастер-пароль, чтобы расшифровать записи в локальном хранилище.");
        subtitle.getStyleClass().add("auth-subtitle");
        subtitle.setWrapText(true);
        subtitle.setMaxWidth(372);
        VBox.setMargin(subtitle, new Insets(6, 0, 20, 0));

        passwordField.setPromptText("Мастер-пароль");
        passwordField.setMaxWidth(Double.MAX_VALUE);
        confirmField.setPromptText("Повторите мастер-пароль");
        confirmField.setMaxWidth(Double.MAX_VALUE);

        VBox fields = new VBox(12);
        fields.getChildren().add(fieldGroup("МАСТЕР-ПАРОЛЬ", passwordField));
        if (firstRun) {
            fields.getChildren().add(fieldGroup("ПОДТВЕРЖДЕНИЕ", confirmField));
        }

        errorLabel.getStyleClass().add("auth-error");
        errorLabel.setWrapText(true);
        errorLabel.setMinHeight(20);
        VBox.setMargin(errorLabel, new Insets(10, 0, 0, 0));

        submitButton.setText(firstRun ? "Создать хранилище" : "Открыть");
        submitButton.getStyleClass().add("primary-button");
        submitButton.setMaxWidth(Double.MAX_VALUE);
        submitButton.setOnAction(event -> submit());
        VBox.setMargin(submitButton, new Insets(14, 0, 0, 0));

        Label cryptoNote = new Label("AES-256-GCM · PBKDF2-HMAC-SHA256 · локально");
        cryptoNote.getStyleClass().add("muted-small");
        VBox.setMargin(cryptoNote, new Insets(16, 0, 0, 0));

        root.getChildren().addAll(
                brand,
                title,
                subtitle,
                fields,
                errorLabel,
                submitButton,
                cryptoNote
        );
        return root;
    }

    // 3. Создаёт подпись и поле ввода.
    private VBox fieldGroup(String labelText, Node control) {
        Label label = new Label(labelText);
        label.getStyleClass().add("field-label");
        return new VBox(6, label, control);
    }

    // 4. Обрабатывает Enter и Esc.
    private void handleKeyPressed(KeyEvent event) {
        if (event.getCode() == KeyCode.ENTER) {
            event.consume();
            submit();
        } else if (event.getCode() == KeyCode.ESCAPE) {
            event.consume();
            close();
        }
    }

    // 5. Проверяет пароль и создаёт или разблокирует хранилище.
    private void submit() {
        errorLabel.setText("");

        // PasswordField отдаёт String; для вывода ключа берём char[], чтобы затереть буфер.
        char[] password = passwordField.getText().toCharArray();
        char[] confirmation = confirmField.getText().toCharArray();

        try {
            if (firstRun) {
                if (password.length < DatabaseManager.MIN_PASSWORD_LEN) {
                    securityLogger.failure("Отклонён мастер-пароль короче "
                            + DatabaseManager.MIN_PASSWORD_LEN + " символов");
                    showError("Мастер-пароль должен быть не короче "
                            + DatabaseManager.MIN_PASSWORD_LEN + " символов.");
                    passwordField.requestFocus();
                    return;
                }
                if (isForbiddenPassword(password)) {
                    securityLogger.failure("Отклонён слабый мастер-пароль из списка запрещённых");
                    showError("Пароль слишком слабый: нельзя использовать 123456 или qwerty.");
                    passwordField.clear();
                    passwordField.requestFocus();
                    return;
                }
                if (!Arrays.equals(password, confirmation)) {
                    showError("Пароли не совпадают.");
                    confirmField.clear();
                    confirmField.requestFocus();
                    return;
                }

                database.createVault(password);
                securityLogger.success("Создано новое локальное хранилище");
                authenticated = true;
                close();
            } else {
                if (password.length == 0) {
                    securityLogger.failure("Пустой мастер-пароль при входе");
                    showError("Введите мастер-пароль.");
                    passwordField.requestFocus();
                    return;
                }

                if (database.unlock(password)) {
                    securityLogger.success("Успешный вход в хранилище");
                    authenticated = true;
                    close();
                } else {
                    securityLogger.failure("Неверный мастер-пароль");
                    showError("Неверный мастер-пароль.");
                    passwordField.clear();
                    passwordField.requestFocus();
                }
            }
        } catch (SQLException | CryptoUtils.CryptoException e) {
            showError(messageOf(e));
        } finally {
            Arrays.fill(password, '\0');
            Arrays.fill(confirmation, '\0');
        }
    }

    // 6. Проверяет пароль по списку запрещённых значений.
    private static boolean isForbiddenPassword(char[] password) {
        for (String weak : WEAK_PASSWORDS) {
            if (password.length != weak.length()) {
                continue;
            }
            boolean matches = true;
            for (int i = 0; i < password.length; i++) {
                if (Character.toLowerCase(password[i]) != weak.charAt(i)) {
                    matches = false;
                    break;
                }
            }
            if (matches) {
                return true;
            }
        }
        return false;
    }

    // 7. Показывает сообщение об ошибке.
    private void showError(String message) {
        errorLabel.setText(message);
    }

    // 8. Достаёт текст исключения или запасное сообщение.
    private static String messageOf(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank()
                ? "Не удалось открыть хранилище."
                : message;
    }

    // 9. Возвращает результат входа.
    public boolean isAuthenticated() {
        return authenticated;
    }
}

//Функция	Что делает
//1. AuthWindow(database, firstRun)	Создаёт окно входа и настраивает сцену.
//2. buildContent()	Собирает содержимое окна.
//3. fieldGroup(labelText, control)	Создаёт подпись и поле ввода.
//4. handleKeyPressed(event)	Обрабатывает Enter и Esc.
//5. submit()	Проверяет пароль и создаёт или разблокирует хранилище.
//6. isForbiddenPassword(password)	Проверяет пароль по списку запрещённых значений.
//7. showError(message)	Показывает сообщение об ошибке.
//8. messageOf(exception)	Достаёт текст исключения или запасное сообщение.
//9. isAuthenticated()	Возвращает результат входа.

package com.example.vault;

import javafx.animation.PauseTransition;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Control;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Окно входа: создание мастер-пароля при первом запуске или разблокировка хранилища.
public class AuthWindow extends Stage {

    private static final int MAX_LOCKOUT_SECONDS = 30;
    private static final double AUTH_WINDOW_WIDTH = 440;

    private final DatabaseManager database;
    private final boolean firstRun;
    private final SecurityLogger securityLogger;
    private final AppSettings settings = new AppSettings();
    private final ExecutorService authExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "localvault-auth");
        thread.setDaemon(true);
        return thread;
    });

    private final PasswordField passwordField = new PasswordField();
    private final PasswordField confirmField = new PasswordField();
    private final Label errorLabel = new Label();
    private final Button submitButton = new Button();
    private final ProgressIndicator progressIndicator = new ProgressIndicator();

    private PauseTransition lockoutTimer;
    private boolean authenticated;
    private boolean authenticating;
    private int failedAttempts;

    // 1. Создаёт окно входа и настраивает сцену.
    public AuthWindow(DatabaseManager database, boolean firstRun) {
        this.database = database;
        this.firstRun = firstRun;
        this.securityLogger = new SecurityLogger(database.getSecurityLogPath());

        setTitle(firstRun ? "LocalVault — создание хранилища" : "LocalVault — вход");
        setResizable(false);
        Main.setupIcon(this);

        Scene scene = new Scene(buildContent());
        scene.getStylesheets().add(settings.stylesheetUrl());
        Main.applyFont(scene);
        scene.addEventFilter(KeyEvent.KEY_PRESSED, this::handleKeyPressed);
        setScene(scene);

        setOnCloseRequest(event -> {
            if (authenticating) {
                event.consume();
                showError("Дождитесь завершения проверки мастер-пароля.");
            }
        });
        setOnHidden(event -> authExecutor.shutdownNow());

        sizeToScene();
        centerOnScreen();
        setOnShown(event -> passwordField.requestFocus());
    }

    // 2. Собирает содержимое окна.
    private VBox buildContent() {
        VBox root = new VBox();
        root.getStyleClass().add("auth-root");
        root.setPadding(new Insets(28, 34, 24, 34));
        root.setPrefWidth(AUTH_WINDOW_WIDTH);

        Label brandLabel = new Label("LOCALVAULT");
        brandLabel.getStyleClass().add("app-name");
        HBox brand = new HBox(8, Icons.icon(Icons.LOCK, 18), brandLabel);
        brand.setAlignment(Pos.CENTER_LEFT);

        Label title = new Label(firstRun ? "Создание хранилища" : "Вход в хранилище");
        title.getStyleClass().add("auth-title");
        VBox.setMargin(title, new Insets(26, 0, 0, 0));

        Label subtitle = new Label(firstRun
                ? "Придумайте мастер-пароль не короче " + PasswordPolicy.MIN_LENGTH
                  + " символов. Словарные пароли и простые последовательности запрещены. "
                  + "Восстановить пароль невозможно: на диске хранится только ключ, выведенный из него."
                : "Введите мастер-пароль, чтобы расшифровать записи в локальном хранилище.");
        subtitle.getStyleClass().add("auth-subtitle");
        subtitle.setWrapText(true);
        subtitle.setMaxWidth(372);
        VBox.setMargin(subtitle, new Insets(6, 0, 20, 0));

        passwordField.setPromptText("Мастер-пароль");
        passwordField.setMaxWidth(Double.MAX_VALUE);
        passwordField.setAccessibleText("Мастер-пароль");
        confirmField.setPromptText("Повторите мастер-пароль");
        confirmField.setMaxWidth(Double.MAX_VALUE);
        confirmField.setAccessibleText("Подтверждение мастер-пароля");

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
        submitButton.setAccessibleText(submitButton.getText());

        progressIndicator.setPrefSize(18, 18);
        progressIndicator.setVisible(false);
        progressIndicator.setManaged(false);
        HBox submitRow = new HBox(10, submitButton, progressIndicator);
        submitRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(submitButton, Priority.ALWAYS);
        VBox.setMargin(submitRow, new Insets(14, 0, 0, 0));

        Label cryptoNote = new Label("AES-256-GCM · PBKDF2-HMAC-SHA256 · локально");
        cryptoNote.getStyleClass().add("muted-small");
        VBox.setMargin(cryptoNote, new Insets(16, 0, 0, 0));

        root.getChildren().addAll(
                brand,
                title,
                subtitle,
                fields,
                errorLabel,
                submitRow,
                cryptoNote
        );
        return root;
    }

    // 3. Создаёт подпись и поле ввода.
    private VBox fieldGroup(String labelText, Node control) {
        Label label = new Label(labelText);
        label.getStyleClass().add("field-label");
        if (control instanceof Control field) {
            label.setLabelFor(field);
        }
        return new VBox(6, label, control);
    }

    // 4. Обрабатывает Enter и Esc.
    private void handleKeyPressed(KeyEvent event) {
        if (event.getCode() == KeyCode.ENTER) {
            event.consume();
            submit();
        } else if (event.getCode() == KeyCode.ESCAPE && !authenticating) {
            event.consume();
            close();
        }
    }

    // 5. Проверяет пароль и создаёт или разблокирует хранилище.
    private void submit() {
        if (authenticating || submitButton.isDisabled()) {
            return;
        }
        errorLabel.setText("");

        // PasswordField отдаёт String; для вывода ключа берём char[], чтобы затереть буфер.
        char[] password = passwordField.getText().toCharArray();
        char[] confirmation = confirmField.getText().toCharArray();

        try {
            if (firstRun) {
                String policyError = PasswordPolicy.validate(password);
                if (policyError != null) {
                    securityLogger.failure("Отклонён мастер-пароль: " + policyError);
                    showError(policyError);
                    passwordField.requestFocus();
                    return;
                }
                if (!Arrays.equals(password, confirmation)) {
                    showError("Пароли не совпадают.");
                    confirmField.clear();
                    confirmField.requestFocus();
                    return;
                }

                char[] credentials = password.clone();
                runAuth(() -> {
                    database.createVault(credentials);
                    return Boolean.TRUE;
                }, credentials, true);
            } else {
                if (password.length == 0) {
                    securityLogger.failure("Пустой мастер-пароль при входе");
                    showError("Введите мастер-пароль.");
                    passwordField.requestFocus();
                    return;
                }

                char[] credentials = password.clone();
                runAuth(() -> database.unlock(credentials), credentials, false);
            }
        } finally {
            Arrays.fill(password, '\0');
            Arrays.fill(confirmation, '\0');
        }
    }

    // 6. Выполняет PBKDF2 и работу с БД в фоне, не блокируя FX-поток.
    private void runAuth(Callable<Boolean> operation, char[] credentials, boolean creating) {
        authenticating = true;
        setBusy(true, true);

        Task<Boolean> task = new Task<>() {
            @Override
            protected Boolean call() throws Exception {
                try {
                    return operation.call();
                } finally {
                    Arrays.fill(credentials, '\0');
                }
            }
        };

        task.setOnSucceeded(event -> {
            authenticating = false;
            setBusy(false, false);
            boolean success = Boolean.TRUE.equals(task.getValue());
            if (success) {
                securityLogger.success(creating
                        ? "Создано новое локальное хранилище"
                        : "Успешный вход в хранилище");
                authenticated = true;
                close();
                return;
            }
            securityLogger.failure("Неверный мастер-пароль");
            passwordField.clear();
            registerFailedAttempt(creating);
        });

        task.setOnFailed(event -> {
            authenticating = false;
            setBusy(false, false);
            Throwable error = task.getException();
            securityLogger.failure((creating ? "Ошибка создания хранилища: " : "Ошибка входа: ")
                    + messageOf(error));
            showError(messageOf(error));
            passwordField.requestFocus();
        });

        authExecutor.execute(task);
    }

    // 7. Блокирует форму на время операции.
    private void setBusy(boolean busy, boolean showProgress) {
        passwordField.setDisable(busy);
        confirmField.setDisable(busy);
        submitButton.setDisable(busy);
        progressIndicator.setVisible(busy && showProgress);
        progressIndicator.setManaged(busy && showProgress);
    }

    // 8. Вводит нарастающую задержку после неудачных попыток.
    private void registerFailedAttempt(boolean creating) {
        if (creating) {
            showError("Неверный мастер-пароль.");
            return;
        }

        failedAttempts++;
        long seconds = Math.min(MAX_LOCKOUT_SECONDS, 1L << Math.min(failedAttempts - 1, 5));
        String baseMessage = "Неверный мастер-пароль. Следующая попытка через " + seconds + " с.";

        setBusy(true, false);
        showError(baseMessage);
        passwordField.requestFocus();

        if (lockoutTimer != null) {
            lockoutTimer.stop();
        }
        lockoutTimer = new PauseTransition(Duration.seconds(seconds));
        lockoutTimer.setOnFinished(event -> {
            setBusy(false, false);
            errorLabel.setText("");
        });
        lockoutTimer.playFromStart();
    }

    // 9. Показывает сообщение об ошибке.
    private void showError(String message) {
        errorLabel.setText(message);
    }

    // 10. Достаёт текст исключения или запасное сообщение.
    private static String messageOf(Throwable exception) {
        String message = exception == null ? null : exception.getMessage();
        return message == null || message.isBlank()
                ? "Не удалось открыть хранилище."
                : message;
    }

    // 11. Возвращает результат входа.
    public boolean isAuthenticated() {
        return authenticated;
    }
}

//Функция	Что делает
//1. AuthWindow(database, firstRun)	Создаёт окно входа и настраивает сцену.
//2. buildContent()	Собирает содержимое окна.
//3. fieldGroup(labelText, control)	Создаёт подпись и поле ввода, связывая их для скринридера.
//4. handleKeyPressed(event)	Обрабатывает Enter и Esc.
//5. submit()	Проверяет пароль и создаёт или разблокирует хранилище.
//6. runAuth(operation, credentials, creating)	Выполняет PBKDF2 и БД в фоновом потоке.
//7. setBusy(busy, showProgress)	Блокирует форму на время операции.
//8. registerFailedAttempt(creating)	Вводит нарастающую задержку после неудачных попыток.
//9. showError(message)	Показывает сообщение об ошибке.
//10. messageOf(exception)	Достаёт текст исключения или запасное сообщение.
//11. isAuthenticated()	Возвращает результат входа.

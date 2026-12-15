package com.example.vault;

import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Control;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;

// Диалог смены мастер-пароля: новый ключ и перешифрование всех записей.
public final class ChangePasswordWindow extends Dialog<ButtonType> {

    private final DatabaseManager database;
    private final ExecutorService dbExecutor;
    private final SecurityLogger securityLogger;

    private final PasswordField currentField = new PasswordField();
    private final PasswordField newField = new PasswordField();
    private final PasswordField confirmField = new PasswordField();
    private final Label errorLabel = new Label();
    private final ProgressIndicator progressIndicator = new ProgressIndicator();
    private final ButtonType applyType =
            new ButtonType("Сменить пароль", ButtonBar.ButtonData.OK_DONE);

    private boolean changingPassword;

    // 1. Создаёт диалог и настраивает кнопки.
    public ChangePasswordWindow(DatabaseManager database, ExecutorService dbExecutor,
                                AppSettings settings) {
        this.database = database;
        this.dbExecutor = dbExecutor;
        this.securityLogger = new SecurityLogger(database.getSecurityLogPath());

        setTitle("LocalVault — смена мастер-пароля");
        setHeaderText(null);
        setResizable(false);

        DialogPane pane = getDialogPane();
        pane.getButtonTypes().addAll(applyType, new ButtonType("Отмена", ButtonBar.ButtonData.CANCEL_CLOSE));
        pane.setContent(buildContent());
        pane.getStylesheets().add(settings.stylesheetUrl());
        pane.getStyleClass().add("dialog-pane");
        Main.applyFont(pane);

        Node applyButton = pane.lookupButton(applyType);
        applyButton.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            submit();
        });

        setOnCloseRequest(event -> {
            if (changingPassword) {
                event.consume();
                errorLabel.setText("Дождитесь завершения перешифрования.");
            }
        });
        setOnShown(event -> currentField.requestFocus());
    }

    // 2. Собирает содержимое диалога.
    private VBox buildContent() {
        Label title = new Label("Смена мастер-пароля");
        title.getStyleClass().add("auth-title");

        Label subtitle = new Label("Все записи будут расшифрованы старым ключом и зашифрованы новым. "
                + "Операция выполняется одной транзакцией.");
        subtitle.getStyleClass().add("auth-subtitle");
        subtitle.setWrapText(true);
        subtitle.setMaxWidth(420);

        currentField.setPromptText("Текущий мастер-пароль");
        currentField.setMaxWidth(Double.MAX_VALUE);
        newField.setPromptText("Новый мастер-пароль");
        newField.setMaxWidth(Double.MAX_VALUE);
        confirmField.setPromptText("Повторите новый мастер-пароль");
        confirmField.setMaxWidth(Double.MAX_VALUE);

        VBox fields = new VBox(12,
                fieldGroup("ТЕКУЩИЙ ПАРОЛЬ", currentField),
                fieldGroup("НОВЫЙ ПАРОЛЬ", newField),
                fieldGroup("ПОДТВЕРЖДЕНИЕ", confirmField));

        errorLabel.getStyleClass().add("auth-error");
        errorLabel.setWrapText(true);
        errorLabel.setMinHeight(20);

        progressIndicator.setPrefSize(18, 18);
        progressIndicator.setVisible(false);
        progressIndicator.setManaged(false);
        HBox progressRow = new HBox(8, progressIndicator,
                new Label("Перешифрование записей..."));
        progressRow.setAlignment(Pos.CENTER_LEFT);
        progressRow.setVisible(false);
        progressRow.setManaged(false);
        progressIndicator.visibleProperty().addListener((observable, oldValue, visible) -> {
            progressRow.setVisible(visible);
            progressRow.setManaged(visible);
        });

        VBox content = new VBox(14, title, subtitle, fields, errorLabel, progressRow);
        content.setPadding(new Insets(18, 8, 4, 8));
        content.setPrefWidth(460);
        return content;
    }

    // 3. Создаёт подпись и поле ввода.
    private VBox fieldGroup(String labelText, Control control) {
        Label label = new Label(labelText);
        label.getStyleClass().add("field-label");
        label.setLabelFor(control);
        return new VBox(6, label, control);
    }

    // 4. Проверяет ввод и запускает смену пароля в фоне.
    private void submit() {
        if (changingPassword) {
            return;
        }
        errorLabel.setText("");

        char[] current = currentField.getText().toCharArray();
        char[] replacement = newField.getText().toCharArray();
        char[] confirmation = confirmField.getText().toCharArray();

        try {
            if (current.length == 0) {
                errorLabel.setText("Введите текущий мастер-пароль.");
                currentField.requestFocus();
                return;
            }
            String policyError = PasswordPolicy.validate(replacement);
            if (policyError != null) {
                errorLabel.setText(policyError);
                newField.requestFocus();
                return;
            }
            if (!Arrays.equals(replacement, confirmation)) {
                errorLabel.setText("Новые пароли не совпадают.");
                confirmField.clear();
                confirmField.requestFocus();
                return;
            }

            char[] currentCopy = current.clone();
            char[] replacementCopy = replacement.clone();
            runChange(currentCopy, replacementCopy);
        } finally {
            Arrays.fill(current, '\0');
            Arrays.fill(replacement, '\0');
            Arrays.fill(confirmation, '\0');
        }
    }

    // 5. Выполняет перешифрование на выделенном DB-потоке.
    private void runChange(char[] current, char[] replacement) {
        changingPassword = true;
        setBusy(true);

        Task<Void> task = new Task<>() {
            @Override
            protected Void call() throws Exception {
                try {
                    database.changeMasterPassword(current, replacement);
                    return null;
                } finally {
                    Arrays.fill(current, '\0');
                    Arrays.fill(replacement, '\0');
                }
            }
        };

        task.setOnSucceeded(event -> {
            changingPassword = false;
            setBusy(false);
            securityLogger.success("Мастер-пароль изменён, записи перешифрованы");
            setResult(applyType);
            close();
        });

        task.setOnFailed(event -> {
            changingPassword = false;
            setBusy(false);
            Throwable error = task.getException();
            String message = error == null || error.getMessage() == null
                    || error.getMessage().isBlank()
                    ? "Не удалось сменить мастер-пароль."
                    : error.getMessage();
            securityLogger.failure("Не удалось сменить мастер-пароль: " + message);
            errorLabel.setText(message);
            currentField.requestFocus();
        });

        dbExecutor.execute(task);
    }

    // 6. Блокирует форму на время операции.
    private void setBusy(boolean busy) {
        currentField.setDisable(busy);
        newField.setDisable(busy);
        confirmField.setDisable(busy);
        Node applyButton = getDialogPane().lookupButton(applyType);
        if (applyButton != null) {
            applyButton.setDisable(busy);
        }
        progressIndicator.setVisible(busy);
        progressIndicator.setManaged(busy);
    }
}

//Функция	Что делает
//1. ChangePasswordWindow(...)	Создаёт диалог и настраивает кнопки.
//2. buildContent()	Собирает поля и индикатор перешифрования.
//3. fieldGroup(labelText, control)	Создаёт подпись и поле ввода.
//4. submit()	Проверяет ввод и запускает смену пароля.
//5. runChange(current, replacement)	Выполняет перешифрование на DB-потоке.
//6. setBusy(busy)	Блокирует форму на время операции.

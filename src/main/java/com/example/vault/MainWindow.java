package com.example.vault;

import javafx.animation.FadeTransition;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletionException;

/**
 * Главное окно: слева поиск и список записей, справа — редактор.
 * Все операции с базой выполняются на FX-потоке: для локального файла
 * SQLite этого достаточно.
 */
public class MainWindow extends Stage {

    private static final String ALL_CATEGORIES = "Все категории";
    private static final List<String> BASE_CATEGORIES = List.of(
            DatabaseManager.DEFAULT_CATEGORY, "Работа", "Личное",
            "Финансы", "Почта", "Соцсети", "Другое");

    private final DatabaseManager database;

    private final ObservableList<DatabaseManager.Entry> entries = FXCollections.observableArrayList();
    private final FilteredList<DatabaseManager.Entry> filteredEntries =
            new FilteredList<>(entries, entry -> true);

    private final ListView<DatabaseManager.Entry> entryList = new ListView<>(filteredEntries);
    private final TextField searchField = new TextField();
    private final TextField titleField = new TextField();
    private final TextField loginField = new TextField();
    private final PasswordField passwordField = new PasswordField();
    private final TextField visiblePasswordField = new TextField();
    private final StackPane passwordPane = new StackPane(passwordField, visiblePasswordField);
    private final Button passwordVisibilityButton = new Button();
    private final ComboBox<Integer> lengthBox = new ComboBox<>();
    private final ComboBox<String> categoryBox = new ComboBox<>();
    private final ComboBox<String> categoryFilter = new ComboBox<>();

    private final Label editorHeader = new Label();
    private final Label countLabel = new Label();
    private final Label statusLabel = new Label();
    private final Label placeholderLabel = new Label("Записей пока нет");
    private final Label hibpLabel = new Label();
    private final Button deleteButton = new Button("Удалить");
    private final Button hibpCheckButton = new Button("Проверить пароль");
    private final Button themeButton = new Button();

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private long editingId = -1L;
    private long hibpRequestId;
    private boolean lightTheme;
    private boolean passwordVisible;

    public MainWindow(DatabaseManager database) {
        this.database = database;
        this.lightTheme = Main.isLightTheme();

        setTitle("LocalVault");
        setMinWidth(880);
        setMinHeight(560);
        Main.setupIcon(this);

        // Скрытое и видимое поля всегда содержат один и тот же пароль.
        visiblePasswordField.textProperty().bindBidirectional(passwordField.textProperty());

        Scene scene = new Scene(buildRoot(), 1040, 640);
        scene.getStylesheets().add(Main.stylesheetUrl());
        Main.applyFont(scene);
        installShortcuts(scene);
        setScene(scene);

        passwordField.textProperty().addListener(
                (observable, oldValue, newValue) -> clearHibp());

        setOnCloseRequest(event -> Platform.exit());
        // Stage.show() — final. Прячем содержимое до показа, чтобы не было
        // вспышки первого кадра, и запускаем FadeTransition после показа.
        setOnShowing(event -> {
            if (getScene() != null) {
                getScene().getRoot().setOpacity(0.0);
            }
        });
        setOnShown(event -> playFadeIn());

        loadEntries(-1L);
        centerOnScreen();
    }

    private void playFadeIn() {
        if (getScene() == null) {
            return;
        }
        getScene().getRoot().setOpacity(0.0);
        FadeTransition fade = new FadeTransition(
                Duration.millis(500), getScene().getRoot());
        fade.setFromValue(0.0);
        fade.setToValue(1.0);
        fade.play();
    }

    private BorderPane buildRoot() {
        BorderPane root = new BorderPane();
        root.getStyleClass().add("app-root");

        VBox sidebar = buildSidebar();
        VBox editor = buildEditor();
        editor.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(editor, Priority.ALWAYS);

        root.setCenter(new HBox(sidebar, editor));
        root.setBottom(buildStatusBar());
        return root;
    }

    private VBox buildSidebar() {
        VBox sidebar = new VBox(12);
        sidebar.getStyleClass().add("sidebar");
        sidebar.setPadding(new Insets(16, 14, 14, 14));
        sidebar.setPrefWidth(320);
        sidebar.setMinWidth(280);
        sidebar.setMaxHeight(Double.MAX_VALUE);

        Label appName = new Label("LOCALVAULT");
        appName.getStyleClass().add("app-name");

        countLabel.setText("0");
        countLabel.getStyleClass().add("muted-small");
        countLabel.setTooltip(new Tooltip("Количество записей"));

        Region brandSpacer = new Region();
        HBox.setHgrow(brandSpacer, Priority.ALWAYS);
        configureThemeButton();
        HBox brand = new HBox(8, Icons.icon(Icons.LOCK, 16), appName, brandSpacer,
                countLabel, themeButton);
        brand.setAlignment(Pos.CENTER_LEFT);

        StackPane searchBox = buildSearchBox();
        Button addButton = iconButton(Icons.PLUS, "Новая запись (Ctrl+N)");
        addButton.setOnAction(event -> startNewEntry());

        HBox searchRow = new HBox(8, searchBox, addButton);
        HBox.setHgrow(searchBox, Priority.ALWAYS);
        searchRow.setAlignment(Pos.CENTER_LEFT);

        categoryFilter.setMaxWidth(Double.MAX_VALUE);
        categoryFilter.setPromptText(ALL_CATEGORIES);
        categoryFilter.setTooltip(new Tooltip("Фильтр по категории"));
        categoryFilter.valueProperty().addListener(
                (observable, oldValue, newValue) -> applyFilter(searchField.getText()));
        VBox.setMargin(categoryFilter, new Insets(0, 0, 0, 0));

        entryList.getStyleClass().add("entry-list");
        placeholderLabel.getStyleClass().add("placeholder-label");
        entryList.setPlaceholder(placeholderLabel);
        entryList.setCellFactory(list -> new EntryListCell());
        entryList.getSelectionModel().selectedItemProperty().addListener(
                (observable, oldValue, newValue) -> {
                    if (newValue != null) {
                        showEntry(newValue);
                    } else {
                        deleteButton.setDisable(true);
                    }
                });
        VBox.setVgrow(entryList, Priority.ALWAYS);

        sidebar.getChildren().addAll(brand, searchRow, categoryFilter, entryList);
        return sidebar;
    }

    private StackPane buildSearchBox() {
        searchField.setPromptText("Поиск");
        searchField.getStyleClass().add("search-field");
        searchField.textProperty().addListener(
                (observable, oldValue, newValue) -> applyFilter(newValue));
        searchField.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ESCAPE && !searchField.getText().isEmpty()) {
                searchField.clear();
                event.consume();
            }
        });

        Group searchIcon = Icons.icon(Icons.SEARCH, 15);
        searchIcon.setMouseTransparent(true);

        StackPane box = new StackPane(searchField, searchIcon);
        box.getStyleClass().add("search-box");
        StackPane.setAlignment(searchIcon, Pos.CENTER_LEFT);
        StackPane.setMargin(searchIcon, new Insets(0, 0, 0, 10));

        searchField.focusedProperty().addListener((observable, wasFocused, isFocused) -> {
            if (isFocused) {
                if (!box.getStyleClass().contains("search-box-focused")) {
                    box.getStyleClass().add("search-box-focused");
                }
            } else {
                box.getStyleClass().remove("search-box-focused");
            }
        });
        return box;
    }

    private void configureThemeButton() {
        themeButton.getStyleClass().add("icon-button");
        updateThemeButton();
        themeButton.setOnAction(event -> toggleTheme());
    }

    private void updateThemeButton() {
        themeButton.setGraphic(Icons.icon(lightTheme ? Icons.MOON : Icons.SUN, 16));
        themeButton.setTooltip(new Tooltip(lightTheme
                ? "Переключить на тёмную тему"
                : "Переключить на светлую тему"));
    }

    private void toggleTheme() {
        lightTheme = !lightTheme;
        Main.setLightTheme(lightTheme);
        applyTheme();
        updateThemeButton();
        info(lightTheme ? "Включена светлая тема." : "Включена тёмная тема.");
    }

    private void applyTheme() {
        Scene scene = getScene();
        if (scene == null) {
            return;
        }
        scene.getStylesheets().clear();
        scene.getStylesheets().add(lightTheme
                ? Main.lightStylesheetUrl()
                : Main.darkStylesheetUrl());
    }

    private VBox buildEditor() {
        VBox editor = new VBox(16);
        editor.getStyleClass().add("editor");
        editor.setPadding(new Insets(26, 34, 20, 34));
        editor.setMaxWidth(Double.MAX_VALUE);
        editor.setMaxHeight(Double.MAX_VALUE);

        editorHeader.setText("НОВАЯ ЗАПИСЬ");
        editorHeader.getStyleClass().add("editor-header");

        Label hint = new Label("Изменения сохраняются кнопкой «Сохранить» (Ctrl+S).");
        hint.getStyleClass().add("muted-small");
        hint.setWrapText(true);
        VBox headerBlock = new VBox(6, editorHeader, hint);

        titleField.setPromptText("Например, GitHub");
        titleField.setMaxWidth(Double.MAX_VALUE);
        loginField.setPromptText("you@example.com");
        loginField.setMaxWidth(Double.MAX_VALUE);
        passwordField.setPromptText("Пароль");
        passwordField.setMaxWidth(Double.MAX_VALUE);
        visiblePasswordField.setPromptText("Пароль");
        visiblePasswordField.setMaxWidth(Double.MAX_VALUE);

        categoryBox.setEditable(true);
        categoryBox.setMaxWidth(Double.MAX_VALUE);
        categoryBox.setPromptText("Категория");
        categoryBox.getItems().setAll(BASE_CATEGORIES);
        categoryBox.setValue(DatabaseManager.DEFAULT_CATEGORY);

        VBox passwordBlock = new VBox(8, buildPasswordRow(), buildHibpRow());
        VBox form = new VBox(16,
                fieldGroup("НАЗВАНИЕ", titleField),
                fieldGroup("КАТЕГОРИЯ", categoryBox),
                fieldGroup("ЛОГИН", loginField),
                fieldGroup("ПАРОЛЬ", passwordBlock));
        form.setMaxWidth(620);

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        Button saveButton = new Button("Сохранить");
        saveButton.setGraphic(Icons.icon(Icons.SAVE, 15));
        saveButton.getStyleClass().add("primary-button");
        saveButton.setOnAction(event -> saveEntry());

        deleteButton.setGraphic(Icons.icon(Icons.TRASH, 15));
        deleteButton.getStyleClass().add("danger-button");
        deleteButton.setOnAction(event -> deleteEntry());
        deleteButton.setDisable(true);

        HBox actions = new HBox(10, saveButton, deleteButton);
        actions.setAlignment(Pos.CENTER_LEFT);

        editor.getChildren().addAll(headerBlock, form, spacer, actions);
        return editor;
    }

    private HBox buildPasswordRow() {
        HBox row = new HBox(8);
        row.setAlignment(Pos.CENTER_LEFT);

        lengthBox.getItems().clear();
        for (int length = CryptoUtils.MIN_GENERATED_LENGTH;
             length <= CryptoUtils.MAX_GENERATED_LENGTH;
             length++) {
            lengthBox.getItems().add(length);
        }
        lengthBox.setValue(20);
        lengthBox.getStyleClass().add("length-box");
        lengthBox.setPrefWidth(72);
        lengthBox.setMinWidth(64);
        lengthBox.setTooltip(new Tooltip("Длина генерируемого пароля"));

        Button generateButton = iconButton(Icons.REFRESH, "Сгенерировать пароль");
        generateButton.setOnAction(event -> generatePassword());

        Button copyButton = iconButton(Icons.COPY, "Копировать пароль");
        copyButton.setOnAction(event -> copyPassword());

        passwordVisibilityButton.setGraphic(Icons.icon(Icons.EYE, 16));
        passwordVisibilityButton.getStyleClass().add("icon-button");
        passwordVisibilityButton.setTooltip(new Tooltip("Показать пароль"));
        passwordVisibilityButton.setOnAction(event -> togglePasswordVisibility());

        passwordPane.setMaxWidth(Double.MAX_VALUE);
        passwordPane.getStyleClass().add("password-pane");
        passwordField.setMaxWidth(Double.MAX_VALUE);
        visiblePasswordField.setMaxWidth(Double.MAX_VALUE);
        visiblePasswordField.setVisible(false);
        visiblePasswordField.setManaged(false);

        HBox.setHgrow(passwordPane, Priority.ALWAYS);
        row.getChildren().addAll(passwordPane, passwordVisibilityButton, lengthBox, generateButton, copyButton);
        return row;
    }

    private void togglePasswordVisibility() {
        passwordVisible = !passwordVisible;
        updatePasswordVisibility();

        TextField target = passwordVisible ? visiblePasswordField : passwordField;
        target.requestFocus();
        target.positionCaret(target.getText().length());
    }

    private void updatePasswordVisibility() {
        passwordField.setVisible(!passwordVisible);
        passwordField.setManaged(!passwordVisible);
        visiblePasswordField.setVisible(passwordVisible);
        visiblePasswordField.setManaged(passwordVisible);
        passwordVisibilityButton.setGraphic(Icons.icon(passwordVisible ? Icons.EYE_OFF : Icons.EYE, 16));
        passwordVisibilityButton.setTooltip(new Tooltip(
                passwordVisible ? "Скрыть пароль" : "Показать пароль"));
    }

    private void hidePassword() {
        if (passwordVisible) {
            passwordVisible = false;
            updatePasswordVisibility();
        }
    }

    private HBox buildHibpRow() {
        hibpCheckButton.setTooltip(new Tooltip(
                "Проверить пароль по базе Have I Been Pwned (передаются только 5 символов SHA-1)"));
        hibpCheckButton.setOnAction(event -> checkPasswordLeak());

        hibpLabel.getStyleClass().add("muted-small");
        hibpLabel.setWrapText(true);

        HBox row = new HBox(10, hibpCheckButton, hibpLabel);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(hibpLabel, Priority.ALWAYS);
        return row;
    }

    private VBox fieldGroup(String labelText, Node control) {
        Label label = new Label(labelText);
        label.getStyleClass().add("field-label");
        VBox group = new VBox(6, label, control);
        group.setMaxWidth(Double.MAX_VALUE);
        return group;
    }

    private HBox buildStatusBar() {
        String path = database.getDatabasePath().toString();
        Label dbLabel = new Label(path);
        dbLabel.getStyleClass().add("status-label");
        dbLabel.setTooltip(new Tooltip(path));
        dbLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(dbLabel, Priority.ALWAYS);

        statusLabel.getStyleClass().add("status-label");
        statusLabel.setText("Готово");

        HBox bar = new HBox(12, dbLabel, statusLabel);
        bar.getStyleClass().add("status-bar");
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private void installShortcuts(Scene scene) {
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.N, KeyCombination.SHORTCUT_DOWN),
                this::startNewEntry);
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN),
                this::saveEntry);
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.F, KeyCombination.SHORTCUT_DOWN),
                searchField::requestFocus);
    }

    private Button iconButton(String iconPath, String tooltipText) {
        Button button = new Button();
        button.setGraphic(Icons.icon(iconPath, 16));
        button.getStyleClass().add("icon-button");
        button.setTooltip(new Tooltip(tooltipText));
        return button;
    }

    private void applyFilter(String query) {
        String normalized = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String selectedCategory = categoryFilter.getValue();
        boolean allCategories = selectedCategory == null
                || selectedCategory.isBlank()
                || ALL_CATEGORIES.equals(selectedCategory);

        filteredEntries.setPredicate(entry -> {
            boolean categoryMatches = allCategories
                    || DatabaseManager.normalizeCategory(entry.category())
                            .equals(selectedCategory);
            boolean textMatches = normalized.isEmpty()
                    || entry.title().toLowerCase(Locale.ROOT).contains(normalized)
                    || entry.login().toLowerCase(Locale.ROOT).contains(normalized)
                    || DatabaseManager.normalizeCategory(entry.category())
                            .toLowerCase(Locale.ROOT).contains(normalized);
            return categoryMatches && textMatches;
        });
        updateCount();
    }

    /**
     * Обновляет оба ComboBox категорий: фильтр слева и редактор справа.
     * Значения из существующих записей добавляются к базовому списку.
     */
    private void refreshCategoryChoices() {
        String filterValue = categoryFilter.getValue();
        String editorValue = categoryBox.getEditor().getText();

        List<String> filterItems = new ArrayList<>();
        filterItems.add(ALL_CATEGORIES);
        for (String category : BASE_CATEGORIES) {
            addCategoryIfAbsent(filterItems, category);
        }
        for (DatabaseManager.Entry entry : entries) {
            addCategoryIfAbsent(filterItems, entry.category());
        }

        categoryFilter.getItems().setAll(filterItems);
        categoryFilter.setValue(filterValue != null && filterItems.contains(filterValue)
                ? filterValue
                : ALL_CATEGORIES);

        List<String> editorItems = new ArrayList<>(filterItems);
        editorItems.remove(ALL_CATEGORIES);
        categoryBox.getItems().setAll(editorItems);
        if (editorValue != null && !editorValue.isBlank()) {
            categoryBox.getEditor().setText(editorValue);
        }
    }

    private static void addCategoryIfAbsent(List<String> categories, String category) {
        String normalized = DatabaseManager.normalizeCategory(category);
        if (!categories.contains(normalized)) {
            categories.add(normalized);
        }
    }

    private void updateCount() {
        int visible = filteredEntries.size();
        int total = entries.size();
        countLabel.setText(visible == total ? Integer.toString(total) : visible + "/" + total);
        placeholderLabel.setText(entries.isEmpty() ? "Записей пока нет" : "Ничего не найдено");
    }

    private void loadEntries(long selectId) {
        try {
            List<DatabaseManager.Entry> loaded = database.loadEntries();
            entries.setAll(loaded);
            refreshCategoryChoices();
            applyFilter(searchField.getText());

            if (selectId > 0) {
                DatabaseManager.Entry target = findById(selectId);
                if (target != null && !filteredEntries.contains(target)) {
                    // Сохранённая запись не должна потеряться из-за фильтров.
                    if (categoryFilter.getValue() != null
                            && !ALL_CATEGORIES.equals(categoryFilter.getValue())) {
                        categoryFilter.setValue(ALL_CATEGORIES);
                    }
                    searchField.clear();
                }
                selectEntry(selectId);
            } else if (!entries.isEmpty()) {
                if (filteredEntries.isEmpty()) {
                    searchField.clear();
                }
                if (!filteredEntries.isEmpty()) {
                    entryList.getSelectionModel().selectFirst();
                    entryList.scrollTo(0);
                } else {
                    startNewEntry();
                }
            } else {
                startNewEntry();
            }
            updateCount();
        } catch (SQLException | CryptoUtils.CryptoException e) {
            error("Не удалось загрузить записи: " + messageOf(e));
        }
    }

    private DatabaseManager.Entry findById(long id) {
        for (DatabaseManager.Entry entry : entries) {
            if (entry.id() == id) {
                return entry;
            }
        }
        return null;
    }

    private void selectEntry(long id) {
        DatabaseManager.Entry target = findById(id);
        if (target == null) {
            startNewEntry();
            return;
        }
        entryList.getSelectionModel().select(target);
        entryList.scrollTo(target);
    }

    private void startNewEntry() {
        entryList.getSelectionModel().clearSelection();
        editingId = -1L;
        titleField.clear();
        loginField.clear();
        passwordField.clear();
        hidePassword();
        categoryBox.setValue(DatabaseManager.DEFAULT_CATEGORY);
        categoryBox.getEditor().setText(DatabaseManager.DEFAULT_CATEGORY);
        clearHibp();
        editorHeader.setText("НОВАЯ ЗАПИСЬ");
        deleteButton.setDisable(true);
        titleField.requestFocus();
    }

    private void showEntry(DatabaseManager.Entry entry) {
        editingId = entry.id();
        titleField.setText(entry.title());
        loginField.setText(entry.login());
        passwordField.setText(entry.password());
        hidePassword();
        categoryBox.setValue(entry.category());
        categoryBox.getEditor().setText(entry.category());
        clearHibp();
        editorHeader.setText("РЕДАКТИРОВАНИЕ");
        deleteButton.setDisable(false);
    }

    private String currentCategory() {
        String editorText = categoryBox.getEditor().getText();
        if (editorText != null && !editorText.isBlank()) {
            return DatabaseManager.normalizeCategory(editorText);
        }
        return DatabaseManager.normalizeCategory(categoryBox.getValue());
    }

    private void saveEntry() {
        String title = titleField.getText().trim();
        String login = loginField.getText().trim();
        String password = passwordField.getText();
        String category = currentCategory();

        if (title.isEmpty()) {
            error("Укажите название записи.");
            titleField.requestFocus();
            return;
        }
        if (password.isEmpty()) {
            error("Пароль не может быть пустым.");
            (passwordVisible ? visiblePasswordField : passwordField).requestFocus();
            return;
        }

        try {
            long savedId;
            if (editingId > 0) {
                if (!database.updateEntry(editingId, title, login, password, category)) {
                    error("Запись не найдена — возможно, она уже удалена.");
                    loadEntries(-1L);
                    return;
                }
                savedId = editingId;
                info("Запись обновлена.");
            } else {
                savedId = database.insertEntry(title, login, password, category);
                info("Запись добавлена.");
            }
            loadEntries(savedId);
        } catch (SQLException | CryptoUtils.CryptoException e) {
            error("Не удалось сохранить запись: " + messageOf(e));
        }
    }

    private void deleteEntry() {
        DatabaseManager.Entry selected = entryList.getSelectionModel().getSelectedItem();
        if (selected == null) {
            error("Сначала выберите запись в списке.");
            return;
        }

        ButtonType deleteType = new ButtonType("Удалить", ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType("Отмена", ButtonBar.ButtonData.CANCEL_CLOSE);

        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(this);
        alert.setTitle("Удаление записи");
        alert.setHeaderText(null);
        alert.setGraphic(null);
        alert.setContentText("Удалить запись «" + selected.title() + "»? Действие необратимо.");
        alert.getButtonTypes().setAll(deleteType, cancelType);

        DialogPane pane = alert.getDialogPane();
        pane.getStylesheets().add(Main.stylesheetUrl());
        pane.getStyleClass().add("dialog-pane");
        Main.applyFont(pane);
        if (pane.lookupButton(deleteType) instanceof Button confirmDelete) {
            confirmDelete.getStyleClass().add("danger-button");
        }

        Optional<ButtonType> answer = alert.showAndWait();
        if (answer.isEmpty() || answer.get() != deleteType) {
            return;
        }

        try {
            database.deleteEntry(selected.id());
            info("Запись удалена.");
            loadEntries(-1L);
        } catch (SQLException e) {
            error("Не удалось удалить запись: " + messageOf(e));
        }
    }

    private void generatePassword() {
        int length = lengthBox.getValue() == null ? 20 : lengthBox.getValue();
        String password = CryptoUtils.generatePassword(length);
        passwordField.setText(password);
        TextField target = passwordVisible ? visiblePasswordField : passwordField;
        target.positionCaret(password.length());
        target.requestFocus();
        info("Пароль сгенерирован: " + length + " символов.");
    }

    private void copyPassword() {
        String password = passwordField.getText();
        if (password == null || password.isEmpty()) {
            error("Нечего копировать: пароль пуст.");
            return;
        }
        ClipboardContent content = new ClipboardContent();
        content.putString(password);
        Clipboard.getSystemClipboard().setContent(content);
        info("Пароль скопирован в буфер обмена.");
    }

    /**
     * Асинхронная проверка пароля через Have I Been Pwned.
     *
     * <p>Используется k-anonymity: наружу уходят только первые 5 символов
     * SHA-1-хеша. Полный хеш и сам пароль не передаются.</p>
     */
    private void checkPasswordLeak() {
        String password = passwordField.getText();
        if (password == null || password.isEmpty()) {
            setHibp("Сначала введите или сгенерируйте пароль.", "hibp-warning");
            return;
        }

        long requestId = ++hibpRequestId;
        String hash = sha1Hex(password);
        String prefix = hash.substring(0, 5);
        String suffix = hash.substring(5);

        hibpCheckButton.setDisable(true);
        setHibp("Проверка в Have I Been Pwned...", "muted-small");

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://api.pwnedpasswords.com/range/" + prefix))
                .timeout(java.time.Duration.ofSeconds(15))
                .header("Add-Padding", "true")
                .header("User-Agent", "LocalVault/1.0")
                .GET()
                .build();

        httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(response -> {
                    if (response.statusCode() != 200) {
                        throw new CompletionException(new IllegalStateException(
                                "HTTP " + response.statusCode()));
                    }
                    return countLeaks(response.body(), suffix);
                })
                .whenComplete((count, error) -> Platform.runLater(() -> {
                    if (requestId != hibpRequestId) {
                        return;
                    }
                    hibpCheckButton.setDisable(false);
                    if (error != null) {
                        setHibp("Не удалось проверить пароль: " + rootCause(error),
                                "hibp-warning");
                        return;
                    }
                    if (count != null && count > 0) {
                        setHibp("Пароль найден в утечках HIBP: " + count
                                + " раз. Смените его.", "hibp-warning");
                    } else {
                        setHibp("Пароль не найден в известных утечках HIBP.", "hibp-safe");
                    }
                }));
    }

    private void clearHibp() {
        hibpRequestId++;
        hibpCheckButton.setDisable(false);
        hibpLabel.setText("");
        hibpLabel.getStyleClass().removeAll("hibp-warning", "hibp-safe", "muted-small");
    }

    private void setHibp(String message, String styleClass) {
        hibpLabel.setText(message);
        hibpLabel.getStyleClass().removeAll("hibp-warning", "hibp-safe", "muted-small");
        hibpLabel.getStyleClass().add(styleClass);
    }

    private static String sha1Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 недоступен в этой JVM", e);
        }
    }

    private static long countLeaks(String body, String suffix) {
        if (body == null || body.isEmpty()) {
            return 0L;
        }
        long total = 0L;
        for (String line : body.split("\\R")) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            if (!line.substring(0, colon).trim().equalsIgnoreCase(suffix)) {
                continue;
            }
            try {
                total += Long.parseLong(line.substring(colon + 1).trim());
            } catch (NumberFormatException ignored) {
                // Некорректная строка от API не должна ломать проверку.
            }
        }
        return total;
    }

    private static String rootCause(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank()
                ? current.getClass().getSimpleName()
                : message;
    }

    private void info(String message) {
        statusLabel.getStyleClass().remove("status-error");
        statusLabel.setText(message);
    }

    private void error(String message) {
        if (!statusLabel.getStyleClass().contains("status-error")) {
            statusLabel.getStyleClass().add("status-error");
        }
        statusLabel.setText(message);
    }

    private static String messageOf(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank()
                ? exception.getClass().getSimpleName()
                : message;
    }

    /** Ячейка списка: название и логин, без расшифровки пароля на экране. */
    private static final class EntryListCell extends ListCell<DatabaseManager.Entry> {

        private final Label titleLabel = new Label();
        private final Label loginLabel = new Label();
        private final Label categoryLabel = new Label();
        private final VBox content = new VBox(2, titleLabel, loginLabel, categoryLabel);

        private EntryListCell() {
            titleLabel.getStyleClass().add("entry-title");
            loginLabel.getStyleClass().add("entry-login");
            categoryLabel.getStyleClass().add("entry-category");
            titleLabel.setMaxWidth(Double.MAX_VALUE);
            loginLabel.setMaxWidth(Double.MAX_VALUE);
            categoryLabel.setMaxWidth(Double.MAX_VALUE);
            content.setFillWidth(true);
        }

        @Override
        protected void updateItem(DatabaseManager.Entry entry, boolean empty) {
            super.updateItem(entry, empty);

            if (empty || entry == null) {
                setText(null);
                setGraphic(null);
                return;
            }

            titleLabel.setText(entry.title().isBlank() ? "Без названия" : entry.title());
            boolean hasLogin = entry.login() != null && !entry.login().isBlank();
            loginLabel.setText(hasLogin ? entry.login() : "");
            loginLabel.setVisible(hasLogin);
            loginLabel.setManaged(hasLogin);

            String category = DatabaseManager.normalizeCategory(entry.category());
            boolean showCategory = !DatabaseManager.DEFAULT_CATEGORY.equals(category);
            categoryLabel.setText(category);
            categoryLabel.setVisible(showCategory);
            categoryLabel.setManaged(showCategory);

            setText(null);
            setGraphic(content);
        }
    }
}

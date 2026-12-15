package com.example.vault;

import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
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
import javafx.scene.control.Control;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

// Главное окно: список записей слева, редактор справа; БД работает на отдельном потоке.
public class MainWindow extends Stage {

    private static final Logger LOGGER = Logger.getLogger(MainWindow.class.getName());

    private static final String ALL_CATEGORIES = "Все категории";
    private static final List<String> BASE_CATEGORIES = List.of(
            DatabaseManager.DEFAULT_CATEGORY, "Работа", "Личное",
            "Финансы", "Почта", "Соцсети", "Другое");

    private static final int DEFAULT_PASSWORD_LENGTH = 20;
    private static final long KEEP_SELECTION = -2L;
    private static final Duration CLIPBOARD_CLEAR_DELAY = Duration.seconds(30);
    private static final Duration IDLE_TIMEOUT = Duration.minutes(5);
    private static final Duration FADE_DURATION = Duration.millis(500);

    private final DatabaseManager database;
    private final AppSettings settings = new AppSettings();
    private final HibpClient hibpClient = new HibpClient();
    private final ClipboardService clipboardService = new ClipboardService();
    private final SecurityLogger securityLogger;
    private final ExecutorService dbExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "localvault-db");
        thread.setDaemon(true);
        return thread;
    });

    private final ObservableList<DatabaseManager.Entry> entries = FXCollections.observableArrayList();
    private final FilteredList<DatabaseManager.Entry> shownEntries =
            new FilteredList<>(entries, entry -> true);

    private final ListView<DatabaseManager.Entry> entryList = new ListView<>(shownEntries);
    private final TextField searchField = new TextField();
    private final TextField titleField = new TextField();
    private final TextField loginField = new TextField();
    private final PasswordField passwordField = new PasswordField();
    private final TextField plainPwField = new TextField();
    private final StackPane pwPane = new StackPane(passwordField, plainPwField);
    private final Button eyeBtn = new Button();
    private final ComboBox<Integer> lengthBox = new ComboBox<>();
    private final ComboBox<String> categoryBox = new ComboBox<>();
    private final ComboBox<String> catFilter = new ComboBox<>();

    private final Label editorHeader = new Label();
    private final Label countLabel = new Label();
    private final Label statusLabel = new Label();
    private final Label emptyLabel = new Label("Записей пока нет");
    private final Label hibpLabel = new Label();
    private final Button saveButton = new Button("Сохранить");
    private final Button deleteButton = new Button("Удалить");
    private final Button hibpBtn = new Button("Проверить пароль");
    private final Button themeButton = new Button();
    private final Button lockButton = new Button();
    private final Button changePasswordButton = new Button();
    private final Button corruptedButton = new Button();

    private final PauseTransition idleTimer = new PauseTransition(IDLE_TIMEOUT);

    private long editingId = -1L;
    private long hibpRequestId;
    private boolean lightTheme;
    private boolean passwordVisible;
    private boolean dirty;
    private boolean suppressFieldEvents;
    private boolean selectionGuard;
    private boolean hibpPending;
    private boolean closing;
    private List<DatabaseManager.CorruptedEntry> corruptedEntries = List.of();

    // 1. Создаёт главное окно и загружает записи.
    public MainWindow(DatabaseManager database) {
        this.database = database;
        this.securityLogger = new SecurityLogger(database.getSecurityLogPath());
        this.lightTheme = settings.isLightTheme();

        setTitle("LocalVault");
        setMinWidth(880);
        setMinHeight(560);
        Main.setupIcon(this);

        // Скрытое и видимое поля всегда содержат один и тот же пароль.
        plainPwField.textProperty().bindBidirectional(passwordField.textProperty());

        Scene scene = new Scene(buildRoot(), 1040, 640);
        scene.getStylesheets().add(settings.stylesheetUrl());
        Main.applyFont(scene);
        installShortcuts(scene);
        installActivityWatcher(scene);
        setScene(scene);

        installDirtyListeners();
        idleTimer.setOnFinished(event -> lockNow());

        setOnCloseRequest(this::handleCloseRequest);
        // Stage.show() — final: прячем содержимое до показа и запускаем FadeTransition после.
        setOnShowing(event -> {
            if (getScene() != null) {
                getScene().getRoot().setOpacity(0.0);
            }
        });
        setOnShown(event -> {
            playFadeIn();
            resetIdleTimer();
        });

        loadEntries(-1L);
        centerOnScreen();
    }

    // 2. Плавно показывает окно после открытия.
    private void playFadeIn() {
        if (getScene() == null) {
            return;
        }
        if (settings.isReduceMotion()) {
            getScene().getRoot().setOpacity(1.0);
            return;
        }
        getScene().getRoot().setOpacity(0.0);
        FadeTransition fade = new FadeTransition(FADE_DURATION, getScene().getRoot());
        fade.setFromValue(0.0);
        fade.setToValue(1.0);
        fade.play();
    }

    // 3. Собирает корневой BorderPane.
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

    // 4. Создаёт левую панель со списком и поиском.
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
        configureLockButton();
        configureChangePasswordButton();
        HBox brand = new HBox(8, Icons.icon(Icons.LOCK, 16), appName, brandSpacer,
                countLabel, changePasswordButton, lockButton, themeButton);
        brand.setAlignment(Pos.CENTER_LEFT);

        StackPane searchBox = buildSearchBox();
        Button addButton = iconButton(Icons.PLUS, "Новая запись (Ctrl+N)");
        addButton.setOnAction(event -> startNewEntry());

        HBox searchRow = new HBox(8, searchBox, addButton);
        HBox.setHgrow(searchBox, Priority.ALWAYS);
        searchRow.setAlignment(Pos.CENTER_LEFT);

        catFilter.setMaxWidth(Double.MAX_VALUE);
        catFilter.setPromptText(ALL_CATEGORIES);
        catFilter.setTooltip(new Tooltip("Фильтр по категории"));
        catFilter.setAccessibleText("Фильтр по категории");
        catFilter.valueProperty().addListener(
                (observable, oldValue, newValue) -> applyFilter(searchField.getText()));

        entryList.getStyleClass().add("entry-list");
        emptyLabel.getStyleClass().add("placeholder-label");
        entryList.setPlaceholder(emptyLabel);
        entryList.setCellFactory(list -> new EntryListCell());
        entryList.getSelectionModel().selectedItemProperty().addListener(
                (observable, oldValue, newValue) -> handleSelectionChange(oldValue, newValue));
        VBox.setVgrow(entryList, Priority.ALWAYS);

        sidebar.getChildren().addAll(brand, searchRow, catFilter, entryList);
        return sidebar;
    }

    // 5. Создаёт поле поиска с иконкой.
    private StackPane buildSearchBox() {
        searchField.setPromptText("Поиск");
        searchField.setAccessibleText("Поиск по записям");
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

    // 6. Настраивает кнопку темы.
    private void configureThemeButton() {
        themeButton.getStyleClass().add("icon-button");
        updateThemeButton();
        themeButton.setOnAction(event -> toggleTheme());
    }

    // 7. Настраивает кнопку блокировки.
    private void configureLockButton() {
        lockButton.setGraphic(Icons.icon(Icons.LOCK, 16));
        lockButton.getStyleClass().add("icon-button");
        lockButton.setTooltip(new Tooltip("Заблокировать (Ctrl+L)"));
        lockButton.setAccessibleText("Заблокировать хранилище");
        lockButton.setOnAction(event -> requestLock());
    }

    // 8. Настраивает кнопку смены мастер-пароля.
    private void configureChangePasswordButton() {
        changePasswordButton.setGraphic(Icons.icon(Icons.KEY, 16));
        changePasswordButton.getStyleClass().add("icon-button");
        changePasswordButton.setTooltip(new Tooltip("Сменить мастер-пароль"));
        changePasswordButton.setAccessibleText("Сменить мастер-пароль");
        changePasswordButton.setOnAction(event -> openChangePasswordDialog());
    }

    // 9. Обновляет иконку и подсказку кнопки темы.
    private void updateThemeButton() {
        themeButton.setGraphic(Icons.icon(lightTheme ? Icons.MOON : Icons.SUN, 16));
        themeButton.setTooltip(new Tooltip(lightTheme
                ? "Переключить на тёмную тему"
                : "Переключить на светлую тему"));
        themeButton.setAccessibleText("Переключить тему");
    }

    // 10. Переключает светлую и тёмную темы.
    private void toggleTheme() {
        lightTheme = !lightTheme;
        settings.setLightTheme(lightTheme);
        applyTheme();
        updateThemeButton();
        info(lightTheme ? "Включена светлая тема." : "Включена тёмная тема.");
    }

    // 11. Применяет выбранную таблицу стилей.
    private void applyTheme() {
        Scene scene = getScene();
        if (scene == null) {
            return;
        }
        scene.getStylesheets().clear();
        scene.getStylesheets().add(lightTheme
                ? settings.lightStylesheetUrl()
                : settings.darkStylesheetUrl());
    }

    // 12. Создаёт правую панель редактора.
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
        titleField.setAccessibleText("Название записи");
        loginField.setPromptText("you@example.com");
        loginField.setMaxWidth(Double.MAX_VALUE);
        loginField.setAccessibleText("Логин");
        passwordField.setPromptText("Пароль");
        passwordField.setMaxWidth(Double.MAX_VALUE);
        passwordField.setAccessibleText("Пароль");
        plainPwField.setPromptText("Пароль");
        plainPwField.setMaxWidth(Double.MAX_VALUE);
        plainPwField.setAccessibleText("Пароль открытым текстом");

        categoryBox.setEditable(true);
        categoryBox.setMaxWidth(Double.MAX_VALUE);
        categoryBox.setPromptText("Категория");
        categoryBox.setAccessibleText("Категория записи");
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

        saveButton.setGraphic(Icons.icon(Icons.SAVE, 15));
        saveButton.getStyleClass().add("primary-button");
        saveButton.setOnAction(event -> saveEntry(KEEP_SELECTION, null));

        deleteButton.setGraphic(Icons.icon(Icons.TRASH, 15));
        deleteButton.getStyleClass().add("danger-button");
        deleteButton.setOnAction(event -> deleteEntry());
        deleteButton.setDisable(true);

        HBox actions = new HBox(10, saveButton, deleteButton);
        actions.setAlignment(Pos.CENTER_LEFT);

        editor.getChildren().addAll(headerBlock, form, spacer, actions);
        return editor;
    }

    // 13. Создаёт строку с паролем и кнопками.
    private HBox buildPasswordRow() {
        HBox row = new HBox(8);
        row.setAlignment(Pos.CENTER_LEFT);

        lengthBox.getItems().clear();
        for (int length = CryptoUtils.MIN_GENERATED_LENGTH;
             length <= CryptoUtils.MAX_GENERATED_LENGTH;
             length++) {
            lengthBox.getItems().add(length);
        }
        lengthBox.setValue(DEFAULT_PASSWORD_LENGTH);
        lengthBox.getStyleClass().add("length-box");
        lengthBox.setPrefWidth(72);
        lengthBox.setMinWidth(64);
        lengthBox.setTooltip(new Tooltip("Длина генерируемого пароля"));
        lengthBox.setAccessibleText("Длина генерируемого пароля");

        Button generateButton = iconButton(Icons.REFRESH, "Сгенерировать пароль");
        generateButton.setOnAction(event -> generatePassword());

        Button copyButton = iconButton(Icons.COPY, "Копировать пароль");
        copyButton.setOnAction(event -> copyPassword());

        eyeBtn.setGraphic(Icons.icon(Icons.EYE, 16));
        eyeBtn.getStyleClass().add("icon-button");
        eyeBtn.setTooltip(new Tooltip("Показать пароль"));
        eyeBtn.setAccessibleText("Показать или скрыть пароль");
        eyeBtn.setOnAction(event -> togglePassword());

        pwPane.setMaxWidth(Double.MAX_VALUE);
        pwPane.getStyleClass().add("password-pane");
        passwordField.setMaxWidth(Double.MAX_VALUE);
        plainPwField.setMaxWidth(Double.MAX_VALUE);
        plainPwField.setVisible(false);
        plainPwField.setManaged(false);

        HBox.setHgrow(pwPane, Priority.ALWAYS);
        row.getChildren().addAll(pwPane, eyeBtn, lengthBox, generateButton, copyButton);
        return row;
    }

    // 14. Показывает или скрывает пароль.
    private void togglePassword() {
        passwordVisible = !passwordVisible;
        updatePasswordView();

        TextField target = passwordVisible ? plainPwField : passwordField;
        target.requestFocus();
        target.positionCaret(target.getText().length());
    }

    // 15. Обновляет видимость полей и иконку глаза.
    private void updatePasswordView() {
        passwordField.setVisible(!passwordVisible);
        passwordField.setManaged(!passwordVisible);
        plainPwField.setVisible(passwordVisible);
        plainPwField.setManaged(passwordVisible);
        eyeBtn.setGraphic(Icons.icon(passwordVisible ? Icons.EYE_OFF : Icons.EYE, 16));
        eyeBtn.setTooltip(new Tooltip(
                passwordVisible ? "Скрыть пароль" : "Показать пароль"));
    }

    // 16. Скрывает пароль, если он был показан.
    private void hidePassword() {
        if (passwordVisible) {
            passwordVisible = false;
            updatePasswordView();
        }
    }

    // 17. Создаёт строку проверки HIBP.
    private HBox buildHibpRow() {
        hibpBtn.setTooltip(new Tooltip(
                "Проверить пароль по базе Have I Been Pwned (передаются только 5 символов SHA-1)"));
        hibpBtn.setAccessibleText("Проверить пароль в Have I Been Pwned");
        hibpBtn.setOnAction(event -> checkPasswordLeak());

        hibpLabel.getStyleClass().add("muted-small");
        hibpLabel.setWrapText(true);

        HBox row = new HBox(10, hibpBtn, hibpLabel);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(hibpLabel, Priority.ALWAYS);
        return row;
    }

    // 18. Создаёт подпись и поле ввода.
    private VBox fieldGroup(String labelText, Node control) {
        Label label = new Label(labelText);
        label.getStyleClass().add("field-label");
        if (control instanceof Control field) {
            label.setLabelFor(field);
        }
        VBox group = new VBox(6, label, control);
        group.setMaxWidth(Double.MAX_VALUE);
        return group;
    }

    // 19. Создаёт нижнюю строку состояния.
    private HBox buildStatusBar() {
        String path = database.getDatabasePath().toString();
        Label dbLabel = new Label(path);
        dbLabel.getStyleClass().add("status-label");
        dbLabel.setTooltip(new Tooltip(path));
        dbLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(dbLabel, Priority.ALWAYS);

        statusLabel.getStyleClass().add("status-label");
        statusLabel.setText("Готово");

        corruptedButton.getStyleClass().add("danger-button");
        corruptedButton.setVisible(false);
        corruptedButton.setManaged(false);
        corruptedButton.setOnAction(event -> deleteCorruptedEntries());

        HBox bar = new HBox(12, corruptedButton, dbLabel, statusLabel);
        bar.getStyleClass().add("status-bar");
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    // 20. Назначает горячие клавиши Ctrl+N/S/F/L.
    private void installShortcuts(Scene scene) {
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.N, KeyCombination.SHORTCUT_DOWN),
                this::startNewEntry);
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN),
                () -> saveEntry(KEEP_SELECTION, null));
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.F, KeyCombination.SHORTCUT_DOWN),
                searchField::requestFocus);
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.L, KeyCombination.SHORTCUT_DOWN),
                this::requestLock);
    }

    // 21. Создаёт кнопку с иконкой и подсказкой.
    private Button iconButton(String iconPath, String tooltipText) {
        Button button = new Button();
        button.setGraphic(Icons.icon(iconPath, 16));
        button.getStyleClass().add("icon-button");
        button.setTooltip(new Tooltip(tooltipText));
        button.setAccessibleText(tooltipText);
        return button;
    }

    // 22. Применяет фильтр по тексту и категории.
    private void applyFilter(String query) {
        String normalized = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String selectedCategory = catFilter.getValue();
        boolean allCategories = selectedCategory == null
                || selectedCategory.isBlank()
                || ALL_CATEGORIES.equals(selectedCategory);

        shownEntries.setPredicate(entry -> {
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

    // 23. Обновляет категории в фильтре и редакторе.
    private void refreshCategories() {
        String filterValue = catFilter.getValue();
        String editorValue = categoryBox.getEditor().getText();

        List<String> filterItems = new ArrayList<>();
        filterItems.add(ALL_CATEGORIES);
        for (String category : BASE_CATEGORIES) {
            addCategoryIfAbsent(filterItems, category);
        }
        for (DatabaseManager.Entry entry : entries) {
            addCategoryIfAbsent(filterItems, entry.category());
        }

        catFilter.getItems().setAll(filterItems);
        catFilter.setValue(filterValue != null && filterItems.contains(filterValue)
                ? filterValue
                : ALL_CATEGORIES);

        List<String> editorItems = new ArrayList<>(filterItems);
        editorItems.remove(ALL_CATEGORIES);
        categoryBox.getItems().setAll(editorItems);
        if (editorValue != null && !editorValue.isBlank()) {
            categoryBox.getEditor().setText(editorValue);
        }
    }

    // 24. Добавляет категорию, если её ещё нет.
    private static void addCategoryIfAbsent(List<String> categories, String category) {
        String normalized = DatabaseManager.normalizeCategory(category);
        if (!categories.contains(normalized)) {
            categories.add(normalized);
        }
    }

    // 25. Обновляет счётчик и подсказку списка.
    private void updateCount() {
        int visible = shownEntries.size();
        int total = entries.size();
        countLabel.setText(visible == total ? Integer.toString(total) : visible + "/" + total);
        emptyLabel.setText(entries.isEmpty() ? "Записей пока нет" : "Ничего не найдено");
    }

    // 26. Загружает записи и выбирает нужную.
    private void loadEntries(long selectId) {
        loadEntries(selectId, null);
    }

    // 27. Загружает записи, а затем выполняет продолжение в FX-потоке.
    private void loadEntries(long selectId, Runnable afterLoad) {
        runDb(database::loadEntriesWithReport, result -> {
            applyLoadedEntries(result, selectId);
            if (afterLoad != null) {
                afterLoad.run();
            }
        }, error -> error("Не удалось загрузить записи: " + messageOf(error)));
    }

    // 28. Применяет загруженные записи к списку и форме.
    private void applyLoadedEntries(DatabaseManager.LoadResult result, long selectId) {
        selectionGuard = true;
        try {
            entries.setAll(result.entries());
            refreshCategories();
            applyFilter(searchField.getText());

            if (selectId > 0) {
                DatabaseManager.Entry target = findById(selectId);
                if (target != null && !shownEntries.contains(target)) {
                    // Сохранённая запись не должна потеряться из-за фильтров.
                    if (catFilter.getValue() != null
                            && !ALL_CATEGORIES.equals(catFilter.getValue())) {
                        catFilter.setValue(ALL_CATEGORIES);
                    }
                    searchField.clear();
                }
                selectEntry(selectId);
            } else if (!entries.isEmpty()) {
                if (shownEntries.isEmpty()) {
                    searchField.clear();
                }
                if (!shownEntries.isEmpty()) {
                    entryList.getSelectionModel().selectFirst();
                    entryList.scrollTo(0);
                } else {
                    resetEditor();
                }
            } else {
                resetEditor();
            }
        } finally {
            selectionGuard = false;
        }

        dirty = false;
        handleCorruptedEntries(result.corrupted());
        updateCount();
    }

    // 29. Ищет запись по id.
    private DatabaseManager.Entry findById(long id) {
        for (DatabaseManager.Entry entry : entries) {
            if (entry.id() == id) {
                return entry;
            }
        }
        return null;
    }

    // 30. Выделяет запись в списке.
    private void selectEntry(long id) {
        DatabaseManager.Entry target = findById(id);
        if (target == null) {
            resetEditor();
            return;
        }
        selectionGuard = true;
        try {
            entryList.getSelectionModel().select(target);
            entryList.scrollTo(target);
        } finally {
            selectionGuard = false;
        }
    }

    // 31. Обрабатывает выбор другой записи с проверкой несохранённых изменений.
    private void handleSelectionChange(DatabaseManager.Entry oldValue,
                                       DatabaseManager.Entry newValue) {
        if (newValue == null) {
            deleteButton.setDisable(true);
            return;
        }
        if (selectionGuard || !dirty) {
            showEntry(newValue);
            return;
        }

        UnsavedChoice choice = askUnsavedChanges();
        if (choice == UnsavedChoice.CANCEL) {
            restoreSelection(oldValue);
            return;
        }
        if (choice == UnsavedChoice.SAVE) {
            restoreSelection(oldValue);
            saveEntry(newValue.id(), null);
            return;
        }
        showEntry(newValue);
    }

    // 32. Возвращает выделение на прежнюю запись.
    private void restoreSelection(DatabaseManager.Entry entry) {
        if (entry == null) {
            return;
        }
        selectionGuard = true;
        try {
            entryList.getSelectionModel().select(entry);
            entryList.scrollTo(entry);
        } finally {
            selectionGuard = false;
        }
    }

    // 33. Очищает форму для новой записи, спрашивая о несохранённых изменениях.
    private void startNewEntry() {
        if (dirty) {
            UnsavedChoice choice = askUnsavedChanges();
            if (choice == UnsavedChoice.CANCEL) {
                return;
            }
            if (choice == UnsavedChoice.SAVE) {
                saveEntry(-1L, this::resetEditor);
                return;
            }
        }
        resetEditor();
    }

    // 34. Очищает форму без дополнительных вопросов.
    private void resetEditor() {
        selectionGuard = true;
        try {
            entryList.getSelectionModel().clearSelection();
        } finally {
            selectionGuard = false;
        }

        suppressFieldEvents = true;
        try {
            editingId = -1L;
            titleField.clear();
            loginField.clear();
            passwordField.clear();
            hidePassword();
            categoryBox.setValue(DatabaseManager.DEFAULT_CATEGORY);
            categoryBox.getEditor().setText(DatabaseManager.DEFAULT_CATEGORY);
        } finally {
            suppressFieldEvents = false;
        }
        dirty = false;
        clearHibp();
        editorHeader.setText("НОВАЯ ЗАПИСЬ");
        deleteButton.setDisable(true);
        titleField.requestFocus();
    }

    // 35. Показывает выбранную запись в форме.
    private void showEntry(DatabaseManager.Entry entry) {
        suppressFieldEvents = true;
        try {
            editingId = entry.id();
            titleField.setText(entry.title());
            loginField.setText(entry.login());
            passwordField.setText(entry.password());
            hidePassword();
            categoryBox.setValue(entry.category());
            categoryBox.getEditor().setText(entry.category());
        } finally {
            suppressFieldEvents = false;
        }
        dirty = false;
        clearHibp();
        editorHeader.setText("РЕДАКТИРОВАНИЕ");
        deleteButton.setDisable(false);
    }

    // 36. Подписывается на изменения полей для отслеживания dirty-состояния.
    private void installDirtyListeners() {
        titleField.textProperty().addListener((observable, oldValue, newValue) -> markDirty());
        loginField.textProperty().addListener((observable, oldValue, newValue) -> markDirty());
        passwordField.textProperty().addListener((observable, oldValue, newValue) -> {
            markDirty();
            clearHibp();
        });
        categoryBox.getEditor().textProperty().addListener(
                (observable, oldValue, newValue) -> markDirty());
        categoryBox.valueProperty().addListener(
                (observable, oldValue, newValue) -> markDirty());
    }

    // 37. Помечает форму как изменённую.
    private void markDirty() {
        if (!suppressFieldEvents) {
            dirty = true;
        }
    }

    // 38. Возвращает категорию из редактора или списка.
    private String currentCategory() {
        String editorText = categoryBox.getEditor().getText();
        if (editorText != null && !editorText.isBlank()) {
            return DatabaseManager.normalizeCategory(editorText);
        }
        return DatabaseManager.normalizeCategory(categoryBox.getValue());
    }

    // 39. Проверяет поля и сохраняет запись.
    private void saveEntry(long selectAfterSave, Runnable afterSave) {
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
            (passwordVisible ? plainPwField : passwordField).requestFocus();
            return;
        }

        long id = editingId;
        setDbBusy(true);
        runDb(() -> {
            if (id > 0) {
                return database.updateEntry(id, title, login, password, category) ? id : -1L;
            }
            return database.insertEntry(title, login, password, category);
        }, savedId -> {
            setDbBusy(false);
            if (savedId < 0) {
                error("Запись не найдена — возможно, она уже удалена.");
                loadEntries(-1L);
                return;
            }
            dirty = false;
            info(id > 0 ? "Запись обновлена." : "Запись добавлена.");
            long target = selectAfterSave == KEEP_SELECTION ? savedId : selectAfterSave;
            loadEntries(target, afterSave);
        }, error -> {
            setDbBusy(false);
            error("Не удалось сохранить запись: " + messageOf(error));
        });
    }

    // 40. Подтверждает и удаляет запись.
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
        styleDialog(alert.getDialogPane());
        if (alert.getDialogPane().lookupButton(deleteType) instanceof Button confirmDelete) {
            confirmDelete.getStyleClass().add("danger-button");
        }

        idleTimer.pause();
        Optional<ButtonType> answer = alert.showAndWait();
        resetIdleTimer();
        if (answer.isEmpty() || answer.get() != deleteType) {
            return;
        }

        setDbBusy(true);
        runDb(() -> database.deleteEntry(selected.id()), deleted -> {
            setDbBusy(false);
            if (deleted) {
                info("Запись удалена.");
                dirty = false;
                loadEntries(-1L);
            } else {
                error("Запись не найдена — возможно, она уже удалена.");
                loadEntries(-1L);
            }
        }, error -> {
            setDbBusy(false);
            error("Не удалось удалить запись: " + messageOf(error));
        });
    }

    // 41. Удаляет строки, которые не удалось расшифровать.
    private void deleteCorruptedEntries() {
        if (corruptedEntries.isEmpty()) {
            return;
        }
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(this);
        alert.setTitle("Повреждённые записи");
        alert.setHeaderText(null);
        alert.setGraphic(null);
        alert.setContentText("Удалить повреждённые записи (" + corruptedEntries.size()
                + ")? Их содержимое восстановить нельзя.");
        ButtonType deleteType = new ButtonType("Удалить", ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType("Отмена", ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(deleteType, cancelType);
        styleDialog(alert.getDialogPane());

        idleTimer.pause();
        Optional<ButtonType> answer = alert.showAndWait();
        resetIdleTimer();
        if (answer.isEmpty() || answer.get() != deleteType) {
            return;
        }

        List<Long> ids = corruptedEntries.stream()
                .map(DatabaseManager.CorruptedEntry::id)
                .toList();
        setDbBusy(true);
        runDb(() -> {
            for (long id : ids) {
                database.deleteEntry(id);
            }
            return null;
        }, ignored -> {
            setDbBusy(false);
            securityLogger.failure("Удалены повреждённые записи: " + ids.size());
            info("Повреждённые записи удалены.");
            loadEntries(-1L);
        }, error -> {
            setDbBusy(false);
            error("Не удалось удалить повреждённые записи: " + messageOf(error));
        });
    }

    // 42. Показывает сведения о повреждённых строках.
    private void handleCorruptedEntries(List<DatabaseManager.CorruptedEntry> corrupted) {
        corruptedEntries = List.copyOf(corrupted);
        boolean hasCorrupted = !corruptedEntries.isEmpty();
        corruptedButton.setVisible(hasCorrupted);
        corruptedButton.setManaged(hasCorrupted);
        corruptedButton.setText("Повреждённые: " + corruptedEntries.size());
        if (hasCorrupted) {
            securityLogger.failure("Не удалось расшифровать записей: " + corruptedEntries.size());
            error("Не удалось расшифровать записей: " + corruptedEntries.size()
                    + ". Их можно удалить кнопкой в строке состояния.");
        }
    }

    // 43. Генерирует пароль выбранной длины.
    private void generatePassword() {
        int length = lengthBox.getValue() == null
                ? DEFAULT_PASSWORD_LENGTH
                : lengthBox.getValue();
        String password = CryptoUtils.generatePassword(length);
        passwordField.setText(password);
        TextField target = passwordVisible ? plainPwField : passwordField;
        target.positionCaret(password.length());
        target.requestFocus();
        info("Пароль сгенерирован: " + length + " символов.");
    }

    // 44. Копирует пароль в буфер обмена с автоочисткой.
    private void copyPassword() {
        String password = passwordField.getText();
        if (password == null || password.isEmpty()) {
            error("Нечего копировать: пароль пуст.");
            return;
        }
        clipboardService.copy(password, CLIPBOARD_CLEAR_DELAY);
        info("Пароль скопирован. Буфер обмена очистится через 30 секунд.");
    }

    // 45. Проверяет пароль через HIBP: наружу уходят только первые 5 символов SHA-1.
    private void checkPasswordLeak() {
        String password = passwordField.getText();
        if (password == null || password.isEmpty()) {
            setHibp("Сначала введите или сгенерируйте пароль.", "hibp-warning");
            return;
        }
        if (hibpPending) {
            return;
        }

        long requestId = ++hibpRequestId;
        hibpPending = true;
        hibpBtn.setDisable(true);
        setHibp("Проверка в Have I Been Pwned...", "muted-small");

        hibpClient.countLeaks(password).whenComplete((count, error) ->
                Platform.runLater(() -> {
                    if (requestId != hibpRequestId) {
                        return;
                    }
                    hibpPending = false;
                    hibpBtn.setDisable(false);
                    if (error != null) {
                        setHibp("Не удалось проверить пароль: " + HibpClient.rootCause(error),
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

    // 46. Сбрасывает результат проверки HIBP.
    private void clearHibp() {
        hibpRequestId++;
        hibpPending = false;
        hibpBtn.setDisable(false);
        hibpLabel.setText("");
        hibpLabel.getStyleClass().removeAll("hibp-warning", "hibp-safe", "muted-small");
    }

    // 47. Показывает сообщение HIBP с нужным стилем.
    private void setHibp(String message, String styleClass) {
        hibpLabel.setText(message);
        hibpLabel.getStyleClass().removeAll("hibp-warning", "hibp-safe", "muted-small");
        hibpLabel.getStyleClass().add(styleClass);
    }

    // 48. Запрашивает блокировку с проверкой несохранённых изменений.
    private void requestLock() {
        if (dirty) {
            UnsavedChoice choice = askUnsavedChanges();
            if (choice == UnsavedChoice.CANCEL) {
                return;
            }
            if (choice == UnsavedChoice.SAVE) {
                saveEntry(KEEP_SELECTION, this::lockNow);
                return;
            }
        }
        lockNow();
    }

    // 49. Блокирует хранилище и показывает окно входа.
    private void lockNow() {
        if (closing) {
            return;
        }
        idleTimer.stop();
        dirty = false;
        clipboardService.clearNow();
        clearHibp();
        hidePassword();
        resetEditor();
        hide();

        runDb(() -> {
            database.lock();
            return null;
        }, ignored -> showUnlockWindow(), error -> {
            show();
            error("Не удалось заблокировать хранилище: " + messageOf(error));
        });
    }

    // 50. Показывает окно входа после блокировки.
    private void showUnlockWindow() {
        if (closing) {
            return;
        }
        AuthWindow authWindow = new AuthWindow(database, false);
        authWindow.showAndWait();
        if (!authWindow.isAuthenticated()) {
            closeApplication();
            return;
        }
        securityLogger.success("Хранилище разблокировано");
        show();
        resetIdleTimer();
        loadEntries(-1L);
    }

    // 51. Открывает диалог смены мастер-пароля.
    private void openChangePasswordDialog() {
        if (dirty) {
            UnsavedChoice choice = askUnsavedChanges();
            if (choice == UnsavedChoice.CANCEL) {
                return;
            }
            if (choice == UnsavedChoice.SAVE) {
                saveEntry(KEEP_SELECTION, this::openChangePasswordDialog);
                return;
            }
        }

        ChangePasswordWindow dialog = new ChangePasswordWindow(database, dbExecutor, settings);
        dialog.initOwner(this);
        idleTimer.pause();
        Optional<ButtonType> result = dialog.showAndWait();
        resetIdleTimer();
        if (result.isPresent()) {
            info("Мастер-пароль изменён.");
        }
    }

    // 52. Спрашивает, что делать с несохранёнными изменениями.
    private UnsavedChoice askUnsavedChanges() {
        ButtonType saveType = new ButtonType("Сохранить", ButtonBar.ButtonData.OK_DONE);
        ButtonType discardType = new ButtonType("Не сохранять", ButtonBar.ButtonData.OTHER);
        ButtonType cancelType = new ButtonType("Отмена", ButtonBar.ButtonData.CANCEL_CLOSE);

        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(this);
        alert.setTitle("Несохранённые изменения");
        alert.setHeaderText(null);
        alert.setGraphic(null);
        alert.setContentText("В текущей записи есть несохранённые изменения.");
        alert.getButtonTypes().setAll(saveType, discardType, cancelType);
        styleDialog(alert.getDialogPane());

        idleTimer.pause();
        Optional<ButtonType> answer = alert.showAndWait();
        resetIdleTimer();
        if (answer.isEmpty() || answer.get() == cancelType) {
            return UnsavedChoice.CANCEL;
        }
        return answer.get() == saveType ? UnsavedChoice.SAVE : UnsavedChoice.DISCARD;
    }

    // 53. Оформляет диалог в текущей теме.
    private void styleDialog(DialogPane pane) {
        pane.getStylesheets().add(settings.stylesheetUrl());
        pane.getStyleClass().add("dialog-pane");
        Main.applyFont(pane);
    }

    // 54. Обрабатывает закрытие окна.
    private void handleCloseRequest(WindowEvent event) {
        if (closing) {
            event.consume();
            return;
        }
        if (dirty) {
            UnsavedChoice choice = askUnsavedChanges();
            if (choice == UnsavedChoice.SAVE) {
                event.consume();
                saveEntry(KEEP_SELECTION, this::closeApplication);
                return;
            }
            if (choice == UnsavedChoice.CANCEL) {
                event.consume();
                return;
            }
        }
        closeApplication();
    }

    // 55. Закрывает БД и завершает приложение.
    private void closeApplication() {
        if (closing) {
            return;
        }
        closing = true;
        idleTimer.stop();
        clipboardService.clearNow();
        clearHibp();
        try {
            dbExecutor.execute(() -> {
                database.close();
                Platform.runLater(Platform::exit);
            });
        } catch (RejectedExecutionException e) {
            LOGGER.log(Level.FINE, "DB-поток уже остановлен", e);
            Platform.exit();
        } finally {
            dbExecutor.shutdown();
        }
    }

    // 56. Сбрасывает таймер автоблокировки при активности.
    private void installActivityWatcher(Scene scene) {
        scene.addEventFilter(KeyEvent.ANY, event -> resetIdleTimer());
        scene.addEventFilter(MouseEvent.ANY, event -> resetIdleTimer());
        scene.addEventFilter(ScrollEvent.ANY, event -> resetIdleTimer());
    }

    // 57. Перезапускает таймер автоблокировки.
    private void resetIdleTimer() {
        if (!closing) {
            idleTimer.playFromStart();
        }
    }

    // 58. Показывает обычный статус.
    private void info(String message) {
        statusLabel.getStyleClass().remove("status-error");
        statusLabel.setText(message);
    }

    // 59. Показывает статус с ошибкой.
    private void error(String message) {
        if (!statusLabel.getStyleClass().contains("status-error")) {
            statusLabel.getStyleClass().add("status-error");
        }
        statusLabel.setText(message);
    }

    // 60. Блокирует кнопки сохранения и удаления на время операции.
    private void setDbBusy(boolean busy) {
        saveButton.setDisable(busy);
        deleteButton.setDisable(busy || entryList.getSelectionModel().getSelectedItem() == null);
    }

    // 61. Ошибка операции с БД.
    private void handleDbError(Throwable error) {
        setDbBusy(false);
        LOGGER.log(Level.WARNING, "Ошибка операции с хранилищем", error);
        error("Ошибка хранилища: " + messageOf(error));
    }

    // 62. Выполняет операцию с БД в фоне и возвращает результат в FX-поток.
    private <T> void runDb(Callable<T> operation, Consumer<T> onSuccess,
                           Consumer<Throwable> onError) {
        if (closing) {
            return;
        }
        try {
            dbExecutor.execute(() -> {
                try {
                    T result = operation.call();
                    Platform.runLater(() -> onSuccess.accept(result));
                } catch (Throwable error) {
                    Platform.runLater(() -> onError.accept(error));
                }
            });
        } catch (RejectedExecutionException e) {
            LOGGER.log(Level.FINE, "DB-поток уже остановлен", e);
        }
    }

    // 63. Достаёт текст исключения или имя класса.
    private static String messageOf(Throwable exception) {
        String message = exception == null ? null : exception.getMessage();
        return message == null || message.isBlank()
                ? (exception == null ? "Неизвестная ошибка" : exception.getClass().getSimpleName())
                : message;
    }

    // 64. Выбор действия при несохранённых изменениях.
    private enum UnsavedChoice {
        SAVE, DISCARD, CANCEL
    }

    // Ячейка списка: название, логин и категория.
    private static final class EntryListCell extends ListCell<DatabaseManager.Entry> {

        private final Label titleLabel = new Label();
        private final Label loginLabel = new Label();
        private final Label categoryLabel = new Label();
        private final VBox content = new VBox(2, titleLabel, loginLabel, categoryLabel);

        // 65. Создаёт ячейку списка.
        private EntryListCell() {
            titleLabel.getStyleClass().add("entry-title");
            loginLabel.getStyleClass().add("entry-login");
            categoryLabel.getStyleClass().add("entry-category");
            titleLabel.setMaxWidth(Double.MAX_VALUE);
            loginLabel.setMaxWidth(Double.MAX_VALUE);
            categoryLabel.setMaxWidth(Double.MAX_VALUE);
            content.setFillWidth(true);
        }

        // 66. Заполняет ячейку данными записи.
        @Override
        protected void updateItem(DatabaseManager.Entry entry, boolean empty) {
            super.updateItem(entry, empty);

            if (empty || entry == null) {
                setText(null);
                setGraphic(null);
                setAccessibleText(null);
                return;
            }

            String title = entry.title().isBlank() ? "Без названия" : entry.title();
            titleLabel.setText(title);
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
            setAccessibleText(title + (hasLogin ? ", " + entry.login() : "")
                    + (showCategory ? ", " + category : ""));
        }
    }
}

//Функция	Что делает
//1. MainWindow(database)	Создаёт главное окно и загружает записи.
//2. playFadeIn()	Плавно показывает окно, если не включено уменьшение анимаций.
//3. buildRoot()	Собирает корневой BorderPane.
//4. buildSidebar()	Создаёт левую панель со списком и поиском.
//5. buildSearchBox()	Создаёт поле поиска с иконкой.
//6. configureThemeButton()	Настраивает кнопку темы.
//7. configureLockButton()	Настраивает кнопку блокировки.
//8. configureChangePasswordButton()	Настраивает кнопку смены мастер-пароля.
//9. updateThemeButton()	Обновляет иконку и подсказку кнопки темы.
//10. toggleTheme()	Переключает светлую и тёмную темы.
//11. applyTheme()	Применяет выбранную таблицу стилей.
//12. buildEditor()	Создаёт правую панель редактора.
//13. buildPasswordRow()	Создаёт строку с паролем и кнопками.
//14. togglePassword()	Показывает или скрывает пароль.
//15. updatePasswordView()	Обновляет видимость полей и иконку глаза.
//16. hidePassword()	Скрывает пароль, если он был показан.
//17. buildHibpRow()	Создаёт строку проверки HIBP.
//18. fieldGroup(labelText, control)	Создаёт подпись и поле ввода.
//19. buildStatusBar()	Создаёт нижнюю строку состояния.
//20. installShortcuts(scene)	Назначает горячие клавиши Ctrl+N/S/F/L.
//21. iconButton(iconPath, tooltipText)	Создаёт кнопку с иконкой, подсказкой и accessible text.
//22. applyFilter(query)	Применяет фильтр по тексту и категории.
//23. refreshCategories()	Обновляет категории в фильтре и редакторе.
//24. addCategoryIfAbsent(categories, category)	Добавляет категорию, если её ещё нет.
//25. updateCount()	Обновляет счётчик и подсказку списка.
//26. loadEntries(selectId)	Загружает записи и выбирает нужную.
//27. loadEntries(selectId, afterLoad)	Загружает записи и выполняет продолжение.
//28. applyLoadedEntries(result, selectId)	Применяет загруженные записи к списку и форме.
//29. findById(id)	Ищет запись по id.
//30. selectEntry(id)	Выделяет запись в списке.
//31. handleSelectionChange(old, new)	Проверяет несохранённые изменения при смене записи.
//32. restoreSelection(entry)	Возвращает выделение на прежнюю запись.
//33. startNewEntry()	Очищает форму для новой записи, спрашивая о несохранённых изменениях.
//34. resetEditor()	Очищает форму без дополнительных вопросов.
//35. showEntry(entry)	Показывает выбранную запись в форме.
//36. installDirtyListeners()	Подписывается на изменения полей.
//37. markDirty()	Помечает форму как изменённую.
//38. currentCategory()	Возвращает категорию из редактора или списка.
//39. saveEntry(selectAfterSave, afterSave)	Проверяет поля и сохраняет запись в фоне.
//40. deleteEntry()	Подтверждает и удаляет запись.
//41. deleteCorruptedEntries()	Удаляет строки, которые не удалось расшифровать.
//42. handleCorruptedEntries(list)	Показывает сведения о повреждённых строках.
//43. generatePassword()	Генерирует пароль выбранной длины.
//44. copyPassword()	Копирует пароль в буфер с автоочисткой.
//45. checkPasswordLeak()	Проверяет пароль через HIBP по k-anonymity.
//46. clearHibp()	Сбрасывает результат проверки HIBP.
//47. setHibp(message, styleClass)	Показывает сообщение HIBP с нужным стилем.
//48. requestLock()	Запрашивает блокировку с проверкой несохранённых изменений.
//49. lockNow()	Блокирует хранилище и показывает окно входа.
//50. showUnlockWindow()	Показывает окно входа после блокировки.
//51. openChangePasswordDialog()	Открывает диалог смены мастер-пароля.
//52. askUnsavedChanges()	Спрашивает, что делать с несохранёнными изменениями.
//53. styleDialog(pane)	Оформляет диалог в текущей теме.
//54. handleCloseRequest(event)	Обрабатывает закрытие окна.
//55. closeApplication()	Закрывает БД и завершает приложение.
//56. installActivityWatcher(scene)	Сбрасывает таймер автоблокировки при активности.
//57. resetIdleTimer()	Перезапускает таймер автоблокировки.
//58. info(message)	Показывает обычный статус.
//59. error(message)	Показывает статус с ошибкой.
//60. setDbBusy(busy)	Блокирует кнопки на время операции.
//61. handleDbError(error)	Показывает ошибку операции с БД.
//62. runDb(operation, onSuccess, onError)	Выполняет операцию с БД в фоне.
//63. messageOf(exception)	Достаёт текст исключения или имя класса.
//64. UnsavedChoice	Перечисление действий при несохранённых изменениях.
//65. EntryListCell()	Создаёт ячейку списка.
//66. updateItem(entry, empty)	Заполняет ячейку данными записи.

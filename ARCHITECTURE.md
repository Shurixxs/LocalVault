# LocalVault — архитектура

## Назначение

LocalVault — локальный менеджер паролей на JavaFX 21 + SQLite. Мастер-пароль
не хранится: из него через PBKDF2-HMAC-SHA256 выводится AES-256-ключ. В базе
лежат только зашифрованные названия, категории, логины и пароли; проверочный
блок и параметры KDF находятся в таблице `meta`.

## Диаграмма классов

```mermaid
classDiagram
    direction LR

    class Launcher {
        +main(String[] args)
    }

    class Main {
        -DatabaseManager database
        +start(Stage primaryStage)
        +stop()
        +setupIcon(Stage stage)
        +applyFont(Parent root)
        +applyFont(Scene scene)
        +isLightTheme() boolean
        +setLightTheme(boolean light)
        +darkStylesheetUrl() String
        +lightStylesheetUrl() String
        +stylesheetUrl() String
    }

    class AuthWindow {
        -DatabaseManager database
        -boolean firstRun
        -SecurityLogger securityLogger
        -boolean authenticated
        +AuthWindow(DatabaseManager database, boolean firstRun)
        +isAuthenticated() boolean
        -submit()
        -isForbiddenPassword(char[] password) boolean
    }

    class MainWindow {
        -DatabaseManager database
        -ObservableList~Entry~ entries
        -FilteredList~Entry~ filteredEntries
        -ComboBox~String~ categoryFilter
        -ComboBox~String~ categoryBox
        -HttpClient httpClient
        +MainWindow(DatabaseManager database)
        -buildRoot() BorderPane
        -loadEntries(long selectId)
        -saveEntry()
        -checkPasswordLeak()
        -toggleTheme()
        -playFadeIn()
    }

    class DatabaseManager {
        -Path databasePath
        -Connection connection
        -SecretKey key
        +openDefault() DatabaseManager
        +isInitialized() boolean
        +createVault(char[] masterPassword)
        +unlock(char[] masterPassword) boolean
        +loadEntries() List~Entry~
        +insertEntry(String title, String login, String password, String category) long
        +updateEntry(long id, String title, String login, String password, String category) boolean
        +deleteEntry(long id) boolean
        +getDatabasePath() Path
        +getSecurityLogPath() Path
        +normalizeCategory(String category) String
    }

    class Entry {
        <<record>>
        +long id
        +String title
        +String login
        +String password
        +String category
    }

    class CryptoUtils {
        +SALT_LENGTH int
        +ITERATIONS int
        +KEY_BITS int
        +GCM_IV_LENGTH int
        +GCM_TAG_BITS int
        +deriveKey(char[] masterPassword, byte[] salt, int iterations) SecretKey
        +encrypt(String plainText, SecretKey key, String context) byte[]
        +decrypt(byte[] payload, SecretKey key, String context) String
        +generatePassword(int length) String
        +constantTimeEquals(String first, String second) boolean
        +randomBytes(int length) byte[]
    }

    class SecurityLogger {
        -Path logFile
        +SecurityLogger(Path logFile)
        +success(String details)
        +failure(String details)
        -write(String status, String details)
    }

    class Icons {
        +LOCK String
        +SEARCH String
        +PLUS String
        +COPY String
        +REFRESH String
        +TRASH String
        +SAVE String
        +SUN String
        +MOON String
        +icon(String pathData, double size) Group
    }

    Launcher ..> Main : launch
    Main --> DatabaseManager : opens
    Main --> AuthWindow : first window
    Main --> MainWindow : after auth
    AuthWindow --> DatabaseManager : createVault / unlock
    AuthWindow --> SecurityLogger : writes audit
    AuthWindow --> CryptoUtils : via DatabaseManager
    MainWindow --> DatabaseManager : CRUD
    MainWindow --> CryptoUtils : generatePassword
    MainWindow --> Icons : vector icons
    DatabaseManager --> CryptoUtils : AES-GCM / PBKDF2
    DatabaseManager *-- Entry : returns
    SecurityLogger ..> DatabaseManager : log next to vault.db
```

## Потоки данных

1. `Launcher` вызывает `Application.launch(Main.class)`.
2. `Main` открывает `~/.localvault/vault.db` (или путь из `-Dlocalvault.db`).
3. `AuthWindow` создаёт хранилище либо разблокирует его. Каждая попытка
   пишется в `security.log` рядом с базой.
4. `MainWindow` загружает расшифрованные записи в память, фильтрует по строке
   поиска и категории, сохраняет изменения обратно в SQLite.
5. HIBP-проверка выполняется асинхронно: на сервер уходят только первые
   5 символов SHA-1-хеша, результат возвращается в FX-поток через
   `Platform.runLater`.

## Слои

- **UI:** `Main`, `AuthWindow`, `MainWindow`, `Icons`, CSS-темы.
- **Домен/хранилище:** `DatabaseManager`, record `Entry`.
- **Криптография:** `CryptoUtils`.
- **Аудит:** `SecurityLogger`.

## Ограничения

- База целиком не шифруется: метаданные SQLite (число записей, время
  создания/обновления) видны локально.
- Ключ живёт в памяти JVM, пока хранилище разблокировано; отдельного
  авто-блокирования по таймауту нет.
- Установщик не подписан сертификатом code signing.

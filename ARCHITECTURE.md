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
        +main(String[] args)
    }

    class AppSettings {
        +isLightTheme() boolean
        +setLightTheme(boolean light)
        +isReduceMotion() boolean
        +stylesheetUrl() String
        +darkStylesheetUrl() String
        +lightStylesheetUrl() String
    }

    class AuthWindow {
        -DatabaseManager database
        -boolean firstRun
        -SecurityLogger securityLogger
        -ExecutorService authExecutor
        -int failedAttempts
        -boolean authenticated
        +AuthWindow(DatabaseManager database, boolean firstRun)
        +isAuthenticated() boolean
        -submit()
        -runAuth(Callable~Boolean~ operation, char[] credentials, boolean creating)
        -registerFailedAttempt(boolean creating)
    }

    class MainWindow {
        -DatabaseManager database
        -AppSettings settings
        -HibpClient hibpClient
        -ClipboardService clipboardService
        -ExecutorService dbExecutor
        -ObservableList~Entry~ entries
        -FilteredList~Entry~ shownEntries
        -ComboBox~String~ catFilter
        -ComboBox~String~ categoryBox
        -PauseTransition idleTimer
        +MainWindow(DatabaseManager database)
        -loadEntries(long selectId, Runnable afterLoad)
        -saveEntry(long selectAfterSave, Runnable afterSave)
        -checkPasswordLeak()
        -requestLock()
        -lockNow()
        -openChangePasswordDialog()
        -runDb(Callable~T~ operation, Consumer~T~ onSuccess, Consumer~Throwable~ onError)
    }

    class ChangePasswordWindow {
        -DatabaseManager database
        -ExecutorService dbExecutor
        +ChangePasswordWindow(DatabaseManager database, ExecutorService dbExecutor, AppSettings settings)
        -submit()
        -runChange(char[] current, char[] replacement)
    }

    class DatabaseManager {
        -Path databasePath
        -Connection connection
        -SecretKey key
        +openDefault() DatabaseManager
        +isInitialized() boolean
        +createVault(char[] masterPassword)
        +unlock(char[] masterPassword) boolean
        +changeMasterPassword(char[] currentPassword, char[] newPassword)
        +lock()
        +loadEntries() List~Entry~
        +loadEntriesWithReport() LoadResult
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

    class LoadResult {
        <<record>>
        +List~Entry~ entries
        +List~CorruptedEntry~ corrupted
    }

    class CorruptedEntry {
        <<record>>
        +long id
        +String reason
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

    class PasswordPolicy {
        +MIN_LENGTH int
        +MAX_LENGTH int
        +validate(char[] password) String
        +isAcceptable(char[] password) boolean
    }

    class HibpClient {
        +countLeaks(String password) CompletableFuture~Long~
        +sha1Hex(String value) String
        +countLeaks(String body, String suffix) long
        +rootCause(Throwable error) String
    }

    class ClipboardService {
        +copy(String text, Duration delay)
        +clearNow()
    }

    class FilePermissions {
        +restrictDirectory(Path path)
        +restrictFile(Path path)
    }

    class SecurityLogger {
        -Path logFile
        +SecurityLogger(Path logFile)
        +success(String details)
        +failure(String details)
        -write(String status, String details)
        -rotateIfNeeded()
    }

    class Icons {
        +LOCK String
        +KEY String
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
    Main --> AppSettings : styles
    AuthWindow --> DatabaseManager : createVault / unlock
    AuthWindow --> PasswordPolicy : validates
    AuthWindow --> SecurityLogger : writes audit
    MainWindow --> DatabaseManager : CRUD / lock
    MainWindow --> HibpClient : k-anonymity
    MainWindow --> ClipboardService : copy / auto-clear
    MainWindow --> AppSettings : theme / motion
    MainWindow --> ChangePasswordWindow : re-encrypt
    ChangePasswordWindow --> DatabaseManager : changeMasterPassword
    DatabaseManager --> CryptoUtils : AES-GCM / PBKDF2
    DatabaseManager --> PasswordPolicy : create / change
    DatabaseManager --> FilePermissions : POSIX / ACL
    DatabaseManager *-- Entry : returns
    DatabaseManager *-- LoadResult : returns
    SecurityLogger ..> DatabaseManager : log next to vault.db
```

## Потоки данных

1. `Launcher` вызывает `Application.launch(Main.class)`.
2. `Main` открывает `~/.localvault/vault.db` (или путь из `-Dlocalvault.db`).
3. `AuthWindow` создаёт хранилище либо разблокирует его. PBKDF2 и обращение
   к SQLite выполняются в фоновом потоке; UI показывает прогресс и нарастающую
   задержку после неудачных попыток. Каждая попытка пишется в `security.log`.
4. `DatabaseManager.unlock` при необходимости мигрирует старые записи:
   добавляет `record_uuid`, расшифровывает поля с AAD v1 и перешифровывает их
   с AAD v2.
5. `MainWindow` загружает записи через `loadEntriesWithReport`, поэтому одна
   повреждённая строка не блокирует остальные. CRUD, смена мастер-пароля и
   блокировка выполняются на одном выделенном DB-потоке и возвращаются в
   FX-поток через `Platform.runLater`.
6. HIBP-проверка выполняется асинхронно: на сервер уходят только первые
   5 символов SHA-1-хеша, результат возвращается в FX-поток.
7. Через 5 минут бездействия `MainWindow` забывает ключ, очищает буфер обмена,
   скрывает окно и показывает `AuthWindow` для повторного входа.

## Слои

- **UI:** `Main`, `AuthWindow`, `MainWindow`, `ChangePasswordWindow`, `Icons`, CSS-темы.
- **Домен/хранилище:** `DatabaseManager`, records `Entry`, `LoadResult`, `CorruptedEntry`, `PasswordPolicy`.
- **Криптография:** `CryptoUtils`.
- **Интеграции:** `HibpClient`, `ClipboardService`, `AppSettings`.
- **Безопасность/платформа:** `SecurityLogger`, `FilePermissions`.

## Ограничения

- База целиком не шифруется: метаданные SQLite (число записей, время
  создания/обновления) видны локально.
- Ключ живёт в памяти JVM, пока хранилище разблокировано. Автоблокировка
  завершает сессию, но не защищает от офлайн-перебора копии `vault.db`.
- AAD привязан к `record_uuid` и защищает от перестановки полей между
  записями, но не от полного отката базы к старой версии.
- `PasswordField.getText()` создаёт неизменяемую `String`, которую нельзя
  затереть; приложение минимизирует время её жизни.
- Установщик не подписан сертификатом code signing.

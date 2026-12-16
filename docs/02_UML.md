# UML-модели системы LocalVault

Все диаграммы записаны на языке Mermaid — они отображаются в GitHub, VS Code,
Obsidian и на [mermaid.live](https://mermaid.live). Исходники диаграмм также
продублированы отдельными файлами в `docs/diagrams/`.

## 1. Диаграмма вариантов использования (Use Case)

```mermaid
flowchart LR
    U(("Пользователь"))

    subgraph LocalVault["LocalVault"]
        UC01(["Создать хранилище"])
        UC02(["Открыть хранилище"])
        UC03(["Просмотреть записи"])
        UC04(["Найти или отфильтровать записи"])
        UC05(["Создать запись"])
        UC06(["Редактировать запись"])
        UC07(["Удалить запись"])
        UC08(["Сгенерировать пароль"])
        UC09(["Скопировать пароль"])
        UC10(["Проверить пароль в HIBP"])
        UC11(["Сменить мастер-пароль"])
        UC12(["Заблокировать хранилище"])
        UC13(["Переключить тему"])
        UC14(["Удалить повреждённые записи"])

        UC_AUTH["Проверить мастер-пароль"]
        UC_POLICY["Проверить политику пароля"]
        UC_ENC["Расшифровать записи"]
        UC_SAVE["Сохранить vault.db"]
        UC_CLIP["Очистить буфер через 30 с"]
        UC_LOG["Записать событие в security.log"]
        UC_LOCK["Автоблокировка через 5 мин"]
    end

    U --> UC01
    U --> UC02
    U --> UC03
    U --> UC04
    U --> UC05
    U --> UC06
    U --> UC07
    U --> UC08
    U --> UC09
    U --> UC10
    U --> UC11
    U --> UC12
    U --> UC13
    U --> UC14

    UC01 -.->|include| UC_POLICY
    UC01 -.->|include| UC_SAVE
    UC01 -.->|include| UC_LOG
    UC02 -.->|include| UC_AUTH
    UC02 -.->|include| UC_ENC
    UC02 -.->|include| UC_LOG
    UC05 -.->|include| UC_SAVE
    UC06 -.->|include| UC_SAVE
    UC07 -.->|include| UC_SAVE
    UC09 -.->|include| UC_CLIP
    UC11 -.->|include| UC_POLICY
    UC11 -.->|include| UC_AUTH
    UC11 -.->|include| UC_SAVE
    UC11 -.->|include| UC_LOG
    UC12 -.->|include| UC_LOG
    UC13 -.->|include| UC_SAVE
    UC_LOCK -.->|include| UC12
```

## 2. Диаграмма классов (модульная структура)

```mermaid
classDiagram
    direction LR

    class MainProcess {
        <<module>>
        -BrowserWindow mainWindow
        -VaultDatabase database
        -Settings settings
        -SecurityLogger securityLogger
        -number failedAttempts
        -number lockoutUntil
        -number lastActivity
        +start()
        +createWindow()
        +registerIpc()
        +setAuthWindowMode(initialized)
        +setMainWindowMode()
        +lockVault(reason)
        +startIdleMonitor()
        +registerFailedAttempt()
    }

    class VaultDatabase {
        <<class>>
        -string dbPath
        -Database db
        -Buffer key
        -boolean walDetected
        +open(dbPath, options) VaultDatabase
        +isInitialized() boolean
        +isUnlocked() boolean
        +createVault(password)
        +unlock(password) boolean
        +migrateRecordUuids() boolean
        +loadEntriesWithReport() LoadResult
        +insertEntry(entry) number
        +updateEntry(id, entry) boolean
        +deleteEntry(id) boolean
        +deleteEntries(ids) number
        +changeMasterPassword(current, next)
        +lock()
        +close()
        -persist()
        -transaction(work)
        -decryptField(payload, key, uuid, currentAad, legacyAad)
    }

    class Crypto {
        <<module>>
        +SALT_LENGTH = 16
        +ITERATIONS = 600000
        +KEY_BITS = 256
        +GCM_IV_LENGTH = 12
        +GCM_TAG_LENGTH = 16
        +deriveKey(password, salt, iterations) Promise~Buffer~
        +encrypt(plainText, key, context) Buffer
        +decrypt(payload, key, context) string
        +generatePassword(length) string
        +constantTimeEquals(first, second) boolean
        +randomBytes(length) Buffer
        +wipe(buffer)
    }

    class PasswordPolicy {
        <<module>>
        +MIN_LENGTH = 12
        +MAX_LENGTH = 128
        +validate(password) string
        +isAcceptable(password) boolean
    }

    class HibpClient {
        <<module>>
        +sha1Hex(value) string
        +countLeaksInBody(body, suffix) number
        +countLeaks(password) Promise~number~
    }

    class ClipboardService {
        <<module>>
        -Timeout clearTimer
        -string lastCopied
        +copy(text, delayMs)
        +clearNow()
        -clearIfMatches()
    }

    class Settings {
        <<class>>
        -string filePath
        -object data
        +isLightTheme() boolean
        +setLightTheme(light)
        +toJSON() object
        -load()
        -save()
    }

    class SecurityLogger {
        <<class>>
        -string logFile
        +success(details)
        +failure(details)
        -write(status, details)
        -rotateIfNeeded()
        -archive(index) string
    }

    class FilePermissions {
        <<module>>
        +restrictDirectory(path)
        +restrictFile(path)
        -restrictWindowsAcl(path, directory)
        -currentUserSid() string
    }

    class PreloadBridge {
        <<module>>
        +api
    }

    class RendererApp {
        <<module>>
        -object state
        -object refs
        +init()
        +handleAuthSubmit(event)
        +enterMain()
        +handleLocked()
        +applyFilter()
        +renderList()
        +showEntry(entry)
        +saveEntry(options)
        +deleteEntry()
        +changeMasterPassword()
        +checkPasswordLeak()
        +toggleTheme()
        +requestLock()
    }

    class VaultFile {
        <<artifact>>
        +meta
        +entries
    }

    class SecurityLogFile {
        <<artifact>>
        +security.log
        +security.log.1..3
    }

    class SettingsFile {
        <<artifact>>
        +settings.json
    }

    MainProcess --> VaultDatabase : CRUD, lock
    MainProcess --> SecurityLogger : аудит
    MainProcess --> Settings : тема
    MainProcess --> HibpClient : проверка утечек
    MainProcess --> ClipboardService : копирование
    MainProcess --> PasswordPolicy : проверка пароля
    MainProcess --> PreloadBridge : ipcMain
    VaultDatabase --> Crypto : PBKDF2, AES-GCM
    VaultDatabase --> PasswordPolicy : create/change
    VaultDatabase --> FilePermissions : права на файлы
    SecurityLogger --> FilePermissions : права на журнал
    VaultDatabase --> VaultFile : чтение/запись
    SecurityLogger --> SecurityLogFile : запись
    Settings --> SettingsFile : чтение/запись
    RendererApp --> PreloadBridge : window.vault
    PreloadBridge ..> MainProcess : IPC invoke/send
    MainProcess ..> RendererApp : события блокировки и закрытия
```

## 3. Диаграмма компонентов

```mermaid
flowchart TB
    subgraph Desktop["Рабочая станция Windows 10/11"]
        subgraph Electron["Процесс LocalVault (Electron)"]
            subgraph Renderer["Renderer — Chromium, sandbox: true"]
                UI["index.html + styles.css"]
                AppJS["app.js — состояние UI"]
                PolicyShared["shared/password-policy.js"]
                WebCrypto["Web Crypto — генератор паролей"]
            end

            Preload["preload.js — contextBridge"]
            subgraph Main["Main-процесс — Node.js"]
                MainJS["main.js — окна, IPC, автоблокировка"]
                Crypto["crypto.js"]
                DB["database.js — VaultDatabase"]
                HIBP["hibp.js"]
                Clip["clipboard.js"]
                Log["security-log.js"]
                Settings["settings.js"]
                Perm["file-permissions.js"]
            end
        end

        subgraph Files["Каталог ~/.localvault"]
            VaultDB[("vault.db — SQLite/sql.js")]
            SecLog[("security.log")]
            SetJSON[("settings.json")]
        end
    end

    HIBPServer["api.pwnedpasswords.com"]

    UI --> AppJS
    AppJS --> PolicyShared
    AppJS --> WebCrypto
    AppJS -->|"window.vault"| Preload
    Preload -->|"IPC invoke / send"| MainJS
    MainJS --> DB
    MainJS --> HIBP
    MainJS --> Clip
    MainJS --> Log
    MainJS --> Settings
    MainJS --> PolicyShared
    DB --> Crypto
    DB --> Perm
    DB --> VaultDB
    Log --> SecLog
    Settings --> SetJSON
    HIBP -->|"HTTPS, 5 символов SHA-1"| HIBPServer
```

## 4. Диаграмма состояний хранилища

```mermaid
stateDiagram-v2
    [*] --> NotCreated : первый запуск, meta нет
    NotCreated --> Unlocked : createVault — успех
    NotCreated --> NotCreated : createVault — ошибка политики/IO

    [*] --> Locked : хранилище уже создано

    Locked --> Unlocked : unlock — верный пароль
    Locked --> Locked : unlock — неверный пароль (failedAttempts++)
    Locked --> Lockout : неверный пароль
    Lockout --> Locked : истекла задержка 1..30 с
    Lockout --> Lockout : попытка раньше времени отклонена

    Unlocked --> Unlocked : CRUD / поиск / HIBP / смена темы
    Unlocked --> Unlocked : changeMasterPassword — успех
    Unlocked --> Unlocked : changeMasterPassword — ошибка (rollback)
    Unlocked --> Locked : vault:lock (кнопка / Ctrl+L)
    Unlocked --> Locked : бездействие 5 минут
    Unlocked --> Closed : закрытие окна

    Locked --> Closed : закрытие окна входа
    Closed --> [*]
```

Пояснение состояний:

- **NotCreated** — файл базы открыт, но `meta.salt` отсутствует.
- **Locked** — ключ в памяти отсутствует, доступны только окно входа и проверка пароля.
- **Lockout** — временная задержка после неудачного входа (управляется main-процессом).
- **Unlocked** — ключ находится в `VaultDatabase.key`, доступны CRUD, поиск, HIBP.
- **Closed** — ключ затёрт, буфер очищен, соединение/файл закрыты.

## 5. Диаграмма последовательности: создание хранилища

```mermaid
sequenceDiagram
    actor U as Пользователь
    participant R as Renderer (app.js)
    participant P as Preload (window.vault)
    participant M as Main (main.js)
    participant Pol as PasswordPolicy
    participant C as Crypto
    participant D as VaultDatabase
    participant F as Файлы

    U->>R: Ввод мастер-пароля и подтверждения
    R->>R: validate(password) — клиентская проверка
    R->>P: create(password)
    P->>M: invoke('vault:create', password)
    M->>Pol: validate(password)
    alt Политика нарушена
        Pol-->>M: текст ошибки
        M-->>R: { ok: false, error }
        R-->>U: Сообщение об ошибке
    else Пароль допустим
        M->>C: deriveKey(password, salt, 600000)
        C-->>M: key (32 байта)
        M->>C: encrypt(VERIFIER_PLAIN, key, AAD_VERIFIER)
        C-->>M: verifier
        M->>D: createVault(password)
        D->>C: randomBytes(16), deriveKey, encrypt verifier
        D->>D: transaction: writeMeta(salt, iterations, verifier, schema_version=2)
        D->>F: persist(): vault.db.tmp → vault.db
        D->>D: setKey(key)
        D-->>M: готово
        M->>F: security.log: "Создано новое локальное хранилище"
        M->>M: setMainWindowMode() 1040×640
        M-->>P: { ok: true }
        P-->>R: { ok: true }
        R->>R: enterMain(), loadEntries()
        R-->>U: Главное окно, список записей
    end
```

## 6. Диаграмма последовательности: вход и миграция

```mermaid
sequenceDiagram
    actor U as Пользователь
    participant R as Renderer
    participant M as Main
    participant D as VaultDatabase
    participant C as Crypto
    participant F as vault.db

    U->>R: Ввод мастер-пароля
    R->>M: invoke('vault:unlock', password)
    M->>M: проверка lockoutUntil
    M->>D: unlock(password)
    D->>F: readMeta(salt, iterations, verifier)
    D->>D: parseIterations (100000..5000000)
    D->>C: deriveKey(password, salt, iterations)
    C-->>D: candidate
    D->>C: decrypt(verifier, candidate, AAD_VERIFIER)
    alt Тег GCM не сошёлся
        C-->>D: CryptoError
        D->>C: wipe(candidate)
        D-->>M: false
        M->>M: registerFailedAttempt() → retryAfter
        M->>F: security.log: "Неверный мастер-пароль"
        M-->>R: { ok: false, error, retryAfter }
        R-->>U: Сообщение и обратный отсчёт
    else Пароль верный
        D->>D: setKey(candidate)
        D->>D: migrateRecordUuids() при необходимости
        D->>F: persist() если была миграция
        D-->>M: true
        M->>F: security.log: "Успешный вход в хранилище"
        M->>M: setMainWindowMode()
        M-->>R: { ok: true }
        R->>M: invoke('vault:entries')
        M->>D: loadEntriesWithReport()
        D->>D: decryptField для каждой строки
        D-->>M: { entries, corrupted }
        M-->>R: { ok: true, entries, corrupted }
        R-->>U: Список записей или «Повреждённые: N»
    end
```

## 7. Диаграмма последовательности: сохранение записи

```mermaid
sequenceDiagram
    actor U as Пользователь
    participant R as Renderer
    participant M as Main
    participant D as VaultDatabase
    participant C as Crypto
    participant F as vault.db

    U->>R: Заполнение полей, «Сохранить» / Ctrl+S
    R->>R: Проверка title и password
    alt Пустое название или пароль
        R-->>U: Статус ошибки, фокус на поле
    else Поля корректны
        R->>M: invoke('vault:update', id, entry) или insert
        M->>M: requireUnlocked(), проверка id
        M->>D: updateEntry(id, entry) / insertEntry(entry)
        D->>D: normalizeCategory, UUID (если нужен)
        D->>C: encrypt(title/login/password/category, key, AAD + ":" + uuid)
        C-->>D: BLOB-ы IV||ciphertext||tag
        D->>D: INSERT/UPDATE в sql.js, transaction
        D->>F: persist(): vault.db.tmp → vault.db
        D-->>M: id / updated
        M-->>R: { ok: true, id / updated }
        R->>M: invoke('vault:entries')
        M->>D: loadEntriesWithReport()
        D-->>R: обновлённый список
        R-->>U: «Запись добавлена/обновлена», выбор сохранённой
    end
```

## 8. Диаграмма последовательности: смена мастер-пароля

```mermaid
sequenceDiagram
    actor U as Пользователь
    participant R as Renderer (диалог)
    participant M as Main
    participant D as VaultDatabase
    participant C as Crypto
    participant F as vault.db

    U->>R: Текущий, новый пароль, подтверждение
    R->>R: PasswordPolicy.validate(new), проверка совпадения
    R->>M: invoke('vault:change-password', current, next)
    M->>M: requireUnlocked()
    M->>D: changeMasterPassword(current, next)
    D->>F: readMeta
    D->>C: deriveKey(current, salt, iterations)
    D->>C: decrypt(verifier, currentKey, AAD_VERIFIER)
    alt Текущий пароль неверный
        D-->>M: Error «Неверный текущий мастер-пароль.»
        M->>F: security.log: FAILED
        M-->>R: { ok: false, error }
        R-->>U: Ошибка в диалоге
    else Текущий пароль верный
        D->>C: randomBytes(16), deriveKey(next, newSalt, 600000)
        D->>C: encrypt(VERIFIER_PLAIN, newKey, AAD_VERIFIER)
        loop Все строки entries
            D->>C: decryptField(oldKey)
            D->>C: encrypt(newKey, AAD v2)
        end
        D->>D: transaction: UPDATE entries + writeMeta
        D->>F: persist()
        D->>D: wipe(old key), setKey(newKey)
        D-->>M: готово
        M->>F: security.log: "Мастер-пароль изменён..."
        M-->>R: { ok: true }
        R-->>U: «Мастер-пароль изменён.»
    end
```

## 9. Диаграмма последовательности: вход, HIBP и блокировка

```mermaid
sequenceDiagram
    actor U as Пользователь
    participant R as Renderer
    participant M as Main
    participant H as HibpClient
    participant API as api.pwnedpasswords.com
    participant C as ClipboardService
    participant D as VaultDatabase

    Note over U,API: Проверка пароля в HIBP
    U->>R: Нажать «Проверить пароль»
    R->>M: invoke('vault:hibp', password)
    M->>H: countLeaks(password)
    H->>H: SHA-1 → prefix(5), suffix(35)
    H->>API: GET /range/<prefix>, Add-Padding: true
    API-->>H: список суффиксов и счётчиков
    H->>H: countLeaksInBody(body, suffix)
    H-->>M: count
    M-->>R: { ok: true, count }
    R-->>U: «Найден в утечках: N раз» / «не найден»

    Note over U,D: Автоблокировка (бездействие 5 минут)
    R->>M: activity:touch (не чаще 1 раза в 5 с)
    M->>M: раз в 15 с проверить lastActivity
    M->>D: lock() — wipe(key)
    M->>C: clearNow()
    M->>M: setAuthWindowMode()
    M-->>R: событие vault:locked
    R->>R: очистить state, список и поля, показать окно входа
```

## 10. Диаграмма развёртывания

```mermaid
flowchart TB
    subgraph PC["Рабочая станция пользователя (Windows 10/11 x64)"]
        subgraph App["LocalVault.exe (Electron 45)"]
            subgraph P1["Main-процесс (Node.js 22)"]
                Main["main.js, database.js, crypto.js,\nhibp.js, clipboard.js, settings.js,\nsecurity-log.js, file-permissions.js"]
                WASM["sql.js (SQLite WASM)"]
            end
            subgraph P2["Renderer (Chromium, sandbox)"]
                UI["index.html, styles.css, app.js"]
            end
            subgraph P3["Preload (isolated world)"]
                Bridge["preload.js"]
            end
        end

        subgraph Data["~/.localvault"]
            DB[("vault.db")]
            Log[("security.log")]
            Set[("settings.json")]
        end

        Clipboard[("Буфер обмена ОС")]
    end

    HIBP["api.pwnedpasswords.com (HTTPS)"]

    UI <--> Bridge
    Bridge <--> Main
    Main --> WASM
    WASM <--> DB
    Main --> Log
    Main --> Set
    Main <--> Clipboard
    Main -->|"HTTPS: 5 символов SHA-1"| HIBP
```

## 11. Соответствие диаграмм требованиям ТЗ

| Диаграмма | Покрываемые требования |
|---|---|
| Use Case | FR-01–FR-24 |
| Классы | FR-01–FR-20, NFR-03–NFR-06, NFR-11 |
| Компоненты | FR-02, FR-13, FR-15, NFR-04, NFR-14 |
| Состояния | FR-01–FR-04, FR-14–FR-16 |
| Последовательности | FR-02, FR-03, FR-07–FR-14, FR-16, FR-19 |
| Развёртывание | FR-23, NFR-10, NFR-12, NFR-14 |

# LocalVault — архитектура (JavaScript / Electron)

## Назначение

LocalVault 2.0 — локальный менеджер паролей: Electron-окно с интерфейсом на HTML/CSS/JavaScript, main-процесс на Node.js и локальное хранилище SQLite через sql.js (WASM). Мастер-пароль не хранится: из него через PBKDF2-HMAC-SHA256 (600 000 итераций) выводится 256-битный ключ AES-256-GCM. В базе лежат только зашифрованные названия, категории, логины и пароли; проверочный блок и параметры KDF — в таблице `meta`.

## Процессы и границы

```mermaid
flowchart LR
    subgraph Renderer["Renderer (Chromium, sandbox: true)"]
        UI["index.html + styles.css + app.js"]
        Policy["shared/password-policy.js"]
        WebCrypto["Web Crypto: генератор паролей"]
    end

    subgraph Preload["Preload (contextBridge)"]
        Bridge["window.vault.*"]
    end

    subgraph Main["Main process (Node.js)"]
        IPC["ipcMain handlers + проверка отправителя"]
        DB["VaultDatabase (sql.js)"]
        Crypto["crypto.js: PBKDF2 / AES-GCM"]
        HIBP["hibp.js: fetch"]
        Clip["clipboard.js"]
        Log["security-log.js"]
        Settings["settings.js"]
        Perm["file-permissions.js"]
    end

    Disk[("vault.db / security.log / settings.json")]
    HIBPServer["api.pwnedpasswords.com"]

    UI --> Policy
    UI --> WebCrypto
    UI -->|"ipcRenderer.invoke"| Bridge
    Bridge --> IPC
    IPC --> DB
    IPC --> HIBP
    IPC --> Clip
    IPC --> Settings
    DB --> Crypto
    DB --> Perm
    DB --> Disk
    Log --> Disk
    Settings --> Disk
    HIBP --> HIBPServer
```

- **Main-процесс** владеет ключом шифрования, базой, мастер-паролем при вводе, буфером обмена и сетевыми запросами. Он же следит за бездействием и блокирует хранилище.
- **Renderer** изолирован: `nodeIntegration: false`, `contextIsolation: true`, `sandbox: true`. Он не имеет доступа к `require`, файловой системе и ключу; получает расшифрованные записи только через IPC, пока хранилище разблокировано.
- **Preload** (`src/preload.js`) публикует минимальный API `window.vault` через `contextBridge`.
- **IPC-валидация:** каждый `ipcMain.handle` проверяет, что отправитель — локальная страница `src/renderer/index.html`; все ошибки возвращаются как `{ ok: false, error }`.
- **CSP** в `index.html`: `default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' data:; connect-src 'none'` — renderer не может подгружать внешние ресурсы и обращаться к сети.

## Модули

### Main

| Модуль | Ответственность |
|---|---|
| `src/main/main.js` | Создание `BrowserWindow`, меню, размеры окна входа/главного окна, IPC, автоблокировка (5 минут), задержка после неудачных попыток входа, блокировка при закрытии, единственный экземпляр приложения |
| `src/main/crypto.js` | `deriveKey` (async PBKDF2-HMAC-SHA256), `encrypt`/`decrypt` (AES-256-GCM, AAD), `generatePassword`, `constantTimeEquals`, `wipe` |
| `src/main/database.js` | `VaultDatabase`: загрузка/сохранение файла через sql.js, схема v2, `createVault`, `unlock`, `migrateRecordUuids`, `loadEntriesWithReport`, CRUD, `deleteEntries`, `changeMasterPassword`, `lock`, `close` |
| `src/main/hibp.js` | `sha1Hex`, `countLeaksInBody`, `countLeaks` (fetch с таймаутом 15 с, `Add-Padding: true`) |
| `src/main/clipboard.js` | Копирование в системный буфер и очистка через 30 с, если там всё ещё наше значение; очистка при блокировке/выходе |
| `src/main/settings.js` | `settings.json` рядом с базой: светлая/тёмная тема |
| `src/main/security-log.js` | Запись событий с ISO-8601 и локальным смещением, ротация 1 МБ × 3 |
| `src/main/file-permissions.js` | POSIX `700`/`600`; Windows ACL через `icacls` и SID текущего пользователя (best effort) |

### Preload и Renderer

| Модуль | Ответственность |
|---|---|
| `src/preload.js` | `contextBridge.exposeInMainWorld('vault', ...)`: обёртки над IPC, подписки `onLocked`, `onCloseRequested` |
| `src/shared/password-policy.js` | UMD-модуль: `MIN_LENGTH=12`, `MAX_LENGTH=128`, `validate`, запрет частых паролей, повторов, шаблонов и последовательностей |
| `src/renderer/index.html` | Разметка окна входа и главного окна, SVG-спрайт иконок Lucide, диалоги |
| `src/renderer/styles.css` | CSS-переменные тёмной и светлой тем, сетка главного окна, компоненты, `prefers-reduced-motion` |
| `src/renderer/app.js` | Состояние UI, вход/создание хранилища, список и фильтры, редактор с dirty-check, HIBP, генератор, буфер, диалоги, тема, горячие клавиши, автоблокировка через `activity:touch` |

## IPC API

| Канал | Направление | Назначение |
|---|---|---|
| `vault:state` | invoke | `{ initialized, unlocked, authMode, dbPath, settings, walWarning }` |
| `vault:validate-password` | invoke | Проверка политики мастер-пароля |
| `vault:create` | invoke | Создать хранилище (политика проверяется и в main) |
| `vault:unlock` | invoke | Разблокировать; при неверном пароле возвращает `retryAfter` |
| `vault:lock` | invoke | Заблокировать, затереть ключ, очистить буфер |
| `vault:entries` | invoke | `{ entries, corrupted }` |
| `vault:insert` / `vault:update` / `vault:delete` | invoke | CRUD записей |
| `vault:delete-corrupted` | invoke | Удалить повреждённые строки по списку id |
| `vault:change-password` | invoke | Сменить мастер-пароль и перешифровать записи |
| `vault:hibp` | invoke | Проверить пароль по HIBP |
| `vault:copy` / `vault:clear-clipboard` | invoke | Буфер обмена |
| `settings:get` / `settings:set-theme` | invoke | Настройки |
| `activity:touch` | invoke | Отметка активности для автоблокировки |
| `vault:locked` | main → renderer | Хранилище заблокировано (вручную, по таймауту или при сбое renderer) |
| `app:close-requested` | main → renderer | Пользователь закрывает окно; renderer проверяет несохранённые изменения |
| `app:close-confirmed` | send | Разрешение закрыть окно |

## Схема данных

```sql
CREATE TABLE meta (
    key   TEXT PRIMARY KEY,
    value TEXT NOT NULL
);

CREATE TABLE entries (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    record_uuid  TEXT,
    title_enc    BLOB NOT NULL,
    login_enc    BLOB NOT NULL,
    password_enc BLOB NOT NULL,
    category     BLOB,
    created_at   TEXT NOT NULL,
    updated_at   TEXT NOT NULL
);

CREATE UNIQUE INDEX idx_entries_record_uuid ON entries(record_uuid);
```

`meta` содержит:

| Ключ | Значение |
|---|---|
| `salt` | Base64 16 байт соли PBKDF2 |
| `iterations` | Число итераций (600 000; допустимо 100 000–5 000 000) |
| `verifier` | Base64 AES-GCM шифра текста `LOCALVAULT-VERIFIER-V1` с AAD `localvault.verifier.v1` |
| `schema_version` | `2` |

Формат зашифрованного поля: `IV(12 байт) || ciphertext || GCM tag(16 байт)`.

AAD:

- verifier: `localvault.verifier.v1`
- поля v2: `localvault.entry.<title|login|password|category>.v2:<record_uuid>`
- legacy v1 (только для миграции и чтения старых строк): `localvault.entry.<field>.v1`

## Потоки данных

1. **Запуск.** `main.js` открывает `~/.localvault/vault.db` (или путь из `--db=` / `LOCALVAULT_DB`) через `VaultDatabase.open`: читает файл в sql.js, создаёт схему при необходимости, выставляет права на файл. Окно создаётся размером 460×540 в режиме входа или создания.
2. **Создание хранилища.** Renderer отправляет пароль в `vault:create`; main проверяет политику, генерирует соль, выводит ключ (async PBKDF2), шифрует verifier, пишет `meta`, сохраняет базу атомарной заменой файла (`vault.db.tmp-<pid>` → `vault.db`) и переключает окно на 1040×640.
3. **Вход.** `vault:unlock` проверяет задержку после неудач, выводит ключ, расшифровывает verifier и сравнивает за постоянное время. При успехе запускается миграция: строки с пустым `record_uuid` расшифровываются с AAD v1, получают новый UUID и перешифровываются с AAD v2; `schema_version` становится `2`. Таблица `meta` с недопустимыми итерациями отклоняется.
4. **Загрузка записей.** `loadEntriesWithReport` читает строки, расшифровывает каждую независимо; повреждённые попадают в `corrupted` с id и причиной, остальные возвращаются в UI. Список сортируется по названию без учёта регистра.
5. **CRUD.** Renderer при изменении полей поднимает флаг dirty; при смене записи/блокировке/закрытии показывает диалог «Сохранить / Не сохранять / Отмена». Каждая операция записи сохраняет всю базу sql.js на диск атомарной заменой файла.
6. **Смена мастер-пароля.** `changeMasterPassword` проверяет текущий пароль, генерирует новую соль и ключ, в одной транзакции расшифровывает и перешифровывает все строки, обновляет `meta`, сохраняет файл и заменяет ключ в памяти. Старый и новый ключи затираются в `finally`.
7. **HIBP.** Renderer вызывает `vault:hibp`; main считает SHA-1 пароля, отправляет первые 5 символов на `api.pwnedpasswords.com/range/<prefix>`, сопоставляет суффикс в ответе и возвращает количество утечек. Полный хеш и пароль наружу не уходят.
8. **Автоблокировка.** Renderer отправляет `activity:touch` не чаще раза в 5 секунд; main раз в 15 секунд проверяет, прошло ли 5 минут. При превышении: `database.lock()` затирает ключ, буфер очищается, окно сжимается до окна входа, renderer получает `vault:locked` и очищает DOM от записей.
9. **Закрытие.** Main перехватывает `close`, отправляет `app:close-requested`; renderer проверяет dirty (и при необходимости сохраняет) и отправляет `app:close-confirmed`. После закрытия окна `before-quit` очищает буфер и закрывает базу.

## Совместимость с Java-версией

- Схема, KDF, AES-GCM, AAD и кодировка Base64 совпадают с Java-версией 1.1.0.
- PBKDF2 в Node использует UTF-8-байты пароля — так же, как `PBKDF2WithHmacSHA256` в OpenJDK.
- Размер пароля в политике считается в UTF-16 code units (как `char[]` в Java).
- Проверено вручную: база, созданная Java-приложением, читается JS-версией; база, созданная JS-версией, читается Java-версией.
- Ограничение: sql.js не читает WAL. Если рядом с базой есть непустой `vault.db-wal`, main выставляет `walWarning`, а UI показывает предупреждение.

## Ограничения архитектуры

- Вся база экспортируется в память sql.js и перезаписывается целиком при каждом изменении — приемлемо для локального хранилища на сотни/тысячи записей, но не для больших объёмов.
- Ключ и расшифрованные записи находятся в памяти main-процесса и renderer, пока хранилище открыто; строки JS не затираются.
- AAD с `record_uuid` не защищает от полного отката файла базы к старой копии.
- Нет импорта/экспорта, истории версий и синхронизации.
- Установщик не подписан; автообновление не настроено.

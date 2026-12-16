# LocalVault

Локальный менеджер паролей на **JavaScript, Electron 45 и SQLite (sql.js)**. Шифрование — AES-256-GCM, ключ выводится из мастер-пароля через PBKDF2-HMAC-SHA256 (600 000 итераций). Записи хранятся локально в `~/.localvault/vault.db` и не отправляются в облако. Исключение — проверка HIBP: наружу передаются только первые 5 символов SHA-1.

Версия 2.0.0.

![Node.js 22+](https://img.shields.io/badge/Node.js-22%2B-339933)
![Electron 45](https://img.shields.io/badge/Electron-45-47848F)
![SQLite sql.js](https://img.shields.io/badge/SQLite-sql.js-003B57)
![AES-256-GCM](https://img.shields.io/badge/AES--256--GCM-encryption-green)
![License](https://img.shields.io/badge/License-MIT-green)

---

## Навигация

- [Скачать установщик](#скачать)
- [Документация](#документация)
- [Возможности](#возможности)
- [Быстрый старт](#быстрый-старт)
- [Данные и совместимость](#данные-и-совместимость)
- [Безопасность](#безопасность)
- [Структура](#структура)
- [Технологии](#технологии)
- [Ограничения](#ограничения)
- [Лицензия](#лицензия)

## Скачать

Готовый установщик для Windows 10/11 x64:

**[LocalVault-2.0.0-setup.exe](https://github.com/Shurixxs/LocalVault/releases/download/v2.0.0/LocalVault-2.0.0-setup.exe)**

- [Все релизы](https://github.com/Shurixxs/LocalVault/releases)
- SHA-256 установщика — в файле `SHA256SUMS.txt` в релизе `v2.0.0`.

Установщик не подписан сертификатом code signing, поэтому Windows SmartScreen может показать предупреждение.

## Документация

Подробные материалы вынесены в отдельные файлы:

| Документ | Содержание |
|---|---|
| [Техническое задание](docs/01_ТЗ.md) | Функциональные и нефункциональные требования, данные, интерфейс, IPC, приёмка |
| [UML-диаграммы](docs/02_UML.md) | Варианты использования, классы, компоненты, состояния, последовательности, развёртывание |
| [Блок-схемы](docs/03_Блок-схема.md) | Структурная схема системы, DFD, алгоритмы работы |
| [Проектирование модулей](docs/04_Проектирование_модулей.md) | Состав модулей, контракты IPC, структуры данных, трассируемость требований |
| [Оглавление документации](docs/README.md) | Все документы и список диаграмм |
| [Готовые диаграммы](docs/diagrams/README.md) | Исходники Mermaid (`.mmd`) и изображения `.svg` / `.png` |

## Возможности

| Функция | Описание |
|---|---|
| Аутентификация | Мастер-пароль при запуске; при первом запуске создаётся хранилище. Минимум 12 символов; словарные пароли, повторы и последовательности запрещены. |
| CRUD | Создание, просмотр, редактирование и удаление записей: название, категория, логин, пароль. |
| Шифрование полей | Название, категория, логин и пароль шифруются AES-256-GCM перед записью в SQLite. |
| Категории | Выбор категории при редактировании и отдельный фильтр в списке слева. |
| Генератор паролей | 12–32 символа, буквы обоих регистров, цифры и спецсимволы; похожие символы исключены. |
| Поиск и фильтры | Живой поиск по названию, логину и категории; фильтр по категории. |
| Буфер обмена | Копирование пароля одной кнопкой; через 30 секунд буфер очищается, если значение не заменено; очистка при блокировке и выходе. |
| Показ пароля | Переключатель «показать/скрыть»; при смене записи пароль снова скрывается. |
| Автоблокировка | Через 5 минут бездействия хранилище блокируется; есть кнопка и `Ctrl+L`. |
| Смена мастер-пароля | Перешифрование всех записей новой солью и ключом в одной транзакции. |
| Устойчивость | Повреждённая запись не блокирует остальные; её можно удалить отдельной кнопкой в строке состояния. |
| Темы | Светлая и тёмная темы; выбор сохраняется в `settings.json`; анимации отключаются при `prefers-reduced-motion`. |
| Аудит | События входа пишутся в `security.log` рядом с `vault.db`, без паролей и ключей; журнал ротируется по 1 МБ × 3. |
| HIBP | Проверка пароля по Have I Been Pwned через k-anonymity: передаются только первые 5 символов SHA-1. |
| Горячие клавиши | `Ctrl+N` — новая запись, `Ctrl+S` — сохранить, `Ctrl+F` — поиск, `Ctrl+L` — блокировка, `Esc` в поиске — сбросить фильтр. |
| Интерфейс | Окно входа 460×540 и главное окно 1040×640, плавное появление, SVG-иконки Lucide. |

## Быстрый старт

Нужны Node.js 22+ и npm. При первой установке требуется интернет: `npm install` и загрузка бинарника Electron (~100 МБ при первом `npm start`).

```bash
npm install
npm start
```

Проверка синтаксиса и сборка установщика:

```bash
npm run check
npm run dist
npm run pack
```

`npm run dist` создаёт `dist/LocalVault-2.0.0-setup.exe` (NSIS, выбор каталога установки, ярлыки). `npm run pack` собирает распакованную версию в `dist/win-unpacked`.

## Данные и совместимость

| Что | Где |
|---|---|
| Хранилище | `~/.localvault/vault.db` |
| Журнал входа | `~/.localvault/security.log` (+ `.1`…`.3`) |
| Настройки | `~/.localvault/settings.json` |

Путь к базе можно переопределить: `npm start -- --db=C:\path\to\vault.db` или переменной окружения `LOCALVAULT_DB`. Настройки и журнал создаются в том же каталоге, что и база.

Хранилище использует схему v2 (`meta`, `entries`), PBKDF2-HMAC-SHA256, AES-256-GCM и AAD `localvault.entry.<field>.v2:<record_uuid>`. Записи без `record_uuid` и с AAD v1 автоматически мигрируют при первом входе.

> Если рядом с `vault.db` остался непустой `vault.db-wal`, приложение покажет предупреждение: sql.js не читает WAL-журнал. Закройте приложение, использующее базу, и повторите запуск.

## Безопасность

- **Криптография:** AES-256-GCM (тег 128 бит, случайный 12-байтный IV на поле), PBKDF2-HMAC-SHA256 (600 000 итераций, соль 16 байт). В `meta` хранятся соль, итерации и verifier; мастер-пароль не сохраняется.
- **AAD:** `localvault.entry.<field>.v2:<record_uuid>` для каждого поля; verifier — `localvault.verifier.v1`. Число итераций из базы ограничено диапазоном 100 000–5 000 000.
- **Изоляция:** ключ и расшифрованные записи находятся в main-процессе; renderer работает с `contextIsolation: true`, `nodeIntegration: false`, `sandbox: true`, строгим CSP и доступом только к API `window.vault`. Каждый IPC-обработчик проверяет отправителя.
- **Блокировка:** автоблокировка через 5 минут бездействия (таймер в main-процессе), нарастающая задержка после неудачных попыток входа (1–30 с), очистка ключа и буфера обмена.
- **HIBP:** запрос из main-процесса с таймаутом 15 с; передаются только первые 5 символов SHA-1.
- **Файлы и аудит:** POSIX `700`/`600` и Windows ACL через `icacls` (best effort); `security.log` в ISO-8601 с локальным смещением и ротацией 1 МБ × 3.

## Структура

| Файл | Назначение |
|---|---|
| `src/main/main.js` | Окно Electron, IPC, автоблокировка, размеры окон, выход |
| `src/main/crypto.js` | PBKDF2-HMAC-SHA256, AES-256-GCM, генератор паролей |
| `src/main/database.js` | SQLite через sql.js, схема v2, CRUD, миграция, смена пароля |
| `src/main/hibp.js` | HTTP-клиент Have I Been Pwned (k-anonymity) |
| `src/main/clipboard.js` | Копирование и автоочистка буфера обмена |
| `src/main/settings.js` | `settings.json`: тема |
| `src/main/security-log.js` | Аудит и ротация `security.log` |
| `src/main/file-permissions.js` | POSIX-права и Windows ACL |
| `src/preload.js` | `contextBridge` API для renderer |
| `src/shared/password-policy.js` | Политика мастер-пароля |
| `src/renderer/index.html` | Разметка окна входа и главного окна, SVG-иконки |
| `src/renderer/styles.css` | Тёмная и светлая темы, вёрстка, диалоги |
| `src/renderer/app.js` | Состояние UI, список, редактор, HIBP, диалоги, горячие клавиши |
| `src/renderer/assets/app_icon.png` | Иконка окна и установщика |
| `src/renderer/fonts/Hack-Regular.ttf` | Шрифт интерфейса |

## Технологии

| Компонент | Назначение |
|---|---|
| Node.js 22+ | Среда выполнения main-процесса |
| Electron 45 | Окно приложения, Chromium, IPC, буфер обмена |
| HTML/CSS/JavaScript | Renderer без фреймворков и сборщика |
| sql.js 1.17 (SQLite WASM) | Локальная база без нативных модулей |
| node:crypto | PBKDF2, AES-256-GCM, SHA-1/SHA-256, случайные числа |
| Web Crypto (renderer) | Генератор паролей |
| Fetch API | Запросы к HIBP из main-процесса |
| electron-builder 26 | Сборка NSIS-установщика для Windows |
| GitHub Actions + Dependabot | Проверка синтаксиса на Windows и Ubuntu, обновление зависимостей |

## Ограничения

- Мастер-пароль и записи существуют в памяти в открытом виде, пока хранилище разблокировано; строки JavaScript нельзя затереть.
- AAD с `record_uuid` защищает от перестановки полей между записями, но не от полного отката базы к старой версии.
- Автоблокировка не мешает офлайн-перебору копии `vault.db`; PBKDF2 600k лишь замедляет его.
- sql.js не читает WAL: непустой `vault.db-wal` требует предварительного checkpoint базы штатным SQLite.
- История буфера обмена Windows и сторонних менеджеров не очищается.
- Метаданные SQLite (число записей, время) не зашифрованы.
- Установщик не подписан; автообновление не настроено.
- Проект не проходил независимый security-аудит и не предназначен для хранения реальных секретов «боевого» уровня.

## Лицензия

Проект распространяется по лицензии [MIT](LICENSE).

Сторонние ресурсы:

- Шрифт Hack — MIT / Bitstream Vera License, см. `src/renderer/fonts/Hack-LICENSE.md`.
- Иконки — адаптированные пути [Lucide](https://lucide.dev), ISC License:

```text
Copyright (c) for portions of Lucide are held by Cole Bemis 2013-2022 as part of
Feather (MIT). All other copyright (c) for Lucide are held by Lucide Contributors 2022-2024.

Permission to use, copy, modify, and/or distribute this software for any purpose with
or without fee is hereby granted, provided that the above copyright notice and this
permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH REGARD
TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS.
IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY SPECIAL, DIRECT, INDIRECT, OR
CONSEQUENTIAL DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR
PROFITS, WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION,
ARISING OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
```

- Electron (MIT), sql.js (MIT), SQLite (public domain) — лицензии в `node_modules/<пакет>/LICENSE`.

## Автор

GitHub: [Shurixxs](https://github.com/Shurixxs)

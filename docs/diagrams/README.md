# Диаграммы LocalVault

Для каждой диаграммы в папке лежат три файла:

- `<имя>.mmd` — исходник Mermaid;
- `<имя>.svg` — векторное изображение (белый фон);
- `<имя>.png` — растровое изображение 2× (белый фон) для вставки в Word/PowerPoint.

## UML (из `02_UML.md`)

| Диаграмма | Файлы |
|---|---|
| Варианты использования | [mmd](uml_01_use_case.mmd) · [svg](uml_01_use_case.svg) · [png](uml_01_use_case.png) |
| Классы и модули | [mmd](uml_02_classes.mmd) · [svg](uml_02_classes.svg) · [png](uml_02_classes.png) |
| Компоненты | [mmd](uml_03_components.mmd) · [svg](uml_03_components.svg) · [png](uml_03_components.png) |
| Состояния хранилища | [mmd](uml_04_states.mmd) · [svg](uml_04_states.svg) · [png](uml_04_states.png) |
| Последовательность: создание хранилища | [mmd](uml_05_sequence_create.mmd) · [svg](uml_05_sequence_create.svg) · [png](uml_05_sequence_create.png) |
| Последовательность: вход и миграция | [mmd](uml_06_sequence_unlock.mmd) · [svg](uml_06_sequence_unlock.svg) · [png](uml_06_sequence_unlock.png) |
| Последовательность: сохранение записи | [mmd](uml_07_sequence_save.mmd) · [svg](uml_07_sequence_save.svg) · [png](uml_07_sequence_save.png) |
| Последовательность: смена мастер-пароля | [mmd](uml_08_sequence_change_password.mmd) · [svg](uml_08_sequence_change_password.svg) · [png](uml_08_sequence_change_password.png) |
| Последовательность: HIBP и автоблокировка | [mmd](uml_09_sequence_hibp_lock.mmd) · [svg](uml_09_sequence_hibp_lock.svg) · [png](uml_09_sequence_hibp_lock.png) |
| Развёртывание | [mmd](uml_10_deployment.mmd) · [svg](uml_10_deployment.svg) · [png](uml_10_deployment.png) |

## Блок-схемы (из `03_Блок-схема.md`)

| Диаграмма | Файлы |
|---|---|
| Структурная блок-схема системы | [mmd](flow_01_structure.mmd) · [svg](flow_01_structure.svg) · [png](flow_01_structure.png) |
| DFD, уровень 0 | [mmd](flow_02_dfd0.mmd) · [svg](flow_02_dfd0.svg) · [png](flow_02_dfd0.png) |
| DFD, уровень 1 | [mmd](flow_03_dfd1.mmd) · [svg](flow_03_dfd1.svg) · [png](flow_03_dfd1.png) |
| Общий алгоритм работы | [mmd](flow_04_general.mmd) · [svg](flow_04_general.svg) · [png](flow_04_general.png) |
| Создание хранилища | [mmd](flow_05_create_vault.mmd) · [svg](flow_05_create_vault.svg) · [png](flow_05_create_vault.png) |
| Вход и разблокировка | [mmd](flow_06_unlock.mmd) · [svg](flow_06_unlock.svg) · [png](flow_06_unlock.png) |
| Сохранение записи | [mmd](flow_07_save_entry.mmd) · [svg](flow_07_save_entry.svg) · [png](flow_07_save_entry.png) |
| Смена мастер-пароля | [mmd](flow_08_change_password.mmd) · [svg](flow_08_change_password.svg) · [png](flow_08_change_password.png) |
| Автоблокировка | [mmd](flow_09_autolock.mmd) · [svg](flow_09_autolock.svg) · [png](flow_09_autolock.png) |
| Проверка HIBP | [mmd](flow_10_hibp.mmd) · [svg](flow_10_hibp.svg) · [png](flow_10_hibp.png) |
| Закрытие приложения | [mmd](flow_11_close.mmd) · [svg](flow_11_close.svg) · [png](flow_11_close.png) |

## Проектирование модулей (из `04_Проектирование_модулей.md`)

| Диаграмма | Файлы |
|---|---|
| Схема связей модулей | [mmd](modules_01_structure.mmd) · [svg](modules_01_structure.svg) · [png](modules_01_structure.png) |

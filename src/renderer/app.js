'use strict';

(() => {
    const DEFAULT_CATEGORY = 'Без категории';
    const ALL_CATEGORIES = 'Все категории';
    const BASE_CATEGORIES = [
        DEFAULT_CATEGORY, 'Работа', 'Личное', 'Финансы', 'Почта', 'Соцсети', 'Другое'
    ];
    const DEFAULT_PASSWORD_LENGTH = 20;
    const TOUCH_INTERVAL_MS = 5000;

    const LOWER = 'abcdefghijkmnopqrstuvwxyz';
    const UPPER = 'ABCDEFGHJKLMNPQRSTUVWXYZ';
    const DIGITS = '23456789';
    const SYMBOLS = '!@#$%^&*()-_=+[]{};:,.?/';
    const ALL_CHARS = LOWER + UPPER + DIGITS + SYMBOLS;

    const api = window.vault;

    const $ = (id) => document.getElementById(id);

    const authView = $('auth-view');
    const authTitle = $('auth-title');
    const authSubtitle = $('auth-subtitle');
    const authForm = $('auth-form');
    const authPassword = $('auth-password');
    const authConfirm = $('auth-confirm');
    const authConfirmGroup = $('auth-confirm-group');
    const authError = $('auth-error');
    const authSubmit = $('auth-submit');
    const authSpinner = $('auth-spinner');

    const mainView = $('main-view');
    const countLabel = $('count-label');
    const changePasswordBtn = $('change-password-btn');
    const lockBtn = $('lock-btn');
    const themeBtn = $('theme-btn');
    const searchInput = $('search-input');
    const addBtn = $('add-btn');
    const categoryFilter = $('category-filter');
    const entryList = $('entry-list');
    const emptyList = $('empty-list');

    const editorHeader = $('editor-header');
    const entryForm = $('entry-form');
    const titleInput = $('title-input');
    const categoryInput = $('category-input');
    const categoryOptions = $('category-options');
    const loginInput = $('login-input');
    const passwordInput = $('password-input');
    const passwordPlain = $('password-plain');
    const eyeBtn = $('eye-btn');
    const lengthSelect = $('length-select');
    const generateBtn = $('generate-btn');
    const copyBtn = $('copy-btn');
    const hibpBtn = $('hibp-btn');
    const hibpLabel = $('hibp-label');
    const saveBtn = $('save-btn');
    const deleteBtn = $('delete-btn');

    const corruptedBtn = $('corrupted-btn');
    const dbPathLabel = $('db-path');
    const statusLabel = $('status-label');

    const confirmDialogElement = $('confirm-dialog');
    const confirmTitle = $('confirm-title');
    const confirmMessage = $('confirm-message');
    const confirmOk = $('confirm-ok');

    const unsavedDialog = $('unsaved-dialog');

    const changePasswordDialog = $('change-password-dialog');
    const changePasswordForm = $('change-password-form');
    const currentPasswordInput = $('current-password-input');
    const newPasswordInput = $('new-password-input');
    const confirmPasswordInput = $('confirm-password-input');
    const changeError = $('change-error');
    const changeProgress = $('change-progress');
    const changeApply = $('change-apply');
    const changeCancel = $('change-cancel');

    const state = {
        initialized: false,
        unlocked: false,
        authMode: 'unlock',
        entries: [],
        shown: [],
        corrupted: [],
        selectedId: null,
        editingId: null,
        dirty: false,
        suppressEvents: false,
        passwordVisible: false,
        lightTheme: false,
        hibpRequestId: 0,
        busy: false,
        authBusy: false,
        lockoutTimer: null,
        dbPath: '',
        walWarning: null,
        lastTouchSent: 0
    };

    let activeUnsaved = null;
    let changeBusy = false;

    // --- Вспомогательные функции -------------------------------------------

    async function call(promise) {
        const result = await promise;
        if (!result || result.ok !== true) {
            throw new Error(result && result.error ? result.error : 'Неизвестная ошибка');
        }
        return result;
    }

    function normalizeCategory(value) {
        const text = value === null || value === undefined ? '' : String(value).trim();
        return text.length === 0 ? DEFAULT_CATEGORY : text;
    }

    function info(message) {
        statusLabel.classList.remove('status-error');
        statusLabel.textContent = message;
    }

    function errorMessage(message) {
        statusLabel.classList.add('status-error');
        statusLabel.textContent = message;
    }

    function randomInt(max) {
        const limit = Math.floor(0x100000000 / max) * max;
        const buffer = new Uint32Array(1);
        for (;;) {
            crypto.getRandomValues(buffer);
            if (buffer[0] < limit) {
                return buffer[0] % max;
            }
        }
    }

    function pick(alphabet) {
        return alphabet[randomInt(alphabet.length)];
    }

    // Генератор паролей: символы всех классов и перемешивание Фишера — Йетса.
    function generatePassword(length) {
        const chars = new Array(length);
        chars[0] = pick(LOWER);
        chars[1] = pick(UPPER);
        chars[2] = pick(DIGITS);
        chars[3] = pick(SYMBOLS);
        for (let i = 4; i < length; i++) {
            chars[i] = pick(ALL_CHARS);
        }
        for (let i = length - 1; i > 0; i--) {
            const j = randomInt(i + 1);
            const tmp = chars[i];
            chars[i] = chars[j];
            chars[j] = tmp;
        }
        return chars.join('');
    }

    // --- Тема ---------------------------------------------------------------

    function applyTheme() {
        document.documentElement.dataset.theme = state.lightTheme ? 'light' : 'dark';
        const use = themeBtn.querySelector('use');
        use.setAttribute('href', state.lightTheme ? '#i-moon' : '#i-sun');
        const title = state.lightTheme
            ? 'Переключить на тёмную тему'
            : 'Переключить на светлую тему';
        themeBtn.title = title;
        themeBtn.setAttribute('aria-label', 'Переключить тему');
    }

    async function toggleTheme() {
        state.lightTheme = !state.lightTheme;
        applyTheme();
        try {
            await api.setTheme(state.lightTheme);
        } catch (error) {
            errorMessage('Не удалось сохранить настройку темы.');
        }
        info(state.lightTheme ? 'Включена светлая тема.' : 'Включена тёмная тема.');
    }

    // --- Окно входа ---------------------------------------------------------

    function setAuthBusy(busy) {
        state.authBusy = busy;
        authPassword.disabled = busy;
        authConfirm.disabled = busy;
        authSubmit.disabled = busy;
        authSpinner.hidden = !busy;
    }

    function stopLockoutCountdown() {
        if (state.lockoutTimer) {
            clearInterval(state.lockoutTimer);
            state.lockoutTimer = null;
        }
    }

    function startLockoutCountdown(seconds) {
        stopLockoutCountdown();
        let remaining = seconds;
        const render = () => {
            authError.textContent = 'Неверный мастер-пароль. Следующая попытка через '
                + remaining + ' с.';
        };
        setAuthBusy(false);
        authPassword.disabled = true;
        authConfirm.disabled = true;
        authSubmit.disabled = true;
        render();
        state.lockoutTimer = setInterval(() => {
            remaining--;
            if (remaining <= 0) {
                stopLockoutCountdown();
                setAuthBusy(false);
                authError.textContent = '';
                authPassword.focus();
                return;
            }
            render();
        }, 1000);
    }

    function showAuth(mode, message) {
        stopLockoutCountdown();
        state.authMode = mode;
        state.authBusy = false;
        authTitle.textContent = mode === 'create' ? 'Создание хранилища' : 'Вход в хранилище';
        authSubtitle.textContent = mode === 'create'
            ? 'Придумайте мастер-пароль не короче ' + PasswordPolicy.MIN_LENGTH
              + ' символов. Словарные пароли и простые последовательности запрещены. '
              + 'Восстановить пароль невозможно: на диске хранится только ключ, выведенный из него.'
            : 'Введите мастер-пароль, чтобы расшифровать записи в локальном хранилище.';
        authSubmit.textContent = mode === 'create' ? 'Создать хранилище' : 'Открыть';
        authConfirmGroup.hidden = mode !== 'create';
        authPassword.value = '';
        authConfirm.value = '';
        authError.textContent = message || '';
        setAuthBusy(false);
        mainView.hidden = true;
        mainView.classList.remove('fade-in');
        authView.hidden = false;
        authPassword.focus();
    }

    async function handleAuthSubmit(event) {
        event.preventDefault();
        if (state.authBusy || state.lockoutTimer) {
            return;
        }
        const password = authPassword.value;
        if (!password) {
            authError.textContent = 'Введите мастер-пароль.';
            authPassword.focus();
            return;
        }

        if (state.authMode === 'create') {
            const policyError = PasswordPolicy.validate(password);
            if (policyError) {
                authError.textContent = policyError;
                authPassword.focus();
                return;
            }
            if (password !== authConfirm.value) {
                authError.textContent = 'Пароли не совпадают.';
                authConfirm.value = '';
                authConfirm.focus();
                return;
            }
        }

        authError.textContent = '';
        setAuthBusy(true);
        try {
            if (state.authMode === 'create') {
                const result = await api.create(password);
                if (!result.ok) {
                    authError.textContent = result.error || 'Не удалось создать хранилище.';
                    setAuthBusy(false);
                    return;
                }
                state.initialized = true;
                authPassword.value = '';
                authConfirm.value = '';
                await enterMain();
            } else {
                const result = await api.unlock(password);
                if (!result.ok) {
                    authPassword.value = '';
                    if (result.retryAfter) {
                        startLockoutCountdown(result.retryAfter);
                    } else {
                        setAuthBusy(false);
                        authError.textContent = result.error || 'Неверный мастер-пароль.';
                        authPassword.focus();
                    }
                    return;
                }
                authPassword.value = '';
                await enterMain();
            }
        } catch (error) {
            setAuthBusy(false);
            authError.textContent = error.message || String(error);
        }
    }

    async function enterMain() {
        state.unlocked = true;
        state.dirty = false;
        authView.hidden = true;
        mainView.hidden = false;
        mainView.classList.remove('fade-in');
        if (!window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
            void mainView.offsetWidth;
            mainView.classList.add('fade-in');
        }
        await loadEntries(null);
        touch();
        if (state.walWarning) {
            errorMessage(state.walWarning);
        } else if (state.corrupted.length === 0) {
            info('Готово');
        }
    }

    function handleLocked() {
        if (!authView.hidden) {
            return;
        }
        state.unlocked = false;
        state.busy = false;
        state.dirty = false;
        state.entries = [];
        state.shown = [];
        state.corrupted = [];
        state.selectedId = null;
        state.editingId = null;
        state.hibpRequestId++;
        clearEditorFields();
        clearHibp();
        entryList.replaceChildren();
        categoryFilter.replaceChildren();
        categoryOptions.replaceChildren();
        countLabel.textContent = '0';
        mainView.classList.remove('fade-in');
        mainView.hidden = true;
        showAuth('unlock');
    }

    // --- Список и фильтры ---------------------------------------------------

    function addCategoryIfAbsent(categories, category) {
        const normalized = normalizeCategory(category);
        if (!categories.includes(normalized)) {
            categories.push(normalized);
        }
    }

    function refreshCategories() {
        const filterValue = categoryFilter.value;
        const filterItems = [ALL_CATEGORIES];
        for (const category of BASE_CATEGORIES) {
            addCategoryIfAbsent(filterItems, category);
        }
        for (const entry of state.entries) {
            addCategoryIfAbsent(filterItems, entry.category);
        }
        categoryFilter.replaceChildren(...filterItems.map(
            (category) => new Option(category, category)));
        categoryFilter.value = filterItems.includes(filterValue)
            ? filterValue
            : ALL_CATEGORIES;

        const editorItems = filterItems.filter((category) => category !== ALL_CATEGORIES);
        categoryOptions.replaceChildren(...editorItems.map((category) => {
            const option = document.createElement('option');
            option.value = category;
            return option;
        }));
    }

    function applyFilter() {
        const query = (searchInput.value || '').trim().toLowerCase();
        const selectedCategory = categoryFilter.value;
        const allCategories = !selectedCategory || selectedCategory === ALL_CATEGORIES;

        state.shown = state.entries.filter((entry) => {
            const category = normalizeCategory(entry.category);
            const categoryMatches = allCategories || category === selectedCategory;
            const textMatches = query.length === 0
                || String(entry.title).toLowerCase().includes(query)
                || String(entry.login).toLowerCase().includes(query)
                || category.toLowerCase().includes(query);
            return categoryMatches && textMatches;
        });
        renderList();
        updateCount();
    }

    function renderList() {
        const fragment = document.createDocumentFragment();
        for (const entry of state.shown) {
            const item = document.createElement('li');
            item.className = 'entry-item';
            item.dataset.id = String(entry.id);
            item.setAttribute('role', 'option');
            item.setAttribute('aria-selected', entry.id === state.selectedId ? 'true' : 'false');

            const title = document.createElement('span');
            title.className = 'entry-title';
            title.textContent = entry.title && entry.title.trim() ? entry.title : 'Без названия';

            const login = document.createElement('span');
            login.className = 'entry-login';
            const hasLogin = entry.login !== null && entry.login !== undefined
                && String(entry.login).trim().length > 0;
            login.textContent = hasLogin ? entry.login : '';
            login.hidden = !hasLogin;

            const category = normalizeCategory(entry.category);
            const categoryLabel = document.createElement('span');
            categoryLabel.className = 'entry-category';
            const showCategory = category !== DEFAULT_CATEGORY;
            categoryLabel.textContent = category;
            categoryLabel.hidden = !showCategory;

            item.append(title, login, categoryLabel);
            item.setAttribute('aria-label', title.textContent
                + (hasLogin ? ', ' + entry.login : '')
                + (showCategory ? ', ' + category : ''));
            item.addEventListener('click', () => {
                entryList.focus();
                requestSelect(entry.id);
            });
            fragment.appendChild(item);
        }
        entryList.replaceChildren(fragment);
        emptyList.hidden = state.shown.length > 0;
        emptyList.textContent = state.entries.length === 0
            ? 'Записей пока нет'
            : 'Ничего не найдено';

        const selected = entryList.querySelector('[aria-selected="true"]');
        if (selected && selected.scrollIntoView) {
            selected.scrollIntoView({ block: 'nearest' });
        }
    }

    function updateCount() {
        const visible = state.shown.length;
        const total = state.entries.length;
        countLabel.textContent = visible === total
            ? String(total)
            : visible + '/' + total;
        countLabel.title = 'Количество записей';
    }

    function updateSelectionUi() {
        for (const item of entryList.children) {
            const selected = Number(item.dataset.id) === state.selectedId;
            item.setAttribute('aria-selected', selected ? 'true' : 'false');
        }
    }

    // --- Редактор -----------------------------------------------------------

    function setBusy(busy) {
        state.busy = busy;
        saveBtn.disabled = busy;
        deleteBtn.disabled = busy || state.selectedId === null;
    }

    function markDirty() {
        if (!state.suppressEvents) {
            state.dirty = true;
        }
    }

    function updatePasswordView() {
        passwordInput.hidden = state.passwordVisible;
        passwordPlain.hidden = !state.passwordVisible;
        const use = eyeBtn.querySelector('use');
        use.setAttribute('href', state.passwordVisible ? '#i-eye-off' : '#i-eye');
        const title = state.passwordVisible ? 'Скрыть пароль' : 'Показать пароль';
        eyeBtn.title = title;
        eyeBtn.setAttribute('aria-label', 'Показать или скрыть пароль');
    }

    function hidePassword() {
        state.passwordVisible = false;
        updatePasswordView();
    }

    function togglePassword() {
        state.passwordVisible = !state.passwordVisible;
        updatePasswordView();
        const target = state.passwordVisible ? passwordPlain : passwordInput;
        target.focus();
        try {
            target.setSelectionRange(target.value.length, target.value.length);
        } catch (error) {
            // Поле может быть ещё не отрисовано.
        }
    }

    function clearEditorFields() {
        state.suppressEvents = true;
        try {
            titleInput.value = '';
            loginInput.value = '';
            passwordInput.value = '';
            passwordPlain.value = '';
            categoryInput.value = DEFAULT_CATEGORY;
            hidePassword();
        } finally {
            state.suppressEvents = false;
        }
    }

    function resetEditor() {
        clearEditorFields();
        state.editingId = null;
        state.selectedId = null;
        state.dirty = false;
        clearHibp();
        editorHeader.textContent = 'НОВАЯ ЗАПИСЬ';
        setBusy(false);
        renderList();
        titleInput.focus();
    }

    function showEntry(entry) {
        state.suppressEvents = true;
        try {
            state.editingId = entry.id;
            titleInput.value = entry.title || '';
            loginInput.value = entry.login || '';
            passwordInput.value = entry.password || '';
            passwordPlain.value = entry.password || '';
            categoryInput.value = normalizeCategory(entry.category);
            hidePassword();
        } finally {
            state.suppressEvents = false;
        }
        state.dirty = false;
        clearHibp();
        editorHeader.textContent = 'РЕДАКТИРОВАНИЕ';
        setBusy(false);
    }

    function setSelectedEntry(id) {
        const entry = state.entries.find((candidate) => candidate.id === id);
        if (!entry) {
            resetEditor();
            return;
        }
        state.selectedId = id;
        renderList();
        showEntry(entry);
    }

    async function requestSelect(id) {
        if (id === state.selectedId) {
            return;
        }
        if (state.dirty) {
            const choice = await askUnsaved();
            if (choice === 'cancel') {
                updateSelectionUi();
                return;
            }
            if (choice === 'save') {
                const savedId = await saveEntry({ selectAfter: state.selectedId });
                if (!savedId) {
                    updateSelectionUi();
                    return;
                }
            } else {
                state.dirty = false;
            }
        }
        const entry = state.entries.find((candidate) => candidate.id === id);
        if (entry) {
            setSelectedEntry(id);
        } else {
            updateSelectionUi();
        }
    }

    function currentCategory() {
        return normalizeCategory(categoryInput.value);
    }

    async function saveEntry(options = {}) {
        if (state.busy) {
            return null;
        }
        const title = titleInput.value.trim();
        const login = loginInput.value.trim();
        const password = passwordInput.value;
        const category = currentCategory();

        if (!title) {
            errorMessage('Укажите название записи.');
            titleInput.focus();
            return null;
        }
        if (!password) {
            errorMessage('Пароль не может быть пустым.');
            (state.passwordVisible ? passwordPlain : passwordInput).focus();
            return null;
        }

        const id = state.editingId;
        setBusy(true);
        try {
            let savedId;
            if (id) {
                const result = await call(api.updateEntry(id, { title, login, password, category }));
                if (!result.updated) {
                    errorMessage('Запись не найдена — возможно, она уже удалена.');
                    await loadEntries(null);
                    return null;
                }
                savedId = id;
            } else {
                const result = await call(api.insertEntry({ title, login, password, category }));
                savedId = result.id;
            }
            state.dirty = false;
            info(id ? 'Запись обновлена.' : 'Запись добавлена.');
            const selectAfter = options.selectAfter
                && state.entries.some((entry) => entry.id === options.selectAfter)
                ? options.selectAfter
                : savedId;
            await loadEntries(selectAfter);
            return savedId;
        } catch (error) {
            errorMessage('Не удалось сохранить запись: ' + error.message);
            return null;
        } finally {
            setBusy(false);
        }
    }

    async function deleteEntry() {
        const selected = state.entries.find((entry) => entry.id === state.selectedId);
        if (!selected) {
            errorMessage('Сначала выберите запись в списке.');
            return;
        }
        const confirmed = await confirmDialog({
            title: 'Удаление записи',
            message: 'Удалить запись «' + selected.title + '»? Действие необратимо.',
            confirmLabel: 'Удалить'
        });
        if (!confirmed) {
            return;
        }
        setBusy(true);
        try {
            const result = await call(api.deleteEntry(selected.id));
            state.dirty = false;
            state.selectedId = null;
            if (result.deleted) {
                info('Запись удалена.');
            } else {
                errorMessage('Запись не найдена — возможно, она уже удалена.');
            }
            await loadEntries(null);
        } catch (error) {
            errorMessage('Не удалось удалить запись: ' + error.message);
        } finally {
            setBusy(false);
        }
    }

    async function deleteCorrupted() {
        if (state.corrupted.length === 0) {
            return;
        }
        const confirmed = await confirmDialog({
            title: 'Повреждённые записи',
            message: 'Удалить повреждённые записи (' + state.corrupted.length
                + ')? Их содержимое восстановить нельзя.',
            confirmLabel: 'Удалить'
        });
        if (!confirmed) {
            return;
        }
        try {
            const ids = state.corrupted.map((entry) => entry.id);
            await call(api.deleteCorrupted(ids));
            info('Повреждённые записи удалены.');
            await loadEntries(null);
        } catch (error) {
            errorMessage('Не удалось удалить повреждённые записи: ' + error.message);
        }
    }

    function handleCorrupted() {
        const count = state.corrupted.length;
        corruptedBtn.hidden = count === 0;
        corruptedBtn.textContent = 'Повреждённые: ' + count;
        if (count > 0) {
            errorMessage('Не удалось расшифровать записей: ' + count
                + '. Их можно удалить кнопкой в строке состояния.');
        }
    }

    async function loadEntries(selectId) {
        try {
            const result = await call(api.loadEntries());
            state.entries = Array.isArray(result.entries) ? result.entries : [];
            state.corrupted = Array.isArray(result.corrupted) ? result.corrupted : [];
            refreshCategories();
            applyFilter();
            handleCorrupted();

            if (selectId && state.entries.some((entry) => entry.id === selectId)) {
                if (!state.shown.some((entry) => entry.id === selectId)) {
                    if (categoryFilter.value !== ALL_CATEGORIES) {
                        categoryFilter.value = ALL_CATEGORIES;
                    }
                    searchInput.value = '';
                    applyFilter();
                }
                setSelectedEntry(selectId);
            } else if (state.shown.length > 0) {
                setSelectedEntry(state.shown[0].id);
            } else {
                resetEditor();
            }
            updateCount();
            return true;
        } catch (error) {
            errorMessage('Не удалось загрузить записи: ' + error.message);
            return false;
        }
    }

    async function startNewEntry() {
        if (state.dirty) {
            const choice = await askUnsaved();
            if (choice === 'cancel') {
                return;
            }
            if (choice === 'save') {
                const savedId = await saveEntry({ selectAfter: state.editingId });
                if (!savedId) {
                    return;
                }
            } else {
                state.dirty = false;
            }
        }
        resetEditor();
    }

    // --- HIBP ---------------------------------------------------------------

    function clearHibp() {
        state.hibpRequestId++;
        hibpBtn.disabled = false;
        hibpLabel.textContent = '';
        hibpLabel.classList.remove('hibp-warning', 'hibp-safe', 'muted-small');
    }

    function setHibp(message, styleClass) {
        hibpLabel.textContent = message;
        hibpLabel.classList.remove('hibp-warning', 'hibp-safe', 'muted-small');
        hibpLabel.classList.add(styleClass);
    }

    async function checkPasswordLeak() {
        const password = passwordInput.value;
        if (!password) {
            setHibp('Сначала введите или сгенерируйте пароль.', 'hibp-warning');
            return;
        }
        if (hibpBtn.disabled) {
            return;
        }
        const requestId = ++state.hibpRequestId;
        hibpBtn.disabled = true;
        setHibp('Проверка в Have I Been Pwned...', 'muted-small');
        try {
            const result = await api.checkHibp(password);
            if (requestId !== state.hibpRequestId) {
                return;
            }
            if (!result.ok) {
                setHibp('Не удалось проверить пароль: '
                    + (result.error || 'ошибка сети'), 'hibp-warning');
                return;
            }
            if (result.count > 0) {
                setHibp('Пароль найден в утечках HIBP: ' + result.count
                    + ' раз. Смените его.', 'hibp-warning');
            } else {
                setHibp('Пароль не найден в известных утечках HIBP.', 'hibp-safe');
            }
        } catch (error) {
            if (requestId === state.hibpRequestId) {
                setHibp('Не удалось проверить пароль: ' + error.message, 'hibp-warning');
            }
        } finally {
            if (requestId === state.hibpRequestId) {
                hibpBtn.disabled = false;
            }
        }
    }

    // --- Буфер обмена и генератор ------------------------------------------

    async function copyPassword() {
        const password = passwordInput.value;
        if (!password) {
            errorMessage('Нечего копировать: пароль пуст.');
            return;
        }
        try {
            await call(api.copyPassword(password));
            info('Пароль скопирован. Буфер обмена очистится через 30 секунд.');
        } catch (error) {
            errorMessage('Не удалось скопировать пароль: ' + error.message);
        }
    }

    function generate() {
        const length = Number.parseInt(lengthSelect.value, 10) || DEFAULT_PASSWORD_LENGTH;
        const password = generatePassword(length);
        passwordInput.value = password;
        passwordPlain.value = password;
        state.dirty = true;
        clearHibp();
        const target = state.passwordVisible ? passwordPlain : passwordInput;
        target.focus();
        try {
            target.setSelectionRange(password.length, password.length);
        } catch (error) {
            // Поле может быть ещё не отрисовано.
        }
        info('Пароль сгенерирован: ' + length + ' символов.');
    }

    // --- Диалоги ------------------------------------------------------------

    function askUnsaved() {
        if (activeUnsaved) {
            return activeUnsaved;
        }
        unsavedDialog.returnValue = '';
        activeUnsaved = new Promise((resolve) => {
            const onClose = () => {
                unsavedDialog.removeEventListener('close', onClose);
                activeUnsaved = null;
                const value = unsavedDialog.returnValue;
                resolve(value === 'save' ? 'save' : value === 'discard' ? 'discard' : 'cancel');
            };
            unsavedDialog.addEventListener('close', onClose);
            unsavedDialog.showModal();
        });
        return activeUnsaved;
    }

    function confirmDialog({ title, message, confirmLabel = 'Удалить' }) {
        return new Promise((resolve) => {
            confirmTitle.textContent = title;
            confirmMessage.textContent = message;
            confirmOk.textContent = confirmLabel;
            confirmDialogElement.returnValue = '';
            const onClose = () => {
                confirmDialogElement.removeEventListener('close', onClose);
                resolve(confirmDialogElement.returnValue === 'ok');
            };
            confirmDialogElement.addEventListener('close', onClose);
            confirmDialogElement.showModal();
        });
    }

    function resetChangePasswordForm() {
        changePasswordForm.reset();
        changeError.textContent = '';
        changeProgress.hidden = true;
        changeBusy = false;
        changeApply.disabled = false;
        changeCancel.disabled = false;
        currentPasswordInput.disabled = false;
        newPasswordInput.disabled = false;
        confirmPasswordInput.disabled = false;
    }

    function openChangePasswordDialog() {
        resetChangePasswordForm();
        changePasswordDialog.returnValue = '';
        changePasswordDialog.showModal();
        currentPasswordInput.focus();
    }

    async function requestChangePasswordDialog() {
        if (state.dirty) {
            const choice = await askUnsaved();
            if (choice === 'cancel') {
                return;
            }
            if (choice === 'save') {
                const savedId = await saveEntry({ selectAfter: state.editingId });
                if (!savedId) {
                    return;
                }
            } else {
                state.dirty = false;
            }
        }
        openChangePasswordDialog();
    }

    function setChangeBusy(busy) {
        changeBusy = busy;
        currentPasswordInput.disabled = busy;
        newPasswordInput.disabled = busy;
        confirmPasswordInput.disabled = busy;
        changeApply.disabled = busy;
        changeCancel.disabled = busy;
        changeProgress.hidden = !busy;
    }

    async function handleChangePasswordSubmit(event) {
        event.preventDefault();
        if (changeBusy) {
            return;
        }
        changeError.textContent = '';

        const current = currentPasswordInput.value;
        const replacement = newPasswordInput.value;
        const confirmation = confirmPasswordInput.value;

        if (!current) {
            changeError.textContent = 'Введите текущий мастер-пароль.';
            currentPasswordInput.focus();
            return;
        }
        const policyError = PasswordPolicy.validate(replacement);
        if (policyError) {
            changeError.textContent = policyError;
            newPasswordInput.focus();
            return;
        }
        if (replacement !== confirmation) {
            changeError.textContent = 'Новые пароли не совпадают.';
            confirmPasswordInput.value = '';
            confirmPasswordInput.focus();
            return;
        }

        setChangeBusy(true);
        try {
            const result = await api.changeMasterPassword(current, replacement);
            if (!result.ok) {
                changeError.textContent = result.error || 'Не удалось сменить мастер-пароль.';
                currentPasswordInput.focus();
                return;
            }
            changePasswordDialog.returnValue = 'ok';
            changePasswordDialog.close();
            info('Мастер-пароль изменён.');
        } catch (error) {
            changeError.textContent = error.message || String(error);
            currentPasswordInput.focus();
        } finally {
            setChangeBusy(false);
        }
    }

    // --- Блокировка и закрытие ---------------------------------------------

    async function lockNow() {
        try {
            await api.lock();
        } catch (error) {
            errorMessage('Не удалось заблокировать хранилище: ' + error.message);
            return;
        }
        handleLocked();
    }

    async function requestLock() {
        if (state.busy) {
            return;
        }
        if (state.dirty) {
            const choice = await askUnsaved();
            if (choice === 'cancel') {
                return;
            }
            if (choice === 'save') {
                const savedId = await saveEntry({ selectAfter: state.editingId });
                if (!savedId) {
                    return;
                }
            } else {
                state.dirty = false;
            }
        }
        await lockNow();
    }

    async function handleCloseRequested() {
        if (state.dirty) {
            const choice = await askUnsaved();
            if (choice === 'cancel') {
                return;
            }
            if (choice === 'save') {
                const savedId = await saveEntry({ selectAfter: state.editingId });
                if (!savedId) {
                    return;
                }
            }
        }
        state.dirty = false;
        api.closeConfirmed();
    }

    function touch() {
        const now = Date.now();
        if (now - state.lastTouchSent < TOUCH_INTERVAL_MS) {
            return;
        }
        state.lastTouchSent = now;
        if (state.unlocked) {
            api.touch().catch(() => {});
        }
    }

    // --- События ------------------------------------------------------------

    function bindEvents() {
        authForm.addEventListener('submit', handleAuthSubmit);

        themeBtn.addEventListener('click', toggleTheme);
        changePasswordBtn.addEventListener('click', requestChangePasswordDialog);
        lockBtn.addEventListener('click', requestLock);
        addBtn.addEventListener('click', startNewEntry);

        searchInput.addEventListener('input', applyFilter);
        searchInput.addEventListener('keydown', (event) => {
            if (event.key === 'Escape' && searchInput.value) {
                searchInput.value = '';
                applyFilter();
                event.stopPropagation();
            }
        });
        categoryFilter.addEventListener('change', applyFilter);
        corruptedBtn.addEventListener('click', deleteCorrupted);

        entryList.addEventListener('keydown', (event) => {
            if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)
                    || state.shown.length === 0) {
                return;
            }
            event.preventDefault();
            let index = state.shown.findIndex((entry) => entry.id === state.selectedId);
            if (event.key === 'ArrowDown') {
                index = Math.min(state.shown.length - 1, index + 1);
            } else if (event.key === 'ArrowUp') {
                index = Math.max(0, index - 1);
            } else if (event.key === 'Home') {
                index = 0;
            } else {
                index = state.shown.length - 1;
            }
            const targetId = state.shown[Math.max(0, index)].id;
            requestSelect(targetId).then(() => entryList.focus());
        });

        titleInput.addEventListener('input', markDirty);
        loginInput.addEventListener('input', markDirty);
        categoryInput.addEventListener('input', markDirty);
        passwordInput.addEventListener('input', () => {
            if (passwordPlain.value !== passwordInput.value) {
                passwordPlain.value = passwordInput.value;
            }
            markDirty();
            clearHibp();
        });
        passwordPlain.addEventListener('input', () => {
            if (passwordInput.value !== passwordPlain.value) {
                passwordInput.value = passwordPlain.value;
            }
            markDirty();
            clearHibp();
        });

        entryForm.addEventListener('submit', (event) => {
            event.preventDefault();
            saveEntry();
        });
        deleteBtn.addEventListener('click', deleteEntry);
        eyeBtn.addEventListener('click', togglePassword);
        generateBtn.addEventListener('click', generate);
        copyBtn.addEventListener('click', copyPassword);
        hibpBtn.addEventListener('click', checkPasswordLeak);

        changePasswordForm.addEventListener('submit', handleChangePasswordSubmit);
        changeCancel.addEventListener('click', () => {
            if (!changeBusy) {
                changePasswordDialog.returnValue = 'cancel';
                changePasswordDialog.close();
            }
        });
        changePasswordDialog.addEventListener('cancel', (event) => {
            if (changeBusy) {
                event.preventDefault();
            }
        });
        changePasswordDialog.addEventListener('close', () => {
            resetChangePasswordForm();
        });

        window.addEventListener('keydown', (event) => {
            if (!state.unlocked || document.querySelector('dialog[open]')) {
                return;
            }
            const modifier = event.ctrlKey || event.metaKey;
            if (!modifier) {
                return;
            }
            const key = event.key.toLowerCase();
            if (key === 'n') {
                event.preventDefault();
                startNewEntry();
            } else if (key === 's') {
                event.preventDefault();
                saveEntry();
            } else if (key === 'f') {
                event.preventDefault();
                searchInput.focus();
                searchInput.select();
            } else if (key === 'l') {
                event.preventDefault();
                requestLock();
            }
        });

        for (const eventName of ['keydown', 'mousemove', 'mousedown', 'scroll', 'wheel']) {
            window.addEventListener(eventName, touch, { passive: true });
        }

        api.onLocked(() => handleLocked());
        api.onCloseRequested(() => {
            handleCloseRequested();
        });
    }

    function populateLengths() {
        const fragment = document.createDocumentFragment();
        for (let length = 12; length <= 32; length++) {
            fragment.appendChild(new Option(String(length), String(length)));
        }
        lengthSelect.replaceChildren(fragment);
        lengthSelect.value = String(DEFAULT_PASSWORD_LENGTH);
    }

    async function init() {
        populateLengths();
        hidePassword();
        bindEvents();

        try {
            const info = await api.getState();
            if (!info || info.ok !== true) {
                throw new Error(info && info.error ? info.error : 'Не удалось получить состояние');
            }
            state.initialized = Boolean(info.initialized);
            state.dbPath = info.dbPath || '';
            state.lightTheme = Boolean(info.settings && info.settings.lightTheme);
            state.walWarning = info.walWarning || null;
            applyTheme();
            dbPathLabel.textContent = state.dbPath;
            dbPathLabel.title = state.dbPath;

            if (info.unlocked) {
                state.unlocked = true;
                authView.hidden = true;
                mainView.hidden = false;
                await loadEntries(null);
            } else {
                showAuth(info.initialized ? 'unlock' : 'create');
            }
        } catch (error) {
            showAuth('unlock', 'Ошибка запуска: ' + (error.message || String(error)));
        }
    }

    init();
})();

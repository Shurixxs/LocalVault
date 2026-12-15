/* Политика мастер-пароля. Модуль работает и в main-процессе (require),
   и в renderer (обычный <script>), поэтому оформлен как UMD. */
(function (root, factory) {
    if (typeof module === 'object' && module.exports) {
        module.exports = factory();
    } else {
        root.PasswordPolicy = factory();
    }
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
    'use strict';

    const MIN_LENGTH = 12;
    const MAX_LENGTH = 128;

    // Небольшой встроенный список: полноценный zxcvbn можно добавить позже.
    const COMMON_PASSWORDS = Object.freeze([
        '123456', '1234567', '12345678', '123456789', '1234567890',
        'qwerty', 'qwerty123', 'qwertyuiop', 'qazwsx', '1q2w3e4r',
        'password', 'password1', 'password123', 'passw0rd', 'p@ssw0rd',
        '111111', '000000', '123123', '654321', 'abc123', 'letmein',
        'admin', 'administrator', 'welcome', 'monkey', 'dragon',
        'iloveyou', 'sunshine', 'princess', 'football', 'baseball',
        'shadow', 'superman', 'trustno1', 'master', 'login',
        'localvault', 'secret', 'changeme', 'default'
    ]);

    const COMMON_SET = new Set(COMMON_PASSWORDS);

    for (const value of COMMON_PASSWORDS) {
        if (value !== value.toLowerCase()) {
            throw new Error('Список паролей должен быть в нижнем регистре');
        }
    }

    /**
     * Возвращает текст ошибки или null, если пароль допустим.
     * Длина считается в UTF-16 code units — так же, как char[] в Java-версии.
     */
    function validate(password) {
        if (password === null || password === undefined || password.length === 0) {
            return 'Введите мастер-пароль.';
        }
        if (typeof password !== 'string') {
            return 'Мастер-пароль должен быть строкой.';
        }
        if (password.length < MIN_LENGTH) {
            return 'Мастер-пароль должен быть не короче ' + MIN_LENGTH + ' символов.';
        }
        if (password.length > MAX_LENGTH) {
            return 'Мастер-пароль не должен быть длиннее ' + MAX_LENGTH + ' символов.';
        }
        const lower = password.toLowerCase();
        if (COMMON_SET.has(lower)) {
            return 'Этот пароль слишком распространён. Выберите другой.';
        }
        if (isRepeated(lower)) {
            return 'Пароль не должен состоять из одного повторяющегося символа.';
        }
        if (isRepeatedPattern(lower)) {
            return 'Пароль не должен быть повтором короткого шаблона.';
        }
        if (isSimpleSequence(lower)) {
            return 'Пароль не должен содержать длинную последовательность символов.';
        }
        return null;
    }

    function isAcceptable(password) {
        return validate(password) === null;
    }

    function isRepeated(value) {
        const first = value[0];
        for (let i = 1; i < value.length; i++) {
            if (value[i] !== first) {
                return false;
            }
        }
        return true;
    }

    // Отсекает abababab и abcabcabc.
    function isRepeatedPattern(value) {
        for (let period = 1; period <= 4 && period * 2 <= value.length; period++) {
            let repeated = true;
            for (let i = period; i < value.length; i++) {
                if (value[i] !== value[i - period]) {
                    repeated = false;
                    break;
                }
            }
            if (repeated) {
                return true;
            }
        }
        return false;
    }

    // Отсекает 1234567890, abcdefghijkl и их обратные варианты.
    function isSimpleSequence(value) {
        if (value.length < 4) {
            return false;
        }
        let ascendingRun = 1;
        let descendingRun = 1;
        for (let i = 1; i < value.length; i++) {
            const previous = value.charCodeAt(i - 1);
            const current = value.charCodeAt(i);
            ascendingRun = current === previous + 1 ? ascendingRun + 1 : 1;
            descendingRun = current === previous - 1 ? descendingRun + 1 : 1;
            if (ascendingRun >= 6 || descendingRun >= 6) {
                return true;
            }
        }
        return false;
    }

    return { MIN_LENGTH, MAX_LENGTH, validate, isAcceptable };
});

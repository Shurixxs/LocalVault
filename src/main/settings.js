'use strict';

// Настройки приложения: тема. Хранятся в settings.json рядом с vault.db.

const fs = require('node:fs');
const path = require('node:path');

class Settings {
    constructor(filePath) {
        this.filePath = path.resolve(filePath);
        this.data = this.load();
    }

    load() {
        try {
            if (!fs.existsSync(this.filePath)) {
                return {};
            }
            const parsed = JSON.parse(fs.readFileSync(this.filePath, 'utf8'));
            return parsed && typeof parsed === 'object' ? parsed : {};
        } catch (error) {
            console.warn('[LocalVault] Не удалось прочитать settings.json:', error.message);
            return {};
        }
    }

    save() {
        try {
            const parent = path.dirname(this.filePath);
            fs.mkdirSync(parent, { recursive: true });
            const temp = this.filePath + '.tmp-' + process.pid;
            fs.writeFileSync(temp, JSON.stringify(this.data, null, 2), {
                encoding: 'utf8',
                mode: 0o600
            });
            fs.renameSync(temp, this.filePath);
        } catch (error) {
            console.warn('[LocalVault] Не удалось сохранить settings.json:', error.message);
        }
    }

    isLightTheme() {
        return this.data.lightTheme === true;
    }

    setLightTheme(light) {
        this.data.lightTheme = Boolean(light);
        this.save();
    }

    toJSON() {
        return {
            lightTheme: this.isLightTheme()
        };
    }
}

module.exports = { Settings };

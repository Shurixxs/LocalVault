package com.example.vault;

import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.prefs.Preferences;

// Настройки приложения: тема и уменьшение анимаций.
public final class AppSettings {

    private static final Logger LOGGER = Logger.getLogger(AppSettings.class.getName());

    private static final String THEME_PREFERENCE = "lightTheme";
    private static final String REDUCE_MOTION_PREFERENCE = "reduceMotion";
    private static final String DARK_STYLESHEET = "/styles/app.css";
    private static final String LIGHT_STYLESHEET = "/styles/app-light.css";

    private final Preferences preferences;

    public AppSettings() {
        this(Preferences.userNodeForPackage(AppSettings.class));
    }

    AppSettings(Preferences preferences) {
        this.preferences = Objects.requireNonNull(preferences, "preferences");
    }

    public boolean isLightTheme() {
        try {
            return preferences.getBoolean(THEME_PREFERENCE, false);
        } catch (SecurityException e) {
            LOGGER.log(Level.WARNING, "Нет доступа к настройкам темы", e);
            return false;
        }
    }

    public void setLightTheme(boolean light) {
        try {
            preferences.putBoolean(THEME_PREFERENCE, light);
            preferences.flush();
        } catch (SecurityException | java.util.prefs.BackingStoreException e) {
            LOGGER.log(Level.WARNING, "Не удалось сохранить настройку темы", e);
        }
    }

    public boolean isReduceMotion() {
        if (Boolean.getBoolean("localvault.reduceMotion")) {
            return true;
        }
        try {
            return preferences.getBoolean(REDUCE_MOTION_PREFERENCE, false);
        } catch (SecurityException e) {
            return false;
        }
    }

    public String darkStylesheetUrl() {
        return resourceUrl(DARK_STYLESHEET);
    }

    public String lightStylesheetUrl() {
        return resourceUrl(LIGHT_STYLESHEET);
    }

    public String stylesheetUrl() {
        return isLightTheme() ? lightStylesheetUrl() : darkStylesheetUrl();
    }

    private static String resourceUrl(String resource) {
        return Objects.requireNonNull(
                AppSettings.class.getResource(resource),
                "Не найден ресурс " + resource).toExternalForm();
    }
}

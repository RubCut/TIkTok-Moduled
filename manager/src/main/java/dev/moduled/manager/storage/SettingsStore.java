package dev.moduled.manager.storage;

import dev.moduled.core.AtomicFile;
import dev.moduled.core.Result;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Настройки TModules (ТЗ §21.2 экран 9): тема, приватность журналов,
 * автокопирование crash-отчёта. Значения хранятся простым текстом и пишутся
 * атомарно; повреждённый файл не роняет менеджер, а даёт значения по умолчанию.
 */
public final class SettingsStore {

    public static final String KEY_THEME = "theme";
    public static final String KEY_AUTO_COPY_CRASH = "autoCopyCrashReport";
    public static final String KEY_LOG_PRIVACY = "logPrivacy";
    public static final String KEY_FIRST_RUN_SHOWN = "firstRunShown";
    public static final String KEY_LAST_CATALOG_UPDATE = "lastCatalogUpdateMs";
    public static final String KEY_AUTO_CHECK_UPDATES = "autoCheckUpdates";
    public static final String KEY_AUTO_REFRESH_CATALOG = "autoRefreshCatalog";
    public static final String KEY_NOTIFY_MODULE_UPDATES = "notifyModuleUpdates";
    /** Legacy preference retained for stored settings; no longer schedules checks. */
    public static final String KEY_NOTIFY_TIKTOK_UPDATES = "notifyTikTokUpdates";
    public static final String KEY_RESTART_AFTER_APPLY = "restartAfterApply";
    public static final String KEY_START_SCREEN = "startScreen";

    public enum StartScreen { HOME, MODULES, PATCHER }

    /** Уровень приватности журнала (§22). */
    public enum LogPrivacy {
        /** Только события без содержимого конфигов. */
        MINIMAL,
        /** События и технические подробности. */
        NORMAL,
        /** Подробно, включая сообщения модулей. */
        VERBOSE
    }

    private final Path file;
    private final Map<String, String> values = new LinkedHashMap<>();

    public SettingsStore(File file) {
        this.file = file.toPath();
        load();
    }

    private void load() {
        values.clear();
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    values.put(line.substring(0, eq), line.substring(eq + 1));
                }
            }
        } catch (IOException e) {
            // Повреждённые настройки читаются как пустые: значения по умолчанию.
        }
    }

    public synchronized String getString(String key, String fallback) {
        String value = values.get(key);
        return value != null ? value : fallback;
    }

    public synchronized boolean getBoolean(String key, boolean fallback) {
        String value = values.get(key);
        if (value == null) {
            return fallback;
        }
        return "true".equals(value);
    }

    public synchronized long getLong(String key, long fallback) {
        String value = values.get(key);
        if (value == null) {
            return fallback;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public synchronized Result<Void> setString(String key, String value) {
        String previous = values.get(key);
        values.put(key, value != null ? value : "");
        Result<Void> result = flush();
        if (!result.isOk()) {
            if (previous == null) values.remove(key);
            else values.put(key, previous);
        }
        return result;
    }

    public Result<Void> setBoolean(String key, boolean value) {
        return setString(key, value ? "true" : "false");
    }

    public Result<Void> setLong(String key, long value) {
        return setString(key, Long.toString(value));
    }

    private Result<Void> flush() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            sb.append(entry.getKey()).append('=')
                    .append(entry.getValue().replace("\n", " ")).append('\n');
        }
        return AtomicFile.write(file, sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    public LogPrivacy logPrivacy() {
        try {
            return LogPrivacy.valueOf(getString(KEY_LOG_PRIVACY, LogPrivacy.MINIMAL.name()));
        } catch (IllegalArgumentException e) {
            return LogPrivacy.MINIMAL;
        }
    }

    public Result<Void> setLogPrivacy(LogPrivacy privacy) {
        return setString(KEY_LOG_PRIVACY, privacy.name());
    }

    /**
     * Автокопирование crash-отчёта включается только явным согласием: логи могут
     * содержать личные данные (ТЗ §18.3, §22).
     */
    public boolean autoCopyCrashReport() {
        return getBoolean(KEY_AUTO_COPY_CRASH, false);
    }

    public boolean autoCheckUpdates() { return getBoolean(KEY_AUTO_CHECK_UPDATES, true); }
    public boolean autoRefreshCatalog() { return getBoolean(KEY_AUTO_REFRESH_CATALOG, true); }
    public boolean notifyModuleUpdates() { return getBoolean(KEY_NOTIFY_MODULE_UPDATES, true); }
    public boolean notifyTikTokUpdates() { return getBoolean(KEY_NOTIFY_TIKTOK_UPDATES, true); }
    public boolean restartAfterApply() { return getBoolean(KEY_RESTART_AFTER_APPLY, true); }

    public StartScreen startScreen() {
        try {
            return StartScreen.valueOf(getString(KEY_START_SCREEN, StartScreen.HOME.name()));
        } catch (IllegalArgumentException error) {
            return StartScreen.HOME;
        }
    }
}

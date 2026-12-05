package dev.moduled.manager.storage;

import dev.moduled.core.ArchiveValidator;
import dev.moduled.core.AtomicFile;
import dev.moduled.core.ConfigValidator;
import dev.moduled.core.DexValidator;
import dev.moduled.core.Hashing;
import dev.moduled.core.Limits;
import dev.moduled.core.ManifestValidator;
import dev.moduled.core.ModuleManifest;
import dev.moduled.core.ModulePaths;
import dev.moduled.core.Result;
import dev.moduled.manager.repo.OfficialRepository;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Хранилище установленных модулей TModules (ТЗ §11, §20.3, PKG-05/PKG-06).
 *
 * <p>Установка атомарна: staging → проверка → публикация. При ошибке сохраняется
 * предыдущая рабочая версия и конфиг. Исполняемые файлы лежат во внутреннем
 * хранилище менеджера, а не в общей папке пользователя.</p>
 *
 * <p>Класс работает только с java.nio/java.io, поэтому проверяется JVM-тестами
 * без эмулятора.</p>
 */
public final class ModuleStore {

    private static final String STATE_FILE = "state.json";
    private static final String MANIFEST_FILE = "module.json";
    private static final String DEX_FILE = "classes.dex";
    private static final String CONFIG_FILE = "config.txt";
    private static final String DEFAULT_CONFIG_FILE = ArchiveValidator.DEFAULT_CONFIG_ENTRY;
    private static final String KEPT_CONFIGS = ".kept-configs";
    private static final String STAGING_PREFIX = ".staging-";
    private static final String PREVIOUS_PREFIX = ".previous-";

    private final Path root;

    public ModuleStore(File root) {
        this.root = root.toPath().toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    // --- Установка ------------------------------------------------------------

    public Result<InstallOutcome> install(InstallRequest request) {
        if (request == null || request.archive == null) {
            return Result.fail("INSTALL_NO_INPUT", "No module package file selected");
        }
        if (!request.archive.isFile()) {
            return Result.fail("INSTALL_NO_INPUT",
                    "Package file unavailable: " + request.archive);
        }

        Result<ArchiveValidator.ValidatedArchive> archive =
                ArchiveValidator.validate(request.archive.toPath());
        if (!archive.isOk()) {
            return Result.fail(archive.errorCode(), archive.errorMessage());
        }
        byte[] manifestBytes = archive.value().get(MANIFEST_FILE);
        byte[] dexBytes = archive.value().get(DEX_FILE);

        Result<ModuleManifest> manifestResult = ArchiveValidator.validateModuleContents(archive.value());
        if (!manifestResult.isOk()) {
            return Result.fail(manifestResult.errorCode(), manifestResult.errorMessage());
        }
        byte[] defaultConfig = archive.value().get(DEFAULT_CONFIG_FILE);
        if (defaultConfig == null) defaultConfig = new byte[0]; // Legacy two-file packages.
        ModuleManifest manifest = manifestResult.value();
        String moduleId = manifest.id;
        String actualArchiveHash = hashFile(request.archive.toPath());
        if (actualArchiveHash.isEmpty()) return Result.fail("INSTALL_UNREADABLE", "Cannot hash package");
        if (!request.archiveSha256.isEmpty() && !actualArchiveHash.equalsIgnoreCase(request.archiveSha256)) {
            return Result.fail("INSTALL_HASH_MISMATCH", "Archive changed after download verification");
        }

        Result<Path> targetPath = ModulePaths.moduleDir(root, moduleId);
        if (!targetPath.isOk()) {
            return Result.fail(targetPath.errorCode(), targetPath.errorMessage());
        }
        Path target = targetPath.value();
        boolean update = Files.isDirectory(target);

        ModuleState previousState = null;
        byte[] preservedConfig = null;
        if (update) {
            previousState = readState(target);
            Result<ModuleRecord> previousRecord = readRecord(moduleId);
            boolean officialUpdate = request.origin == ModuleState.Origin.REPOSITORY
                    && OfficialRepository.isOfficial(request.sourceUrl) && request.trustConfirmed
                    && previousState != null && previousState.origin == ModuleState.Origin.REPOSITORY
                    && OfficialRepository.isOfficial(previousState.sourceUrl) && previousState.trustConfirmed
                    && previousRecord.isOk() && manifest.versionCode > previousRecord.value().manifest.versionCode;
            // PKG-06: замена существующего ID требует явного подтверждения.
            if (!request.confirmReplace && !officialUpdate) {
                return Result.fail("INSTALL_REQUIRES_CONFIRMATION",
                        "Module ID " + moduleId + " is already installed. The ID alone does not confirm "
                                + "the same author: confirm replacement or choose another package.");
            }
            String previousFingerprint = previousState != null ? previousState.authorKeyFingerprint : "";
            if (!previousFingerprint.isEmpty() && !request.authorKeyFingerprint.isEmpty()
                    && !previousFingerprint.equalsIgnoreCase(request.authorKeyFingerprint)
                    && !request.confirmNewKey) {
                // §14.2: смена ключа требует подтверждённой ротации или нового согласия.
                return Result.fail("INSTALL_KEY_CHANGED",
                        "The author key differs from the saved key ("
                                + shortFingerprint(previousFingerprint) + " → "
                                + shortFingerprint(request.authorKeyFingerprint)
                                + "). Explicit consent to the new key is required.");
            }
            Result<byte[]> config = readConfigBytes(target);
            if (!config.isOk()) {
                return Result.fail(config.errorCode(), config.errorMessage());
            }
            // Updating the factory file must never overwrite the user's config.
            preservedConfig = config.value();
        }

        byte[] configBytes = preservedConfig != null ? preservedConfig : defaultConfig;
        boolean configRestored = false;
        if (!update && hasKeptConfig(moduleId)) {
            Result<byte[]> kept = readKeptConfig(moduleId);
            if (!kept.isOk()) {
                return Result.fail(kept.errorCode(), kept.errorMessage());
            }
            configBytes = kept.value();
            configRestored = true;
        }
        Result<Void> configCheck = ConfigValidator.validate(configBytes);
        if (!configCheck.isOk()) {
            return Result.fail(configCheck.errorCode(), configCheck.errorMessage());
        }

        long timestamp = System.currentTimeMillis();
        Path staging = root.resolve(STAGING_PREFIX + moduleId + '-' + timestamp);
        try {
            Files.createDirectories(staging);
            Files.write(staging.resolve(MANIFEST_FILE), manifestBytes);
            Files.write(staging.resolve(DEX_FILE), dexBytes);
            Files.write(staging.resolve(DEFAULT_CONFIG_FILE), defaultConfig);
            Files.write(staging.resolve(CONFIG_FILE), configBytes);

            ModuleState state = previousState != null ? previousState.copy() : new ModuleState();
            state.appliedGeneration = 0;
            state.origin = request.origin;
            state.sourceUrl = request.sourceUrl;
            state.archiveSha256 = actualArchiveHash;
            state.authorKeyFingerprint = request.authorKeyFingerprint;
            state.trustConfirmed = request.trustConfirmed;
            if (previousState == null) {
                state.installedAtMs = timestamp;
                // §11: новый сторонний модуль устанавливается выключенным до явного согласия.
                state.enabled = false;
            } else {
                state.updatedAtMs = timestamp;
                if (request.enableAfterInstall) {
                    state.enabled = true;
                }
            }
            Result<Void> stateWritten = AtomicFile.write(staging.resolve(STATE_FILE),
                    ModuleState.encodeBytes(state));
            if (!stateWritten.isOk()) {
                return Result.fail(stateWritten.errorCode(), stateWritten.errorMessage());
            }

            // Проверка staging перед публикацией (PKG-05).
            Result<Void> staged = verifyStaged(staging, manifest, dexBytes, defaultConfig);
            if (!staged.isOk()) {
                deleteQuietly(staging);
                return Result.fail(staged.errorCode(), staged.errorMessage());
            }

            Path previous = null;
            if (update) {
                previous = root.resolve(PREVIOUS_PREFIX + moduleId + '-' + timestamp);
                try {
                    Files.move(target, previous, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException | RuntimeException e) {
                    Files.move(target, previous, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            try {
                Files.move(staging, target);
            } catch (IOException | RuntimeException e) {
                // Откат: возвращаем предыдущую рабочую версию.
                if (previous != null) {
                    try {
                        Files.move(previous, target);
                    } catch (IOException ignored) {
                        return Result.fail("INSTALL_ROLLBACK_FAILED",
                                "Publishing and rollback failed: " + e
                                        + "; the previous version is kept at " + previous);
                    }
                }
                deleteQuietly(staging);
                return Result.fail("INSTALL_PUBLISH_FAILED",
                        "Could not publish the module: " + e.getMessage());
            }
            if (previous != null) {
                prunePrevious(moduleId);
                deleteQuietly(previous);
            }
            if (!update) {
                deleteKeptConfig(moduleId);
            }
            Result<ModuleRecord> record = readRecord(moduleId);
            if (!record.isOk()) {
                return Result.fail(record.errorCode(), record.errorMessage());
            }
            return Result.ok(new InstallOutcome(record.value(), update, configRestored,
                    record.value().state.enabled));
        } catch (IOException | RuntimeException e) {
            deleteQuietly(staging);
            return Result.fail("INSTALL_FAILED", "Installation failed: " + e);
        }
    }

    private Result<Void> verifyStaged(Path staging, ModuleManifest manifest, byte[] expectedDex,
                                      byte[] expectedDefaultConfig) {
        try {
            byte[] manifestBytes = Files.readAllBytes(staging.resolve(MANIFEST_FILE));
            Result<ModuleManifest> stagedManifest = ManifestValidator.validate(manifestBytes);
            if (!stagedManifest.isOk()) {
                return Result.fail("STAGING_MANIFEST_INVALID", stagedManifest.errorMessage());
            }
            if (!stagedManifest.value().id.equals(manifest.id)
                    || stagedManifest.value().versionCode != manifest.versionCode) {
                return Result.fail("STAGING_MISMATCH",
                        "Staged manifest does not match the original");
            }
            Path dexPath = staging.resolve(DEX_FILE);
            if (!Hashing.sha256Hex(dexPath, Limits.MAX_DEX_BYTES)
                    .equals(Hashing.sha256Hex(expectedDex))) {
                return Result.fail("STAGING_DEX_MISMATCH",
                        "Staged DEX hash does not match the original package");
            }
            Result<Void> dex = DexValidator.validateFile(dexPath);
            if (!dex.isOk()) {
                return Result.fail(dex.errorCode(), dex.errorMessage());
            }
            Path stateFile = staging.resolve(STATE_FILE);
            if (!Files.isRegularFile(stateFile)) {
                return Result.fail("STAGING_STATE_MISSING", "Staged module state missing");
            }
            Path configFile = staging.resolve(CONFIG_FILE);
            if (!Files.isRegularFile(configFile)) {
                return Result.fail("STAGING_CONFIG_MISSING", "Staged config file missing");
            }
            byte[] defaults = Files.readAllBytes(staging.resolve(DEFAULT_CONFIG_FILE));
            if (!Hashing.sha256Hex(defaults).equals(Hashing.sha256Hex(expectedDefaultConfig))) {
                return Result.fail("STAGING_CONFIG_MISMATCH",
                        "Staged default config does not match the original package");
            }
            return Result.ok(null);
        } catch (IOException e) {
            return Result.fail("STAGING_UNREADABLE", "Could not read staged files: " + e.getMessage());
        }
    }

    // --- Чтение и список ------------------------------------------------------

    public Result<List<ModuleRecord>> list() {
        List<ModuleRecord> records = new ArrayList<>();
        try {
            if (!Files.isDirectory(root)) {
                return Result.ok(records);
            }
            List<Path> candidates = new ArrayList<>();
            try (var stream = Files.list(root)) {
                stream.filter(Files::isDirectory).forEach(candidates::add);
            }
            candidates.sort(Comparator.comparing(p -> p.getFileName().toString()));
            for (Path dir : candidates) {
                String name = dir.getFileName().toString();
                if (name.startsWith(".")) {
                    continue; // staging, previous и сохранённые конфиги
                }
                Result<ModuleRecord> record = readRecordFrom(dir);
                if (record.isOk()) {
                    records.add(record.value());
                }
            }
        } catch (IOException e) {
            return Result.fail("STORE_UNREADABLE", "Could not read module storage: " + e.getMessage());
        }
        return Result.ok(records);
    }

    public Result<ModuleRecord> get(String moduleId) {
        Result<Path> path = ModulePaths.moduleDir(root, moduleId);
        if (!path.isOk()) {
            return Result.fail(path.errorCode(), path.errorMessage());
        }
        if (!Files.isDirectory(path.value())) {
            return Result.fail("MODULE_NOT_FOUND", "Module not installed: " + moduleId);
        }
        return readRecordFrom(path.value());
    }

    private Result<ModuleRecord> readRecord(String moduleId) {
        Result<Path> path = ModulePaths.moduleDir(root, moduleId);
        if (!path.isOk()) {
            return Result.fail(path.errorCode(), path.errorMessage());
        }
        return readRecordFrom(path.value());
    }

    private Result<ModuleRecord> readRecordFrom(Path dir) {
        String moduleId = dir.getFileName().toString();
        Path manifestPath = dir.resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(manifestPath)) {
            return Result.fail("MODULE_BROKEN", "Module " + moduleId + " has no manifest");
        }
        Result<ModuleManifest> manifest;
        try {
            manifest = ManifestValidator.validate(Files.readAllBytes(manifestPath));
        } catch (IOException e) {
            return Result.fail("MODULE_UNREADABLE", "Could not read manifest: " + e.getMessage());
        }
        if (!manifest.isOk()) {
            return Result.fail(manifest.errorCode(), manifest.errorMessage());
        }
        Path dexPath = dir.resolve(DEX_FILE);
        String dexHash = "";
        if (Files.isRegularFile(dexPath)) {
            try {
                dexHash = Hashing.sha256Hex(dexPath, Limits.MAX_DEX_BYTES);
            } catch (IOException e) {
                return Result.fail("MODULE_UNREADABLE", "Could not read DEX: " + e.getMessage());
            }
        }
        byte[] config = new byte[0];
        Path configPath = dir.resolve(CONFIG_FILE);
        if (Files.isRegularFile(configPath)) {
            try {
                config = Files.readAllBytes(configPath);
            } catch (IOException e) {
                return Result.fail("MODULE_UNREADABLE", "Could not read config: " + e.getMessage());
            }
        }
        ModuleState state = readState(dir);
        return Result.ok(new ModuleRecord(manifest.value(),
                state != null ? state : new ModuleState(), dir.toFile(), dexHash,
                Hashing.sha256Hex(config), config.length));
    }

    private ModuleState readState(Path dir) {
        Path statePath = dir.resolve(STATE_FILE);
        if (!Files.isRegularFile(statePath)) {
            return null;
        }
        try {
            return ModuleState.decode(new String(Files.readAllBytes(statePath), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            // Повреждённое состояние не интерпретируется как разрешение: модуль
            // считается выключенным (консервативное значение, ср. CR-08).
            ModuleState safe = new ModuleState();
            safe.enabled = false;
            return safe;
        }
    }

    // --- Состояние и конфиг ---------------------------------------------------

    public Result<Void> setEnabled(String moduleId, boolean enabled) {
        Result<Path> dir = ModulePaths.moduleDir(root, moduleId);
        if (!dir.isOk()) {
            return Result.fail(dir.errorCode(), dir.errorMessage());
        }
        ModuleState state = readState(dir.value());
        if (state == null) {
            return Result.fail("MODULE_NOT_FOUND", "Module not installed: " + moduleId);
        }
        if (state.enabled != enabled) state.appliedGeneration = 0;
        state.enabled = enabled;
        return AtomicFile.write(dir.value().resolve(STATE_FILE), ModuleState.encodeBytes(state));
    }

    public Result<Void> setTrustConfirmed(String moduleId, String fingerprint) {
        Result<Path> dir = ModulePaths.moduleDir(root, moduleId);
        if (!dir.isOk()) {
            return Result.fail(dir.errorCode(), dir.errorMessage());
        }
        ModuleState state = readState(dir.value());
        if (state == null) {
            return Result.fail("MODULE_NOT_FOUND", "Module not installed: " + moduleId);
        }
        state.trustConfirmed = true;
        if (fingerprint != null && !fingerprint.isEmpty()) {
            state.authorKeyFingerprint = fingerprint;
        }
        return AtomicFile.write(dir.value().resolve(STATE_FILE), ModuleState.encodeBytes(state));
    }

    public Result<Void> markAppliedGeneration(String moduleId, long generation) {
        Result<Path> dir = ModulePaths.moduleDir(root, moduleId);
        if (!dir.isOk()) {
            return Result.fail(dir.errorCode(), dir.errorMessage());
        }
        ModuleState state = readState(dir.value());
        if (state == null) {
            return Result.fail("MODULE_NOT_FOUND", "Module not installed: " + moduleId);
        }
        state.appliedGeneration = generation;
        return AtomicFile.write(dir.value().resolve(STATE_FILE), ModuleState.encodeBytes(state));
    }

    /** Точные байты конфига без преобразований (CFG-03, CFG-04). */
    public Result<byte[]> readConfig(String moduleId) {
        Result<Path> dir = ModulePaths.moduleDir(root, moduleId);
        if (!dir.isOk()) {
            return Result.fail(dir.errorCode(), dir.errorMessage());
        }
        return readConfigBytes(dir.value());
    }

    private Result<byte[]> readConfigBytes(Path dir) {
        return readConfigFile(dir.resolve(CONFIG_FILE));
    }

    /** Factory bytes are kept separately and never changed by editing or import. */
    public Result<byte[]> readDefaultConfig(String moduleId) {
        Result<Path> dir = ModulePaths.moduleDir(root, moduleId);
        if (!dir.isOk()) {
            return Result.fail(dir.errorCode(), dir.errorMessage());
        }
        if (!Files.isDirectory(dir.value())) {
            return Result.fail("MODULE_NOT_FOUND", "Module not installed: " + moduleId);
        }
        // Modules installed before factory configs were supported had empty defaults.
        return readConfigFile(dir.value().resolve(DEFAULT_CONFIG_FILE));
    }

    /** Atomically restores the factory file and returns the exact restored bytes. */
    public Result<byte[]> resetConfig(String moduleId) {
        Result<byte[]> defaults = readDefaultConfig(moduleId);
        if (!defaults.isOk()) {
            return Result.fail(defaults.errorCode(), defaults.errorMessage());
        }
        Result<Void> written = writeConfig(moduleId, defaults.value());
        if (!written.isOk()) {
            return Result.fail(written.errorCode(), written.errorMessage());
        }
        return Result.ok(defaults.value());
    }

    private Result<byte[]> readConfigFile(Path configPath) {
        if (!Files.isRegularFile(configPath)) {
            return Result.ok(new byte[0]);
        }
        try {
            if (Files.size(configPath) > Limits.MAX_CONFIG_BYTES) {
                return Result.fail("CONFIG_TOO_LARGE", "Saved config exceeds the limit of "
                        + Limits.MAX_CONFIG_BYTES + " bytes");
            }
            byte[] data = Files.readAllBytes(configPath);
            Result<Void> valid = ConfigValidator.validate(data);
            if (!valid.isOk()) {
                return Result.fail(valid.errorCode(),
                        "Saved config is damaged: " + valid.errorMessage());
            }
            return Result.ok(data);
        } catch (IOException e) {
            return Result.fail("CONFIG_UNREADABLE", "Could not read config: " + e.getMessage());
        }
    }

    /** Атомарное сохранение конфига (CFG-05, CFG-06): старый файл не теряется. */
    public Result<Void> writeConfig(String moduleId, byte[] data) {
        Result<Path> dir = ModulePaths.moduleDir(root, moduleId);
        if (!dir.isOk()) {
            return Result.fail(dir.errorCode(), dir.errorMessage());
        }
        if (!Files.isDirectory(dir.value())) {
            return Result.fail("MODULE_NOT_FOUND", "Module not installed: " + moduleId);
        }
        Result<Void> valid = ConfigValidator.validate(data);
        if (!valid.isOk()) {
            return Result.fail(valid.errorCode(), valid.errorMessage());
        }
        ModuleState state = readState(dir.value());
        if (state != null) {
            state.appliedGeneration = 0;
            Result<Void> invalidated = AtomicFile.write(dir.value().resolve(STATE_FILE), ModuleState.encodeBytes(state));
            if (!invalidated.isOk()) return invalidated;
        }
        return AtomicFile.write(dir.value().resolve(CONFIG_FILE), ConfigValidator.preserve(data));
    }

    // --- Удаление -------------------------------------------------------------

    /**
     * Удаление модуля (ТЗ §11). Безопасное значение по умолчанию — сохранить
     * конфиг: он остаётся в хранилище и предлагается при повторной установке
     * того же ID (CFG-11). Данные модуля внутри хоста менеджеру недоступны, и
     * это объясняется пользователю, а не имитируется.
     */
    public Result<Void> uninstall(String moduleId, boolean keepConfig) {
        Result<Path> dir = ModulePaths.moduleDir(root, moduleId);
        if (!dir.isOk()) {
            return Result.fail(dir.errorCode(), dir.errorMessage());
        }
        if (!Files.isDirectory(dir.value())) {
            return Result.fail("MODULE_NOT_FOUND", "Module not installed: " + moduleId);
        }
        if (keepConfig) {
            Result<byte[]> config = readConfigBytes(dir.value());
            if (!config.isOk()) {
                return Result.fail(config.errorCode(), config.errorMessage());
            }
            Result<Void> saved = saveKeptConfig(moduleId, config.value());
            if (!saved.isOk()) {
                return Result.fail(saved.errorCode(),
                        "Could not keep config before uninstalling: " + saved.errorMessage());
            }
        } else {
            deleteKeptConfig(moduleId);
        }
        try {
            deleteRecursively(dir.value());
            return Result.ok(null);
        } catch (IOException e) {
            return Result.fail("UNINSTALL_FAILED", "Could not uninstall module: " + e.getMessage());
        }
    }

    private Result<Void> saveKeptConfig(String moduleId, byte[] data) {
        Path kept = root.resolve(KEPT_CONFIGS).resolve(moduleId);
        try {
            Files.createDirectories(kept);
        } catch (IOException e) {
            return Result.fail("CONFIG_KEPT_FAILED", e.getMessage());
        }
        return AtomicFile.write(kept.resolve(CONFIG_FILE), data);
    }

    private Result<byte[]> readKeptConfig(String moduleId) {
        Path kept = root.resolve(KEPT_CONFIGS).resolve(moduleId).resolve(CONFIG_FILE);
        if (!Files.isRegularFile(kept)) {
            return Result.fail("CONFIG_NOT_KEPT", "No saved config found");
        }
        try {
            return Result.ok(Files.readAllBytes(kept));
        } catch (IOException e) {
            return Result.fail("CONFIG_UNREADABLE", e.getMessage());
        }
    }

    private void deleteKeptConfig(String moduleId) {
        deleteQuietly(root.resolve(KEPT_CONFIGS).resolve(moduleId));
    }

    public boolean hasKeptConfig(String moduleId) {
        return Files.isRegularFile(root.resolve(KEPT_CONFIGS).resolve(moduleId).resolve(CONFIG_FILE));
    }

    // --- Служебное ------------------------------------------------------------

    private void prunePrevious(String moduleId) {
        try (var stream = Files.list(root)) {
            List<Path> previous = new ArrayList<>();
            stream.filter(p -> p.getFileName().toString()
                            .startsWith(PREVIOUS_PREFIX + moduleId + '-'))
                    .forEach(previous::add);
            previous.sort(Comparator.comparing(p -> p.getFileName().toString()));
            for (int i = 0; i < previous.size() - 1; i++) {
                deleteQuietly(previous.get(i));
            }
        } catch (IOException ignored) {
            // Очистка старых версий не критична для установки.
        }
    }

    /** Удаляет незавершённый staging при отказе или отмене (ТЗ §7.5). */
    public int cleanStaging() {
        int removed = 0;
        try {
            if (!Files.isDirectory(root)) {
                return 0;
            }
            try (var stream = Files.list(root)) {
                List<Path> stale = new ArrayList<>();
                stream.filter(p -> p.getFileName().toString().startsWith(STAGING_PREFIX))
                        .forEach(stale::add);
                for (Path path : stale) {
                    deleteRecursively(path);
                    removed++;
                }
            }
        } catch (IOException ignored) {
            // Очистка best effort.
        }
        return removed;
    }

    private static String shortFingerprint(String fingerprint) {
        if (fingerprint == null || fingerprint.length() < 16) {
            return "—";
        }
        return fingerprint.substring(0, 8) + "…" + fingerprint.substring(fingerprint.length() - 8);
    }

    private static String hashFile(Path path) {
        try {
            return Hashing.sha256Hex(path, Limits.MAX_ARCHIVE_FILE_BYTES);
        } catch (IOException e) {
            return "";
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            deleteRecursively(path);
        } catch (IOException ignored) {
            // Очистка не должна ронять операцию.
        }
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (var stream = Files.walk(path)) {
            List<Path> all = new ArrayList<>();
            stream.forEach(all::add);
            all.sort(Comparator.reverseOrder());
            for (Path item : all) {
                Files.deleteIfExists(item);
            }
        }
    }
}

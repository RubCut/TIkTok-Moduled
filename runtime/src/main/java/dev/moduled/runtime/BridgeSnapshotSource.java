package dev.moduled.runtime;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import dev.moduled.core.BridgeContract;
import dev.moduled.core.ConfigValidator;
import dev.moduled.core.Hashing;
import dev.moduled.core.ManifestValidator;
import dev.moduled.core.ModuleManifest;
import dev.moduled.core.ModulePaths;
import dev.moduled.core.Result;
import dev.moduled.core.Snapshot;
import dev.moduled.core.SnapshotCodec;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Получение снимка через защищённый мост менеджера (ТЗ §20.1, §20.2).
 *
 * <p>Метаданные передаются Bundle'ом, а DEX и конфиги — файловыми
 * дескрипторами: большой Binder-payload запрещён. Каждый файл проверяется по
 * SHA-256 из снимка; несовпадение блокирует модуль, а не весь запуск (RUN-07).</p>
 *
 * <p>Сетевые операции в этом пути отсутствуют (RUN-03): мост читает локальное
 * хранилище менеджера.</p>
 */
public final class BridgeSnapshotSource implements SnapshotSource {

    private final Context hostContext;
    private final File storageRoot;
    private final RuntimeLog log;
    private final String hostPackage;
    private final String processName;

    public BridgeSnapshotSource(Context hostContext, File storageRoot, RuntimeLog log,
                                String hostPackage, String processName) {
        this.hostContext = hostContext;
        this.storageRoot = storageRoot;
        this.log = log;
        this.hostPackage = hostPackage;
        this.processName = processName;
    }

    @Override
    public Result<SnapshotData> load(boolean safeMode) {
        long startedAt = System.currentTimeMillis();
        log.log(RuntimeEvent.SNAPSHOT_REQUESTED, null,
                "Requesting snapshot through bridge " + BridgeContract.AUTHORITY);
        ContentResolver resolver = hostContext.getContentResolver();
        Bundle request = new Bundle();
        request.putString(BridgeContract.KEY_RUNTIME_VERSION, RuntimeVersion.VERSION);
        request.putString(BridgeContract.KEY_PROCESS_NAME, processName);

        Bundle response;
        try {
            response = resolver.call(Uri.parse("content://" + BridgeContract.AUTHORITY),
                    BridgeContract.METHOD_GET_SNAPSHOT, null, request);
        } catch (SecurityException e) {
            return Result.fail("BRIDGE_PERMISSION_DENIED",
                    "Bridge rejected the call: " + e.getMessage());
        } catch (RuntimeException e) {
            return Result.fail("BRIDGE_UNAVAILABLE",
                    "Manager unavailable: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        if (response == null) {
            return Result.fail("BRIDGE_EMPTY_RESPONSE", "Bridge returned an empty response");
        }
        if (!response.getBoolean(BridgeContract.KEY_OK, false)) {
            return Result.fail(response.getString(BridgeContract.KEY_ERROR_CODE, "BRIDGE_REJECTED"),
                    response.getString(BridgeContract.KEY_MESSAGE, "Bridge rejected snapshot request"));
        }
        String json = response.getString(BridgeContract.KEY_SNAPSHOT_JSON);
        Result<Snapshot> decoded = SnapshotCodec.decode(json);
        if (!decoded.isOk()) {
            log.log(RuntimeEvent.SNAPSHOT_REJECTED, null,
                    "Snapshot rejected: " + decoded.errorCode() + " — " + decoded.errorMessage());
            return Result.fail(decoded.errorCode(), decoded.errorMessage());
        }
        Snapshot snapshot = decoded.value();
        boolean stale = response.getBoolean(BridgeContract.KEY_STALE, false);

        List<ResolvedModule> modules = new ArrayList<>();
        for (Snapshot.ModuleEntry entry : snapshot.activeSortedById()) {
            if (safeMode) {
                break;
            }
            Result<ResolvedModule> prepared = prepare(entry, snapshot.generation);
            if (prepared.isOk()) {
                modules.add(prepared.value());
            } else {
                // RUN-07: ошибка одного пакета не останавливает остальные.
                log.log(RuntimeEvent.MODULE_ERROR, entry.id,
                        "Package not prepared: " + prepared.errorCode()
                                + " — " + prepared.errorMessage());
            }
        }

        cacheSnapshot(json, snapshot);
        long elapsed = System.currentTimeMillis() - startedAt;
        log.log(RuntimeEvent.SNAPSHOT_IMPORTED, null,
                "Snapshot generation " + snapshot.generation + " imported in " + elapsed
                        + " ms; modules prepared: " + modules.size());
        if (stale) {
            log.log(RuntimeEvent.SNAPSHOT_STALE, null,
                    "Manager reported a stale snapshot (age "
                            + (System.currentTimeMillis() - snapshot.createdWallMs) + " ms)");
        }
        return Result.ok(new SnapshotData(snapshot, modules, stale,
                System.currentTimeMillis(), "bridge:" + BridgeContract.AUTHORITY, safeMode));
    }

    private Result<ResolvedModule> prepare(Snapshot.ModuleEntry entry, long generation) {
        Result<File> dexResult = fetchDex(entry);
        if (!dexResult.isOk()) {
            return Result.fail(dexResult.errorCode(), dexResult.errorMessage());
        }
        Result<byte[]> configResult = fetchConfig(entry);
        if (!configResult.isOk()) {
            return Result.fail(configResult.errorCode(), configResult.errorMessage());
        }
        byte[] configBytes = configResult.value();
        Result<ModuleManifest> manifestResult = fetchManifest(entry);
        if (!manifestResult.isOk()) {
            return Result.fail(manifestResult.errorCode(), manifestResult.errorMessage());
        }
        ModuleManifest manifest = manifestResult.value();
        if (!entry.id.equals(manifest.id) || manifest.versionCode != entry.versionCode) {
            return Result.fail("MODULE_VERSION_MISMATCH",
                    "Module " + entry.id + " manifest has versionCode " + manifest.versionCode
                            + "; snapshot expects " + entry.versionCode);
        }
        Result<Void> configSaved = dev.moduled.core.AtomicFile.write(
                ModulePaths.configFile(storageRoot.toPath(), entry.id).value(), configBytes);
        if (!configSaved.isOk()) {
            return Result.fail(configSaved.errorCode(), configSaved.errorMessage());
        }
        return Result.ok(new ResolvedModule(manifest, dexResult.value(), entry.dexSha256,
                configBytes, entry.configSha256, generation));
    }

    private Result<File> fetchDex(Snapshot.ModuleEntry entry) {
        Result<File> local = ModulePaths.dexFile(storageRoot.toPath(), entry.id)
                .isOk()
                ? Result.ok(ModulePaths.dexFile(storageRoot.toPath(), entry.id).value().toFile())
                : Result.fail("PATH_BAD_ID", "Invalid module ID: " + entry.id);
        if (!local.isOk()) {
            return local;
        }
        File existing = local.value();
        try {
            if (existing.isFile()) {
                if (Hashing.sha256Hex(existing.toPath(), dev.moduled.core.Limits.MAX_DEX_BYTES)
                        .equalsIgnoreCase(entry.dexSha256)) {
                    if (!existing.setWritable(false, false)) {
                        return Result.fail("DEX_NOT_READ_ONLY", "Cannot protect cached DEX: " + existing);
                    }
                    log.log(RuntimeEvent.MODULE_COPIED_TO_SNAPSHOT, entry.id,
                            "DEX already in private storage; hash matches");
                    return Result.ok(existing);
                }
                // Файл остался от прошлой версии: делаем его записываемым для замены.
                //noinspection ResultOfMethodCallIgnored
                existing.setWritable(true, true);
            }
        } catch (IOException e) {
            log.log(RuntimeEvent.MODULE_ERROR, entry.id,
                    "Could not read local DEX: " + e.getMessage());
        }

        ContentResolver resolver = hostContext.getContentResolver();
        Uri uri = Uri.parse(BridgeContract.dexUri(entry.id));
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) {
                return Result.fail("BRIDGE_NO_DEX", "Bridge did not provide DEX for " + entry.id);
            }
            DexImporter importer = new DexImporter(storageRoot);
            return importer.importDex(entry.id, entry.dexSha256, in);
        } catch (SecurityException e) {
            return Result.fail("BRIDGE_PERMISSION_DENIED",
                    "Bridge denied reading DEX for " + entry.id + ": " + e.getMessage());
        } catch (IOException | RuntimeException e) {
            return Result.fail("BRIDGE_DEX_FAILED",
                    "Could not fetch DEX for " + entry.id + ": " + e);
        }
    }

    private Result<byte[]> fetchConfig(Snapshot.ModuleEntry entry) {
        ContentResolver resolver = hostContext.getContentResolver();
        Uri uri = Uri.parse(BridgeContract.configUri(entry.id));
        byte[] data;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) {
                // Отсутствие конфига допустимо: пустой файл валиден (CFG-02).
                data = new byte[0];
            } else {
                data = readLimited(in, dev.moduled.core.Limits.MAX_CONFIG_BYTES);
            }
        } catch (SecurityException e) {
            return Result.fail("BRIDGE_PERMISSION_DENIED",
                    "Bridge denied reading config for " + entry.id + ": " + e.getMessage());
        } catch (IOException | RuntimeException e) {
            // Конфиг мог отсутствовать у модуля, который его не использует.
            data = new byte[0];
        }
        Result<Void> valid = ConfigValidator.validate(data);
        if (!valid.isOk()) {
            return Result.fail(valid.errorCode(),
                    "Config for " + entry.id + " rejected: " + valid.errorMessage());
        }
        String actualHash = Hashing.sha256Hex(data);
        if (!actualHash.equalsIgnoreCase(entry.configSha256)) {
            return Result.fail("CONFIG_HASH_MISMATCH",
                    "Config hash for " + entry.id + " does not match snapshot: expected "
                            + entry.configSha256 + ", received " + actualHash);
        }
        return Result.ok(data);
    }

    private Result<ModuleManifest> fetchManifest(Snapshot.ModuleEntry entry) {
        String moduleId = entry.id;
        Result<java.nio.file.Path> path = ModulePaths.descriptorFile(storageRoot.toPath(), moduleId);
        if (!path.isOk()) {
            return Result.fail(path.errorCode(), path.errorMessage());
        }
        try (InputStream in = hostContext.getContentResolver().openInputStream(
                Uri.parse(BridgeContract.manifestUri(moduleId)))) {
            if (in == null) {
                return Result.fail("MANIFEST_MISSING", "Bridge provided no manifest for " + moduleId);
            }
            byte[] bytes = readLimited(in, dev.moduled.core.Limits.MAX_DESCRIPTOR_BYTES);
            Result<ModuleManifest> manifest = ManifestValidator.validate(bytes);
            if (!manifest.isOk()) {
                return manifest;
            }
            if (!moduleId.equals(manifest.value().id)) {
                return Result.fail("MODULE_ID_MISMATCH", "Bridge manifest ID does not match " + moduleId);
            }
            if (manifest.value().versionCode != entry.versionCode) {
                return Result.fail("MODULE_VERSION_MISMATCH", "Bridge manifest version does not match snapshot for " + moduleId);
            }
            Result<Void> saved = dev.moduled.core.AtomicFile.write(path.value(), bytes);
            return saved.isOk() ? manifest : Result.fail(saved.errorCode(), saved.errorMessage());
        } catch (IOException | RuntimeException e) {
            return Result.fail("MANIFEST_UNREADABLE",
                    "Could not read manifest for " + moduleId + ": " + e.getMessage());
        }
    }

    private void cacheSnapshot(String json, Snapshot snapshot) {
        try {
            java.nio.file.Path active = ModulePaths.activeSnapshot(storageRoot.toPath());
            dev.moduled.core.AtomicFile.write(active, json.getBytes(StandardCharsets.UTF_8));
            log.log(RuntimeEvent.SNAPSHOT_IMPORTED, null,
                    "Snapshot generation " + snapshot.generation + " saved locally as a fallback");
        } catch (RuntimeException e) {
            log.log(RuntimeEvent.SNAPSHOT_REJECTED, null,
                    "Could not save fallback snapshot: " + e.getMessage());
        }
    }

    private static byte[] readLimited(InputStream in, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > limit) {
                throw new IOException("Config exceeds " + limit + " bytes");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}

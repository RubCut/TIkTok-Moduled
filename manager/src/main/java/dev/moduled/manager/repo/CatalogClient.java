package dev.moduled.manager.repo;

import dev.moduled.core.ArchiveValidator;
import dev.moduled.core.CatalogIndex;
import dev.moduled.core.Hashing;
import dev.moduled.core.Limits;
import dev.moduled.core.ModuleManifest;
import dev.moduled.core.RemoteDescriptor;
import dev.moduled.core.Result;
import dev.moduled.core.UrlPolicy;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Клиент каталога и репозиториев (ТЗ §13.1, §13.2).
 *
 * <p>Порядок установки из репозитория: скачать descriptor → скачать архив во
 * временный файл → проверить SHA-256 точных байтов → сравнить общие значимые
 * поля descriptor и манифеста архива → проверить пакет → передать в хранилище.
 * Скачанный код не исполняется до установки и явного включения (§13.2).</p>
 */
public final class CatalogClient {

    /** Таймаут по умолчанию: 15 секунд на соединение и чтение (§13.2). */
    public static final int DEFAULT_TIMEOUT_MS = 15_000;

    private final HttpFetcher fetcher;
    private final int timeoutMs;

    public CatalogClient(HttpFetcher fetcher) {
        this(fetcher, DEFAULT_TIMEOUT_MS);
    }

    public CatalogClient(HttpFetcher fetcher, int timeoutMs) {
        this.fetcher = fetcher;
        this.timeoutMs = timeoutMs;
    }

    public Result<CatalogIndex> fetchCatalog(String url, boolean[] cancel) {
        return fetchCatalog(url, cancel, null);
    }

    public Result<CatalogIndex> fetchCatalog(String url, AtomicBoolean cancel) {
        return fetchCatalog(url, null, cancel);
    }

    private Result<CatalogIndex> fetchCatalog(String url, boolean[] legacyCancel,
                                              AtomicBoolean atomicCancel) {
        Result<Void> policy = UrlPolicy.check(url);
        if (!policy.isOk()) {
            return Result.fail(policy.errorCode(), policy.errorMessage());
        }
        byte[] data;
        try {
            data = fetch(OfficialRepository.isOfficial(url) ? OfficialRepository.PRESENTATION_URL : url,
                    Limits.MAX_CATALOG_BYTES, legacyCancel, atomicCancel);
        } catch (IOException e) {
            if (isCancelled(legacyCancel, atomicCancel)) {
                return Result.fail("CATALOG_CANCELLED", "Catalog refresh cancelled");
            }
            return Result.fail("CATALOG_FETCH_FAILED", "Could not fetch catalog: " + e.getMessage());
        }
        if (isCancelled(legacyCancel, atomicCancel)) {
            return Result.fail("CATALOG_CANCELLED", "Catalog refresh cancelled");
        }
        Result<CatalogIndex> index = CatalogIndex.validate(data);
        if (!index.isOk()) {
            return Result.fail(index.errorCode(), index.errorMessage());
        }
        return index;
    }

    public Result<RemoteDescriptor> fetchDescriptor(String url, boolean[] cancel) {
        return fetchDescriptor(url, cancel, null);
    }

    public Result<RemoteDescriptor> fetchDescriptor(String url, AtomicBoolean cancel) {
        return fetchDescriptor(url, null, cancel);
    }

    private Result<RemoteDescriptor> fetchDescriptor(String url, boolean[] legacyCancel,
                                                     AtomicBoolean atomicCancel) {
        Result<Void> policy = UrlPolicy.check(url);
        if (!policy.isOk()) {
            return Result.fail(policy.errorCode(), policy.errorMessage());
        }
        byte[] data;
        try {
            data = fetch(url, Limits.MAX_DESCRIPTOR_BYTES, legacyCancel, atomicCancel);
        } catch (IOException e) {
            if (isCancelled(legacyCancel, atomicCancel)) {
                return Result.fail("DESCRIPTOR_CANCELLED", "Download cancelled");
            }
            return Result.fail("DESCRIPTOR_FETCH_FAILED",
                    "Could not fetch descriptor: " + e.getMessage());
        }
        if (isCancelled(legacyCancel, atomicCancel)) {
            return Result.fail("DESCRIPTOR_CANCELLED", "Download cancelled");
        }
        return RemoteDescriptor.validate(data);
    }

    /**
     * Скачивает архив модуля во временный файл и проверяет его до установки.
     *
     * @param descriptor авторский descriptor с {@code downloadUrl} и {@code archiveSha256}
     * @param tempDir    каталог для временного файла (не каталог исполнения)
     * @param cancel     флаг отмены
     * @return файл архива, готовый к установке, или причина отказа
     */
    public Result<DownloadedModule> downloadModule(RemoteDescriptor descriptor, File tempDir,
                                                   boolean[] cancel) {
        return downloadModule(descriptor, tempDir, cancel, null);
    }

    public Result<DownloadedModule> downloadModule(RemoteDescriptor descriptor, File tempDir,
                                                   AtomicBoolean cancel) {
        return downloadModule(descriptor, tempDir, null, cancel);
    }

    private Result<DownloadedModule> downloadModule(RemoteDescriptor descriptor, File tempDir,
                                                    boolean[] legacyCancel,
                                                    AtomicBoolean atomicCancel) {
        if (descriptor == null) {
            return Result.fail("DOWNLOAD_NO_DESCRIPTOR", "Descriptor missing");
        }
        Result<Void> policy = UrlPolicy.check(descriptor.downloadUrl);
        if (!policy.isOk()) {
            return Result.fail(policy.errorCode(), policy.errorMessage());
        }
        if (!tempDir.isDirectory() && !tempDir.mkdirs()) {
            return Result.fail("DOWNLOAD_NO_TEMP_DIR",
                    "Could not create temporary directory: " + tempDir);
        }
        File target = new File(tempDir, "download-" + descriptor.manifest.id + '-'
                + System.currentTimeMillis() + ".zip");
        long written;
        try {
            written = fetchToFile(descriptor.downloadUrl, target, legacyCancel, atomicCancel);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            if (isCancelled(legacyCancel, atomicCancel)) {
                return Result.fail("DOWNLOAD_CANCELLED", "Download cancelled by user");
            }
            return Result.fail("DOWNLOAD_FAILED", "Download failed: " + e.getMessage());
        }
        if (isCancelled(legacyCancel, atomicCancel)) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            return Result.fail("DOWNLOAD_CANCELLED", "Download cancelled by user");
        }
        String actualHash;
        try {
            actualHash = Hashing.sha256Hex(target.toPath(), Limits.MAX_DOWNLOAD_BYTES);
        } catch (IOException e) {
            return Result.fail("DOWNLOAD_UNREADABLE", "Could not read downloaded file: " + e.getMessage());
        }
        if (isCancelled(legacyCancel, atomicCancel)) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            return Result.fail("DOWNLOAD_CANCELLED", "Download cancelled by user");
        }
        if (!actualHash.equalsIgnoreCase(descriptor.archiveSha256)) {
            // §13.2: подмена архива — отказ до установки.
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            return Result.fail("DOWNLOAD_HASH_MISMATCH",
                    "Archive SHA-256 mismatch: expected " + descriptor.archiveSha256
                            + ", received " + actualHash + ". Installation cancelled.");
        }
        Result<ModuleManifest> archiveManifest = ArchiveValidator.validateModulePackage(target.toPath());
        if (!archiveManifest.isOk()) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            return Result.fail(archiveManifest.errorCode(),
                    "Downloaded package failed verification: " + archiveManifest.errorMessage());
        }
        Result<Void> match = RemoteDescriptor.matchesArchiveManifest(descriptor, archiveManifest.value());
        if (!match.isOk()) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            return Result.fail(match.errorCode(), match.errorMessage());
        }
        if (isCancelled(legacyCancel, atomicCancel)) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            return Result.fail("DOWNLOAD_CANCELLED", "Download cancelled by user");
        }
        return Result.ok(new DownloadedModule(target, descriptor, archiveManifest.value(),
                actualHash, written));
    }

    private byte[] fetch(String url, long maxBytes, boolean[] legacyCancel,
                         AtomicBoolean atomicCancel) throws IOException {
        if (atomicCancel != null) {
            return fetcher.fetch(url, maxBytes, timeoutMs, UrlPolicy.MAX_REDIRECTS, atomicCancel);
        }
        return fetcher.fetch(url, maxBytes, timeoutMs, UrlPolicy.MAX_REDIRECTS, legacyCancel);
    }

    private long fetchToFile(String url, File target, boolean[] legacyCancel,
                             AtomicBoolean atomicCancel) throws IOException {
        if (atomicCancel != null) {
            return fetcher.fetchToFile(url, target, Limits.MAX_DOWNLOAD_BYTES, timeoutMs,
                    UrlPolicy.MAX_REDIRECTS, atomicCancel);
        }
        return fetcher.fetchToFile(url, target, Limits.MAX_DOWNLOAD_BYTES, timeoutMs,
                UrlPolicy.MAX_REDIRECTS, legacyCancel);
    }

    private static boolean isCancelled(boolean[] legacyCancel, AtomicBoolean atomicCancel) {
        return atomicCancel != null ? atomicCancel.get()
                : legacyCancel != null && legacyCancel.length > 0 && legacyCancel[0];
    }

    /** Скачанный и проверенный архив, готовый к установке. */
    public static final class DownloadedModule {
        public final File archive;
        public final RemoteDescriptor descriptor;
        public final ModuleManifest manifest;
        public final String archiveSha256;
        public final long sizeBytes;

        DownloadedModule(File archive, RemoteDescriptor descriptor, ModuleManifest manifest,
                         String archiveSha256, long sizeBytes) {
            this.archive = archive;
            this.descriptor = descriptor;
            this.manifest = manifest;
            this.archiveSha256 = archiveSha256;
            this.sizeBytes = sizeBytes;
        }
    }
}

package dev.moduled.runtime;

import dev.moduled.core.DexValidator;
import dev.moduled.core.Hashing;
import dev.moduled.core.Limits;
import dev.moduled.core.ModulePaths;
import dev.moduled.core.Result;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Импорт DEX в private storage хоста (ТЗ §5.2, §14.2).
 *
 * <p>Порядок: временный файл → проверка SHA-256 и заголовка DEX → атомарная
 * публикация → перевод в read-only. Для Android 14 при {@code targetSdk} 34+
 * динамически загружаемый файл обязан быть read-only, иначе загрузка запрещена
 * системой; порядок создания и проверки тестируется отдельно.</p>
 */
public final class DexImporter {

    private final File targetDirectory;

    public DexImporter(File targetDirectory) {
        this.targetDirectory = targetDirectory;
    }

    /**
     * Импортирует DEX из потока.
     *
     * @param moduleId         ID модуля (валидированный)
     * @param expectedSha256   SHA-256 из снимка
     * @param input            поток байтов DEX
     * @return файл в private storage или причина отказа
     */
    public Result<File> importDex(String moduleId, String expectedSha256, InputStream input) {
        Result<Path> targetPath = ModulePaths.dexFile(targetDirectory.toPath(), moduleId);
        if (!targetPath.isOk()) {
            return Result.fail(targetPath.errorCode(), targetPath.errorMessage());
        }
        if (!Hashing.isSha256Hex(expectedSha256)) {
            return Result.fail("DEX_BAD_EXPECTED_HASH",
                    "Snapshot hash for " + moduleId + " is not a SHA-256 value");
        }
        Path target = targetPath.value();
        Path temp = target.resolveSibling(target.getFileName() + ".importing");
        try {
            Files.createDirectories(target.getParent());
            long copied = Files.copy(input, temp,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            if (copied > Limits.MAX_DEX_BYTES) {
                Files.deleteIfExists(temp);
                return Result.fail("DEX_TOO_LARGE",
                        "DEX of " + moduleId + " exceeds " + Limits.MAX_DEX_BYTES);
            }
            String actualHash = Hashing.sha256Hex(temp, Limits.MAX_DEX_BYTES);
            if (!actualHash.equalsIgnoreCase(expectedSha256)) {
                Files.deleteIfExists(temp);
                return Result.fail("DEX_HASH_MISMATCH",
                        "DEX hash mismatch for " + moduleId + ": expected " + expectedSha256
                                + ", got " + actualHash);
            }
            Result<Void> dexCheck = DexValidator.validateFile(temp);
            if (!dexCheck.isOk()) {
                Files.deleteIfExists(temp);
                return Result.fail(dexCheck.errorCode(), dexCheck.errorMessage());
            }
            try (FileChannel channel = FileChannel.open(temp, java.nio.file.StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            syncParent(target.getParent());
            // Read-only до загрузки: требование Android 14+ (ТЗ §14.2 [S3]).
            File targetFile = target.toFile();
            boolean writable = targetFile.setWritable(false, true);
            if (!writable && targetFile.canWrite()) {
                return Result.fail("DEX_NOT_READ_ONLY",
                        "DEX file could not be made read-only: " + target);
            }
            return Result.ok(targetFile);
        } catch (IOException e) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // очистка временного файла не критична
            }
            return Result.fail("DEX_IMPORT_FAILED", "Cannot import DEX for " + moduleId + ": " + e);
        }
    }

    private static void syncParent(Path parent) {
        try (FileChannel channel = FileChannel.open(parent)) {
            channel.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Some Android filesystems do not allow opening a directory as a channel.
        }
    }
}

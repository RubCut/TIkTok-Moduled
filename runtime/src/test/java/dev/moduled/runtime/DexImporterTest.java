package dev.moduled.runtime;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import dev.moduled.core.Hashing;
import dev.moduled.core.ModulePaths;
import dev.moduled.core.Result;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class DexImporterTest {

    private static final String MODULE_ID = "test.module";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void importsValidDexAndPublishesCompleteFile() throws Exception {
        File root = folder.newFolder("storage");
        byte[] dex = TestDex.validHeader();

        Result<File> result = new DexImporter(root).importDex(MODULE_ID,
                Hashing.sha256Hex(dex), new ByteArrayInputStream(dex));

        assertTrue(result.errorMessage(), result.isOk());
        assertArrayEquals(dex, Files.readAllBytes(result.value().toPath()));
        assertFalse(new File(result.value().getParentFile(), "classes.dex.importing").exists());
    }

    @Test
    public void hashMismatchLeavesPreviouslyPublishedDexUntouched() throws Exception {
        File root = folder.newFolder("storage");
        byte[] previous = TestDex.validHeader();
        byte[] incoming = TestDex.validHeader();
        incoming[20] = 1;
        File target = ModulePaths.dexFile(root.toPath(), MODULE_ID).value().toFile();
        Files.createDirectories(target.toPath().getParent());
        Files.write(target.toPath(), previous);

        Result<File> result = new DexImporter(root).importDex(MODULE_ID, "0".repeat(64),
                new ByteArrayInputStream(incoming));

        assertFalse(result.isOk());
        assertEquals("DEX_HASH_MISMATCH", result.errorCode());
        assertArrayEquals(previous, Files.readAllBytes(target.toPath()));
        assertFalse(new File(target.getParentFile(), "classes.dex.importing").exists());
    }

    @Test
    public void invalidDexLeavesPreviouslyPublishedDexUntouched() throws Exception {
        File root = folder.newFolder("invalid-storage");
        byte[] previous = TestDex.validHeader();
        byte[] invalid = TestDex.validHeader();
        invalid[0] = 'x';
        File target = ModulePaths.dexFile(root.toPath(), MODULE_ID).value().toFile();
        Files.createDirectories(target.toPath().getParent());
        Files.write(target.toPath(), previous);

        Result<File> result = new DexImporter(root).importDex(MODULE_ID, Hashing.sha256Hex(invalid),
                new ByteArrayInputStream(invalid));

        assertFalse(result.isOk());
        assertEquals("DEX_BAD_MAGIC", result.errorCode());
        assertArrayEquals(previous, Files.readAllBytes(target.toPath()));
        assertFalse(new File(target.getParentFile(), "classes.dex.importing").exists());
    }
}

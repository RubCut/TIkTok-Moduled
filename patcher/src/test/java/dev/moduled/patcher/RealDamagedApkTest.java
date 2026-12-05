package dev.moduled.patcher;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import dev.moduled.core.Hashing;
import dev.moduled.core.Limits;
import dev.moduled.core.Result;
import java.io.File;
import org.junit.Test;

/** Optional regression against the actual damaged user input, never rewritten. */
public class RealDamagedApkTest {
    @Test public void rejectsUnreadableResourcesBeforePatching() throws Exception {
        String path = System.getenv("TMODULED_VERIFY_DAMAGED_APK");
        assumeTrue("Set TMODULED_VERIFY_DAMAGED_APK", path != null);
        File input = new File(path);
        String before = Hashing.sha256Hex(input.toPath(), Limits.MAX_APK_FILE_BYTES);
        Result<ApkAnalysis> result = ApkAnalyzer.analyze(input);
        assertFalse("Damaged APK must not be presented as patchable", result.isOk());
        assertEquals("APK_ENTRY_CORRUPT", result.errorCode());
        assertTrue(result.errorMessage(), result.errorMessage().contains("resources.arsc"));
        assertEquals(before, Hashing.sha256Hex(input.toPath(), Limits.MAX_APK_FILE_BYTES));
        System.out.println("Rejected damaged source: " + result.errorCode() + ": " + result.errorMessage());
    }
}

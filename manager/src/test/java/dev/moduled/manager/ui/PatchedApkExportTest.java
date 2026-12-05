package dev.moduled.manager.ui;

import static org.junit.Assert.*;

import dev.moduled.core.Hashing;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class PatchedApkExportTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void exportsByteIdenticalApkAndPreservesTheOriginal() throws Exception {
        byte[] bytes = new byte[1024 * 1024 + 13];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) (i * 31);
        File source = folder.newFile("patched.apk");
        Files.write(source.toPath(), bytes);
        ByteArrayOutputStream destination = new ByteArrayOutputStream();
        PatchedApkExport.copy(source, bytes.length, Hashing.sha256Hex(bytes), destination);
        assertArrayEquals(bytes, destination.toByteArray());
        assertArrayEquals(bytes, Files.readAllBytes(source.toPath()));
    }

    @Test public void rejectsSameSizeFileChangedSincePatching() throws Exception {
        File source = folder.newFile("changed.apk");
        Files.write(source.toPath(), new byte[] {1, 2, 4});
        IOException error = assertThrows(IOException.class, () -> PatchedApkExport.copy(source,
                3, Hashing.sha256Hex(new byte[] {1, 2, 3}), new ByteArrayOutputStream()));
        assertTrue(error.getMessage().contains("changed"));
        assertTrue(source.isFile());
    }

    @Test public void rejectsTruncatedSource() throws Exception {
        File source = folder.newFile("short.apk");
        Files.write(source.toPath(), new byte[] {1, 2});
        IOException error = assertThrows(IOException.class, () -> PatchedApkExport.copy(source,
                3, Hashing.sha256Hex(new byte[] {1, 2, 3}), new ByteArrayOutputStream()));
        assertTrue(error.getMessage().contains("ended early"));
    }

    @Test public void destinationFailureDoesNotRemoveTheOriginal() throws Exception {
        File source = folder.newFile("preserved.apk");
        byte[] bytes = {1, 2, 3};
        Files.write(source.toPath(), bytes);
        OutputStream broken = new OutputStream() {
            @Override public void write(int value) throws IOException { throw new IOException("No space"); }
        };
        assertThrows(IOException.class, () -> PatchedApkExport.copy(source, bytes.length,
                Hashing.sha256Hex(bytes), broken));
        assertArrayEquals(bytes, Files.readAllBytes(source.toPath()));
    }

    @Test public void recoversTheRecordedRejectedApkWithoutRepatching() throws Exception {
        File directory = folder.newFolder("out");
        File apk = new File(directory, "com.zhiliaoapp.musically-tmoduled-v48.1.3.apk");
        byte[] rejectedApk = {1, 2, 3};
        Files.write(apk.toPath(), rejectedApk);
        File report = folder.newFile("last-patch-report.txt");
        Files.write(report.toPath(), ("=== Patch result ===\nFile: " + apk.getAbsolutePath() + "\n")
                .getBytes(StandardCharsets.UTF_8));
        assertEquals(apk.getCanonicalFile(), PatchedApkExport.findPrevious(report,
                Collections.singletonList(directory)));
        assertArrayEquals(rejectedApk, Files.readAllBytes(apk.toPath()));
    }

    @Test public void neverExportsAnUnrelatedFileNamedInTheReport() throws Exception {
        File directory = folder.newFolder("outputs");
        File unrelated = folder.newFile("outside.apk");
        Files.write(unrelated.toPath(), new byte[] {1});
        File report = folder.newFile("untrusted-report.txt");
        Files.write(report.toPath(), ("File: " + unrelated.getAbsolutePath() + "\n")
                .getBytes(StandardCharsets.UTF_8));
        assertNull(PatchedApkExport.findPrevious(report, Collections.singletonList(directory)));
    }

    @Test public void findsExistingNamedPatchWhenTheReportIsMissing() throws Exception {
        File directory = folder.newFolder("fallback");
        File apk = new File(directory, "com.zhiliaoapp.musically-tmoduled-v48.1.3.apk");
        Files.write(apk.toPath(), new byte[] {1, 2, 3});
        assertEquals(apk, PatchedApkExport.findPrevious(new File(folder.getRoot(), "missing.txt"),
                Collections.singletonList(directory)));
        assertTrue(apk.delete());
        assertNull(PatchedApkExport.findPrevious(new File(folder.getRoot(), "missing.txt"),
                Collections.singletonList(directory)));
    }

    @Test public void recoversAndExportsTheCompleteApkSetByteForByte() throws Exception {
        File directory = folder.newFolder("bundle-outputs");
        File bundle = new File(directory, "com.example-tmoduled-v48.1.3.apks");
        byte[] bytes = {1, 2, 3, 4, 5};
        Files.write(bundle.toPath(), bytes);
        File report = new File(folder.getRoot(), "missing-report.txt");
        assertEquals(bundle, PatchedApkExport.findPrevious(report, Collections.singletonList(directory)));
        ByteArrayOutputStream destination = new ByteArrayOutputStream();
        PatchedApkExport.copy(bundle, bytes.length, Hashing.sha256Hex(bytes), destination);
        assertArrayEquals(bytes, destination.toByteArray());
        assertEquals("application/zip", PatchedApkExport.mimeType(bundle));
    }
}

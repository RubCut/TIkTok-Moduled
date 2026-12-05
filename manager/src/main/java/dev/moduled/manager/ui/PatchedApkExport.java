package dev.moduled.manager.ui;

import dev.moduled.core.Hashing;
import dev.moduled.core.Limits;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

/** Streams the exact patch result to a user-selected document without loading it into memory. */
final class PatchedApkExport {
    static final String MIME_TYPE = "application/vnd.android.package-archive";

    static String mimeType(File file) {
        return file.getName().endsWith(".apks") ? "application/zip" : MIME_TYPE;
    }

    private PatchedApkExport() { }

    /** Recovers existing results, including a rejected APK, without repatching or modifying it. */
    static File findPrevious(File report, List<File> directories) throws IOException {
        if (report.isFile() && report.length() <= 1024 * 1024) {
            for (String line : Files.readAllLines(report.toPath(), StandardCharsets.UTF_8)) {
                if (!line.startsWith("File: ")) continue;
                File recorded = new File(line.substring(6)).getCanonicalFile();
                for (File directory : directories) {
                    if (directory != null && directory.getCanonicalFile().equals(recorded.getParentFile())
                            && isApk(recorded)) return recorded;
                }
                break;
            }
        }
        File latest = null;
        for (File directory : directories) {
            File[] files = directory == null ? null : directory.listFiles();
            if (files == null) continue;
            for (File file : files) {
                if (!file.getName().contains("-tmoduled-v") || !isApk(file)) continue;
                if (!directory.getCanonicalFile().equals(file.getCanonicalFile().getParentFile())) continue;
                if (latest == null || file.lastModified() > latest.lastModified()) latest = file;
            }
        }
        return latest;
    }

    private static boolean isApk(File file) {
        return file.isFile() && (file.getName().endsWith(".apk") || file.getName().endsWith(".apks"))
                && file.length() > 0 && file.length() <= Limits.MAX_APK_SET_FILE_BYTES;
    }

    static void copy(File source, long size, String sha256, OutputStream output) throws IOException {
        if (source == null || !source.isFile() || !Hashing.isSha256Hex(sha256)) {
            throw new IOException("The patched APK is no longer available");
        }
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        try (DigestInputStream input = new DigestInputStream(new FileInputStream(source), digest)) {
            DocumentCopySupport.copy(input, output, size, Limits.MAX_APK_SET_FILE_BYTES);
        }
        byte[] hash = digest.digest();
        for (int i = 0; i < hash.length; i++) {
            int expected = Character.digit(sha256.charAt(i * 2), 16) * 16
                    + Character.digit(sha256.charAt(i * 2 + 1), 16);
            if ((hash[i] & 0xff) != expected) {
                throw new IOException("The patched APK changed after verification; patch it again before exporting");
            }
        }
        output.flush();
    }
}

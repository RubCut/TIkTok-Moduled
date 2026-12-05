package dev.moduled.patcher;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import dev.moduled.core.Result;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Пересборка APK обязана быть побайтово точной для нетронутых записей и
 * корректной для изменённых/добавленных — при этом без повторного сжатия.
 */
public class ZipRewriterTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void copiesUntouchedEntriesVerbatimWithoutRecompressing() throws Exception {
        byte[] text = repeatedText(64 * 1024);
        byte[] nativeLib = patterned(96 * 1024);
        Map<String, byte[]> expected = new LinkedHashMap<>();
        expected.put("classes.dex", text);
        expected.put("lib/arm64-v8a/libhook.so", nativeLib);
        expected.put("assets/empty.txt", new byte[0]);
        File source = buildZip("source.zip", expected, ZipEntry.DEFLATED);

        long sourceCompressed = compressedSize(source, "lib/arm64-v8a/libhook.so");

        File target = folder.newFile("rewritten.apk");
        Result<Void> rewritten = ZipRewriter.rewrite(source, target, copyAll());
        assertTrue(rewritten.errorMessage(), rewritten.isOk());

        assertEquals(new ArrayList<>(expected.keySet()), entryNames(target));
        for (Map.Entry<String, byte[]> entry : expected.entrySet()) {
            assertArrayEquals("запись " + entry.getKey(),
                    entry.getValue(), read(target, entry.getKey()));
        }
        // Данные не пересжимались: сжатый размер остался тем же байт в байт.
        assertEquals(sourceCompressed, compressedSize(target, "lib/arm64-v8a/libhook.so"));
    }

    @Test
    public void replacesSkipsAndAddsEntries() throws Exception {
        Map<String, byte[]> sourceEntries = new LinkedHashMap<>();
        sourceEntries.put("AndroidManifest.xml", patterned(4096));
        sourceEntries.put("classes.dex", patterned(8192));
        sourceEntries.put("META-INF/CERT.SF", patterned(512));
        File source = buildZip("source2.zip", sourceEntries, ZipEntry.DEFLATED);

        byte[] newManifest = repeatedText(2048);
        File payload = folder.newFile("hook.so");
        byte[] payloadBytes = patterned(32 * 1024);
        Files.write(payload.toPath(), payloadBytes);

        final List<ZipRewriter.NewEntry> additions = new ArrayList<>();
        additions.add(ZipRewriter.NewEntry.ofBytes("assets/tmoduled/adapter.json",
                ZipEntry.DEFLATED, "{\"schemaVersion\":1}".getBytes(StandardCharsets.UTF_8)));
        additions.add(ZipRewriter.NewEntry.ofFile("lib/arm64-v8a/libhook.so",
                ZipEntry.STORED, payload));

        File target = folder.newFile("rewritten2.apk");
        Result<Void> rewritten = ZipRewriter.rewrite(source, target, new ZipRewriter.Policy() {
            @Override
            public boolean skip(String name) {
                return name.startsWith("META-INF/");
            }

            @Override
            public byte[] replacement(String name) {
                return "AndroidManifest.xml".equals(name) ? newManifest : null;
            }

            @Override
            public List<ZipRewriter.NewEntry> additions() {
                return additions;
            }

            @Override
            public void onEntry(int processed, int total, String name) {
            }
        });
        assertTrue(rewritten.errorMessage(), rewritten.isOk());

        assertEquals(List.of("AndroidManifest.xml", "classes.dex",
                "assets/tmoduled/adapter.json", "lib/arm64-v8a/libhook.so"), entryNames(target));
        assertArrayEquals(newManifest, read(target, "AndroidManifest.xml"));
        assertArrayEquals(patterned(8192), read(target, "classes.dex"));
        assertArrayEquals("{\"schemaVersion\":1}".getBytes(StandardCharsets.UTF_8),
                read(target, "assets/tmoduled/adapter.json"));
        assertArrayEquals(payloadBytes, read(target, "lib/arm64-v8a/libhook.so"));
        try (ZipFile zip = new ZipFile(target)) {
            assertNull(zip.getEntry("META-INF/CERT.SF"));
        }
    }

    @Test
    public void recoversEntryWhoseCatalogCompressedSizeIsShort() throws Exception {
        byte[] content = patterned(48 * 1024);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("classes.dex", repeatedText(1024));
        entries.put("lib/arm64-v8a/libfdk-aac.so", content);
        File source = buildZip("source3.zip", entries, ZipEntry.DEFLATED);
        shortenCentralDirectoryCompressedSize(source, 1, 2);

        File target = folder.newFile("rewritten3.apk");
        Result<Void> rewritten = ZipRewriter.rewrite(source, target, copyAll());
        assertTrue(rewritten.errorMessage(), rewritten.isOk());

        assertArrayEquals(content, read(target, "lib/arm64-v8a/libfdk-aac.so"));
        assertArrayEquals(repeatedText(1024), read(target, "classes.dex"));
    }

    @Test
    public void keepsFileValidWhenEveryEntryIsCopied() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        for (int i = 0; i < 40; i++) {
            entries.put("res/raw/file" + i + ".bin", patterned(1024 * (i + 1)));
        }
        File source = buildZip("source4.zip", entries, ZipEntry.DEFLATED);
        File target = folder.newFile("rewritten4.apk");

        final int[] progress = new int[2];
        Result<Void> rewritten = ZipRewriter.rewrite(source, target, new ZipRewriter.Policy() {
            @Override
            public boolean skip(String name) {
                return false;
            }

            @Override
            public byte[] replacement(String name) {
                return null;
            }

            @Override
            public List<ZipRewriter.NewEntry> additions() {
                return Collections.emptyList();
            }

            @Override
            public void onEntry(int processed, int total, String name) {
                progress[0] = processed;
                progress[1] = total;
            }
        });
        assertTrue(rewritten.errorMessage(), rewritten.isOk());
        assertEquals(new ArrayList<>(entries.keySet()), entryNames(target));
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            assertArrayEquals(entry.getValue(), read(target, entry.getKey()));
        }
        assertEquals(entries.size(), progress[0]);
        assertEquals(entries.size(), progress[1]);
    }

    // --- helpers -------------------------------------------------------------

    @Test public void rejectsCorruptStoredEntryRatherThanSigningItsBytes() throws Exception {
        rejectsCorruptEntry(ZipEntry.STORED);
    }

    @Test public void rejectsCorruptDeflatedEntryWithoutRecompressingIt() throws Exception {
        rejectsCorruptEntry(ZipEntry.DEFLATED);
    }

    private void rejectsCorruptEntry(int method) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("first.txt", repeatedText(512));
        entries.put("resources.arsc", patterned(4096));
        File source = buildZip("corrupt-" + method + ".apk", entries, method);
        byte[] bytes = Files.readAllBytes(source.toPath());
        // Keep the deflate stream readable while making the advertised CRC wrong.
        // Both directory and local header still agree: header-only checks miss this.
        for (int p = 0; p + 46 < bytes.length; p++) {
            boolean local = bytes[p] == 0x50 && bytes[p + 1] == 0x4b && bytes[p + 2] == 3 && bytes[p + 3] == 4;
            boolean central = bytes[p] == 0x50 && bytes[p + 1] == 0x4b && bytes[p + 2] == 1 && bytes[p + 3] == 2;
            if (!local && !central) continue;
            int nameStart = p + (local ? 30 : 46);
            int nameLengthOffset = p + (local ? 26 : 28);
            int length = (bytes[nameLengthOffset] & 255) | (bytes[nameLengthOffset + 1] & 255) << 8;
            if (nameStart + length <= bytes.length && "resources.arsc".equals(
                    new String(bytes, nameStart, length, StandardCharsets.UTF_8))) bytes[p + (local ? 14 : 16)] ^= 0x40;
        }
        Files.write(source.toPath(), bytes);
        Result<Void> result = ZipRewriter.rewrite(source, folder.newFile("rejected-" + method + ".apk"), copyAll());
        assertFalse("Damaged entries must never be blindly copied", result.isOk());
        assertTrue(result.errorMessage(), result.errorMessage().contains("resources.arsc"));
    }

    @Test public void firstEntryAtOffsetZeroHasAValidLocalHeader() throws Exception {
        File source = buildZip("first.apk", Collections.singletonMap("AndroidManifest.xml", patterned(512)), ZipEntry.STORED);
        Result<List<ZipRewriter.EntryLayout>> inspected = ZipRewriter.inspect(source);
        assertTrue(inspected.errorMessage(), inspected.isOk());
        assertEquals(0, inspected.value().get(0).localOffset);
        assertTrue(inspected.value().get(0).dataOffset > 0);
    }

    private ZipRewriter.Policy copyAll() {
        return new ZipRewriter.Policy() {
            @Override
            public boolean skip(String name) {
                return false;
            }

            @Override
            public byte[] replacement(String name) {
                return null;
            }

            @Override
            public List<ZipRewriter.NewEntry> additions() {
                return Collections.emptyList();
            }

            @Override
            public void onEntry(int processed, int total, String name) {
            }
        };
    }

    private File buildZip(String fileName, Map<String, byte[]> entries, int method)
            throws Exception {
        File file = folder.newFile(fileName);
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(file))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                ZipEntry written = new ZipEntry(entry.getKey());
                written.setMethod(method);
                if (method == ZipEntry.STORED) {
                    CRC32 crc = new CRC32();
                    crc.update(entry.getValue());
                    written.setSize(entry.getValue().length);
                    written.setCompressedSize(entry.getValue().length);
                    written.setCrc(crc.getValue());
                }
                out.putNextEntry(written);
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return file;
    }

    private List<String> entryNames(File archive) throws Exception {
        List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(archive)) {
            zip.stream().forEach(entry -> names.add(entry.getName()));
        }
        return names;
    }

    private long compressedSize(File archive, String name) throws Exception {
        try (ZipFile zip = new ZipFile(archive)) {
            return zip.getEntry(name).getCompressedSize();
        }
    }

    private byte[] read(File archive, String name) throws Exception {
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry entry = zip.getEntry(name);
            Result<byte[]> bytes = ZipEntrySupport.read(zip, entry, 16L * 1024 * 1024);
            assertTrue(name + ": " + bytes.errorMessage(), bytes.isOk());
            return bytes.value();
        }
    }

    private static byte[] patterned(int size) {
        byte[] content = new byte[size];
        for (int i = 0; i < size; i++) {
            content[i] = (byte) (i * 17 + 3);
        }
        return content;
    }

    private static byte[] repeatedText(int size) {
        StringBuilder builder = new StringBuilder(size);
        while (builder.length() < size) {
            builder.append("moduled runtime payload; ");
        }
        return builder.substring(0, size).getBytes(StandardCharsets.UTF_8);
    }

    /** Уменьшает compressedSize выбранной записи в центральном каталоге. */
    private void shortenCentralDirectoryCompressedSize(File archive, int index, int delta)
            throws Exception {
        byte[] data = Files.readAllBytes(archive.toPath());
        int eocd = lastSignature(data, 0x06054b50);
        int position = littleEndianInt(data, eocd + 16);
        for (int i = 0; i < index; i++) {
            int nameLength = littleEndianShort(data, position + 28);
            int extraLength = littleEndianShort(data, position + 30);
            int commentLength = littleEndianShort(data, position + 32);
            position += 46 + nameLength + extraLength + commentLength;
        }
        int current = littleEndianInt(data, position + 20);
        putLittleEndianInt(data, position + 20, Math.max(1, current - delta));
        Files.write(archive.toPath(), data);
    }

    private int lastSignature(byte[] data, int signature) {
        for (int i = data.length - 22; i >= 0; i--) {
            if (littleEndianInt(data, i) == signature) {
                return i;
            }
        }
        throw new AssertionError("EOCD не найден");
    }

    private int littleEndianShort(byte[] data, int offset) {
        return (data[offset] & 0xff) | ((data[offset + 1] & 0xff) << 8);
    }

    private int littleEndianInt(byte[] data, int offset) {
        return (data[offset] & 0xff) | ((data[offset + 1] & 0xff) << 8)
                | ((data[offset + 2] & 0xff) << 16) | ((data[offset + 3] & 0xff) << 24);
    }

    private void putLittleEndianInt(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
        data[offset + 2] = (byte) (value >>> 16);
        data[offset + 3] = (byte) (value >>> 24);
    }

}

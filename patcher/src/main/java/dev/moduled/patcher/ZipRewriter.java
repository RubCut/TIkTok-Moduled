package dev.moduled.patcher;

import dev.moduled.core.Result;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Быстрая пересборка APK/ZIP.
 *
 * <p>Главная идея: записи, которые патчер не меняет, копируются «как есть» —
 * уже сжатыми, байт в байт, без распаковки и повторного сжатия. Распаковка и
 * сжатие применяются только к реально изменённым записям (manifest) и к
 * добавленным (runtime DEX, native backend, adapter.json). Для APK на 200–300
 * МБ это разница между десятками секунд (inflate+deflate каждой библиотеки) и
 * секундами (обычное копирование файла).</p>
 *
 * <p>Размеры и CRC берутся из центрального каталога, границы данных записи —
 * из смещений локальных заголовков. Если каталог врёт (типичная поломка
 * «пересобранных» APK), запись пересобирается потоково с дескриптором данных
 * через {@link ZipEntrySupport}, то есть работает тот же механизм совместимого
 * чтения, что и при анализе.</p>
 */
public final class ZipRewriter {

    private static final int LOCAL_SIG = 0x04034b50;
    private static final int CENTRAL_SIG = 0x02014b50;
    private static final int EOCD_SIG = 0x06054b50;
    private static final int DESCRIPTOR_SIG = 0x08074b50;

    private static final int FLAG_DESCRIPTOR = 0x0008;
    private static final int FLAG_ENCRYPTED = 0x0001;

    /**
     * Android-поле «выравнивание данных» в extra локального заголовка
     * (APK alignment field, ID 0xD935). Без него apksig/apksigner не знает
     * требуемое выравнивание: несжатый {@code resources.arsc} и {@code .so}
     * оказываются не выровненными, и установщик Android отказывается разбирать
     * пакет («There was a problem while parsing the package»).
     */
    private static final int ALIGNMENT_EXTRA_ID = 0xd935;
    private static final int ALIGNMENT_EXTRA_MIN_SIZE = 6;
    private static final int ALIGNMENT_UNCOMPRESSED = 4;
    private static final int ALIGNMENT_NATIVE_LIBRARY = 16384;

    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int EOCD_MIN_SIZE = 22;
    private static final int EOCD_SCAN = 64 * 1024;

    private ZipRewriter() {
    }

    /** Новая запись, добавляемая в конец архива. */
    public static final class NewEntry {
        final String name;
        final int method;
        final byte[] bytes;
        final File file;

        private NewEntry(String name, int method, byte[] bytes, File file) {
            this.name = name;
            this.method = method;
            this.bytes = bytes;
            this.file = file;
        }

        public static NewEntry ofBytes(String name, int method, byte[] bytes) {
            return new NewEntry(name, method, bytes, null);
        }

        public static NewEntry ofFile(String name, int method, File file) {
            return new NewEntry(name, method, null, file);
        }
    }

    /**
     * Разметка записи готового APK: где лежат данные и как они сжаты.
     * Нужна проверке структуры ({@link ApkStructureCheck}): выравнивание
     * {@code resources.arsc} и native-библиотек задаётся именно смещением
     * данных относительно начала файла.
     */
    public static final class EntryLayout {
        public final String name;
        public final int method;
        public final long compressedSize;
        public final long uncompressedSize;
        public final long localOffset;
        public final long dataOffset;
        public final int flags;

        EntryLayout(String name, int method, long compressedSize, long uncompressedSize,
                    long localOffset, long dataOffset, int flags) {
            this.name = name;
            this.method = method;
            this.compressedSize = compressedSize;
            this.uncompressedSize = uncompressedSize;
            this.localOffset = localOffset;
            this.dataOffset = dataOffset;
            this.flags = flags;
        }

        public boolean isStored() {
            return method == ZipEntry.STORED;
        }
    }

    /** Читает центральный каталог и локальные заголовки без распаковки данных. */
    public static Result<List<EntryLayout>> inspect(File apk) {
        if (apk == null || !apk.isFile()) {
            return Result.fail("REPACK_FAILED", "APK not found: " + apk);
        }
        try (RandomAccessFile input = new RandomAccessFile(apk, "r")) {
            long length = input.length();
            long eocd = findEndOfCentralDirectory(input, length);
            long centralOffset = readInt(input, eocd + 16) & 0xffffffffL;
            long centralSize = readInt(input, eocd + 12) & 0xffffffffL;
            int count = readShort(input, eocd + 10) & 0xffff;
            if (centralOffset <= 0 || centralOffset + centralSize > length) {
                return Result.fail("REPACK_FAILED",
                        "APK central directory extends beyond the file");
            }
            List<Record> records = readCentralDirectory(input, centralOffset, centralSize, count);
            List<EntryLayout> layouts = new ArrayList<>(records.size());
            for (Record record : records) {
                layouts.add(new EntryLayout(record.name(), record.method, record.csize,
                        record.usize, record.localOffset,
                        record.broken ? -1L : record.dataOffset, record.flags));
            }
            return Result.ok(layouts);
        } catch (IOException e) {
            return Result.fail("REPACK_FAILED",
                    "Could not read APK structure: " + e.getMessage());
        }
    }

    /** Решения патчера по записям исходного APK. */
    public interface Policy {
        /** {@code true} — запись не попадает в результат (старая подпись, лишние ABI, заменённые). */
        boolean skip(String name);

        /** Новое содержимое записи или {@code null}, если копировать как есть. */
        byte[] replacement(String name);

        /** Записи, которые нужно дописать после всех скопированных. */
        List<NewEntry> additions();

        /** Прогресс: сколько записей исходного APK уже обработано. */
        void onEntry(int processed, int total, String name);
    }

    public static Result<Void> rewrite(File source, File target, Policy policy) {
        try (RandomAccessFile input = new RandomAccessFile(source, "r");
             CountingOutputStream out = new CountingOutputStream(new BufferedOutputStream(
                     new FileOutputStream(target), BUFFER_SIZE))) {
            long length = input.length();
            long eocd = findEndOfCentralDirectory(input, length);
            long centralOffset = readInt(input, eocd + 16) & 0xffffffffL;
            long centralSize = readInt(input, eocd + 12) & 0xffffffffL;
            int count = readShort(input, eocd + 10) & 0xffff;
            if (centralOffset == 0xffffffffL || centralSize == 0xffffffffL || count == 0xffff) {
                return Result.fail("REPACK_FAILED",
                        "APK uses ZIP64; this format is not supported by the patcher");
            }
            if (centralOffset <= 0 || centralOffset + centralSize > length) {
                return Result.fail("REPACK_FAILED",
                        "APK central directory extends beyond the file");
            }
            List<Record> records = readCentralDirectory(input, centralOffset, centralSize, count);
            if (records.isEmpty()) {
                return Result.fail("REPACK_FAILED", "APK has no entries");
            }
            List<Record> fileOrder = new ArrayList<>(records);
            fileOrder.sort(Comparator.comparingLong((Record record) -> record.localOffset));
            for (int i = 0; i < fileOrder.size(); i++) {
                Record record = fileOrder.get(i);
                record.entryEnd = i + 1 < fileOrder.size()
                        ? fileOrder.get(i + 1).localOffset : centralOffset;
            }

            List<Written> written = new ArrayList<>(fileOrder.size() + 8);
            int total = fileOrder.size();
            int processed = 0;
            try (ZipFile zip = new ZipFile(source)) {
                byte[] copyBuffer = new byte[BUFFER_SIZE];
                ZipEntrySupport.ExpansionBudget budget = new ZipEntrySupport.ExpansionBudget(
                        ZipEntrySupport.MAX_APK_UNPACKED_BYTES);
                for (Record record : fileOrder) {
                    processed++;
                    String name = record.name();
                    if (policy != null) {
                        policy.onEntry(processed, total, name);
                    }
                    if (policy != null && policy.skip(name)) {
                        continue;
                    }
                    byte[] replacement = policy == null ? null : policy.replacement(name);
                    long offset = out.position();
                    Written entry;
                    if (replacement != null) {
                        entry = writeBytes(out, record, replacement);
                    } else if (record.isCopyable()) {
                        // Header consistency does not prove payload integrity. Verify
                        // the decoded size/CRC before retaining the compressed bytes.
                        Result<Void> verified = ZipEntrySupport.verify(zip, zip.getEntry(name),
                                ZipEntrySupport.MAX_APK_UNPACKED_BYTES, budget);
                        if (!verified.isOk()) {
                            return Result.fail(verified.errorCode(), verified.errorMessage());
                        }
                        entry = writeRaw(out, input, record, copyBuffer);
                    } else {
                        entry = writeStreamed(out, zip, record, budget);
                    }
                    entry.localOffset = offset;
                    written.add(entry);
                }
            }
            if (policy != null && policy.additions() != null) {
                for (NewEntry addition : policy.additions()) {
                    long offset = out.position();
                    Written entry = writeAddition(out, addition);
                    entry.localOffset = offset;
                    written.add(entry);
                }
            }
            long directoryOffset = out.position();
            writeCentralDirectory(out, written);
            writeEndOfCentralDirectory(out, written.size(), out.position() - directoryOffset,
                    directoryOffset);
            out.flush();
            return Result.ok(null);
        } catch (IOException e) {
            return Result.fail("REPACK_FAILED",
                    "APK repack failed: " + e.getClass().getSimpleName()
                            + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
    }

    // --- записи результата ---------------------------------------------------

    private static final class Written {
        int versionMadeBy;
        int versionNeeded;
        int flags;
        int method;
        int time;
        int date;
        long crc;
        long csize;
        long usize;
        byte[] name;
        /** Extra центрального каталога (копируется из источника). */
        byte[] extra = new byte[0];
        /** Extra локального заголовка: только поле выравнивания. */
        byte[] localExtra = new byte[0];
        byte[] comment = new byte[0];
        int internalAttrs;
        long externalAttrs;
        long localOffset;
    }

    private static Written baseRecord(Record record) {
        Written written = new Written();
        written.versionMadeBy = record.versionMadeBy;
        written.versionNeeded = record.versionNeeded;
        written.flags = record.flags & ~FLAG_DESCRIPTOR;
        written.method = record.method;
        written.time = record.time;
        written.date = record.date;
        written.name = record.name;
        written.extra = record.extra;
        written.comment = record.comment;
        written.internalAttrs = record.internalAttrs;
        written.externalAttrs = record.externalAttrs;
        return written;
    }

    /** Копирование записи без распаковки: только байты сжатых данных. */
    private static Written writeRaw(CountingOutputStream out, RandomAccessFile input, Record record,
                                    byte[] buffer)
            throws IOException {
        Written written = baseRecord(record);
        written.crc = record.crc;
        written.csize = record.csize;
        written.usize = record.usize;
        writeLocalHeader(out, written);
        long remaining = record.csize;
        input.seek(record.dataOffset);
        while (remaining > 0) {
            int chunk = (int) Math.min(buffer.length, remaining);
            int read = input.read(buffer, 0, chunk);
            if (read <= 0) {
                    throw new IOException("Unexpected end of file in entry " + record.name());
            }
            out.write(buffer, 0, read);
            remaining -= read;
        }
        return written;
    }

    /** Замена содержимого (manifest): пересжимаем только эту запись. */
    private static Written writeBytes(CountingOutputStream out, Record record, byte[] content)
            throws IOException {
        Written written = baseRecord(record);
        written.method = ZipEntry.DEFLATED;
        written.crc = crcOf(content);
        written.usize = content.length;
        Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
        byte[] compressed;
        try {
            compressed = deflate(content, deflater);
        } finally {
            deflater.end();
        }
        written.csize = compressed.length;
        writeLocalHeader(out, written);
        out.write(compressed);
        return written;
    }

    /**
     * Потоковая запись «нестандартной» записи: размеры из каталога недостоверны,
     * поэтому данные читаются совместимым механизмом и пишутся с дескриптором
     * данных. Это редкий путь — только для записей с поломанным каталогом.
     */
    private static Written writeStreamed(CountingOutputStream out, ZipFile zip, Record record,
                                         ZipEntrySupport.ExpansionBudget budget)
            throws IOException {
        if (record.encrypted()) {
            throw new IOException("Entry " + record.name() + " is encrypted; patching is impossible");
        }
        ZipEntry entry = zip.getEntry(record.name());
        if (entry == null) {
            throw new IOException("Entry " + record.name() + " is missing from the APK directory");
        }
        Written written = baseRecord(record);
        written.method = ZipEntry.DEFLATED;
        written.flags = (record.flags | FLAG_DESCRIPTOR) & ~FLAG_ENCRYPTED;
        written.crc = 0L;
        written.csize = 0L;
        written.usize = 0L;
        writeLocalHeader(out, written);
        long dataStart = out.position();
        Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
        DeflaterOutputStream compressed = new DeflaterOutputStream(out, deflater, BUFFER_SIZE);
        CrcCountStream sink = new CrcCountStream(compressed);
        // Сначала анализ записи: он включает совместимое чтение и помечает
        // запись как «нестандартную», после чего copy() идёт безопасным путём.
        Result<Void> verified = ZipEntrySupport.verify(zip, entry,
                ZipEntrySupport.MAX_APK_UNPACKED_BYTES);
        Result<Void> copied;
        try {
            copied = verified.isOk()
                    ? ZipEntrySupport.copy(zip, entry, sink,
                            ZipEntrySupport.MAX_APK_UNPACKED_BYTES, budget)
                    : verified;
            compressed.finish();
        } finally {
            deflater.end();
        }
        if (!copied.isOk()) {
                throw new IOException("Could not read entry " + record.name() + ": "
                    + copied.errorCode());
        }
        written.crc = sink.crc();
        written.usize = sink.size();
        written.csize = out.position() - dataStart;
        writeDataDescriptor(out, written);
        return written;
    }

    private static Written writeAddition(CountingOutputStream out, NewEntry addition)
            throws IOException {
        if (addition == null || addition.name == null) {
            throw new IOException("Invalid added entry");
        }
        Written written = new Written();
        written.versionMadeBy = 20;
        written.versionNeeded = addition.method == ZipEntry.STORED ? 10 : 20;
        written.flags = 0;
        written.method = addition.method;
        written.name = addition.name.getBytes(StandardCharsets.UTF_8);
        if (addition.bytes != null) {
            written.crc = crcOf(addition.bytes);
            written.usize = addition.bytes.length;
            if (written.method == ZipEntry.STORED) {
                written.csize = addition.bytes.length;
                writeLocalHeader(out, written);
                out.write(addition.bytes);
            } else {
                Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
                byte[] compressed;
                try {
                    compressed = deflate(addition.bytes, deflater);
                } finally {
                    deflater.end();
                }
                written.csize = compressed.length;
                writeLocalHeader(out, written);
                out.write(compressed);
            }
            return written;
        }
        if (written.method == ZipEntry.STORED) {
            // Несжатая запись: размер и CRC считаем заранее (файлы payload
            // небольшие), чтобы обойтись без дескриптора данных.
            long size = 0;
            CRC32 crc = new CRC32();
            byte[] buffer = new byte[BUFFER_SIZE];
            try (InputStream in = new FileInputStream(addition.file)) {
                int read;
                while ((read = in.read(buffer)) > 0) {
                    crc.update(buffer, 0, read);
                    size += read;
                }
            }
            written.crc = crc.getValue();
            written.usize = size;
            written.csize = size;
            writeLocalHeader(out, written);
            try (InputStream in = new FileInputStream(addition.file)) {
                int read;
                while ((read = in.read(buffer)) > 0) {
                    out.write(buffer, 0, read);
                }
            }
            return written;
        }
        // Сжатый файл: размеры заранее не считаем — пишем с дескриптором данных.
        written.flags |= FLAG_DESCRIPTOR;
        written.crc = 0L;
        written.csize = 0L;
        written.usize = 0L;
        writeLocalHeader(out, written);
        long dataStart = out.position();
        CRC32 crc = new CRC32();
        long size = 0;
        byte[] buffer = new byte[BUFFER_SIZE];
        if (written.method == ZipEntry.STORED) {
            try (InputStream in = new FileInputStream(addition.file)) {
                int read;
                while ((read = in.read(buffer)) > 0) {
                    crc.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                    size += read;
                }
            }
        } else {
            Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
            try {
                DeflaterOutputStream compressed =
                        new DeflaterOutputStream(out, deflater, BUFFER_SIZE);
                try (InputStream in = new FileInputStream(addition.file)) {
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        crc.update(buffer, 0, read);
                        compressed.write(buffer, 0, read);
                        size += read;
                    }
                }
                compressed.finish();
            } finally {
                deflater.end();
            }
        }
        written.crc = crc.getValue();
        written.usize = size;
        written.csize = out.position() - dataStart;
        writeDataDescriptor(out, written);
        return written;
    }

    // --- структура ZIP -------------------------------------------------------

    /**
     * Выравнивание данных несжатой записи: {@code .so} — на страницу памяти,
     * остальное (в первую очередь {@code resources.arsc}) — на 4 байта.
     * Сжатые записи не выравниваются.
     */
    private static int alignmentFor(String name, int method) {
        if (method != ZipEntry.STORED) {
            return 1;
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".so")) {
            return ALIGNMENT_NATIVE_LIBRARY;
        }
        return ALIGNMENT_UNCOMPRESSED;
    }

    /**
     * Поле extra, выравнивающее начало данных записи на {@code alignment}.
     * Формат: ID 0xD935, размер (2 + padding), uint16 alignment, padding нулями.
     */
    private static byte[] alignmentExtra(long headerOffset, int nameLength, int alignment) {
        if (alignment <= 1) {
            return new byte[0];
        }
        long dataStartWithoutExtra = headerOffset + 30L + nameLength + ALIGNMENT_EXTRA_MIN_SIZE;
        int padding = (int) ((alignment - (dataStartWithoutExtra % alignment)) % alignment);
        byte[] extra = new byte[ALIGNMENT_EXTRA_MIN_SIZE + padding];
        putShort(extra, 0, ALIGNMENT_EXTRA_ID);
        putShort(extra, 2, 2 + padding);
        putShort(extra, 4, alignment);
        return extra;
    }

    private static void writeLocalHeader(CountingOutputStream out, Written written)
            throws IOException {
        written.localExtra = alignmentExtra(out.position(), written.name.length,
                alignmentFor(new String(written.name, StandardCharsets.UTF_8), written.method));
        byte[] header = new byte[30];
        putInt(header, 0, LOCAL_SIG);
        putShort(header, 4, written.versionNeeded);
        putShort(header, 6, written.flags);
        putShort(header, 8, written.method);
        putShort(header, 10, written.time);
        putShort(header, 12, written.date);
        putInt(header, 14, (int) written.crc);
        putInt(header, 18, (int) written.csize);
        putInt(header, 22, (int) written.usize);
        putShort(header, 26, written.name.length);
        putShort(header, 28, written.localExtra.length);
        out.write(header);
        out.write(written.name);
        out.write(written.localExtra);
    }

    private static void writeDataDescriptor(CountingOutputStream out, Written written)
            throws IOException {
        byte[] descriptor = new byte[16];
        putInt(descriptor, 0, DESCRIPTOR_SIG);
        putInt(descriptor, 4, (int) written.crc);
        putInt(descriptor, 8, (int) written.csize);
        putInt(descriptor, 12, (int) written.usize);
        out.write(descriptor);
    }

    private static void writeCentralDirectory(CountingOutputStream out, List<Written> entries)
            throws IOException {
        for (Written entry : entries) {
            if (entry == null) {
                continue;
            }
            byte[] header = new byte[46];
            putInt(header, 0, CENTRAL_SIG);
            putShort(header, 4, entry.versionMadeBy);
            putShort(header, 6, entry.versionNeeded);
            putShort(header, 8, entry.flags);
            putShort(header, 10, entry.method);
            putShort(header, 12, entry.time);
            putShort(header, 14, entry.date);
            putInt(header, 16, (int) entry.crc);
            putInt(header, 20, (int) entry.csize);
            putInt(header, 24, (int) entry.usize);
            putShort(header, 28, entry.name.length);
            putShort(header, 30, entry.extra.length);
            putShort(header, 32, entry.comment.length);
            putShort(header, 34, 0);
            putShort(header, 36, entry.internalAttrs);
            putInt(header, 38, (int) entry.externalAttrs);
            putInt(header, 42, (int) entry.localOffset);
            out.write(header);
            out.write(entry.name);
            out.write(entry.extra);
            out.write(entry.comment);
        }
    }

    private static void writeEndOfCentralDirectory(CountingOutputStream out, int count,
                                                   long directorySize, long directoryOffset)
            throws IOException {
        byte[] eocd = new byte[EOCD_MIN_SIZE];
        putInt(eocd, 0, EOCD_SIG);
        putShort(eocd, 4, 0);
        putShort(eocd, 6, 0);
        putShort(eocd, 8, count);
        putShort(eocd, 10, count);
        putInt(eocd, 12, (int) directorySize);
        putInt(eocd, 16, (int) directoryOffset);
        putShort(eocd, 20, 0);
        out.write(eocd);
    }

    // --- чтение исходного архива ---------------------------------------------

    private static final class Record {
        int versionMadeBy;
        int versionNeeded;
        int flags;
        int method;
        int time;
        int date;
        long crc;
        long csize;
        long usize;
        byte[] name;
        byte[] extra = new byte[0];
        byte[] comment = new byte[0];
        int internalAttrs;
        long externalAttrs;
        long localOffset;
        long dataOffset;
        long entryEnd;
        boolean broken;

        String name() {
            return new String(name, StandardCharsets.UTF_8);
        }

        boolean encrypted() {
            return (flags & FLAG_ENCRYPTED) != 0;
        }

        /**
         * Можно ли скопировать данные байт в байт: метод поддерживается, размеры
         * из каталога не противоречат фактическим границам записи.
         */
        boolean isCopyable() {
            if (broken || encrypted()) {
                return false;
            }
            if (method != ZipEntry.STORED && method != ZipEntry.DEFLATED) {
                return false;
            }
            if (csize < 0 || usize < 0 || crc < 0) {
                return false;
            }
            long available = entryEnd - dataOffset;
            if (available < 0 || csize > available) {
                // Каталог завышает размер: нужен совместимый путь.
                return false;
            }
            if (method == ZipEntry.STORED && csize != usize) {
                return false;
            }
            // Границы данных должны точно совпадать с объявленным размером:
            // допускается только дескриптор данных после записи. Иначе каталог
            // врёт (типичная поломка «пересобранных» APK), и байтовое
            // копирование записало бы обрезанную или лишнюю запись.
            boolean descriptor = (flags & FLAG_DESCRIPTOR) != 0;
            long span = available - csize;
            if (span == 0) {
                return true;
            }
            return descriptor && (span == 12 || span == 16);
        }
    }

    private static long findEndOfCentralDirectory(RandomAccessFile input, long length)
            throws IOException {
        if (length < EOCD_MIN_SIZE) {
            throw new IOException("File is too small to be a ZIP archive");
        }
        long start = Math.max(0, length - EOCD_SCAN);
        byte[] buffer = new byte[(int) (length - start)];
        input.seek(start);
        input.readFully(buffer);
        for (int i = buffer.length - EOCD_MIN_SIZE; i >= 0; i--) {
            if (readInt(buffer, i) == EOCD_SIG) {
                return start + i;
            }
        }
        throw new IOException("End of central directory not found: file is damaged");
    }

    private static List<Record> readCentralDirectory(RandomAccessFile input, long offset,
                                                     long size, int count) throws IOException {
        byte[] directory = new byte[(int) size];
        input.seek(offset);
        input.readFully(directory);
        List<Record> records = new ArrayList<>(Math.max(8, count));
        int position = 0;
        while (position + 46 <= directory.length) {
            if (readInt(directory, position) != CENTRAL_SIG) {
                break;
            }
            Record record = new Record();
            record.versionMadeBy = readShort(directory, position + 4);
            record.versionNeeded = readShort(directory, position + 6);
            record.flags = readShort(directory, position + 8);
            record.method = readShort(directory, position + 10);
            record.time = readShort(directory, position + 12);
            record.date = readShort(directory, position + 14);
            record.crc = readInt(directory, position + 16) & 0xffffffffL;
            record.csize = readInt(directory, position + 20) & 0xffffffffL;
            record.usize = readInt(directory, position + 24) & 0xffffffffL;
            int nameLength = readShort(directory, position + 28);
            int extraLength = readShort(directory, position + 30);
            int commentLength = readShort(directory, position + 32);
            record.internalAttrs = readShort(directory, position + 36);
            record.externalAttrs = readInt(directory, position + 38) & 0xffffffffL;
            record.localOffset = readInt(directory, position + 42) & 0xffffffffL;
            int nameStart = position + 46;
            if (nameLength < 0 || nameStart + nameLength + extraLength + commentLength
                    > directory.length) {
                break;
            }
            record.name = new byte[nameLength];
            System.arraycopy(directory, nameStart, record.name, 0, nameLength);
            record.extra = new byte[extraLength];
            System.arraycopy(directory, nameStart + nameLength, record.extra, 0, extraLength);
            record.comment = new byte[commentLength];
            System.arraycopy(directory, nameStart + nameLength + extraLength, record.comment, 0,
                    commentLength);
            position = nameStart + nameLength + extraLength + commentLength;
            records.add(record);
        }
        for (Record record : records) {
            readLocalHeader(input, record);
        }
        return records;
    }

    private static void readLocalHeader(RandomAccessFile input, Record record) throws IOException {
        if (record.localOffset < 0 || record.localOffset + 30 > input.length()) {
            record.broken = true;
            return;
        }
        input.seek(record.localOffset);
        byte[] header = new byte[30];
        input.readFully(header);
        if (readInt(header, 0) != LOCAL_SIG) {
            record.broken = true;
            return;
        }
        int nameLength = readShort(header, 26);
        int extraLength = readShort(header, 28);
        record.dataOffset = record.localOffset + 30L + nameLength + extraLength;
        if (nameLength < 0 || extraLength < 0 || record.dataOffset > input.length()) {
            record.broken = true;
        }
    }

    // --- инфраструктура ------------------------------------------------------

    /** Считает CRC32 и объём распакованных данных по пути к сжатому потоку. */
    private static final class CrcCountStream extends OutputStream {
        private final OutputStream out;
        private final CRC32 crc = new CRC32();
        private long size;

        CrcCountStream(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int value) throws IOException {
            out.write(value);
            crc.update(value);
            size++;
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            out.write(buffer, offset, length);
            crc.update(buffer, offset, length);
            size += length;
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        long crc() {
            return crc.getValue();
        }

        long size() {
            return size;
        }
    }

    private static final class CountingOutputStream extends FilterOutputStream {
        private long position;

        CountingOutputStream(OutputStream out) {
            super(out);
        }

        long position() {
            return position;
        }

        @Override
        public void write(int value) throws IOException {
            out.write(value);
            position++;
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            out.write(buffer, offset, length);
            position += length;
        }
    }

    private static long crcOf(byte[] content) {
        CRC32 crc = new CRC32();
        crc.update(content);
        return crc.getValue();
    }

    private static byte[] deflate(byte[] content, Deflater deflater) throws IOException {
        ByteArrayOutputStream buffer =
                new ByteArrayOutputStream(Math.max(64, content.length / 2));
        DeflaterOutputStream out = new DeflaterOutputStream(buffer, deflater, BUFFER_SIZE);
        out.write(content);
        out.finish();
        return buffer.toByteArray();
    }

    private static int readInt(RandomAccessFile input, long offset) throws IOException {
        input.seek(offset);
        byte[] buffer = new byte[4];
        input.readFully(buffer);
        return readInt(buffer, 0);
    }

    private static int readShort(RandomAccessFile input, long offset) throws IOException {
        input.seek(offset);
        byte[] buffer = new byte[2];
        input.readFully(buffer);
        return readShort(buffer, 0);
    }

    private static int readInt(byte[] data, int offset) {
        return (data[offset] & 0xff) | ((data[offset + 1] & 0xff) << 8)
                | ((data[offset + 2] & 0xff) << 16) | ((data[offset + 3] & 0xff) << 24);
    }

    private static int readShort(byte[] data, int offset) {
        return (data[offset] & 0xff) | ((data[offset + 1] & 0xff) << 8);
    }

    private static void putInt(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
        data[offset + 2] = (byte) (value >>> 16);
        data[offset + 3] = (byte) (value >>> 24);
    }

    private static void putShort(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
    }
}

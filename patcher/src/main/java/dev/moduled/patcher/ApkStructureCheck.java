package dev.moduled.patcher;

import dev.moduled.core.Result;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Проверка структуры готового APK требованиями установщика Android.
 *
 * <p>Проверка подписи ({@code ApkVerifier}) подтверждает только целостность и
 * корректность схем подписи. Android PackageParser при установке дополнительно
 * требует от самого архива:</p>
 * <ul>
 *   <li>{@code AndroidManifest.xml} присутствует и читается;</li>
 *   <li>{@code resources.arsc} не сжат (Android 11+, targetSdk 30+);</li>
 *   <li>{@code lib/**.so} выровнены на страницу памяти, если лежат несжатыми;</li>
 *   <li>нет дубликатов имён, абсолютных путей и сегментов {@code ..}.</li>
 * </ul>
 *
 * <p>Раньше эти условия не проверялись, и APK, который формально имел верную
 * подпись, отклонялся установщиком с сообщением «There was a problem while
 * parsing the package». Теперь причины собираются в отчёт патча.</p>
 */
public final class ApkStructureCheck {

    /** Требование 16 КБ-страниц: Android 15+ и библиотеки без извлечения. */
    private static final int NATIVE_PAGE_ALIGNMENT = 16384;
    private static final int ARSC_ALIGNMENT = 4;

    private ApkStructureCheck() {
    }

    /** Результат проверки: подтверждённые факты и причины отказа установщика. */
    public static final class Report {
        public final List<String> checks = new ArrayList<>();
        public final List<String> problems = new ArrayList<>();

        public boolean installable() {
            return problems.isEmpty();
        }
    }

    /**
     * @param targetSdk {@code android:targetSdkVersion} host-приложения: от него
     *                  зависит, запрещён ли сжатый {@code resources.arsc}
     *                  (Android 11+ отклоняет его начиная с targetSdk 30).
     */
    public static Result<Report> check(File apk, int targetSdk) {
        return check(apk, targetSdk, false);
    }

    /** Configuration/native splits may legitimately contain neither DEX nor resources. */
    public static Result<Report> check(File apk, int targetSdk, boolean split) {
        Result<List<ZipRewriter.EntryLayout>> inspected = ZipRewriter.inspect(apk);
        if (!inspected.isOk()) {
            return Result.fail(inspected.errorCode(), inspected.errorMessage());
        }
        Report report = new Report();
        List<ZipRewriter.EntryLayout> layouts = inspected.value();
        report.checks.add("APK entries: " + layouts.size());
        if (layouts.isEmpty()) {
            report.problems.add("APK has no entries");
            return Result.ok(report);
        }

        Set<String> names = new HashSet<>();
        ZipRewriter.EntryLayout manifest = null;
        ZipRewriter.EntryLayout arsc = null;
        int nativeLibraries = 0;
        int compressedNativeLibraries = 0;
        int misalignedNativeLibraries = 0;
        int dexEntries = 0;
        for (ZipRewriter.EntryLayout layout : layouts) {
            String name = layout.name;
            if (!names.add(name)) {
                report.problems.add("Duplicate APK entry: " + name);
            }
            if (name.startsWith("/") || name.contains("../") || name.indexOf('\\') >= 0) {
                report.problems.add("Invalid entry name: " + name);
            }
            if ("AndroidManifest.xml".equals(name)) {
                manifest = layout;
            } else if ("resources.arsc".equals(name)) {
                arsc = layout;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.startsWith("lib/") && lower.endsWith(".so")) {
                nativeLibraries++;
                if (layout.isStored()) {
                    if (layout.dataOffset % NATIVE_PAGE_ALIGNMENT != 0) {
                        misalignedNativeLibraries++;
                    }
                } else {
                    compressedNativeLibraries++;
                }
            } else if (lower.matches("classes(?:[1-9][0-9]*)?\\.dex")) {
                dexEntries++;
            }
        }

        if (manifest == null) {
            report.problems.add("APK has no AndroidManifest.xml; the installer cannot parse the package");
        }
        if (arsc == null && !split) {
            report.problems.add("APK has no resources.arsc");
        } else if (arsc != null) {
            if (arsc.isStored()) {
                if (arsc.dataOffset % ARSC_ALIGNMENT != 0) {
                    report.problems.add("resources.arsc is not aligned to " + ARSC_ALIGNMENT
                            + " bytes (data offset " + arsc.dataOffset + ')');
                } else {
                    report.checks.add("resources.arsc: " + arsc.uncompressedSize
                            + " bytes, uncompressed, aligned to " + ARSC_ALIGNMENT);
                }
            } else if (targetSdk >= 30) {
                report.problems.add("resources.arsc is compressed and targetSdk=" + targetSdk
                        + ": Android 11+ rejects this APK");
            } else {
                report.checks.add("resources.arsc: " + arsc.uncompressedSize
                        + " bytes, compressed (allowed for targetSdk=" + targetSdk + ')');
            }
        }

        if (nativeLibraries == 0) {
            report.checks.add("APK has no native libraries");
        } else {
            report.checks.add("Native libraries: " + nativeLibraries
                    + ", compressed: " + compressedNativeLibraries
                    + ", not aligned to " + NATIVE_PAGE_ALIGNMENT + ": "
                    + misalignedNativeLibraries);
            if (misalignedNativeLibraries > 0) {
                report.problems.add(misalignedNativeLibraries
                        + " native libraries are not aligned to " + NATIVE_PAGE_ALIGNMENT
                        + " bytes: on Android 15+ with extractNativeLibs=false this APK"
                        + " cannot be installed");
            }
        }
        if (dexEntries == 0 && !split) {
            report.problems.add("APK has no classes.dex");
        } else {
            report.checks.add("DEX files: " + dexEntries);
        }
        report.checks.add("APK size: " + apk.length() + " bytes");
        return Result.ok(report);
    }
}

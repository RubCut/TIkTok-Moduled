package dev.moduled.patcher;

import dev.moduled.core.Hashing;
import dev.moduled.core.Limits;
import dev.moduled.core.Result;
import dev.moduled.patcher.xml.BinaryXmlReader;
import dev.moduled.patcher.xml.XmlDocument;
import dev.moduled.patcher.xml.XmlElement;
import dev.moduled.patcher.xml.XmlValue;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Предварительный анализ входного APK (ТЗ §7.2 PAT-01, PAT-11).
 *
 * <p>Manifest читается целиком, ресурсы проверяются потоково; содержимое
 * остальных записей проверяется при пересборке.
 * Исходный файл не изменяется (§7.1).</p>
 */
public final class ApkAnalyzer {

    /** Маркеры того, что вход уже изменён платформой (PAT-11). */
    public static final String MARKER_ADAPTER_ASSET = "assets/tmoduled/adapter.json";
    public static final String MARKER_RUNTIME_CLASS = "Ldev/moduled/runtime/RuntimeBootstrap;";
    public static final String MARKER_RECOVERY_ACTIVITY =
            "dev.moduled.runtime.SafeModeRecoveryActivity";

    /** Ограничение на размер читаемого manifest: 4 MiB достаточно для любого APK. */
    private static final long MAX_MANIFEST_BYTES = 4L * 1024 * 1024;

    private ApkAnalyzer() {
    }

    public static Result<ApkAnalysis> analyze(File apk) {
        if (apk == null || !apk.isFile()) {
            return Result.fail("APK_MISSING", "APK file unavailable: " + apk);
        }
        long size = apk.length();
        if (size > Limits.MAX_APK_FILE_BYTES) {
            return Result.fail("APK_TOO_LARGE",
                        "APK exceeds the analysis size limit: " + size + " bytes");
        }
        ApkAnalysis.Builder builder = ApkAnalysis.builder(apk).sizeBytes(size);
        try (java.io.FileInputStream input = new java.io.FileInputStream(apk)) {
            builder.sha256(Hashing.sha256Hex(input, Limits.MAX_APK_FILE_BYTES));
        } catch (IOException e) {
            return Result.fail("APK_UNREADABLE", "Could not read APK: " + e.getMessage());
        }

        List<String> entryNames = new ArrayList<>();
        try (ZipFile zip = new ZipFile(apk)) {
            if (zip.size() > ZipEntrySupport.MAX_APK_ENTRIES) {
                return Result.fail("APK_TOO_MANY_ENTRIES", "Too many APK entries: " + zip.size());
            }
            Set<String> seen = new HashSet<>();
            long nameChars = 0;
            long declaredTotal = 0;
            Enumeration<? extends ZipEntry> headers = zip.entries();
            while (headers.hasMoreElements()) {
                ZipEntry entry = headers.nextElement();
                nameChars += entry.getName().length();
                if (nameChars > ZipEntrySupport.MAX_ENTRY_NAME_CHARS) {
                    return Result.fail("APK_ENTRY_NAMES_TOO_LARGE", "APK entry names are too large");
                }
                if (!seen.add(entry.getName())) {
                    return Result.fail("APK_DUPLICATE_ENTRY", "Duplicate entry: " + entry.getName());
                }
                long entrySize = entry.getSize();
                if (entrySize < 0 || entrySize > ZipEntrySupport.MAX_APK_UNPACKED_BYTES - declaredTotal) {
                    return Result.fail("APK_TOTAL_UNPACKED_TOO_LARGE",
                            "Uncompressed APK size is too large (entry " + entry.getName() + ')');
                }
                declaredTotal += entrySize;
            }
            ZipEntrySupport.ExpansionBudget budget = new ZipEntrySupport.ExpansionBudget(
                    ZipEntrySupport.MAX_APK_UNPACKED_BYTES);
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                entryNames.add(name);
                if (entry.isDirectory()) {
                    continue;
                }
                if (!ZipEntrySupport.supported(entry)) {
                    return Result.fail("APK_UNSUPPORTED_COMPRESSION",
                            "Entry " + name + " uses an unsupported compression method "
                                    + entry.getMethod());
                }
                classifyEntry(name, entry.getSize(), builder);
                if ("AndroidManifest.xml".equals(name)) {
                    Result<byte[]> manifestBytes = ZipEntrySupport.read(zip, entry,
                            MAX_MANIFEST_BYTES, budget);
                    if (!manifestBytes.isOk()) {
                        return Result.fail(manifestBytes.errorCode(), manifestBytes.errorMessage());
                    }
                    Result<XmlDocument> manifest = BinaryXmlReader.parse(manifestBytes.value());
                    if (!manifest.isOk()) {
                        return Result.fail("APK_MANIFEST_UNREADABLE",
                                "Could not read AndroidManifest.xml: " + manifest.errorCode()
                                        + " — " + manifest.errorMessage());
                    }
                    Result<Void> parsed = readManifest(manifest.value(), builder);
                    if (!parsed.isOk()) {
                        return Result.fail(parsed.errorCode(), parsed.errorMessage());
                    }
                }
                if ("resources.arsc".equals(name)) {
                    // Resource corruption can leave the manifest readable and the
                    // file size unchanged. Catch it before offering a patch; signing
                    // the same damaged bytes cannot make Android load the table.
                    Result<Void> resources = ZipEntrySupport.verify(zip, entry,
                            ZipEntrySupport.MAX_APK_UNPACKED_BYTES, budget);
                    if (!resources.isOk()) {
                        return Result.fail(resources.errorCode(), resources.errorMessage());
                    }
                }
                // Other entries are verified by CRC/size during repacking, including
                // the raw-copy path. APK signing alone does not validate their data.
            }
        } catch (IOException | RuntimeException e) {
            return Result.fail("APK_NOT_A_ZIP", "Not a valid APK/ZIP file: " + e.getMessage());
        }

        if (builder.build().packageId.isEmpty()) {
            return Result.fail("APK_NO_MANIFEST",
                    "APK has no readable AndroidManifest.xml with a package ID");
        }
        if (entryNames.contains(MARKER_ADAPTER_ASSET)) {
            builder.addMarker(MARKER_ADAPTER_ASSET);
        }
        String fileName = apk.getName().toLowerCase(java.util.Locale.ROOT);
        if (fileName.startsWith("split_") || fileName.contains(".split_config.")
                || fileName.startsWith("config.")) {
            builder.looksLikeSplit(true);
            builder.splitName(fileName);
        }
        return Result.ok(builder.build());
    }

    private static void classifyEntry(String name, long size, ApkAnalysis.Builder builder) {
        if (name.startsWith("lib/")) {
            String[] parts = name.split("/");
            if (parts.length >= 3) {
                builder.addAbi(parts[1]);
                builder.addNativeLibrary(name);
            }
            return;
        }
        if (name.endsWith(".dex")) {
            builder.addDex(name, Math.max(size, 0));
            return;
        }
        if ("resources.arsc".equals(name)) {
            builder.hasResourcesArsc(true);
            return;
        }
        String upper = name.toUpperCase(java.util.Locale.ROOT);
        if (upper.startsWith("META-INF/")
                && (upper.endsWith(".SF") || upper.endsWith(".RSA")
                || upper.endsWith(".DSA") || upper.endsWith(".EC"))) {
            builder.addSignatureFile(name);
        }
    }

    private static Result<Void> readManifest(XmlDocument document, ApkAnalysis.Builder builder) {
        XmlElement root = document.root;
        if (!"manifest".equals(root.name)) {
            return Result.fail("APK_MANIFEST_ROOT",
                    "Expected a manifest root element; found: " + root.name);
        }
        String packageId = root.stringAttribute("package");
        if (packageId == null || packageId.isEmpty()) {
            return Result.fail("APK_NO_PACKAGE", "Manifest has no package attribute");
        }
        builder.packageId(packageId);
        builder.versionName(root.stringAttribute("versionName"));
        Integer versionCode = root.intAttribute("versionCode");
        builder.versionCode(versionCode != null ? versionCode : 0L);
        String split = root.stringAttribute("split");
        if (split != null && !split.isEmpty()) {
            builder.splitName(split).looksLikeSplit(true);
        }

        XmlElement usesSdk = root.firstChild("uses-sdk");
        if (usesSdk != null) {
            builder.minSdkVersion(usesSdk.intAttribute("minSdkVersion"));
            builder.targetSdkVersion(usesSdk.intAttribute("targetSdkVersion"));
        }
        for (XmlElement permission : root.childrenNamed("uses-permission")) {
            String name = permission.stringAttribute("name");
            if (name != null) {
                builder.addUsesPermission(name);
            }
        }
        for (XmlElement permission : root.childrenNamed("uses-permission-sdk-23")) {
            String name = permission.stringAttribute("name");
            if (name != null) {
                builder.addUsesPermission(name);
            }
        }
        for (XmlElement permission : root.childrenNamed("permission")) {
            String name = permission.stringAttribute("name");
            XmlValue protection = permission.attribute("protectionLevel");
            builder.addDeclaredPermission(name + (protection != null
                    ? " (protectionLevel=" + protection.asString() + ')' : ""));
        }

        XmlElement application = root.firstChild("application");
        if (application != null) {
            String appName = application.stringAttribute("name");
            builder.applicationName(appName != null ? appName : "");
            // PAT-10: существующие providers, authorities и launcher-компоненты
            // обязательно учитываются, чтобы патч их не ломал.
            for (XmlElement provider : application.childrenNamed("provider")) {
                String authorities = provider.stringAttribute("authorities");
                String providerName = provider.stringAttribute("name");
                if (authorities != null) {
                    builder.addProviderAuthority(authorities);
                }
                if (MARKER_RECOVERY_ACTIVITY.equals(providerName)) {
                    builder.addMarker(providerName);
                }
            }
            List<XmlElement> activities = new ArrayList<>(application.childrenNamed("activity"));
            activities.addAll(application.childrenNamed("activity-alias"));
            for (XmlElement activity : activities) {
                String activityName = activity.stringAttribute("name");
                if (activityName != null) {
                    builder.addActivityName(activityName);
                }
                if (MARKER_RECOVERY_ACTIVITY.equals(activityName)) {
                    builder.addMarker(activityName);
                }
                // Launcher-компонент фиксируется отдельно: его нельзя ломать (PAT-10),
                // но маркером предыдущего патча он не является.
                for (XmlElement filter : activity.childrenNamed("intent-filter")) {
                    boolean main = false;
                    boolean launcher = false;
                    for (XmlElement action : filter.childrenNamed("action")) {
                        if ("android.intent.action.MAIN".equals(action.stringAttribute("name"))) {
                            main = true;
                        }
                    }
                    for (XmlElement category : filter.childrenNamed("category")) {
                        if ("android.intent.category.LAUNCHER".equals(category.stringAttribute("name"))) {
                            launcher = true;
                        }
                    }
                    if (main && launcher) builder.addLauncherActivity(activityName);
                }
            }
        }
        return Result.ok(null);
    }

    /**
     * Проверяет, содержит ли DEX маркер runtime (PAT-11). Анализ идёт по байтам
     * записи: строковый пул DEX хранит имена типов в UTF-8.
     */
    public static boolean dexContainsRuntimeMarker(File apk) {
        if (apk == null || !apk.isFile() || apk.length() > Limits.MAX_APK_FILE_BYTES) {
            return false;
        }
        try (ZipFile zip = new ZipFile(apk)) {
            if (zip.size() > ZipEntrySupport.MAX_APK_ENTRIES) {
                return false;
            }
            ZipEntrySupport.ExpansionBudget budget = new ZipEntrySupport.ExpansionBudget(
                    ZipEntrySupport.MAX_APK_UNPACKED_BYTES);
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.getName().endsWith(".dex") || entry.getSize() > Limits.MAX_DEX_BYTES * 4) {
                    continue;
                }
                Result<Boolean> contains = ZipEntrySupport.containsAscii(zip, entry,
                        MARKER_RUNTIME_CLASS, Limits.MAX_DEX_BYTES * 4, budget);
                if (!contains.isOk()) {
                    return false;
                }
                if (contains.isOk() && contains.value()) {
                    return true;
                }
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return false;
    }

}

package dev.moduled.patcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import dev.moduled.core.Result;
import dev.moduled.patcher.xml.BinaryXmlReader;
import dev.moduled.patcher.xml.XmlElement;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Сквозной тест патчера (ТЗ §7 PAT-01…PAT-11):
 * анализ → план → пересборка → подпись → проверка → публикация.
 * Исходный APK не изменяется; лишние ABI исключаются; launcher, authorities и
 * package ID сохраняются; повторный патч распознаётся и идемпотентен.
 */
public class PatcherEngineTest {

    private static final String PACKAGE = "com.example.host";
    private static final long VERSION_CODE = 30430000L;
    private static final String VERSION_NAME = "30.4.3";
    private static final String APP_CLASS = "com.example.host.HostApplication";
    private static final String AUTHORITIES = "com.example.host.fileprovider";
    private static final String LAUNCHER = "com.example.host.LauncherActivity";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File inputApk;
    private RuntimePayload payload;
    private PatcherEngine engine;
    private File keyDir;
    private File outDir;

    @Before
    public void setUp() throws Exception {
        inputApk = buildFakeApk();
        File work = folder.newFolder("work");
        File payloadDir = folder.newFolder("payload");
        File dex = new File(payloadDir, "runtime-classes.dex");
        Files.write(dex.toPath(), fakeDex());
        File arm64 = new File(payloadDir, "libtmoduled-hook-arm64.so");
        Files.write(arm64.toPath(), "fake-native-arm64".getBytes(StandardCharsets.UTF_8));
        File armv7 = new File(payloadDir, "libtmoduled-hook-armv7.so");
        Files.write(armv7.toPath(), "fake-native-armv7".getBytes(StandardCharsets.UTF_8));
        payload = RuntimePayload.builder()
                .dex(dex)
                .nativeLibrary("arm64-v8a", arm64)
                .nativeLibrary("armeabi-v7a", armv7)
                .runtimeVersion("0.1.0")
                .adapterName("tiktok-generic")
                .build();
        engine = new PatcherEngine(payload, work);
        keyDir = folder.newFolder("keys");
        outDir = folder.newFolder("out");
    }

    private byte[] fakeDex() throws Exception {
        return ApplicationDexEditorTest.hostDex(false);
    }

    private File buildFakeApk() throws Exception {
        return buildFakeApk("host.apk", VERSION_CODE, VERSION_NAME);
    }

    private File buildFakeApk(String filename, long versionCode, String versionName) throws Exception {
        File apk = folder.newFile(filename);
        byte[] manifest = TestAxml.manifest(PACKAGE, versionCode, versionName,
                APP_CLASS, AUTHORITIES, LAUNCHER, 28, 35);
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(apk))) {
            addDeflated(out, "AndroidManifest.xml", manifest);
            addDeflated(out, "classes.dex", fakeDex());
            addDeflated(out, "classes2.dex", fakeDex());
            // Реальные APK держат resources.arsc и native-библиотеки несжатыми:
            // Android 11+ отклоняет сжатый resources.arsc, а .so при
            // extractNativeLibs=false должны лежать с выравниванием.
            addStored(out, "resources.arsc", new byte[] {1, 2, 3, 4});
            addStored(out, "lib/arm64-v8a/libhost.so",
                    "host-arm64".getBytes(StandardCharsets.UTF_8));
            addStored(out, "lib/armeabi-v7a/libhost.so",
                    "host-armv7".getBytes(StandardCharsets.UTF_8));
            addStored(out, "lib/x86_64/libhost.so",
                    "host-x86_64".getBytes(StandardCharsets.UTF_8));
            addDeflated(out, "res/layout/main.xml", "<x/>".getBytes(StandardCharsets.UTF_8));
            addStored(out, "META-INF/CERT.RSA", "old-signature".getBytes(StandardCharsets.UTF_8));
            addStored(out, "META-INF/CERT.SF", "old-signature-sf".getBytes(StandardCharsets.UTF_8));
        }
        return apk;
    }

    private void addDeflated(ZipOutputStream out, String name, byte[] content) throws Exception {
        ZipEntry entry = new ZipEntry(name);
        out.putNextEntry(entry);
        out.write(content);
        out.closeEntry();
    }

    private void addStored(ZipOutputStream out, String name, byte[] content) throws Exception {
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(content.length);
        entry.setCompressedSize(content.length);
        CRC32 crc = new CRC32();
        crc.update(content);
        entry.setCrc(crc.getValue());
        out.putNextEntry(entry);
        out.write(content);
        out.closeEntry();
    }

    private CompatibilityProfile matchingProfile() {
        return CompatibilityProfile.builder("tiktok-arm64")
                .packageId(PACKAGE)
                .versionName(VERSION_NAME)
                .versionCodes(VERSION_CODE)
                .supportedAbis(AbiSupport.ARM64_V8A, AbiSupport.ARMEABI_V7A)
                .abiName("arm64-v8a")
                .baseApkOnly(true)
                .note("Тестовый профиль")
                .build();
    }

    private Result<PatchPlan> planDefault() {
        return engine.plan(inputApk, matchingProfile(),
                Arrays.asList(AbiSupport.ARM64_V8A),
                null, "AA:BB:CC:DD", null);
    }

    @Test public void genericPatchUsesManifestVersionsWithoutAReleaseAllowlist() throws Exception {
        String[] versions = {"30.4.3", "48.1.3", "111.2.3"};
        long[] codes = {30430000L, 2024801030L, 2100000011L};
        for (int i = 0; i < versions.length; i++) {
            File input = buildFakeApk("generic-" + i + ".apk", codes[i], versions[i]);
            Result<PatchPlan> planned = engine.plan(input, null, Arrays.asList(AbiSupport.ARM64_V8A),
                    null, null, null);
            assertTrue(planned.errorMessage(), planned.isOk());
            assertTrue(planned.value().toText(), planned.value().canProceed());
            Result<PatchOutcome> patched = engine.patch(planned.value(), input, keyDir,
                    SigningKeys.DEFAULT_ALIAS, "generic-patched-" + i + ".apk", outDir);
            assertTrue(patched.errorMessage(), patched.isOk());
            assertTrue(patched.value().succeeded());
            Result<ApkAnalysis> result = ApkAnalyzer.analyze(patched.value().output);
            assertTrue(result.errorMessage(), result.isOk());
            assertEquals(codes[i], result.value().versionCode);
            assertEquals(versions[i], result.value().versionName);
        }
    }

    @Test
    public void analysisReadsHostApk() {
        Result<ApkAnalysis> analysis = ApkAnalyzer.analyze(inputApk);
        assertTrue(analysis.errorMessage(), analysis.isOk());
        ApkAnalysis value = analysis.value();
        assertEquals(PACKAGE, value.packageId);
        assertEquals(VERSION_NAME, value.versionName);
        assertEquals(VERSION_CODE, value.versionCode);
        assertEquals(Integer.valueOf(28), value.minSdkVersion);
        assertEquals(Integer.valueOf(35), value.targetSdkVersion);
        assertTrue(value.abis.contains("arm64-v8a"));
        assertEquals(Arrays.asList("classes.dex", "classes2.dex"), value.dexEntries);
        assertEquals(Arrays.asList(AUTHORITIES), value.providerAuthorities);
        assertEquals(Arrays.asList(LAUNCHER), value.launcherActivities);
        assertEquals(APP_CLASS, value.applicationName);
        assertTrue(value.hasResourcesArsc);
        assertFalse(value.alreadyPatched());
        assertFalse(value.looksLikeSplit);
        assertEquals(64, value.sha256.length());
    }

    @Test
    public void rejectsDamagedResourceTableBeforePlanningOrSigning() throws Exception {
        corruptStoredResourceTable();
        Result<ApkAnalysis> analysis = ApkAnalyzer.analyze(inputApk);
        assertFalse("A damaged source must not be offered for patching", analysis.isOk());
        assertTrue(analysis.errorMessage(), analysis.errorMessage().contains("resources.arsc"));
        Result<PatchPlan> plan = engine.plan(inputApk, null, Arrays.asList(AbiSupport.ARM64_V8A),
                null, null, null);
        assertFalse(plan.isOk());
        assertEquals(0, outDir.list().length);
    }

    private void corruptStoredResourceTable() throws Exception {
        byte[] bytes = Files.readAllBytes(inputApk.toPath());
        byte[] name = "resources.arsc".getBytes(StandardCharsets.UTF_8);
        for (int p = 0; p + 30 + name.length < bytes.length; p++) {
            if (bytes[p] != 0x50 || bytes[p + 1] != 0x4b || bytes[p + 2] != 3 || bytes[p + 3] != 4) continue;
            int length = (bytes[p + 26] & 255) | (bytes[p + 27] & 255) << 8;
            if (length != name.length || !Arrays.equals(name, Arrays.copyOfRange(bytes, p + 30, p + 30 + length))) continue;
            int extra = (bytes[p + 28] & 255) | (bytes[p + 29] & 255) << 8;
            bytes[p + 30 + length + extra] ^= 0x40;
            Files.write(inputApk.toPath(), bytes);
            return;
        }
        throw new AssertionError("Resource entry not found");
    }

    @Test
    public void planIncludesAbiExclusionAndEntryPoint() {
        Result<PatchPlan> planned = planDefault();
        assertTrue(planned.errorMessage(), planned.isOk());
        PatchPlan plan = planned.value();
        assertTrue(plan.toText(), plan.canProceed());
        assertEquals(PACKAGE, plan.targetPackageId);
        assertFalse(plan.repatch);
        assertEquals(Arrays.asList("arm64-v8a"), plan.keptAbis);
        assertTrue(plan.excludedEntries.contains("lib/armeabi-v7a/libhost.so"));
        assertTrue(plan.excludedEntries.contains("lib/x86_64/libhost.so"));
        assertFalse(plan.excludedEntries.contains("lib/arm64-v8a/libhost.so"));
        assertEquals("classes3.dex", plan.runtimeDexEntry);
        assertTrue(plan.addedEntries.contains(plan.runtimeDexEntry));
        assertTrue(plan.addedEntries.contains(RuntimePayload.ENTRY_ADAPTER));
        assertTrue(plan.addedEntries.contains("lib/arm64-v8a/libtmoduled-hook.so"));
        assertFalse(plan.addedEntries.contains("lib/armeabi-v7a/libtmoduled-hook.so"));
        assertNotNull(plan.entryPoint);
        assertEquals(APP_CLASS,
                plan.entryPoint.runtimeClassName);
        assertEquals(APP_CLASS, plan.entryPoint.originalApplicationName);
        assertEquals(EntryPointAnalysis.Strategy.INJECT_EXISTING_APPLICATION,
                plan.entryPoint.strategy);
        assertTrue(plan.signatureFingerprint.contains("AA:BB"));
    }

    @Test
    public void planBlocksOnProfileMismatch() {
        CompatibilityProfile wrong = CompatibilityProfile.builder("other")
                .packageId("com.other.app")
                .versionCodes(1L)
                .abiName("arm64-v8a")
                .build();
        Result<PatchPlan> planned = engine.plan(inputApk, wrong,
                Arrays.asList(AbiSupport.ARM64_V8A), null, "AA", null);
        assertTrue(planned.isOk());
        assertFalse(planned.value().canProceed());
        String text = planned.value().toText();
        assertTrue(text.contains("package ID"));
        assertTrue(text.contains("BLOCKER"));
    }

    @Test
    public void planBlocksOnPackageIdChange() {
        Result<PatchPlan> planned = engine.plan(inputApk, matchingProfile(),
                Arrays.asList(AbiSupport.ARM64_V8A), null, "AA", "com.example.host.clone");
        assertTrue(planned.isOk());
        assertFalse("смена package ID — отдельный профиль (§7.7)",
                planned.value().canProceed());
        assertTrue(planned.value().toText().contains("separate compatibility profile"));
    }

    @Test
    public void planBlocksOnSignatureConflictBeforeInstall() {
        Result<PatchPlan> planned = engine.plan(inputApk, matchingProfile(),
                Arrays.asList(AbiSupport.ARM64_V8A),
                "11:22:33:44", "AA:BB:CC:DD", null);
        assertTrue(planned.isOk());
        assertFalse("конфликт подписи обязан блокировать патч до установки (§7.8)",
                planned.value().canProceed());
        assertTrue(planned.value().toText().contains("signature conflict"));
    }

    @Test
    public void planAllowsUpdateWithSameSignature() {
        Result<PatchPlan> planned = engine.plan(inputApk, matchingProfile(),
                Arrays.asList(AbiSupport.ARM64_V8A),
                "AA:BB:CC:DD", "aa:bb:cc:dd", null);
        assertTrue(planned.isOk());
        assertTrue(planned.value().canProceed());
        assertTrue(planned.value().signatureKeyReused);
    }

    @Test
    public void patchProducesSignedVerifiedApk() throws Exception {
        Result<PatchPlan> planned = planDefault();
        assertTrue(planned.isOk());
        String inputHashBefore = planned.value().analysis.sha256;

        Result<PatchOutcome> patched = engine.patch(planned.value(), inputApk, keyDir,
                SigningKeys.DEFAULT_ALIAS, "host-patched.apk", outDir);
        assertTrue(patched.errorMessage(), patched.isOk());
        PatchOutcome outcome = patched.value();
        assertTrue(outcome.toReportText(), outcome.succeeded());
        File output = outcome.output;
        assertNotNull(output);
        assertTrue(output.isFile());
        assertEquals(64, outcome.sha256.length());
        assertEquals(PACKAGE, outcome.packageId);
        assertTrue(outcome.signatureFingerprint.contains(":"));
        // Проверка по требованиям установщика оставила след в отчёте.
        assertTrue(outcome.checks.toString(),
                outcome.checks.toString().contains("resources.arsc"));

        // §7.1: исходный APK не изменён.
        Result<ApkAnalysis> afterAnalysis = ApkAnalyzer.analyze(inputApk);
        assertTrue(afterAnalysis.isOk());
        assertEquals(inputHashBefore, afterAnalysis.value().sha256);

        List<String> entries = new ArrayList<>();
        try (ZipFile zip = new ZipFile(output)) {
            Enumeration<? extends ZipEntry> enumeration = zip.entries();
            while (enumeration.hasMoreElements()) {
                entries.add(enumeration.nextElement().getName());
            }
        }
        // Записи платформы добавлены, лишние ABI и старая подпись исключены.
        assertTrue(entries.contains(planned.value().runtimeDexEntry));
        assertFalse(entries.contains(RuntimePayload.ENTRY_DEX));
        assertTrue(entries.contains(RuntimePayload.ENTRY_ADAPTER));
        assertTrue(entries.contains(RuntimePayload.ENTRY_MARKER));
        assertTrue(entries.contains("lib/arm64-v8a/libtmoduled-hook.so"));
        assertFalse(entries.contains("lib/armeabi-v7a/libhost.so"));
        assertFalse(entries.contains("lib/x86_64/libhost.so"));
        assertFalse(entries.contains("META-INF/CERT.RSA"));
        // Собственные записи хоста сохранены.
        assertTrue(entries.contains("classes.dex"));
        assertTrue(entries.contains("classes2.dex"));
        assertTrue(entries.contains("resources.arsc"));
        assertTrue(entries.contains("res/layout/main.xml"));
        assertTrue(entries.contains("lib/arm64-v8a/libhost.so"));

        // Manifest: точка запуска заменена, launcher/authorities/package сохранены.
        try (ZipFile zip = new ZipFile(output)) {
            ZipEntry manifestEntry = zip.getEntry("AndroidManifest.xml");
            assertNotNull(manifestEntry);
            ByteArrayOutputStream manifestBytes = new ByteArrayOutputStream();
            try (java.io.InputStream in = zip.getInputStream(manifestEntry)) {
                byte[] buffer = new byte[4096];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    manifestBytes.write(buffer, 0, read);
                }
            }
            Result<dev.moduled.patcher.xml.XmlDocument> parsed =
                    BinaryXmlReader.parse(manifestBytes.toByteArray());
            assertTrue(parsed.errorMessage(), parsed.isOk());
            XmlElement root = parsed.value().root;
            assertEquals(PACKAGE, root.stringAttribute("package"));
            assertEquals(VERSION_NAME, root.stringAttribute("versionName"));
            XmlElement application = root.firstChild("application");
            assertEquals(APP_CLASS, application.stringAttribute("name"));
            boolean launcherFound = false;
            boolean recoveryFound = false;
            for (XmlElement activity : application.descendantsNamed("activity")) {
                String name = activity.stringAttribute("name");
                if (LAUNCHER.equals(name)) {
                    launcherFound = true;
                    assertEquals("true", activity.stringAttribute("exported"));
                }
                if (ManifestEditor.SAFE_MODE_ACTIVITY.equals(name)) {
                    recoveryFound = true;
                    assertEquals("false", activity.stringAttribute("exported"));
                }
            }
            assertTrue("launcher обязан сохраниться (PAT-10)", launcherFound);
            assertTrue("экран восстановления обязан быть объявлен", recoveryFound);
            assertEquals(AUTHORITIES, application.descendantsNamed("provider")
                    .get(0).stringAttribute("authorities"));
        }

        // Подпись валидна независимым верификатором apksig.
        com.android.apksig.ApkVerifier.Result verification =
                new com.android.apksig.ApkVerifier.Builder(output).build().verify();
        assertTrue("подпись патченного APK обязана проходить проверку: "
                + verification.getErrors(), verification.isVerified());

        // adapter.json содержит сведения для runtime и оригинальный Application.
        try (ZipFile zip = new ZipFile(output)) {
            ZipEntry adapterEntry = zip.getEntry(RuntimePayload.ENTRY_ADAPTER);
            assertNotNull(adapterEntry);
            ByteArrayOutputStream adapterBytes = new ByteArrayOutputStream();
            try (java.io.InputStream in = zip.getInputStream(adapterEntry)) {
                byte[] buffer = new byte[4096];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    adapterBytes.write(buffer, 0, read);
                }
            }
            String json = new String(adapterBytes.toByteArray(), StandardCharsets.UTF_8);
            assertTrue(json.contains("\"targetPackage\":\"" + PACKAGE + '"'));
            assertTrue(json.contains("\"originalApplication\":\"" + APP_CLASS + '"'));
            assertTrue(json.contains("\"adapterName\":\"tiktok-generic\""));
            assertTrue(json.contains("\"runtimeDexEntry\":\"classes3.dex\""));
            assertTrue(json.contains("\"supported\":true"));
        }
        // Отчёт не содержит секретов: ни пароля, ни приватного ключа.
        String report = outcome.toReportText();
        assertFalse(report.toLowerCase(java.util.Locale.ROOT).contains("private"));
        assertFalse(report.contains("BEGIN"));
    }

    @Test
    public void repatchIsDetectedAndIdempotent() throws Exception {
        Result<PatchPlan> first = planDefault();
        assertTrue(first.isOk());
        Result<PatchOutcome> firstPatch = engine.patch(first.value(), inputApk, keyDir,
                SigningKeys.DEFAULT_ALIAS, "host-patched.apk", outDir);
        assertTrue(firstPatch.errorMessage(), firstPatch.isOk());
        File patched = firstPatch.value().output;

        Result<PatchPlan> second = engine.plan(patched, matchingProfile(),
                Arrays.asList(AbiSupport.ARM64_V8A), null, "AA:BB:CC:DD", null);
        assertTrue(second.errorMessage(), second.isOk());
        assertTrue("повторный патч обязан распознаваться (PAT-11)", second.value().repatch);
        assertTrue(second.value().canProceed());
        assertEquals("имя runtime DEX должно сохраняться", first.value().runtimeDexEntry,
                second.value().runtimeDexEntry);
        assertEquals("настоящий Application должен восстанавливаться из adapter.json",
                APP_CLASS, second.value().entryPoint.originalApplicationName);
        boolean hasReplace = false;
        for (ConflictResolver.Conflict conflict : second.value().conflicts) {
            if (conflict.decision == ConflictResolver.Decision.REPLACE) {
                hasReplace = true;
            }
            assertFalse("при повторном патче не должно быть неразрешимых конфликтов",
                    conflict.decision == ConflictResolver.Decision.REJECT);
        }
        assertTrue("записи платформы заменяются, а не дублируются", hasReplace);

        Result<PatchOutcome> secondPatch = engine.patch(second.value(), patched, keyDir,
                SigningKeys.DEFAULT_ALIAS, "host-repatched.apk", outDir);
        assertTrue(secondPatch.errorMessage(), secondPatch.isOk());
        assertTrue(secondPatch.value().succeeded());
        assertTrue(secondPatch.value().repatch);
        // Ключ тот же: обновления ставятся без удаления (§7.8).
        assertEquals(firstPatch.value().signatureFingerprint,
                secondPatch.value().signatureFingerprint);

        Result<PatchPlan> third = engine.plan(secondPatch.value().output, matchingProfile(),
                Arrays.asList(AbiSupport.ARM64_V8A), null, "AA:BB:CC:DD", null);
        assertTrue(third.errorMessage(), third.isOk());
        assertTrue(third.value().repatch);
        assertTrue(third.value().canProceed());
        assertEquals("имя runtime DEX не должно накапливать classesN.dex",
                first.value().runtimeDexEntry, third.value().runtimeDexEntry);
        assertEquals(APP_CLASS, third.value().entryPoint.originalApplicationName);

        Result<PatchOutcome> thirdPatch = engine.patch(third.value(), secondPatch.value().output,
                keyDir, SigningKeys.DEFAULT_ALIAS, "host-repatched-3.apk", outDir);
        assertTrue(thirdPatch.errorMessage(), thirdPatch.isOk());
        assertTrue(thirdPatch.value().succeeded());
        assertEquals(first.value().runtimeDexEntry, third.value().runtimeDexEntry);

        // В итоговом APK нет дублей записей платформы и ровно один recovery-экран.
        try (ZipFile zip = new ZipFile(secondPatch.value().output)) {
            int dexCount = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                if (second.value().runtimeDexEntry.equals(entries.nextElement().getName())) {
                    dexCount++;
                }
            }
            assertEquals(1, dexCount);
        }
        com.android.apksig.ApkVerifier.Result verification =
                new com.android.apksig.ApkVerifier.Builder(secondPatch.value().output)
                        .build().verify();
        assertTrue(verification.isVerified());

        assertTrue(readZipEntry(thirdPatch.value().output, RuntimePayload.ENTRY_ADAPTER)
                .contains("\"originalApplication\":\"" + APP_CLASS + '"'));
    }

    @Test
    public void repatchWithMissingOriginalApplicationIsBlocked() throws Exception {
        Result<PatchPlan> first = planDefault();
        assertTrue(first.errorMessage(), first.isOk());
        Result<PatchOutcome> patched = engine.patch(first.value(), inputApk, keyDir,
                SigningKeys.DEFAULT_ALIAS, "host-patched.apk", outDir);
        assertTrue(patched.errorMessage(), patched.isOk());

        File damaged = apkWithAdapter(patched.value().output,
                "{\"schemaVersion\":1,\"targetPackage\":\"" + PACKAGE + "\"}");
        Result<PatchPlan> planned = engine.plan(damaged, matchingProfile(),
                Arrays.asList(AbiSupport.ARM64_V8A), null, "AA:BB:CC:DD", null);
        assertTrue(planned.errorMessage(), planned.isOk());
        assertFalse("без originalApplication нельзя безопасно повторять патч",
                planned.value().canProceed());
        assertTrue(planned.value().toText().contains("originalApplication"));

        Result<PatchOutcome> refused = engine.patch(planned.value(), damaged, keyDir,
                SigningKeys.DEFAULT_ALIAS, "lost-host.apk", outDir);
        assertTrue(refused.isOk());
        assertFalse(refused.value().succeeded());
        assertFalse(new File(outDir, "lost-host.apk").exists());
    }

    @Test
    public void repatchWithInvalidOriginalApplicationIsBlocked() throws Exception {
        Result<PatchPlan> first = planDefault();
        assertTrue(first.errorMessage(), first.isOk());
        Result<PatchOutcome> patched = engine.patch(first.value(), inputApk, keyDir,
                SigningKeys.DEFAULT_ALIAS, "host-patched.apk", outDir);
        assertTrue(patched.errorMessage(), patched.isOk());

        String[] invalidValues = {
                "7",
                "\"dev.moduled.runtime.RuntimeApplication\""
        };
        for (int i = 0; i < invalidValues.length; i++) {
            File damaged = apkWithAdapter(patched.value().output,
                    "{\"schemaVersion\":1,\"originalApplication\":"
                            + invalidValues[i] + "}");
            Result<PatchPlan> planned = engine.plan(damaged, matchingProfile(),
                    Arrays.asList(AbiSupport.ARM64_V8A), null, "AA:BB:CC:DD", null);
            assertTrue(planned.errorMessage(), planned.isOk());
            assertFalse("некорректный originalApplication нельзя принимать молча",
                    planned.value().canProceed());
            assertTrue(planned.value().toText().contains("originalApplication"));
        }
    }

    @Test
    public void patchWithoutPlanBlockersOnlyIsRefused() {
        Result<PatchPlan> planned = engine.plan(inputApk, matchingProfile(),
                Arrays.asList(AbiSupport.ARM64_V8A), "11:22", "AA:BB", null);
        assertTrue(planned.isOk());
        assertFalse(planned.value().canProceed());
        Result<PatchOutcome> patched = engine.patch(planned.value(), inputApk, keyDir,
                SigningKeys.DEFAULT_ALIAS, "host-patched.apk", outDir);
        assertTrue(patched.isOk());
        assertFalse("патч с блокерами не должен публиковать файл",
                patched.value().succeeded());
        assertEquals(null, patched.value().output);
        assertTrue(patched.value().toReportText().contains("BLOCKER"));
    }

    @Test
    public void patchRefusesSourceChangedAfterPlanning() throws Exception {
        Result<PatchPlan> planned = planDefault();
        assertTrue(planned.errorMessage(), planned.isOk());
        byte[] changed = Files.readAllBytes(inputApk.toPath());
        changed[changed.length - 1] ^= 0x01;
        Files.write(inputApk.toPath(), changed);

        Result<PatchOutcome> patched = engine.patch(planned.value(), inputApk, keyDir,
                SigningKeys.DEFAULT_ALIAS, "changed.apk", outDir);
        assertFalse(patched.isOk());
        assertEquals("APK_CHANGED", patched.errorCode());
        assertFalse(new File(outDir, "changed.apk").exists());
    }

    private String readZipEntry(File apk, String name) throws Exception {
        try (ZipFile zip = new ZipFile(apk)) {
            ZipEntry entry = zip.getEntry(name);
            assertNotNull(entry);
            try (java.io.InputStream in = zip.getInputStream(entry)) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }

    private File apkWithAdapter(File source, String adapterJson) throws Exception {
        File target = folder.newFile("adapter-damaged-" + System.nanoTime() + ".apk");
        try (ZipFile zip = new ZipFile(source);
             ZipOutputStream out = new ZipOutputStream(new FileOutputStream(target))) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry sourceEntry = entries.nextElement();
                String name = sourceEntry.getName();
                if (sourceEntry.isDirectory()) {
                    out.putNextEntry(new ZipEntry(name));
                    out.closeEntry();
                    continue;
                }
                byte[] content;
                if (RuntimePayload.ENTRY_ADAPTER.equals(name)) {
                    content = adapterJson.getBytes(StandardCharsets.UTF_8);
                } else {
                    try (java.io.InputStream in = zip.getInputStream(sourceEntry)) {
                        content = in.readAllBytes();
                    }
                }
                addDeflated(out, name, content);
            }
        }
        return target;
    }
}

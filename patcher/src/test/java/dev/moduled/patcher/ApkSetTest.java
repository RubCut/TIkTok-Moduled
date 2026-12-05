package dev.moduled.patcher;

import static org.junit.Assert.*;

import dev.moduled.core.Hashing;
import dev.moduled.core.Result;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ApkSetTest {
    private static final String PACKAGE = "com.example.host";
    private static final long VERSION = 2024801030;
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private SigningKeys.Loaded key;
    private File base;
    private File nativeSplit;
    private File languageSplit;
    private File workspace;
    private PatcherEngine engine;
    private int sequence;

    private static <T> T require(Result<T> result) {
        assertTrue(result.errorCode() + ": " + result.errorMessage(), result.isOk());
        return result.value();
    }

    @Before public void setUp() throws Exception {
        key = require(SigningKeys.loadOrCreate(temp.newFolder("keys"), SigningKeys.DEFAULT_ALIAS, SigningProfile.Kind.DEVELOPMENT_SELF_SIGNED));
        workspace = temp.newFolder("work");
        base = apk(TestAxml.manifest(PACKAGE, VERSION, "48.1.3", "com.example.host.HostApplication",
                "com.example.host.provider", "com.example.host.LauncherActivity", 28, 35), true, false, key);
        nativeSplit = split("config.arm64_v8a", null, null, VERSION, PACKAGE, key);
        languageSplit = split("config.en", "base", null, VERSION, PACKAGE, key);
        File payload = temp.newFolder("payload");
        File dex = new File(payload, "runtime.dex");
        Files.write(dex.toPath(), ApplicationDexEditorTest.hostDex(false));
        File library = new File(payload, "libhook.so");
        Files.write(library.toPath(), "native hook fixture".getBytes(StandardCharsets.UTF_8));
        engine = new PatcherEngine(RuntimePayload.builder().dex(dex).nativeLibrary("arm64-v8a", library)
                .runtimeVersion("1.0.4").adapterName("generic").build(), temp.newFolder("patcher"));
    }

    private File apk(byte[] manifest, boolean runnable, boolean nativeLibrary, SigningKeys.Loaded signer) throws Exception {
        return apk(manifest, runnable, runnable, nativeLibrary, signer);
    }

    private File apk(byte[] manifest, boolean runnable, boolean resources, boolean nativeLibrary, SigningKeys.Loaded signer) throws Exception {
        File unsigned = temp.newFile("unsigned-" + sequence++ + ".apk");
        try (ZipOutputStream output = new ZipOutputStream(new FileOutputStream(unsigned))) {
            entry(output, "AndroidManifest.xml", manifest);
            if (runnable) {
                entry(output, "classes.dex", ApplicationDexEditorTest.hostDex(false));
            }
            if (resources) entry(output, "resources.arsc", new byte[] {1, 2, 3, 4});
            if (nativeLibrary) entry(output, "lib/arm64-v8a/libhost.so", new byte[] {4, 3, 2, 1});
            entry(output, "assets/preserved.txt", "preserved content".getBytes(StandardCharsets.UTF_8));
        }
        File signed = temp.newFile("signed-" + sequence++ + ".apk");
        require(PatcherEngine.sign(unsigned, signed, signer, false));
        return signed;
    }

    private File split(String name, String configFor, String dependency, long version,
                       String pkg, SigningKeys.Loaded signer) throws Exception {
        return apk(TestAxml.splitManifest(pkg, version, name, configFor, dependency), false,
                name.equals("config.arm64_v8a"), signer);
    }

    private static void entry(ZipOutputStream output, String name, byte[] bytes) throws Exception {
        ZipEntry entry = new ZipEntry(name);
        if (name.equals("resources.arsc")) {
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(bytes);
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(bytes.length);
            entry.setCompressedSize(bytes.length);
            entry.setCrc(crc.getValue());
        }
        output.putNextEntry(entry);
        output.write(bytes);
        output.closeEntry();
    }

    private File bundle(String extension, Map<String, File> members) throws Exception {
        File archive = temp.newFile("bundle-" + sequence++ + "." + extension);
        try (ZipOutputStream output = new ZipOutputStream(new FileOutputStream(archive))) {
            entry(output, "info.json", "{}".getBytes(StandardCharsets.UTF_8));
            for (Map.Entry<String, File> member : members.entrySet()) {
                entry(output, member.getKey(), Files.readAllBytes(member.getValue().toPath()));
            }
        }
        return archive;
    }

    private Map<String, File> members() {
        Map<String, File> files = new LinkedHashMap<>();
        files.put("splits/native.apk", nativeSplit);
        files.put("base.apk", base);
        files.put("splits/language.apk", languageSplit);
        return files;
    }

    private static byte[] bytes(File apk, String name) throws Exception {
        try (ZipFile zip = new ZipFile(apk)) { return zip.getInputStream(zip.getEntry(name)).readAllBytes(); }
    }

    @Test public void opensEachBundleFormatBaseFirstAndCleansOnlyItsWorkspace() throws Exception {
        for (String extension : List.of("apkm", "xapk", "apks")) {
            File source = bundle(extension, members());
            ApkSet set = require(ApkSet.open(source, workspace));
            File extractedBase = set.base.file;
            assertTrue(set.isBundle());
            assertEquals(3, set.members.size());
            assertEquals(set.base, set.members.get(0));
            assertTrue(set.abis.contains("arm64-v8a"));
            assertEquals(1, workspace.list().length);
            set.close();
            assertFalse(extractedBase.exists());
            assertEquals(0, workspace.list().length);
            assertTrue(source.exists());
        }
        try (ApkSet set = require(ApkSet.open(base, workspace))) {
            assertFalse(set.isBundle());
            assertEquals(base, set.base.file);
        }
        assertTrue(base.exists());
    }

    @Test public void patchesAndRepatchesFullSetWithSameCertificateAndUnchangedSplitContents() throws Exception {
        File source = bundle("apkm", members());
        byte[] original = Files.readAllBytes(source.toPath());
        File output = temp.newFolder("output");
        try (ApkSet set = require(ApkSet.open(source, workspace))) {
            PatchPlan plan = require(set.plan(engine, null, List.of(AbiSupport.ARM64_V8A), null, key.fingerprint));
            assertTrue(plan.toText(), plan.canProceed());
            PatchOutcome patched = require(set.patch(engine, plan, key, "patched.apks", output, null));
            assertTrue(patched.succeeded());
            assertEquals(Hashing.sha256Hex(Files.readAllBytes(patched.output.toPath())), patched.sha256);
            try (ApkSet result = require(ApkSet.open(patched.output, workspace))) {
                assertEquals(3, result.members.size());
                assertTrue(result.base.alreadyPatched());
                for (ApkAnalysis member : result.members) {
                    assertEquals(ApkSet.signerFingerprints(result.base.file), ApkSet.signerFingerprints(member.file));
                    assertTrue(require(ApkStructureCheck.check(member.file, 35, member.looksLikeSplit)).installable());
                }
                for (int i = 1; i < set.members.size(); i++) {
                    assertArrayEquals(bytes(set.members.get(i).file, "AndroidManifest.xml"),
                            bytes(result.members.get(i).file, "AndroidManifest.xml"));
                    assertArrayEquals(bytes(set.members.get(i).file, "assets/preserved.txt"),
                            bytes(result.members.get(i).file, "assets/preserved.txt"));
                }
                PatchPlan secondPlan = require(result.plan(engine, null, List.of(AbiSupport.ARM64_V8A), null, key.fingerprint));
                PatchOutcome second = require(result.patch(engine, secondPlan, key, "repatched.apks", output, null));
                assertTrue(second.repatch);
                try (ApkSet repatched = require(ApkSet.open(second.output, workspace))) {
                    assertEquals(3, repatched.members.size());
                    assertEquals(result.base.dexEntries.size(), repatched.base.dexEntries.size());
                }
            }
        }
        assertArrayEquals(original, Files.readAllBytes(source.toPath()));
        assertEquals(0, workspace.list().length);
    }

    private void rejects(Map<String, File> files, String message) throws Exception {
        Result<ApkSet> result = ApkSet.open(bundle("apkm", files), workspace);
        assertFalse(result.isOk());
        assertTrue(result.errorMessage(), result.errorMessage().contains(message));
        assertEquals(0, workspace.list().length);
    }

    @Test public void rejectsMixedPackagesVersionsSignersAndDuplicateSplits() throws Exception {
        rejects(Map.of("base.apk", base, "wrong.apk", split("config.en", null, null, VERSION + 1, PACKAGE, key)), "version");
        rejects(Map.of("base.apk", base, "wrong.apk", split("config.en", null, null, VERSION, "com.other.app", key)), "package");
        SigningKeys.Loaded other = require(SigningKeys.loadOrCreate(temp.newFolder("other-key"), SigningKeys.DEFAULT_ALIAS, SigningProfile.Kind.DEVELOPMENT_SELF_SIGNED));
        rejects(Map.of("base.apk", base, "wrong.apk", split("config.en", null, null, VERSION, PACKAGE, other)), "certificates");
        rejects(Map.of("base.apk", base, "a.apk", languageSplit, "b.apk", languageSplit), "Duplicate split");
        rejects(Map.of("base.apk", base, "base2.apk", base), "Multiple base");
        rejects(Map.of("a.apk", nativeSplit), "No base");
    }

    @Test public void rejectsMissingFeatureDependenciesAndUnsafeArchives() throws Exception {
        rejects(Map.of("base.apk", base, "feature.apk", split("config.feature", "missing", null, VERSION, PACKAGE, key)), "Missing feature");
        rejects(Map.of("base.apk", base, "feature.apk", split("feature", null, "missing", VERSION, PACKAGE, key)), "Missing required");
        rejects(Map.of("base.apk", base, "../escape.apk", nativeSplit), "Unsafe");
        rejects(Map.of("base.apk", base, "main.obb", nativeSplit), "OBB");
        assertFalse(ApkSet.open(nativeSplit, workspace).isOk());
    }

    @Test public void refusesChangedSplitsAndLeavesNoPublishedPartialResult() throws Exception {
        try (ApkSet set = require(ApkSet.open(bundle("apks", members()), workspace))) {
            PatchPlan plan = require(set.plan(engine, null, List.of(AbiSupport.ARM64_V8A), null, key.fingerprint));
            File output = temp.newFolder("failed-output");
            Files.write(set.members.get(1).file.toPath(), new byte[] {0});
            Result<PatchOutcome> result = set.patch(engine, plan, key, "changed.apks", output, null);
            assertFalse(result.isOk());
            assertTrue(result.errorMessage(), result.errorMessage().contains("changed"));
            assertEquals(0, output.list().length);
        }
    }

    @Test public void rejectsCyclicSplitDependenciesAndAcceptsACompleteChain() throws Exception {
        File self = split("self", null, "self", VERSION, PACKAGE, key);
        rejects(Map.of("base.apk", base, "self.apk", self), "Cyclic split dependency");
        File first = split("first", null, "second", VERSION, PACKAGE, key);
        File second = split("second", "first", null, VERSION, PACKAGE, key);
        rejects(Map.of("base.apk", base, "first.apk", first, "second.apk", second), "Cyclic split dependency");
        File leaf = split("second", "base", null, VERSION, PACKAGE, key);
        try (ApkSet accepted = require(ApkSet.open(bundle("apks", Map.of("base.apk", base, "first.apk", first, "second.apk", leaf)), workspace))) {
            assertEquals(3, accepted.members.size());
        }
    }

    @Test public void plansUsingNativeAbisFromSplitsAndDoesNotGuessAnUnavailableAbi() throws Exception {
        try (ApkSet set = require(ApkSet.open(bundle("apkm", members()), workspace))) {
            assertTrue(set.base.abis.isEmpty());
            PatchPlan supported = require(set.plan(engine, null, List.of(AbiSupport.ARM64_V8A), null, key.fingerprint));
            assertTrue(supported.canProceed());
            assertEquals(List.of("arm64-v8a"), supported.keptAbis);
            CompatibilityProfile profile = CompatibilityProfile.builder("bundle-arm64").packageId(PACKAGE)
                    .versionCodes(VERSION).abiName("arm64-v8a").supportedAbis(AbiSupport.ARM64_V8A).build();
            PatchPlan withProfile = require(set.plan(engine, profile, List.of(AbiSupport.ARM64_V8A), null, key.fingerprint));
            assertTrue(withProfile.toText(), withProfile.canProceed());
            PatchPlan wrong = require(set.plan(engine, null, List.of(AbiSupport.ARMEABI_V7A), null, key.fingerprint));
            assertFalse(wrong.canProceed());
        }
    }

    @Test public void preservesResourceOnlySplitAndAcceptsOneBaseArchiveAsStandalone() throws Exception {
        File resources = apk(TestAxml.splitManifest(PACKAGE, VERSION, "config.resources", null, null), false, true, false, key);
        try (ApkSet set = require(ApkSet.open(bundle("apks", Map.of("base.apk", base, "resource.apk", resources)), workspace))) {
            assertTrue(set.members.get(1).dexEntries.isEmpty());
            PatchPlan plan = require(set.plan(engine, null, List.of(AbiSupport.ARM64_V8A), null, key.fingerprint));
            PatchOutcome outcome = require(set.patch(engine, plan, key, "resource.apks", temp.newFolder("resources-output"), null));
            try (ApkSet patched = require(ApkSet.open(outcome.output, workspace))) {
                assertArrayEquals(bytes(resources, "resources.arsc"), bytes(patched.members.get(1).file, "resources.arsc"));
                assertTrue(patched.members.get(1).dexEntries.isEmpty());
            }
        }
        try (ApkSet single = require(ApkSet.open(bundle("xapk", Map.of("base.apk", base)), workspace))) {
            assertFalse(single.isBundle());
            PatchPlan plan = require(single.plan(engine, null, List.of(AbiSupport.ARM64_V8A), null, key.fingerprint));
            PatchOutcome outcome = require(single.patch(engine, plan, key, "single.apk", temp.newFolder("single-output"), null));
            assertTrue(require(ApkAnalyzer.analyze(outcome.output)).alreadyPatched());
        }
    }

    @Test public void rejectsBaseWithoutRequiredSplitsAndMissingSplitTypes() throws Exception {
        File requiresSplits = apk(TestAxml.splitManifest(PACKAGE, VERSION, null, null, null, true, null, null), true, false, key);
        assertFalse(ApkSet.open(requiresSplits, workspace).isOk());
        rejects(Map.of("base.apk", requiresSplits), "requires splits");
        File requiresTypes = apk(TestAxml.splitManifest(PACKAGE, VERSION, null, null, null, true, "config.abi,config.density", null), true, false, key);
        rejects(Map.of("base.apk", requiresTypes, "native.apk", nativeSplit), "split types");
        File provides = apk(TestAxml.splitManifest(PACKAGE, VERSION, "config.complete", null, null, false, null, "config.abi,config.density"), false, false, key);
        try (ApkSet accepted = require(ApkSet.open(bundle("apks", Map.of("base.apk", requiresTypes, "split.apk", provides)), workspace))) {
            assertEquals(2, accepted.members.size());
        }
    }

    @Test public void cancellationCleansWorkspaceAndKeepsExistingOutput() throws Exception {
        File source = bundle("apks", members());
        Thread.currentThread().interrupt();
        try { assertFalse(ApkSet.open(source, workspace).isOk()); }
        finally { Thread.interrupted(); }
        assertEquals(0, workspace.list().length);
        try (ApkSet set = require(ApkSet.open(source, workspace))) {
            PatchPlan plan = require(set.plan(engine, null, List.of(AbiSupport.ARM64_V8A), null, key.fingerprint));
            File output = temp.newFolder("cancelled-output");
            File existing = new File(output, "cancelled.apks");
            byte[] original = {9, 8, 7};
            Files.write(existing.toPath(), original);
            Result<PatchOutcome> cancelled = set.patch(engine, plan, key, existing.getName(), output,
                    (percent, stage) -> { if (stage.equals("Signing bundle splits")) throw new IllegalStateException("cancelled"); });
            assertFalse(cancelled.isOk());
            assertArrayEquals(original, Files.readAllBytes(existing.toPath()));
            assertEquals(1, output.list().length);
        }
    }

    @Test public void verifiesOuterCrcAndEnforcesIndividualApkLimitBeforeExtraction() throws Exception {
        for (boolean oversize : List.of(false, true)) {
            File source = bundle("apks", members());
            byte[] archive = Files.readAllBytes(source.toPath());
            for (int i = 0; i < archive.length - 46; i++) {
                if (archive[i] == 'P' && archive[i + 1] == 'K' && archive[i + 2] == 1 && archive[i + 3] == 2) {
                    int length = (archive[i + 28] & 255) | (archive[i + 29] & 255) << 8;
                    String name = new String(archive, i + 46, length, StandardCharsets.UTF_8);
                    if (!name.equals("splits/native.apk")) continue;
                    if (oversize) {
                        int size = (int) dev.moduled.core.Limits.MAX_APK_FILE_BYTES + 1;
                        for (int b = 0; b < 4; b++) archive[i + 24 + b] = (byte) (size >>> (8 * b));
                    } else archive[i + 16] ^= 1;
                    break;
                }
            }
            Files.write(source.toPath(), archive);
            Result<ApkSet> result = ApkSet.open(source, workspace);
            assertFalse(result.isOk());
            assertTrue(result.errorMessage(), result.errorMessage().contains(oversize ? "size limit" : "CRC"));
            assertEquals(0, workspace.list().length);
        }
    }
}

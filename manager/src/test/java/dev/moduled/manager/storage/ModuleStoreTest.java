package dev.moduled.manager.storage;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import dev.moduled.core.Limits;
import dev.moduled.core.Hashing;
import dev.moduled.manager.repo.OfficialRepository;
import dev.moduled.core.Result;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Хранилище модулей (ТЗ §11, §13.3, PKG-05/PKG-06, CFG-03..CFG-06, CFG-11).
 */
public class ModuleStoreTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private ModuleStore store;
    private File packages;

    @Before
    public void setUp() throws IOException {
        store = new ModuleStore(tmp.newFolder("modules"));
        packages = tmp.newFolder("packages");
    }

    private Result<InstallOutcome> install(File archive) {
        return store.install(InstallRequest.fromFile(archive).build());
    }

    @Test public void changesAfterVerifiedApplyBecomePendingAgainWithoutLosingData() throws IOException {
        File archive = TestModulePackage.buildValid(packages, "first.zip", "sample.module", "1.0", 1);
        assertTrue(install(archive).isOk());
        assertTrue(store.markAppliedGeneration("sample.module", 7).isOk());
        assertFalse(store.get("sample.module").value().pendingApply(7));
        assertTrue(store.setEnabled("sample.module", true).isOk());
        assertTrue(store.get("sample.module").value().pendingApply(7));
        assertTrue(store.markAppliedGeneration("sample.module", 7).isOk());
        byte[] config = "country=JP".getBytes(StandardCharsets.UTF_8);
        assertTrue(store.writeConfig("sample.module", config).isOk());
        assertTrue(store.get("sample.module").value().pendingApply(7));
        assertTrue(store.get("sample.module").value().state.enabled);
        assertArrayEquals(config, store.readConfig("sample.module").value());
        assertTrue(store.markAppliedGeneration("sample.module", 7).isOk());
        assertTrue(store.install(InstallRequest.fromFile(archive).confirmReplace(true).build()).isOk());
        assertTrue(store.get("sample.module").value().pendingApply(7));
        assertArrayEquals(config, store.readConfig("sample.module").value());
    }

    @Test
    public void officialInstallCanBeEnabledWithoutTrustWarningAndUpdatedWithoutReplacementPrompt() throws IOException {
        File first = TestModulePackage.buildValid(packages, "v1.zip", "sample.module", "1.0", 1);
        Result<InstallOutcome> result = store.install(InstallRequest.fromRepository(first, OfficialRepository.CATALOG_URL)
                .archiveSha256(Hashing.sha256Hex(Files.readAllBytes(first.toPath())))
                .trustConfirmed(true).build());
        assertTrue(result.errorMessage(), result.isOk());
        assertTrue(result.value().record.state.trustConfirmed);
        assertFalse(result.value().record.state.enabled); // Installing is not an automatic enable.
        assertTrue(store.setEnabled("sample.module", true).isOk());
        assertTrue(store.writeConfig("sample.module", "country=us".getBytes(StandardCharsets.UTF_8)).isOk());
        File second = TestModulePackage.buildValid(packages, "v2.zip", "sample.module", "1.1", 2);
        Result<InstallOutcome> updated = store.install(InstallRequest.fromRepository(second, OfficialRepository.CATALOG_URL)
                .trustConfirmed(true).build());
        assertTrue(updated.errorMessage(), updated.isOk());
        assertTrue(updated.value().record.state.trustConfirmed);
        assertTrue(updated.value().record.state.enabled);
        assertEquals("country=us", new String(store.readConfig("sample.module").value(), StandardCharsets.UTF_8));
        assertEquals("INSTALL_REQUIRES_CONFIRMATION", store.install(InstallRequest.fromFile(second).build()).errorCode());
    }

    @Test
    public void officialSourceDoesNotSilentlyReplaceLocalModuleOrAcceptWrongHash() throws IOException {
        File first = TestModulePackage.buildValid(packages, "v1.zip", "sample.module", "1.0", 1);
        assertTrue(install(first).isOk());
        assertFalse(store.get("sample.module").value().state.trustConfirmed);
        File second = TestModulePackage.buildValid(packages, "v2.zip", "sample.module", "1.1", 2);
        assertEquals("INSTALL_REQUIRES_CONFIRMATION", store.install(InstallRequest.fromRepository(second,
                OfficialRepository.CATALOG_URL).trustConfirmed(true).build()).errorCode());
        assertEquals("INSTALL_HASH_MISMATCH", store.install(InstallRequest.fromRepository(second,
                OfficialRepository.CATALOG_URL).trustConfirmed(true).archiveSha256("a".repeat(64)).build()).errorCode());
        assertEquals(1L, store.get("sample.module").value().manifest.versionCode);
    }

    @Test
    public void installsNewModuleDisabledByDefault() throws IOException {
        File archive = TestModulePackage.buildValid(packages, "sample.zip",
                "sample.module", "1.0.0", 1);
        Result<InstallOutcome> result = install(archive);
        assertTrue(result.errorMessage(), result.isOk());
        ModuleRecord record = result.value().record;
        assertEquals("sample.module", record.id());
        assertFalse("Новый сторонний модуль устанавливается выключенным (§11)",
                record.state.enabled);
        assertFalse(result.value().update);
        assertTrue(new File(record.directory, "classes.dex").isFile());
        assertTrue(new File(record.directory, "module.json").isFile());
        assertTrue(new File(record.directory, "config.txt").isFile());
        assertTrue(new File(record.directory, "default-config.txt").isFile());
        assertFalse("DEX hash must be computed", record.dexSha256.isEmpty());
    }

    @Test
    public void rejectsBrokenPackages() throws IOException {
        File badManifest = TestModulePackage.build(packages, "bad-manifest.zip",
                "{ not json", TestModulePackage.validDex());
        assertEquals("MANIFEST_BAD_JSON", install(badManifest).errorCode());

        File badDex = TestModulePackage.build(packages, "bad-dex.zip",
                TestModulePackage.manifest("a.module", "1.0", 1, 1, "A", "dev.moduled.demo"),
                "not a dex".getBytes(StandardCharsets.UTF_8));
        assertTrue(install(badDex).errorCode().startsWith("DEX_"));

        File extraFile = new File(packages, "extra.zip");
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(
                Files.newOutputStream(extraFile.toPath()))) {
            out.putNextEntry(new java.util.zip.ZipEntry("module.json"));
            out.write(TestModulePackage.manifest("a.module", "1.0", 1, 1, "A", "dev.moduled.demo")
                    .getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new java.util.zip.ZipEntry("classes.dex"));
            out.write(TestModulePackage.validDex());
            out.closeEntry();
            out.putNextEntry(new java.util.zip.ZipEntry("lib/arm64-v8a/libx.so"));
            out.write(new byte[] {1, 2, 3});
            out.closeEntry();
        }
        assertEquals("PACKAGE_LAYOUT", install(extraFile).errorCode());

        File zipSlip = new File(packages, "slip.zip");
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(
                Files.newOutputStream(zipSlip.toPath()))) {
            out.putNextEntry(new java.util.zip.ZipEntry("../../evil.sh"));
            out.write("rm -rf".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        assertEquals("ARCHIVE_PATH_TRAVERSAL", install(zipSlip).errorCode());

        assertEquals("INSTALL_NO_INPUT", store.install(
                InstallRequest.fromFile(new File(packages, "absent.zip")).build()).errorCode());
    }

    /** PKG-06: установка поверх существующего ID требует подтверждения. */
    @Test
    public void replacingExistingIdRequiresConfirmation() throws IOException {
        File first = TestModulePackage.buildValid(packages, "v1.zip", "sample.module", "1.0.0", 1);
        assertTrue(install(first).isOk());
        File second = TestModulePackage.buildValid(packages, "v2.zip", "sample.module", "1.1.0", 2);

        Result<InstallOutcome> blocked = install(second);
        assertFalse(blocked.isOk());
        assertEquals("INSTALL_REQUIRES_CONFIRMATION", blocked.errorCode());
        assertTrue(blocked.errorMessage().contains("does not confirm"));

        Result<InstallOutcome> confirmed = store.install(
                InstallRequest.fromFile(second).confirmReplace(true).build());
        assertTrue(confirmed.errorMessage(), confirmed.isOk());
        assertTrue(confirmed.value().update);
        assertEquals(2L, confirmed.value().record.manifest.versionCode);
    }

    /** §14.2: смена авторского ключа требует нового согласия. */
    @Test
    public void keyChangeRequiresConsent() throws IOException {
        File first = TestModulePackage.buildValid(packages, "v1.zip", "sample.module", "1.0.0", 1);
        assertTrue(store.install(InstallRequest.fromFile(first)
                .authorKeyFingerprint("a".repeat(64))
                .trustConfirmed(true)
                .build()).isOk());

        File second = TestModulePackage.buildValid(packages, "v2.zip", "sample.module", "1.1.0", 2);
        Result<InstallOutcome> blocked = store.install(InstallRequest.fromFile(second)
                .confirmReplace(true)
                .authorKeyFingerprint("b".repeat(64))
                .build());
        assertEquals("INSTALL_KEY_CHANGED", blocked.errorCode());

        Result<InstallOutcome> confirmed = store.install(InstallRequest.fromFile(second)
                .confirmReplace(true)
                .confirmNewKey(true)
                .authorKeyFingerprint("b".repeat(64))
                .build());
        assertTrue(confirmed.isOk());
        assertEquals("b".repeat(64), confirmed.value().record.state.authorKeyFingerprint);
    }

    /** §13.3: обновление сохраняет конфиг и данные. */
    @Test
    public void updatePreservesConfig() throws IOException {
        File first = TestModulePackage.buildValid(packages, "v1.zip", "sample.module", "1.0.0", 1);
        assertTrue(install(first).isOk());
        byte[] config = "region=us\r\ncomment=сохранить".getBytes(StandardCharsets.UTF_8);
        assertTrue(store.writeConfig("sample.module", config).isOk());

        File second = TestModulePackage.buildValid(packages, "v2.zip", "sample.module", "1.1.0", 2);
        Result<InstallOutcome> updated = store.install(
                InstallRequest.fromFile(second).confirmReplace(true).build());
        assertTrue(updated.isOk());
        assertArrayEquals(config, store.readConfig("sample.module").value());
    }

    @Test
    public void enableDisableIsPersisted() throws IOException {
        File archive = TestModulePackage.buildValid(packages, "sample.zip",
                "sample.module", "1.0.0", 1);
        assertTrue(install(archive).isOk());
        assertTrue(store.setEnabled("sample.module", true).isOk());
        assertTrue(store.get("sample.module").value().state.enabled);
        assertTrue(store.setEnabled("sample.module", false).isOk());
        assertFalse(store.get("sample.module").value().state.enabled);
        assertEquals("MODULE_NOT_FOUND", store.setEnabled("absent.module", true).errorCode());
    }

    /** §11: безопасное значение по умолчанию — сохранить конфиг; CFG-11: восстановление. */
    @Test
    public void uninstallKeepsConfigAndReinstallRestoresIt() throws IOException {
        File archive = TestModulePackage.buildValid(packages, "sample.zip",
                "sample.module", "1.0.0", 1);
        assertTrue(install(archive).isOk());
        byte[] config = "ключ=значение".getBytes(StandardCharsets.UTF_8);
        assertTrue(store.writeConfig("sample.module", config).isOk());

        assertTrue(store.uninstall("sample.module", true).isOk());
        assertFalse(store.get("sample.module").isOk());
        assertTrue(store.hasKeptConfig("sample.module"));

        Result<InstallOutcome> reinstalled = install(archive);
        assertTrue(reinstalled.isOk());
        assertTrue("Пользователю показывается восстановленный конфиг",
                reinstalled.value().configRestored);
        assertArrayEquals(config, store.readConfig("sample.module").value());
    }

    @Test
    public void uninstallWithoutKeepingConfigDropsIt() throws IOException {
        File archive = TestModulePackage.buildValid(packages, "sample.zip",
                "sample.module", "1.0.0", 1);
        assertTrue(install(archive).isOk());
        assertTrue(store.writeConfig("sample.module", "secret".getBytes(StandardCharsets.UTF_8)).isOk());
        assertTrue(store.uninstall("sample.module", false).isOk());
        assertFalse(store.hasKeptConfig("sample.module"));
        Result<InstallOutcome> reinstalled = install(archive);
        assertTrue(reinstalled.isOk());
        assertFalse(reinstalled.value().configRestored);
        assertEquals(0, store.readConfig("sample.module").value().length);
    }

    /** CFG-03/CFG-04: точные байты без преобразований. */
    @Test
    public void configIsStoredByteForByte() throws IOException {
        File archive = TestModulePackage.buildValid(packages, "sample.zip",
                "sample.module", "1.0.0", 1);
        assertTrue(install(archive).isOk());
        byte[] exact = "\uFEFFa = 1\r\n\tb=2  \r\nбез финального перевода".getBytes(StandardCharsets.UTF_8);
        assertTrue(store.writeConfig("sample.module", exact).isOk());
        assertArrayEquals(exact, store.readConfig("sample.module").value());

        // Пустой конфиг допустим (CFG-02).
        assertTrue(store.writeConfig("sample.module", new byte[0]).isOk());
        assertEquals(0, store.readConfig("sample.module").value().length);
    }

    @Test
    public void configOverLimitIsRejectedAndOldKept() throws IOException {
        File archive = TestModulePackage.buildValid(packages, "sample.zip",
                "sample.module", "1.0.0", 1);
        assertTrue(install(archive).isOk());
        byte[] original = "original".getBytes(StandardCharsets.UTF_8);
        assertTrue(store.writeConfig("sample.module", original).isOk());

        byte[] tooBig = new byte[Limits.MAX_CONFIG_BYTES + 1];
        java.util.Arrays.fill(tooBig, (byte) 'x');
        Result<Void> result = store.writeConfig("sample.module", tooBig);
        assertEquals("CONFIG_TOO_LARGE", result.errorCode());
        assertArrayEquals("Старый конфиг не теряется при ошибке (CFG-06)",
                original, store.readConfig("sample.module").value());
    }

    @Test
    public void invalidUtf8ConfigIsRejected() throws IOException {
        File archive = TestModulePackage.buildValid(packages, "sample.zip",
                "sample.module", "1.0.0", 1);
        assertTrue(install(archive).isOk());
        byte[] invalid = new byte[] {'a', (byte) 0xC3, (byte) 0x28};
        assertEquals("CONFIG_NOT_UTF8", store.writeConfig("sample.module", invalid).errorCode());
    }

    @Test
    public void listIgnoresServiceDirectories() throws IOException {
        File archive = TestModulePackage.buildValid(packages, "sample.zip",
                "sample.module", "1.0.0", 1);
        assertTrue(install(archive).isOk());
        Files.createDirectories(store.root().resolve(".staging-junk"));
        Files.createDirectories(store.root().resolve(".previous-sample.module-1"));
        List<ModuleRecord> records = store.list().value();
        assertEquals(1, records.size());
        assertEquals("sample.module", records.get(0).id());
    }

    /** PKG-05: после отказа staging не остаётся в хранилище. */
    @Test
    public void stagingIsCleanedAfterFailure() throws IOException {
        File badDex = TestModulePackage.build(packages, "bad.zip",
                TestModulePackage.manifest("a.module", "1.0", 1, 1, "A", "dev.moduled.demo"),
                "plain text".getBytes(StandardCharsets.UTF_8));
        assertFalse(install(badDex).isOk());
        assertEquals(0, store.cleanStaging());
        try (var stream = Files.list(store.root())) {
            stream.forEach(path -> assertFalse("staging left behind: " + path,
                    path.getFileName().toString().startsWith(".staging-")));
        }
    }

    /** Повреждённое состояние читается консервативно: модуль выключен. */
    @Test
    public void corruptedStateFailsSafe() throws IOException {
        File archive = TestModulePackage.buildValid(packages, "sample.zip",
                "sample.module", "1.0.0", 1);
        assertTrue(install(archive).isOk());
        assertTrue(store.setEnabled("sample.module", true).isOk());
        Files.write(new File(store.root().resolve("sample.module").toFile(), "state.json").toPath(),
                "мусор вместо json".getBytes(StandardCharsets.UTF_8));
        ModuleRecord record = store.get("sample.module").value();
        assertFalse("Повреждённое состояние не включает модуль", record.state.enabled);
    }

    @Test
    public void freshModuleStaysDisabledEvenWhenEnableAfterInstallWasRequested() throws IOException {
        File archive = TestModulePackage.buildValid(packages, "region.zip",
                "dev.moduled.region", "1.0.0", 1);
        Result<InstallOutcome> result = store.install(InstallRequest.fromFile(archive)
                .enableAfterInstall(true)
                .trustConfirmed(true)
                .build());
        assertTrue(result.errorMessage(), result.isOk());
        assertFalse(result.value().enabled);
        assertEquals(ModuleState.Origin.LOCAL_FILE, result.value().record.state.origin);
    }

    @Test public void legacyBundledStateRetainsEnabledTrustAndAppliedGeneration() {
        ModuleState state = ModuleState.decode("{\"origin\":\"BUNDLED\",\"bundled\":true,"
                + "\"enabled\":true,\"trustConfirmed\":true,\"appliedGeneration\":42}");
        assertEquals(ModuleState.Origin.LOCAL_FILE, state.origin);
        assertTrue(state.enabled);
        assertTrue(state.trustConfirmed);
        assertEquals(42, state.appliedGeneration);
        assertFalse(state.encode().contains("bundled"));
    }

    @Test
    public void freshInstallUsesSeparateFactoryConfig() throws IOException {
        byte[] defaults = "\uFEFFenabled=true\r\nkey=значение  ".getBytes(StandardCharsets.UTF_8);
        File archive = TestModulePackage.buildValid(packages, "default.zip",
                "sample.module", "1.0.0", 1, defaults);
        Result<InstallOutcome> installed = install(archive);
        assertTrue(installed.errorMessage(), installed.isOk());
        assertFalse("Factory defaults are not a restored user config", installed.value().configRestored);
        assertArrayEquals(defaults, store.readConfig("sample.module").value());
        assertArrayEquals(defaults, store.readDefaultConfig("sample.module").value());

        assertTrue(store.writeConfig("sample.module", "custom".getBytes(StandardCharsets.UTF_8)).isOk());
        assertArrayEquals(defaults, store.readDefaultConfig("sample.module").value());
        assertArrayEquals(defaults, store.resetConfig("sample.module").value());
        assertArrayEquals(defaults, store.readConfig("sample.module").value());
    }

    @Test
    public void resetUsesOnlyTheSelectedModulesDefaults() throws IOException {
        byte[] firstDefaults = "region=US".getBytes(StandardCharsets.UTF_8);
        byte[] secondDefaults = "enabled=true".getBytes(StandardCharsets.UTF_8);
        assertTrue(install(TestModulePackage.buildValid(packages, "first.zip",
                "first.module", "1.0.0", 1, firstDefaults)).isOk());
        assertTrue(install(TestModulePackage.buildValid(packages, "second.zip",
                "second.module", "1.0.0", 1, secondDefaults)).isOk());
        byte[] custom = "custom=1".getBytes(StandardCharsets.UTF_8);
        assertTrue(store.writeConfig("first.module", custom).isOk());
        assertTrue(store.writeConfig("second.module", custom).isOk());
        assertTrue(store.resetConfig("first.module").isOk());
        assertArrayEquals(firstDefaults, store.readConfig("first.module").value());
        assertArrayEquals(custom, store.readConfig("second.module").value());
    }

    @Test
    public void updateRefreshesDefaultsButPreservesEvenAnEmptyUserConfig() throws IOException {
        byte[] defaults = "region=US".getBytes(StandardCharsets.UTF_8);
        assertTrue(install(TestModulePackage.buildValid(packages, "first.zip",
                "sample.module", "1.0.0", 1, defaults)).isOk());
        assertTrue(store.writeConfig("sample.module", new byte[0]).isOk());

        byte[] updatedDefaults = "region=GB".getBytes(StandardCharsets.UTF_8);
        File update = TestModulePackage.buildValid(packages, "second.zip",
                "sample.module", "2.0.0", 2, updatedDefaults);
        assertTrue(store.install(InstallRequest.fromFile(update).confirmReplace(true).build()).isOk());
        assertArrayEquals(new byte[0], store.readConfig("sample.module").value());
        assertArrayEquals(updatedDefaults, store.readDefaultConfig("sample.module").value());
        assertTrue(store.resetConfig("sample.module").isOk());
        assertArrayEquals(updatedDefaults, store.readConfig("sample.module").value());
    }

    @Test
    public void reinstallKeepsExplicitlyEmptyConfigInsteadOfApplyingDefaults() throws IOException {
        byte[] defaults = "enabled=true".getBytes(StandardCharsets.UTF_8);
        File archive = TestModulePackage.buildValid(packages, "default.zip",
                "sample.module", "1.0.0", 1, defaults);
        assertTrue(install(archive).isOk());
        assertTrue(store.writeConfig("sample.module", new byte[0]).isOk());
        assertTrue(store.uninstall("sample.module", true).isOk());
        assertTrue(store.hasKeptConfig("sample.module"));
        Result<InstallOutcome> reinstalled = install(archive);
        assertTrue(reinstalled.isOk());
        assertTrue(reinstalled.value().configRestored);
        assertArrayEquals(new byte[0], store.readConfig("sample.module").value());
        assertTrue(store.resetConfig("sample.module").isOk());
        assertArrayEquals(defaults, store.readConfig("sample.module").value());
    }

    @Test
    public void deleteAllThenReinstallUsesFactoryConfig() throws IOException {
        byte[] defaults = "enabled=true".getBytes(StandardCharsets.UTF_8);
        File archive = TestModulePackage.buildValid(packages, "default.zip",
                "sample.module", "1.0.0", 1, defaults);
        assertTrue(install(archive).isOk());
        assertTrue(store.writeConfig("sample.module", "custom".getBytes(StandardCharsets.UTF_8)).isOk());
        assertTrue(store.uninstall("sample.module", false).isOk());
        Result<InstallOutcome> reinstalled = install(archive);
        assertTrue(reinstalled.isOk());
        assertFalse(reinstalled.value().configRestored);
        assertArrayEquals(defaults, store.readConfig("sample.module").value());
    }

    @Test
    public void invalidFactoryConfigCannotReplaceAnInstalledModule() throws IOException {
        byte[] defaults = "original".getBytes(StandardCharsets.UTF_8);
        assertTrue(install(TestModulePackage.buildValid(packages, "first.zip",
                "sample.module", "1.0.0", 1, defaults)).isOk());
        byte[] custom = "custom".getBytes(StandardCharsets.UTF_8);
        assertTrue(store.writeConfig("sample.module", custom).isOk());
        File update = TestModulePackage.buildValid(packages, "second.zip",
                "sample.module", "2.0.0", 2, new byte[] {(byte) 0xC3, 0x28});
        Result<InstallOutcome> result = store.install(
                InstallRequest.fromFile(update).confirmReplace(true).build());
        assertEquals("CONFIG_NOT_UTF8", result.errorCode());
        assertEquals(1L, store.get("sample.module").value().manifest.versionCode);
        assertArrayEquals(custom, store.readConfig("sample.module").value());
        assertArrayEquals(defaults, store.readDefaultConfig("sample.module").value());
        assertEquals(0, store.cleanStaging());
    }

    @Test
    public void damagedFactoryFileDoesNotOverwriteUserConfigOnReset() throws IOException {
        assertTrue(install(TestModulePackage.buildValid(packages, "default.zip",
                "sample.module", "1.0.0", 1, "original".getBytes(StandardCharsets.UTF_8))).isOk());
        byte[] custom = "custom".getBytes(StandardCharsets.UTF_8);
        assertTrue(store.writeConfig("sample.module", custom).isOk());
        Files.write(store.root().resolve("sample.module/default-config.txt"),
                new byte[] {(byte) 0xC3, 0x28});
        assertEquals("CONFIG_NOT_UTF8", store.resetConfig("sample.module").errorCode());
        assertArrayEquals(custom, store.readConfig("sample.module").value());
    }

    @Test
    public void legacyModulesHaveEmptyFactoryDefaults() throws IOException {
        assertTrue(install(TestModulePackage.buildValid(packages, "legacy.zip",
                "sample.module", "1.0.0", 1)).isOk());
        Files.delete(store.root().resolve("sample.module/default-config.txt"));
        assertTrue(store.writeConfig("sample.module", "custom".getBytes(StandardCharsets.UTF_8)).isOk());
        assertArrayEquals(new byte[0], store.readDefaultConfig("sample.module").value());
        assertTrue(store.resetConfig("sample.module").isOk());
        assertArrayEquals(new byte[0], store.readConfig("sample.module").value());
        assertEquals("MODULE_NOT_FOUND", store.resetConfig("missing.module").errorCode());
    }
}

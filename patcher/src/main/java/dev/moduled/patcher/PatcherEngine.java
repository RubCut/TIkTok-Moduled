package dev.moduled.patcher;

import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;
import dev.moduled.core.Hashing;
import dev.moduled.core.JsonParser;
import dev.moduled.core.Limits;
import dev.moduled.core.Result;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Патчер APK (ТЗ §7 PAT-01…PAT-11).
 *
 * <p>Порядок работы обязателен (§7.1):</p>
 * <ol>
 *   <li>предварительный анализ входа (PAT-01) — исходный APK не изменяется;</li>
 *   <li>план: профиль совместимости, точка запуска (PAT-08), разрешение
 *       конфликтов (PAT-06), распознавание повторного патча (PAT-11), проверка
 *       подписи ДО установки (PAT-07, §7.8);</li>
 *   <li>пересборка во временном каталоге: manifest правится точечно (PAT-09,
 *       PAT-10), добавляется runtime DEX и native hook backend только для
 *       выбранных ABI (PAT-05);</li>
 *   <li>подпись сохранённым ключом (PAT-07) и проверка результата;</li>
 *   <li>публикация готового файла только после всех проверок (атомарный move).</li>
 * </ol>
 */
public final class PatcherEngine {

    /**
     * Обратный вызов прогресса: 0..100 и человекочитаемое имя этапа. Вызывается
     * из рабочего потока, поэтому UI обязан переключаться на main-поток сам.
     */
    public interface ProgressListener {
        void onProgress(int percent, String stage);
    }

    private static void report(ProgressListener listener, int percent, String stage) {
        if (listener != null) {
            listener.onProgress(Math.max(0, Math.min(100, percent)), stage);
        }
    }

    private static final long MAX_MANIFEST_BYTES = 4L * 1024 * 1024;

    /** Префикс записи runtime DEX в патченном APK (PAT-05). */
    public static final String ENTRY_RUNTIME_DEX = RuntimePayload.ENTRY_DEX;
    public static final String ENTRY_ADAPTER_JSON = RuntimePayload.ENTRY_ADAPTER;

    private final RuntimePayload payload;
    private final File workDirectory;

    public PatcherEngine(RuntimePayload payload, File workDirectory) {
        this.payload = payload;
        this.workDirectory = workDirectory;
    }

    /**
     * Строит план патча без изменения входного файла (PAT-01, PAT-02).
     *
     * @param apk            входной APK
     * @param profile        выбранный профиль совместимости (§5.1)
     * @param selectedAbis   ABI, выбранные пользователем (PAT-05)
     * @param installedSignatureFingerprint отпечаток подписи уже установленного
     *                       пакета (если известен) — конфликт подписи виден ДО
     *                       установки (PAT-07, §7.8)
     * @param newSignatureFingerprint        отпечаток ключа, которым будет подписан APK
     * @param requestedPackageId целевой package ID (смена — отдельный профиль, §7.8)
     */
    public Result<PatchPlan> plan(File apk, CompatibilityProfile profile,
                                  List<Integer> selectedAbis,
                                  String installedSignatureFingerprint,
                                  String newSignatureFingerprint,
                                  String requestedPackageId) {
        return plan(apk, profile, selectedAbis, installedSignatureFingerprint,
                newSignatureFingerprint, requestedPackageId, null);
    }

    /** ApkSet supplies the ABIs of all validated members, including native-only splits. */
    Result<PatchPlan> plan(File apk, CompatibilityProfile profile, List<Integer> selectedAbis,
                           String installedSignatureFingerprint, String newSignatureFingerprint,
                           String requestedPackageId, java.util.Set<String> setAbis) {
        Result<ApkAnalysis> analyzed = ApkAnalyzer.analyze(apk);
        if (!analyzed.isOk()) {
            return Result.fail(analyzed.errorCode(), analyzed.errorMessage());
        }
        ApkAnalysis analysis = analyzed.value();
        PatchPlan.Builder plan = PatchPlan.builder(analysis, profile);
        java.util.Set<String> availableAbis = setAbis == null ? analysis.abis : setAbis;

        if (profile != null) {
            List<String> mismatches = profile.mismatchReasons(analysis, availableAbis);
            for (String mismatch : mismatches) {
            plan.block("Profile " + profile.id + " does not match: " + mismatch);
            }
        }
        if (analysis.dexEntries.isEmpty()) {
            plan.block("APK has no DEX files: this is not a runnable app");
        }
        if (analysis.signatureFiles.isEmpty()) {
            plan.warn("Input has no v1 signature files (META-INF/*.SF|.RSA|.DSA|.EC): "
                    + "it may be a split or unpacked APK");
        }
        if (analysis.looksLikeSplit) {
            plan.block("Input looks like a split APK (" + (analysis.splitName != null
                    ? analysis.splitName : apk.getName()) + "): only a base APK can be patched");
        }

        // Точка запуска — по фактическому анализу manifest (PAT-08). При
        // повторном патче manifest уже указывает на runtime, поэтому настоящий
        // Application восстанавливается из adapter.json. Если метаданные
        // отсутствуют или повреждены, патч блокируется: молча записывать
        // RuntimeApplication как originalApplication нельзя.
        String restoredOriginalApplication = null;
        if (isRuntimeApplicationName(analysis.applicationName) || analysis.alreadyPatched()) {
            Result<String> restored = originalApplicationFromAdapter(apk);
            if (!restored.isOk()) {
                plan.block(restored.errorCode() + ": " + restored.errorMessage());
            } else {
                restoredOriginalApplication = restored.value();
            }
        }
        EntryPointAnalysis entryPoint = EntryPointAnalysis.from(
                analysis, restoredOriginalApplication);
        plan.entryPoint(entryPoint);
        if (entryPoint.strategy == EntryPointAnalysis.Strategy.UNSUPPORTED) {
            plan.block("Entry point undefined: could not read manifest");
        }

        // Повторный патч (PAT-11).
        RepatchDetector.Verdict repatch = RepatchDetector.detect(analysis, apk);
        plan.repatch(repatch.repatched);
        if (repatch.repatched) {
            plan.warn("Input already modified by the platform. This is a repatch: "
                    + "markers " + repatch.markers);
        }

        // ABI: оставляем только выбранные и реально присутствующие (PAT-05).
        List<String> keep = AbiSupport.resolve(selectedAbis, availableAbis);
        if (selectedAbis != null && !selectedAbis.isEmpty() && keep.isEmpty()) {
            if (availableAbis.isEmpty()) {
                // Хост без native-библиотек: используем выбранные ABI, для которых
                // есть hook backend в payload, иначе патч соберётся без хуков.
                keep = new ArrayList<>();
                for (Integer index : selectedAbis) {
                    String abi = AbiSupport.name(index);
                    if (abi != null) {
                        keep.add(abi);
                    }
                }
                if (keep.isEmpty()) {
                    plan.block("Selected ABIs are missing from input APK: " + selectedAbis
                            + ", found " + analysis.abis);
                } else {
                    plan.warn("Input APK has no native libraries; selected runtime ABIs: " + keep);
                }
            } else {
                plan.block("Selected ABIs are missing from input APK: " + selectedAbis
                        + ", found " + availableAbis);
            }
        }
        if (keep.isEmpty()) {
            keep = new ArrayList<>(availableAbis);
            if (keep.isEmpty()) {
                // Чисто Java APK: включаем все ABI, которые есть в payload, чтобы
                // hook backend был доступен на устройстве.
                keep = new ArrayList<>(payload.nativeLibraries.keySet());
                if (!keep.isEmpty()) {
                    plan.warn("Input APK has no native libraries; hook backend "
                            + "added for payload ABIs: " + keep);
                }
            } else {
                plan.warn("No ABIs selected: using the native hook backend for all detected ABIs "
                        + keep + ". Explicit selection is recommended (PAT-05).");
            }
        }
        for (String abi : keep) {
            plan.addKeptAbi(abi);
        }
        Result<Void> payloadCheck = payload.validate();
        if (!payloadCheck.isOk()) {
            plan.block(payloadCheck.errorCode() + ": " + payloadCheck.errorMessage());
        }
        List<String> missingNative = payload.missingNativeAbis(keep);
        if (!missingNative.isEmpty()) {
            // PAT-05: без native hook backend перехват методов недоступен —
            // это видно в плане и в диагностике, но патч не блокирует (§27).
            plan.warn("No native hook backend for ABIs " + missingNative
                    + ": method hooking unavailable; modules without hooks still work");
        }

        // Runtime должен быть настоящим APK DEX, а не asset: Application и Pine
        // должны быть видимы базовому PathClassLoader до onCreate(). Для APK с
        // classes.dex/classes2.dex/... выбираем следующий номер; при повторном
        // патче заменяем имя, записанное в adapter.json.
        List<String> originalEntries = entryNamesOf(apk);
        String runtimeDexEntry = runtimeDexEntry(apk, originalEntries);
        plan.runtimeDexEntry(runtimeDexEntry);

        // Конфликты записей (PAT-06) — детерминированно, по имени. При повторном
        // патче (PAT-11) собственные записи платформы заменяются новой версией,
        // а не переименовываются: иначе в ZIP появились бы дубли.
        List<String> addedEntries = payload.entryNames(keep, runtimeDexEntry);
        List<String> replacedEntries = new ArrayList<>();
        List<String> freshEntries = new ArrayList<>();
        for (String entry : addedEntries) {
            if (originalEntries.contains(entry)) {
                replacedEntries.add(entry);
            } else {
                freshEntries.add(entry);
            }
        }
        List<ConflictResolver.Conflict> conflicts =
                ConflictResolver.resolve(originalEntries, freshEntries, true);
        for (String entry : replacedEntries) {
            conflicts.add(ConflictResolver.replaced(entry));
        }
        Collections.sort(replacedEntries);
        plan.addConflicts(conflicts);
        if (ConflictResolver.hasBlocking(conflicts)) {
            for (ConflictResolver.Conflict conflict : conflicts) {
                if (conflict.decision == ConflictResolver.Decision.REJECT) {
                plan.block("Unresolved conflict: " + conflict);
                }
            }
        }

        // Исключение лишних ABI (PAT-05).
        List<String> excluded = AbiSupport.entriesToExclude(originalEntries, keep);
        Collections.sort(excluded);
        for (String entry : excluded) {
            plan.excludeEntry(entry);
        }
        for (String entry : addedEntries) {
            plan.addEntry(entry);
        }

        // Смена package ID — отдельный профиль (§7.8).
        if (requestedPackageId != null && !requestedPackageId.isEmpty()
                && !requestedPackageId.equals(analysis.packageId)) {
            ConflictResolver.Conflict packageConflict =
                    ConflictResolver.resolvePackageId(analysis.packageId, requestedPackageId);
            plan.addConflict(packageConflict);
            plan.block(packageConflict.reason);
        } else {
            plan.targetPackageId(analysis.packageId);
        }

        // Подпись (PAT-07, §7.8): конфликт показывается до установки.
        ConflictResolver.Conflict signatureConflict = ConflictResolver.resolveSignature(
                installedSignatureFingerprint, newSignatureFingerprint);
        plan.addConflict(signatureConflict);
        plan.signatureFingerprint(newSignatureFingerprint);
        plan.signatureKeyReused(installedSignatureFingerprint != null
                && installedSignatureFingerprint.equalsIgnoreCase(newSignatureFingerprint));
        if (signatureConflict.decision == ConflictResolver.Decision.REJECT) {
            plan.block(signatureConflict.reason);
        }
        return Result.ok(plan.build());
    }

    /**
     * Выполняет патч: пересборка во временном каталоге, подпись, проверка,
     * публикация (PAT-03, PAT-04, §7.1).
     *
     * @param plan        план, полученный из {@link #plan}
     * @param apk         исходный APK (не изменяется)
     * @param keyDirectory каталог внутреннего хранилища с ключом подписи
     * @param keyAlias    алиас ключа
     * @param outputName  имя готового файла (каталог публикации —
     *                    {@code /storage/emulated/0/tmoduled}, §20.4)
     * @param outputDirectory каталог публикации
     */
    public Result<PatchOutcome> patch(PatchPlan plan, File apk, File keyDirectory,
                                      String keyAlias, String outputName,
                                      File outputDirectory) {
        return patchInternal(plan, apk, keyDirectory, keyAlias, null, outputName, outputDirectory,
                null);
    }

    /** Signs the patched APK with a key already unlocked by the caller. */
    public Result<PatchOutcome> patch(PatchPlan plan, File apk, SigningKeys.Loaded signingKey,
                                      String outputName, File outputDirectory) {
        return patch(plan, apk, signingKey, outputName, outputDirectory, null);
    }

    /** Same as above, but reports coarse progress so the UI can show a real bar. */
    public Result<PatchOutcome> patch(PatchPlan plan, File apk, SigningKeys.Loaded signingKey,
                                      String outputName, File outputDirectory,
                                      ProgressListener progress) {
        return patchInternal(plan, apk, null, null, signingKey, outputName, outputDirectory,
                progress);
    }

    private Result<PatchOutcome> patchInternal(PatchPlan plan, File apk, File keyDirectory,
                                               String keyAlias, SigningKeys.Loaded suppliedKey,
                                               String outputName, File outputDirectory,
                                               ProgressListener progress) {
        PatchOutcome.Builder outcome = PatchOutcome.builder()
                .packageId(plan.targetPackageId)
                .repatch(plan.repatch)
                .signatureFingerprint(plan.signatureFingerprint);
        outcome.addPlan(plan.toText());
        for (String warning : plan.warnings) {
            outcome.warn(warning);
        }
        for (String blocker : plan.blockers) {
            outcome.block(blocker);
        }
        if (!plan.canProceed()) {
            return Result.ok(outcome.build());
        }

        report(progress, 3, "Checking input APK");
        Result<Void> unchanged = verifyInputSnapshot(plan, apk);
        if (!unchanged.isOk()) {
            return Result.fail(unchanged.errorCode(), unchanged.errorMessage());
        }

        if (!workDirectory.isDirectory() && !workDirectory.mkdirs()) {
            return Result.fail("PATCH_NO_WORKDIR",
                    "Could not create working directory: " + workDirectory);
        }
        File unsigned = new File(workDirectory, "unsigned-" + System.nanoTime() + ".apk");
        File signed = new File(workDirectory, "signed-" + System.nanoTime() + ".apk");
        try {
            Result<byte[]> manifestBytes = readManifest(apk);
            if (!manifestBytes.isOk()) {
                return Result.fail(manifestBytes.errorCode(), manifestBytes.errorMessage());
            }
            Result<ManifestEditor.EditResult> edit = ManifestEditor.apply(
                    manifestBytes.value(), plan.entryPoint.runtimeClassName,
                    ManifestEditor.SAFE_MODE_ACTIVITY);
            if (!edit.isOk()) {
                return Result.fail(edit.errorCode(), edit.errorMessage());
            }
            outcome.addManifestDiff(ManifestEditor.diffText(edit.value().changes));

            byte[] adapterJson = buildAdapterJson(plan);
            report(progress, 8, "Packing APK");
            Result<Void> repacked = repack(apk, unsigned, edit.value().manifestBytes, plan,
                    adapterJson, progress);
            if (!repacked.isOk()) {
                return Result.fail(repacked.errorCode(), repacked.errorMessage());
            }
            List<String> excludedAbiNames = new ArrayList<>();
            for (String excludedEntry : plan.excludedEntries) {
                // В отчёт попадают только ABI-каталоги, чтобы не раздувать список.
                if (excludedEntry.startsWith("lib/")) {
                    String[] parts = excludedEntry.split("/");
                    if (parts.length >= 2 && !excludedAbiNames.contains(parts[1])) {
                        excludedAbiNames.add(parts[1]);
                        outcome.addExcludedAbi(parts[1]);
                    }
                }
            }

            Result<SigningKeys.Loaded> key = suppliedKey != null
                    ? Result.ok(suppliedKey)
                    : SigningKeys.loadOrCreate(
                            keyDirectory, keyAlias, SigningProfile.Kind.DEVELOPMENT_SELF_SIGNED);
            if (!key.isOk()) {
                return Result.fail(key.errorCode(), key.errorMessage());
            }
            report(progress, 82, "Signing APK");
            // Подпись идёт во внутренний рабочий каталог: писать напрямую в
            // общую папку нельзя — на Android 10+ scoped storage отдаёт EPERM.
            Integer hostMinSdk = plan.analysis == null ? null : plan.analysis.minSdkVersion;
            boolean v1Signing = hostMinSdk == null || hostMinSdk < 24;
            // Формулировка без слова «подпись»: отчёт проходит через
            // redactSensitiveDetail и такие строки скрываются целиком.
            outcome.addCheck("APK signature schemes: v2, v3"
                    + (v1Signing
                            ? " and v1 (host minSdk " + hostMinSdk + " < 24)"
                            : " (v1 not required: host minSdk " + hostMinSdk + ')'));
            Result<Void> signResult = sign(unsigned, signed, key.value(), v1Signing);
            if (!signResult.isOk()) {
                return Result.fail(signResult.errorCode(), signResult.errorMessage());
            }
            outcome.signatureFingerprint(key.value().fingerprint);

            report(progress, 90, "Verifying signature and structure");
            Result<Void> verified = verify(signed, plan, edit.value().manifestBytes.length);
            if (!verified.isOk()) {
                return Result.fail(verified.errorCode(), verified.errorMessage());
            }
            // Установщик Android проверяет не только подпись: сжатый
            // resources.arsc или невыровненные .so дают «There was a problem
            // while parsing the package» уже после успешной проверки подписи.
            int hostTargetSdk = plan.analysis == null || plan.analysis.targetSdkVersion == null
                    ? 0 : plan.analysis.targetSdkVersion;
            Result<ApkStructureCheck.Report> structure =
                    ApkStructureCheck.check(signed, hostTargetSdk);
            if (!structure.isOk()) {
                return Result.fail(structure.errorCode(), structure.errorMessage());
            }
            for (String line : structure.value().checks) {
                outcome.addCheck(line);
            }
            if (!structure.value().installable()) {
                return Result.fail("VERIFY_STRUCTURE",
                        "The installer will reject this APK: "
                                + String.join("; ", structure.value().problems));
            }
            long signedSize = signed.length();
            int signedEntries = entryNamesOf(signed).size();
            String signedHash;
            try (FileInputStream signedInput = new FileInputStream(signed)) {
                signedHash = Hashing.sha256Hex(signedInput, Limits.MAX_APK_FILE_BYTES);
            }

            report(progress, 96, "Publishing result");
            File published = new File(outputDirectory, outputName);
            // Публикация только после всех проверок (§7.1).
            Result<Void> publishResult = publish(signed, published);
            if (!publishResult.isOk()) {
                return Result.fail(publishResult.errorCode(), publishResult.errorMessage());
            }
            // Копирование в общую папку могло прерваться (нет места, отзыв
            // доступа): проверяем, что опубликован ровно тот APK, что подписан.
            if (published.length() != signedSize) {
                //noinspection ResultOfMethodCallIgnored
                published.delete();
                return Result.fail("PATCH_OUTPUT_CORRUPT",
                        "Published APK is damaged: size " + published.length()
                                + " bytes instead of " + signedSize);
            }
            if (entryNamesOf(published).size() != signedEntries) {
                //noinspection ResultOfMethodCallIgnored
                published.delete();
                return Result.fail("PATCH_OUTPUT_CORRUPT",
                        "Published APK is damaged: entry count mismatch");
            }
            String publishedHash;
            try (FileInputStream publishedInput = new FileInputStream(published)) {
                publishedHash = Hashing.sha256Hex(publishedInput, Long.MAX_VALUE);
            }
            if (!signedHash.equals(publishedHash)) {
                // Equal length and entry count can still hide truncated/zeroed ranges.
                // Never report a different file as the verified patch result.
                published.delete();
                return Result.fail("PATCH_OUTPUT_CORRUPT",
                        "Published APK differs from the verified file (SHA-256 mismatch)");
            }
            outcome.output(published)
                    .sizeBytes(published.length())
                    .sha256(publishedHash);
            report(progress, 100, "Done");
            return Result.ok(outcome.build());
        } catch (IOException | RuntimeException e) {
            return Result.fail("PATCH_FAILED",
                    "Patch failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            // Исходный APK не изменяется (§7.1), временные файлы удаляются.
            //noinspection ResultOfMethodCallIgnored
            unsigned.delete();
            //noinspection ResultOfMethodCallIgnored
            signed.delete();
        }
    }

    /**
     * Метаданные адаптера (PAT-08): runtime читает их из assets. Сведения о
     * версии хоста и адаптере носят информационный характер — работоспособность
     * модулей от версии TikTok не зависит. Оригинальный класс Application
     * сохраняется здесь же, чтобы RuntimeApplication делегировал ему колбэки
     * (PAT-10).
     */
    private byte[] buildAdapterJson(PatchPlan plan) {
        Map<String, Object> adapter = new LinkedHashMap<>();
        adapter.put("schemaVersion", 1);
        adapter.put("adapterName", payload.adapterName);
        adapter.put("adapterVersion", payload.runtimeVersion);
        adapter.put("runtimeApiVersion", payload.runtimeApiVersion);
        adapter.put("targetPackage", plan.targetPackageId);
        adapter.put("targetVersionName", plan.analysis.versionName);
        adapter.put("targetVersionCode", plan.analysis.versionCode);
        adapter.put("supported", plan.canProceed());
        adapter.put("keptAbis", new ArrayList<>(plan.keptAbis));
        adapter.put("originalApplication", plan.entryPoint != null
                ? plan.entryPoint.originalApplicationName : "");
        adapter.put("entryPoint", plan.entryPoint != null
                ? plan.entryPoint.runtimeClassName : ManifestEditor.RUNTIME_APPLICATION);
        adapter.put("runtimeDexEntry", plan.runtimeDexEntry);
        adapter.put("repatch", plan.repatch);
        return dev.moduled.core.JsonWriter.writeValue(adapter)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * Пересборка APK. Нетронутые записи сохраняют исходные сжатые байты
     * (см. {@link ZipRewriter}); перед копированием их содержимое потоково
     * проверяется по размеру и CRC. Повторное сжатие для них не требуется.
     */
    private Result<Void> repack(File apk, File target, final byte[] manifestBytes,
                                final PatchPlan plan, byte[] adapterJson,
                                final ProgressListener progress) {
        final Map<String, byte[]> dexEdits = new LinkedHashMap<>();
        if (plan.entryPoint.strategy == EntryPointAnalysis.Strategy.INJECT_EXISTING_APPLICATION) {
            try (ZipFile zip = new ZipFile(apk)) {
                for (String name : plan.analysis.dexEntries) {
                    if (name.equals(plan.runtimeDexEntry)) {
                        continue;
                    }
                    Result<byte[]> bytes = ZipEntrySupport.read(zip, zip.getEntry(name), Limits.MAX_DEX_BYTES);
                    if (!bytes.isOk()) {
                        return Result.fail(bytes.errorCode(), bytes.errorMessage());
                    }
                    Result<byte[]> edited = ApplicationDexEditor.instrument(bytes.value(),
                            plan.entryPoint.originalApplicationName);
                    if (!edited.isOk()) {
                        return Result.fail(edited.errorCode(), edited.errorMessage());
                    }
                    if (edited.value() != null) {
                        dexEdits.put(name, edited.value());
                        break;
                    }
                }
            } catch (IOException failure) {
                return Result.fail("APPLICATION_DEX_READ", failure.toString());
            }
            if (dexEdits.isEmpty()) {
                return Result.fail("APPLICATION_CLASS_MISSING", "Host Application is not defined in the APK: "
                        + plan.entryPoint.originalApplicationName);
            }
        }
        Result<List<ZipRewriter.NewEntry>> additions = buildAdditions(plan, adapterJson);
        if (!additions.isOk()) {
            return Result.fail(additions.errorCode(), additions.errorMessage());
        }
        final List<ZipRewriter.NewEntry> newEntries = additions.value();
        final int[] lastPercent = {-1};
        Result<Void> rewritten = ZipRewriter.rewrite(apk, target, new ZipRewriter.Policy() {
            @Override
            public boolean skip(String name) {
                // Прежняя подпись снимается: файл подписывается заново (PAT-07).
                if (isSignatureBlock(name)) {
                    return true;
                }
                if (plan.excludedEntries.contains(name)) {
                    return true;
                }
                if (plan.addedEntries.contains(name)) {
                    // Запись платформы заменяется новой версией (PAT-11).
                    return true;
                }
                return RuntimePayload.ENTRY_DEX.equals(name)
                        && !RuntimePayload.ENTRY_DEX.equals(plan.runtimeDexEntry);
            }

            @Override
            public byte[] replacement(String name) {
                return "AndroidManifest.xml".equals(name) ? manifestBytes : dexEdits.get(name);
            }

            @Override
            public List<ZipRewriter.NewEntry> additions() {
                return newEntries;
            }

            @Override
            public void onEntry(int processed, int total, String name) {
                int percent = 8 + (int) (72L * processed / Math.max(1, total));
                if (percent != lastPercent[0]) {
                    lastPercent[0] = percent;
        report(progress, percent, "Packing entries: " + processed + "/" + total);
                }
            }
        });
        return rewritten;
    }

    /** Записи платформы: runtime DEX, native backend, adapter.json и маркер. */
    private Result<List<ZipRewriter.NewEntry>> buildAdditions(PatchPlan plan, byte[] adapterJson) {
        List<String> added = payload.entryNames(plan.keptAbis, plan.runtimeDexEntry);
        Collections.sort(added);
        List<ZipRewriter.NewEntry> entries = new ArrayList<>(added.size());
        for (String entryName : added) {
            File file = payloadFile(entryName);
            boolean generated = ENTRY_ADAPTER_JSON.equals(entryName)
                    || RuntimePayload.ENTRY_MARKER.equals(entryName);
            if (!generated && (file == null || !file.isFile())) {
                return Result.fail("PAYLOAD_MISSING",
                    "Payload file missing: " + entryName);
            }
            if (ENTRY_ADAPTER_JSON.equals(entryName)) {
                entries.add(ZipRewriter.NewEntry.ofBytes(entryName, ZipEntry.DEFLATED, adapterJson));
            } else if (RuntimePayload.ENTRY_MARKER.equals(entryName)) {
                byte[] marker = ("tmoduled-platform " + payload.runtimeVersion + '\n')
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                entries.add(ZipRewriter.NewEntry.ofBytes(entryName, ZipEntry.DEFLATED, marker));
            } else {
                // DEX и native-библиотеки не сжимаются: они уже сжаты/выровнены.
                entries.add(ZipRewriter.NewEntry.ofFile(entryName, ZipEntry.STORED, file));
            }
        }
        return Result.ok(entries);
    }

    /**
     * Публикация готового APK: переименование (быстро, если каталог на той же
     * файловой системе) или копирование. Если каталог недоступен для записи —
     * возвращается {@code PATCH_OUTPUT_UNWRITABLE}, чтобы UI предложил другую
     * папку (scoped storage на Android 10+ запрещает запись в /storage/emulated/0).
     */
    private static Result<Void> publish(File signed, File published) {
        File directory = published.getParentFile();
        try {
            if (directory != null && !directory.isDirectory()) {
                //noinspection ResultOfMethodCallIgnored
                directory.mkdirs();
            }
            Files.move(signed.toPath(), published.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return Result.ok(null);
        } catch (IOException moveFailed) {
            try {
                Files.copy(signed.toPath(), published.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
                //noinspection ResultOfMethodCallIgnored
                signed.delete();
                return Result.ok(null);
            } catch (IOException copyFailed) {
                //noinspection ResultOfMethodCallIgnored
                published.delete();
                return Result.fail("PATCH_OUTPUT_UNWRITABLE",
                "Could not save APK to " + directory + ": "
                                + copyFailed.getClass().getSimpleName()
                                + (copyFailed.getMessage() == null
                                        ? "" : ": " + copyFailed.getMessage()));
            }
        }
    }

    /**
     * Файл полезной нагрузки для записи. Для adapter.json и маркера контент
     * генерируется патчером, поэтому файл не требуется.
     */
    private File payloadFile(String entryName) {
        if (entryName != null && entryName.matches("classes(?:[1-9][0-9]*)?\\.dex")) {
            return payload.dexFile;
        }
        if (ENTRY_ADAPTER_JSON.equals(entryName) || RuntimePayload.ENTRY_MARKER.equals(entryName)) {
            return null;
        }
        if (entryName.startsWith("lib/") && entryName.endsWith(".so")) {
            String[] parts = entryName.split("/");
            return parts.length >= 2 ? payload.nativeLibraries.get(parts[1]) : null;
        }
        return null;
    }

    /**
     * Подпись собранного APK: схемы v2/v3 нужны всем поддерживаемым версиям
     * Android (minSdk 24+), схема v1 — только если host объявляет minSdk ниже 24.
     *
     * <p>Отказ от v1 там, где она не нужна, экономит минуты на больших APK:
     * JAR-подпись пересчитывает SHA-256 каждой из десятков тысяч записей и
     * переписывает {@code META-INF/MANIFEST.MF} (на APK 300 МБ это ~14 с на
     * телефоне против ~1 с у v2/v3). Заодно исчезает устаревший
     * {@code META-INF/MANIFEST.MF} исходного APK со ссылками на удалённые записи.</p>
     */
    static Result<Void> sign(File input, File output, SigningKeys.Loaded key, boolean v1) {
        try {
            ApkSigner.SignerConfig signerConfig = new ApkSigner.SignerConfig.Builder(
                    key.alias, key.privateKey,
                    key.certificateChain)
                    .build();
            ApkSigner signer = new ApkSigner.Builder(Collections.singletonList(signerConfig))
                    .setInputApk(input)
                    .setOutputApk(output)
                    .setV1SigningEnabled(v1)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .setAlignFileSize(true)
                    .build();
            signer.sign();
            return Result.ok(null);
        } catch (Exception e) {
            return Result.fail("SIGN_FAILED", "APK signing failed: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private Result<Void> verify(File signed, PatchPlan plan, int manifestLength) {
        // 1. Подпись валидна (PAT-07).
        try {
            ApkVerifier verifier = new ApkVerifier.Builder(signed).build();
            ApkVerifier.Result result = verifier.verify();
            if (!result.isVerified()) {
                List<String> errors = new ArrayList<>();
                for (ApkVerifier.IssueWithParams issue : result.getErrors()) {
                    errors.add(issue.toString());
                }
                return Result.fail("VERIFY_SIGNATURE", "Signature verification failed: " + errors);
            }
        } catch (Exception e) {
            return Result.fail("VERIFY_SIGNATURE", "Could not verify signature: " + e.getMessage());
        }
        // 2. Manifest читается, package ID сохранён, launcher и authorities на месте (PAT-09, PAT-10).
        try (ZipFile zip = new ZipFile(signed)) {
            ZipEntry manifestEntry = zip.getEntry("AndroidManifest.xml");
            if (manifestEntry == null) {
                return Result.fail("VERIFY_NO_MANIFEST", "Patched APK has no AndroidManifest.xml");
            }
            Result<byte[]> manifestBytes = ZipEntrySupport.read(zip, manifestEntry,
                    MAX_MANIFEST_BYTES);
            if (!manifestBytes.isOk()) {
                return Result.fail(manifestBytes.errorCode(), manifestBytes.errorMessage());
            }
            Result<dev.moduled.patcher.xml.XmlDocument> document =
                    dev.moduled.patcher.xml.BinaryXmlReader.parse(manifestBytes.value());
            if (!document.isOk()) {
                return Result.fail("VERIFY_MANIFEST",
                        "Could not read patched APK manifest: " + document.errorCode());
            }
            dev.moduled.patcher.xml.XmlElement root = document.value().root;
            String packageId = root.stringAttribute("package");
            if (!plan.targetPackageId.equals(packageId)) {
                return Result.fail("VERIFY_PACKAGE_ID",
                        "package ID changed: expected " + plan.targetPackageId
                                + ", found " + packageId);
            }
            dev.moduled.patcher.xml.XmlElement application = root.firstChild("application");
            if (application == null) {
                return Result.fail("VERIFY_NO_APPLICATION", "Patched manifest has no <application>");
            }
            String appName = application.stringAttribute("name");
            if (!plan.entryPoint.runtimeClassName.equals(appName)) {
                return Result.fail("VERIFY_ENTRY_POINT",
                        "Entry point not set: android:name=" + appName);
            }
            boolean recoveryDeclared = false;
            for (dev.moduled.patcher.xml.XmlElement activity
                    : application.childrenNamed("activity")) {
                if (ManifestEditor.SAFE_MODE_ACTIVITY.equals(activity.stringAttribute("name"))) {
                    recoveryDeclared = true;
                    break;
                }
            }
            if (!recoveryDeclared) {
                return Result.fail("VERIFY_RECOVERY_MISSING",
                        "Safe mode recovery screen is not declared in the manifest");
            }
            // 3. Записи платформы присутствуют, исключённые ABI отсутствуют (PAT-05).
            for (String entry : plan.addedEntries) {
                if (zip.getEntry(entry) == null) {
                    return Result.fail("VERIFY_ENTRY_MISSING",
                            "Platform entry not added to APK: " + entry);
                }
            }
            for (String entry : plan.excludedEntries) {
                if (zip.getEntry(entry) != null) {
                    return Result.fail("VERIFY_ABI_NOT_EXCLUDED",
                            "Excluded entry remains in APK: " + entry);
                }
            }
            // 4. Оригинальные launcher-компоненты и authorities сохранены (PAT-10).
            List<String> authorities = new ArrayList<>();
            for (dev.moduled.patcher.xml.XmlElement provider
                    : application.descendantsNamed("provider")) {
                String value = provider.stringAttribute("authorities");
                if (value != null) {
                    authorities.add(value);
                }
            }
            for (String expected : plan.analysis.providerAuthorities) {
                if (!authorities.contains(expected)) {
                    return Result.fail("VERIFY_AUTHORITIES_LOST",
                                "Authority missing from patched manifest: " + expected);
                }
            }
            if (!plan.analysis.launcherActivities.isEmpty()) {
                List<String> activities = new ArrayList<>();
                for (dev.moduled.patcher.xml.XmlElement activity
                        : application.childrenNamed("activity")) {
                    String name = activity.stringAttribute("name");
                    if (name != null) {
                        activities.add(name);
                    }
                }
                for (dev.moduled.patcher.xml.XmlElement alias : application.childrenNamed("activity-alias")) {
                    String name = alias.stringAttribute("name");
                    if (name != null) {
                        activities.add(name);
                    }
                }
                for (String launcher : plan.analysis.launcherActivities) {
                    if (!activities.contains(launcher)) {
                        return Result.fail("VERIFY_LAUNCHER_LOST",
                                "Launcher component missing from patched manifest: " + launcher);
                    }
                }
            }
        } catch (IOException e) {
            return Result.fail("VERIFY_IO", "Patched APK verification failed: " + e.getMessage());
        }
        if (signed.length() > Limits.MAX_APK_FILE_BYTES) {
            return Result.fail("VERIFY_TOO_LARGE",
                    "Patched APK exceeds the size limit: " + signed.length());
        }
        return Result.ok(null);
    }

    /**
     * Записи прежнего JAR-подписи. {@code MANIFEST.MF} тоже выбрасывается:
     * в нём остаются секции с дайджестами записей, которых в патченном APK уже
     * нет (удалённые ABI, старый manifest), а apksig при v1-подписи дополняет
     * существующий файл, а не пересоздаёт его.
     */
    private static boolean isSignatureBlock(String name) {
        String upper = name.toUpperCase(java.util.Locale.ROOT);
        if (!upper.startsWith("META-INF/")) {
            return false;
        }
        return upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA")
                || upper.endsWith(".EC") || "META-INF/MANIFEST.MF".equals(upper);
    }

    private static List<String> entryNamesOf(File apk) {
        List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                names.add(entries.nextElement().getName());
            }
        } catch (IOException e) {
            return names;
        }
        return names;
    }

    /**
     * Выбирает имя runtime DEX. При повторном патче берём имя из собственного
     * adapter.json, чтобы не оставлять старую копию runtime в APK. Для старых
     * артефактов без этого поля сначала ищется DEX с маркером runtime, а если
     * его нельзя однозначно определить — выбирается следующий свободный
     * classesN.dex, чтобы не перезаписать DEX хоста.
     */
    private static String runtimeDexEntry(File apk, List<String> entries) {
        String recorded = recordedRuntimeDexEntry(apk);
        if (recorded != null && entries.contains(recorded)) {
            return recorded;
        }
        String detected = runtimeDexEntryWithMarker(apk, entries);
        if (detected != null) {
            return detected;
        }
        int max = 0;
        for (String entry : entries) {
            if (!entry.startsWith(RuntimePayload.ENTRY_DEX_PREFIX)
                    || !entry.endsWith(RuntimePayload.ENTRY_DEX_SUFFIX)) {
                continue;
            }
            String number = entry.substring(RuntimePayload.ENTRY_DEX_PREFIX.length(),
                    entry.length() - RuntimePayload.ENTRY_DEX_SUFFIX.length());
            if (number.isEmpty()) {
                max = Math.max(max, 1);
            } else {
                try {
                    max = Math.max(max, Integer.parseInt(number));
                } catch (NumberFormatException ignored) {
                    // Не-Dex запись с похожим именем не влияет на выбор.
                }
            }
        }
        int next = max + 1;
        return next == 1 ? "classes.dex" : "classes" + next + ".dex";
    }

    private static String runtimeDexEntryWithMarker(File apk, List<String> entries) {
        if (apk == null || entries == null || entries.isEmpty()) {
            return null;
        }
        try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> zipEntries = zip.entries();
            while (zipEntries.hasMoreElements()) {
                ZipEntry entry = zipEntries.nextElement();
                String name = entry.getName();
                if (!entries.contains(name) || !name.matches("classes(?:[1-9][0-9]*)?\\.dex")) {
                    continue;
                }
                Result<Boolean> contains = ZipEntrySupport.containsAscii(zip, entry,
                        ApkAnalyzer.MARKER_RUNTIME_CLASS, Limits.MAX_DEX_BYTES * 4);
                if (contains.isOk() && contains.value()) {
                    return name;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Ниже будет безопасный выбор свободного имени, без перезаписи DEX хоста.
        }
        return null;
    }

    private static String recordedRuntimeDexEntry(File apk) {
        Result<Map<String, Object>> metadata = readAdapterMetadata(apk);
        if (!metadata.isOk()) {
            return null;
        }
        Object value = metadata.value().get("runtimeDexEntry");
        if (!(value instanceof String)) {
            return null;
        }
        String entry = (String) value;
        return entry.matches("classes(?:[1-9][0-9]*)?\\.dex") ? entry : null;
    }

    /**
     * Читает настоящий Application из metadata предыдущего патча. Пустая
     * строка допустима: так записывается хост, у которого не было собственного
     * Application. Отсутствующее поле, null, другой JSON-тип и имя runtime —
     * ошибки, потому что продолжение патча потеряло бы хост.
     */
    private static Result<String> originalApplicationFromAdapter(File apk) {
        Result<Map<String, Object>> metadata = readAdapterMetadata(apk);
        if (!metadata.isOk()) {
            return Result.fail("REPATCH_METADATA", metadata.errorMessage());
        }
        Map<String, Object> values = metadata.value();
        if (!values.containsKey("originalApplication")) {
            return Result.fail("REPATCH_METADATA",
                    "assets/tmoduled/adapter.json has no originalApplication");
        }
        Object value = values.get("originalApplication");
        if (!(value instanceof String)) {
            return Result.fail("REPATCH_METADATA",
                    "originalApplication in adapter.json must be a string");
        }
        String name = (String) value;
        if (!isApplicationClassName(name)) {
            return Result.fail("REPATCH_METADATA",
                    "originalApplication in adapter.json contains an invalid name");
        }
        if (isRuntimeApplicationName(name)) {
            return Result.fail("REPATCH_METADATA",
                    "originalApplication already points to the runtime; the original Application is lost");
        }
        return Result.ok(name);
    }

    private static Result<Map<String, Object>> readAdapterMetadata(File apk) {
        if (apk == null || !apk.isFile()) {
            return Result.fail("REPATCH_METADATA", "APK unavailable for reading adapter.json");
        }
        try (ZipFile zip = new ZipFile(apk)) {
            ZipEntry adapter = zip.getEntry(RuntimePayload.ENTRY_ADAPTER);
            if (adapter == null) {
                return Result.fail("REPATCH_METADATA",
                        "APK has no assets/tmoduled/adapter.json");
            }
            Result<byte[]> bytes = ZipEntrySupport.read(zip, adapter, Limits.MAX_DESCRIPTOR_BYTES);
            if (!bytes.isOk()) {
                return Result.fail("REPATCH_METADATA",
                        "Could not read adapter.json: " + bytes.errorMessage());
            }
            Object parsed = JsonParser.parse(new String(bytes.value(),
                    java.nio.charset.StandardCharsets.UTF_8));
            if (!(parsed instanceof Map)) {
                return Result.fail("REPATCH_METADATA",
                        "adapter.json root must be a JSON object");
            }
            Map<String, Object> values = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) parsed).entrySet()) {
                if (!(entry.getKey() instanceof String)) {
                    return Result.fail("REPATCH_METADATA",
                            "adapter.json key has an invalid type");
                }
                values.put((String) entry.getKey(), entry.getValue());
            }
            return Result.ok(values);
        } catch (IOException e) {
            return Result.fail("REPATCH_METADATA",
                    "Could not open adapter.json: " + e.getMessage());
        } catch (RuntimeException e) {
            return Result.fail("REPATCH_METADATA",
                    "adapter.json contains invalid JSON: " + e.getMessage());
        }
    }

    private static boolean isRuntimeApplicationName(String name) {
        return name != null && name.startsWith("dev.moduled.runtime.");
    }

    private static boolean isApplicationClassName(String name) {
        if (name == null || name.isEmpty()) {
            return name != null;
        }
        if (name.startsWith(".") && name.length() == 1) {
            return false;
        }
        String candidate = name.startsWith(".") ? name.substring(1) : name;
        String[] parts = candidate.split("\\.", -1);
        for (String part : parts) {
            if (part.isEmpty() || !Character.isJavaIdentifierStart(part.charAt(0))) {
                return false;
            }
            for (int i = 1; i < part.length(); i++) {
                if (!Character.isJavaIdentifierPart(part.charAt(i))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Result<byte[]> readManifest(File apk) {
        try (ZipFile zip = new ZipFile(apk)) {
            ZipEntry entry = zip.getEntry("AndroidManifest.xml");
            if (entry == null) {
                return Result.fail("APK_NO_MANIFEST", "APK has no AndroidManifest.xml");
            }
            return ZipEntrySupport.read(zip, entry, MAX_MANIFEST_BYTES);
        } catch (IOException e) {
            return Result.fail("APK_UNREADABLE", "Could not read APK: " + e.getMessage());
        }
    }

    private static Result<Void> verifyInputSnapshot(PatchPlan plan, File apk) {
        if (apk == null || !apk.isFile()) {
            return Result.fail("APK_CHANGED", "Source APK unavailable: " + apk);
        }
        long currentSize = apk.length();
        if (currentSize != plan.analysis.sizeBytes) {
                return Result.fail("APK_CHANGED", "Source APK changed after analysis: size was "
                        + plan.analysis.sizeBytes + ", now " + currentSize + " bytes");
        }
        try (FileInputStream input = new FileInputStream(apk)) {
            String currentHash = Hashing.sha256Hex(input, Limits.MAX_APK_FILE_BYTES);
            if (!plan.analysis.sha256.equalsIgnoreCase(currentHash)) {
                return Result.fail("APK_CHANGED", "Source APK changed after analysis (SHA-256 mismatch)");
            }
            return Result.ok(null);
        } catch (IOException e) {
            return Result.fail("APK_UNREADABLE", "Could not verify APK integrity: " + e.getMessage());
        }
    }
}

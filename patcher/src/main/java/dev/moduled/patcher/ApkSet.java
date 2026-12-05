package dev.moduled.patcher;

import com.android.apksig.ApkVerifier;
import dev.moduled.core.Hashing;
import dev.moduled.core.Limits;
import dev.moduled.core.Result;
import dev.moduled.patcher.xml.BinaryXmlReader;
import dev.moduled.patcher.xml.XmlDocument;
import dev.moduled.patcher.xml.XmlElement;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** A standalone APK or one coherent, signed base/split set (APKM, XAPK or APKS).
 * Resource tables stay in their original APKs; they must never be naively merged.
 * Only the base is patched, all members are signed with the same persistent key.
 */
public final class ApkSet implements AutoCloseable {
    private static final int MAX_MEMBERS = 256;
    private static final int MAX_OUTER_ENTRIES = 2048;
    public final ApkAnalysis base;
    /** Base first, then splits in archive order. */
    public final List<ApkAnalysis> members;
    public final Set<String> abis;
    private final File directory;

    private ApkSet(ApkAnalysis base, List<ApkAnalysis> members, File directory) {
        this.base = base;
        this.members = Collections.unmodifiableList(new ArrayList<>(members));
        this.directory = directory;
        Set<String> architectures = new LinkedHashSet<>();
        for (ApkAnalysis member : members) architectures.addAll(member.abis);
        this.abis = Collections.unmodifiableSet(architectures);
    }

    public boolean isBundle() { return members.size() > 1; }

    public Result<PatchPlan> plan(PatcherEngine engine, CompatibilityProfile profile,
                                  List<Integer> selectedAbis, String installedSignature,
                                  String newSignature) {
        return engine.plan(base.file, profile, selectedAbis, installedSignature, newSignature, null, abis);
    }

    public static Result<ApkSet> open(File source, File workspace) {
        File extracted = null;
        try {
            if (source == null || !source.isFile() || source.length() <= 0
                    || source.length() > Limits.MAX_APK_SET_FILE_BYTES) {
                throw new IOException("APK or bundle is missing or exceeds the size limit");
            }
            try (ZipFile zip = new ZipFile(source)) {
                if (zip.getEntry("AndroidManifest.xml") != null) {
                    Result<ApkAnalysis> analyzed = ApkAnalyzer.analyze(source);
                    if (!analyzed.isOk()) return Result.fail(analyzed.errorCode(), analyzed.errorMessage());
                    if (analyzed.value().looksLikeSplit) {
                        throw new IOException("Select the full bundle containing its base APK, not a split alone");
                    }
                    verifyDependencies(analyzed.value(), Collections.emptySet());
                    verifyRequiredTypes(List.of(analyzed.value()));
                    return Result.ok(new ApkSet(analyzed.value(), List.of(analyzed.value()), null));
                }
                if (zip.size() > MAX_OUTER_ENTRIES) throw new IOException("Too many bundle entries");
                if (!workspace.isDirectory() && !workspace.mkdirs()) throw new IOException("Bundle workspace unavailable");
                extracted = Files.createTempDirectory(workspace.toPath(), "apkset-").toFile();
                List<ApkAnalysis> members = new ArrayList<>();
                Set<String> names = new HashSet<>();
                long total = 0;
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    checkInterrupted();
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (name.length() > 1024 || name.startsWith("/") || name.contains("\\")
                            || List.of(name.split("/", -1)).contains("..") || !names.add(name)) {
                        throw new IOException("Unsafe or duplicate bundle entry");
                    }
                    if (entry.isDirectory()) continue;
                    if (name.toLowerCase(Locale.ROOT).endsWith(".obb")) {
                        throw new IOException("This XAPK needs OBB expansion files; choose a bundle with APK splits only");
                    }
                    if (!name.toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
                    if (members.size() >= MAX_MEMBERS) throw new IOException("Too many APKs in the bundle");
                    if (entry.getSize() <= 0 || entry.getSize() > Limits.MAX_APK_FILE_BYTES
                            || entry.getSize() > Limits.MAX_APK_SET_FILE_BYTES - total) {
                        throw new IOException("Bundle APKs exceed the size limit");
                    }
                    total += entry.getSize();
                    // Never use untrusted archive paths as extraction destinations.
                    File apk = new File(extracted, "member-" + members.size() + ".apk");
                    CRC32 crc = new CRC32();
                    long copied = 0;
                    try (InputStream in = zip.getInputStream(entry); FileOutputStream out = new FileOutputStream(apk)) {
                        byte[] buffer = new byte[256 * 1024];
                        int count;
                        while ((count = in.read(buffer)) != -1) {
                            checkInterrupted();
                            copied += count;
                            if (copied > entry.getSize()) throw new IOException("Bundle entry exceeds declared size");
                            crc.update(buffer, 0, count);
                            out.write(buffer, 0, count);
                        }
                    }
                    if (copied != entry.getSize() || crc.getValue() != entry.getCrc()) {
                        throw new IOException("Bundle entry failed size/CRC verification: " + name);
                    }
                    Result<ApkAnalysis> analyzed = ApkAnalyzer.analyze(apk);
                    if (!analyzed.isOk()) throw new IOException(analyzed.errorCode() + ": " + analyzed.errorMessage());
                    members.add(analyzed.value());
                }
                ApkAnalysis base = null;
                Set<String> splitNames = new HashSet<>();
                Set<String> expectedSigners = null;
                for (ApkAnalysis member : members) {
                    if (!member.looksLikeSplit) {
                        if (base != null) throw new IOException("Multiple base APK variants; select a single device APK set");
                        base = member;
                    } else if (!splitNames.add(member.splitName)) {
                        throw new IOException("Duplicate split variant: " + member.splitName);
                    }
                    Set<String> actual = signerFingerprints(member.file);
                    if (expectedSigners == null) expectedSigners = actual;
                    else if (!actual.equals(expectedSigners)) throw new IOException("Bundle APK signing certificates differ");
                }
                if (base == null) throw new IOException("No base APK found. Encrypted APKM and AAB source bundles are unsupported");
                Map<String, Set<String>> dependencies = new LinkedHashMap<>();
                for (ApkAnalysis member : members) {
                    if (!base.packageId.equals(member.packageId) || base.versionCode != member.versionCode) {
                        throw new IOException("Bundle APK package or version codes differ");
                    }
                    dependencies.put(member.looksLikeSplit ? member.splitName : "", verifyDependencies(member, splitNames));
                }
                Set<String> visited = new HashSet<>();
                for (String name : dependencies.keySet()) verifyAcyclic(name, dependencies, new HashSet<>(), visited);
                verifyRequiredTypes(members);
                members.remove(base);
                members.add(0, base);
                return Result.ok(new ApkSet(base, members, extracted));
            }
        } catch (Exception failure) {
            deleteWorkspace(extracted);
            return Result.fail("APK_BUNDLE_INVALID", failure.getMessage());
        }
    }

    private static Set<String> verifyDependencies(ApkAnalysis member, Set<String> splits) throws IOException {
        Set<String> dependencies = new HashSet<>();
        try (ZipFile zip = new ZipFile(member.file)) {
            Result<byte[]> bytes = ZipEntrySupport.read(zip, zip.getEntry("AndroidManifest.xml"), 4L * 1024 * 1024);
            if (!bytes.isOk()) throw new IOException(bytes.errorMessage());
            Result<XmlDocument> parsed = BinaryXmlReader.parse(bytes.value());
            if (!parsed.isOk()) throw new IOException(parsed.errorMessage());
            XmlElement root = parsed.value().root;
            dev.moduled.patcher.xml.XmlValue required = root.attribute("isSplitRequired");
            if (!member.looksLikeSplit && splits.isEmpty() && required != null
                    && ("true".equals(required.asString()) || "1".equals(required.asString()))) {
                throw new IOException("This base APK requires splits; select its complete APK bundle");
            }
            String configFor = root.stringAttribute("configForSplit");
            if (configFor != null && !configFor.isEmpty() && !"base".equals(configFor) && !splits.contains(configFor)) {
                throw new IOException("Missing feature split: " + configFor);
            }
            if (configFor != null && !configFor.isEmpty() && !"base".equals(configFor)) dependencies.add(configFor);
            for (XmlElement dependency : root.childrenNamed("uses-split")) {
                String name = dependency.stringAttribute("name");
                if (name == null || name.isEmpty() || (!"base".equals(name) && !splits.contains(name))) {
                    throw new IOException("Missing required split: " + name);
                }
                if (!"base".equals(name)) dependencies.add(name);
            }
        }
        return dependencies;
    }

    private static void verifyAcyclic(String name, Map<String, Set<String>> dependencies,
                                      Set<String> visiting, Set<String> visited) throws IOException {
        if (visited.contains(name)) return;
        if (!visiting.add(name)) throw new IOException("Cyclic split dependency: " + name);
        for (String dependency : dependencies.getOrDefault(name, Collections.emptySet())) {
            verifyAcyclic(dependency, dependencies, visiting, visited);
        }
        visiting.remove(name);
        visited.add(name);
    }

    private static void verifyRequiredTypes(List<ApkAnalysis> members) throws IOException {
        Set<String> provided = new HashSet<>();
        Set<String> required = new HashSet<>();
        for (ApkAnalysis member : members) {
            try (ZipFile zip = new ZipFile(member.file)) {
                Result<byte[]> bytes = ZipEntrySupport.read(zip, zip.getEntry("AndroidManifest.xml"), 4L * 1024 * 1024);
                if (!bytes.isOk()) throw new IOException(bytes.errorMessage());
                Result<XmlDocument> parsed = BinaryXmlReader.parse(bytes.value());
                if (!parsed.isOk()) throw new IOException(parsed.errorMessage());
                addTypes(provided, parsed.value().root.stringAttribute("splitTypes"));
                addTypes(required, parsed.value().root.stringAttribute("requiredSplitTypes"));
            }
        }
        required.removeAll(provided);
        if (!required.isEmpty()) throw new IOException("Missing required split types: " + required);
    }

    private static void addTypes(Set<String> target, String value) {
        if (value != null) for (String type : value.split(",")) {
            if (!type.trim().isEmpty()) target.add(type.trim());
        }
    }

    public static Set<String> signerFingerprints(File apk) throws IOException {
        try {
            ApkVerifier.Result signature = new ApkVerifier.Builder(apk).build().verify();
            if (!signature.isVerified() || signature.getSignerCertificates().isEmpty()) {
                throw new IOException("APK signature is invalid: " + apk.getName());
            }
            Set<String> fingerprints = new HashSet<>();
            for (java.security.cert.X509Certificate signer : signature.getSignerCertificates()) {
                fingerprints.add(Hashing.sha256Hex(signer.getEncoded()));
            }
            return fingerprints;
        } catch (IOException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IOException("Could not verify bundle APK certificate", failure);
        }
    }

    public Result<PatchOutcome> patch(PatcherEngine engine, PatchPlan plan, SigningKeys.Loaded key,
                                      String outputName, File outputDirectory,
                                      PatcherEngine.ProgressListener progress) {
        if (!isBundle()) return engine.patch(plan, base.file, key, outputName, outputDirectory, progress);
        File work = null;
        File partial = null;
        try {
            if (!new File(outputName).getName().equals(outputName) || !outputName.endsWith(".apks")) {
                throw new IOException("Invalid APK set output name");
            }
            work = Files.createTempDirectory(directory.toPath(), "patched-").toFile();
            Result<PatchOutcome> patched = engine.patch(plan, base.file, key, "base.apk", work,
                    (percent, stage) -> report(progress, percent * 3 / 4, stage));
            if (!patched.isOk() || !patched.value().succeeded()) return patched;
            PatchOutcome baseOutcome = patched.value();
            List<File> signed = new ArrayList<>();
            signed.add(baseOutcome.output);
            Set<String> outputSigners = signerFingerprints(baseOutcome.output);
            for (int index = 1; index < members.size(); index++) {
                checkInterrupted();
                ApkAnalysis member = members.get(index);
                if (!member.sha256.equals(hash(member.file, Limits.MAX_APK_FILE_BYTES))) {
                    throw new IOException("Split APK changed after analysis");
                }
                report(progress, 75 + 18 * index / members.size(), "Signing bundle splits");
                File unsigned = new File(work, "unsigned.apk");
                File output = new File(work, "split-" + index + ".apk");
                Result<Void> rewritten = ZipRewriter.rewrite(member.file, unsigned, new ZipRewriter.Policy() {
                    public boolean skip(String name) {
                        String upper = name.toUpperCase(Locale.ROOT);
                        return upper.startsWith("META-INF/") && (upper.endsWith(".SF") || upper.endsWith(".RSA")
                                || upper.endsWith(".DSA") || upper.endsWith(".EC") || upper.equals("META-INF/MANIFEST.MF"));
                    }
                    public byte[] replacement(String name) { return null; }
                    public List<ZipRewriter.NewEntry> additions() { return Collections.emptyList(); }
                    public void onEntry(int processed, int total, String name) { }
                });
                if (!rewritten.isOk()) throw new IOException(rewritten.errorCode() + ": " + rewritten.errorMessage());
                Result<Void> signature = PatcherEngine.sign(unsigned, output, key,
                        member.minSdkVersion == null || member.minSdkVersion < 24);
                unsigned.delete();
                if (!signature.isOk()) throw new IOException(signature.errorMessage());
                if (!signerFingerprints(output).equals(outputSigners)) {
                    throw new IOException("Patched split certificate mismatch");
                }
                Result<ApkStructureCheck.Report> structure = ApkStructureCheck.check(output,
                        base.targetSdkVersion == null ? 0 : base.targetSdkVersion, true);
                if (!structure.isOk() || !structure.value().installable()) throw new IOException("Patched split structure is invalid");
                signed.add(output);
            }
            report(progress, 94, "Packing APK set");
            File archive = new File(work, "result.apks");
            try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(archive))) {
                byte[] buffer = new byte[256 * 1024];
                for (File apk : signed) {
                    checkInterrupted();
                    CRC32 crc = new CRC32();
                    try (InputStream in = new FileInputStream(apk)) {
                        int count;
                        while ((count = in.read(buffer)) != -1) { checkInterrupted(); crc.update(buffer, 0, count); }
                    }
                    ZipEntry entry = new ZipEntry(apk.getName());
                    entry.setMethod(ZipEntry.STORED);
                    entry.setSize(apk.length());
                    entry.setCompressedSize(apk.length());
                    entry.setCrc(crc.getValue());
                    out.putNextEntry(entry);
                    try (InputStream in = new FileInputStream(apk)) {
                        int count;
                        while ((count = in.read(buffer)) != -1) { checkInterrupted(); out.write(buffer, 0, count); }
                    }
                    out.closeEntry();
                    if (outSize(signed) > Limits.MAX_APK_SET_FILE_BYTES) throw new IOException("Patched APK set is too large");
                }
            }
            String sha256 = hash(archive, Limits.MAX_APK_SET_FILE_BYTES);
            if (!outputDirectory.isDirectory() && !outputDirectory.mkdirs()) throw new IOException("Output directory unavailable");
            partial = File.createTempFile(".apkset-", ".part", outputDirectory);
            Files.copy(archive.toPath(), partial.toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (partial.length() != archive.length() || !sha256.equals(hash(partial, Limits.MAX_APK_SET_FILE_BYTES))) {
                throw new IOException("Published APK set failed size/SHA-256 verification");
            }
            checkInterrupted();
            File output = new File(outputDirectory, outputName);
            Files.move(partial.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING);
            PatchOutcome.Builder outcome = PatchOutcome.builder().output(output).sizeBytes(output.length())
                    .sha256(sha256).packageId(baseOutcome.packageId).signatureFingerprint(key.fingerprint)
                    .repatch(baseOutcome.repatch);
            for (String line : baseOutcome.checks) outcome.addCheck(line);
            for (String line : baseOutcome.planText) outcome.addPlan(line);
            for (String line : baseOutcome.manifestDiff) outcome.addManifestDiff(line);
            for (String line : baseOutcome.warnings) outcome.warn(line);
            for (String line : baseOutcome.excludedAbis) outcome.addExcludedAbi(line);
            outcome.addCheck("Base and " + (signed.size() - 1) + " splits verified and signed with the same key");
            outcome.addCheck("Original resource tables and split manifests preserved; install the complete APK set");
            report(progress, 100, "Done");
            return Result.ok(outcome.build());
        } catch (Exception failure) {
            return Result.fail("APK_BUNDLE_PATCH_FAILED", failure.getMessage());
        } finally {
            if (partial != null) partial.delete();
            deleteWorkspace(work);
        }
    }

    private static long outSize(List<File> files) {
        long sum = 0;
        for (File file : files) sum += file.length();
        return sum;
    }

    private static void report(PatcherEngine.ProgressListener progress, int percent, String stage) {
        if (progress != null) progress.onProgress(percent, stage);
    }

    private static String hash(File file, long max) throws IOException {
        try (InputStream input = new FileInputStream(file)) { return Hashing.sha256Hex(input, max); }
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("APK set operation interrupted");
    }

    private static void deleteWorkspace(File directory) {
        if (directory == null) return;
        File[] children = directory.listFiles();
        if (children != null) for (File child : children) {
            if (child.isDirectory()) deleteWorkspace(child);
            else child.delete();
        }
        directory.delete();
    }

    @Override public void close() { deleteWorkspace(directory); }
}

package dev.moduled.manager.update;

import static org.junit.Assert.*;

import dev.moduled.core.JsonWriter;
import dev.moduled.manager.repo.HttpFetcher;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class UpdateClientTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String HASH = "a".repeat(64);

    private Map<String, Object> release(long version, boolean prerelease) {
        Map<String, Object> asset = new LinkedHashMap<>();
        asset.put("name", "tmoduled-manager-" + version + ".apk");
        asset.put("state", "uploaded");
        asset.put("size", 3L);
        asset.put("digest", "sha256:" + HASH);
        asset.put("browser_download_url", "https://github.com/" + UpdateClient.REPOSITORY
                + "/releases/download/v" + version + "/tmoduled-manager-" + version + ".apk");
        Map<String, Object> release = new LinkedHashMap<>();
        release.put("draft", false);
        release.put("prerelease", prerelease);
        release.put("tag_name", "v" + version);
        release.put("body", "Notes");
        release.put("assets", List.of(asset));
        return release;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asset(Map<String, Object> release) {
        return ((List<Map<String, Object>>) release.get("assets")).get(0);
    }

    private UpdateClient.Release select(Map<String, Object> release) throws IOException {
        return UpdateClient.select(JsonWriter.writeValue(List.of(release)), 5);
    }

    @Test public void choosesHighestStableNumericVersionRegardlessOfApiOrder() throws Exception {
        String json = JsonWriter.writeValue(List.of(release(7, false), release(10, true), release(9, false)));
        UpdateClient.Release selected = UpdateClient.select(json, 6);
        assertEquals(9, selected.versionCode);
        assertEquals("v9", selected.versionName);
        assertEquals(HASH, selected.sha256);
        assertNull(UpdateClient.select(json, 10));
    }

    @Test public void ignoresDraftsOldVersionsAndUnrelatedTestApks() throws Exception {
        Map<String, Object> draft = release(20, false);
        draft.put("draft", true);
        Map<String, Object> testBuild = release(21, true);
        asset(testBuild).put("name", "debug-manager-debug.apk");
        assertNull(UpdateClient.select(JsonWriter.writeValue(List.of(draft, testBuild, release(5, false))), 5));
        assertNull(UpdateClient.select("[]", 5));
    }

    @Test public void ignoresIncompleteOversizedAndUnhashedAssets() throws Exception {
        for (Map.Entry<String, Object> mutation : Map.<String, Object>of(
                "digest", "sha256:bad", "size", UpdateClient.MAX_APK_BYTES + 1,
                "state", "new", "name", "tmoduled-manager-9999999999.apk").entrySet()) {
            Map<String, Object> release = release(6, false);
            asset(release).put(mutation.getKey(), mutation.getValue());
            assertNull(select(release));
        }
        Map<String, Object> missingHash = release(6, false);
        asset(missingHash).remove("digest");
        assertNull(select(missingHash));
    }

    @Test public void rejectsForeignHostsRepositoriesQueryAndMismatchedAssetNames() throws Exception {
        for (String url : List.of(
                "https://example.com/tmoduled-manager-6.apk",
                "https://github.com/attacker/repo/releases/download/v6/tmoduled-manager-6.apk",
                "https://github.com/" + UpdateClient.REPOSITORY + "/releases/download/v6/tmoduled-manager-6.apk?token=x",
                "https://github.com/" + UpdateClient.REPOSITORY + "/releases/download/v6/tmoduled-manager-7.apk")) {
            Map<String, Object> release = release(6, false);
            asset(release).put("browser_download_url", url);
            assertNull(select(release));
        }
    }

    @Test public void invalidApiDataIsReportedAsCheckFailure() {
        for (String json : List.of("{", "{}", "null", "[1] garbage")) {
            assertThrows(IOException.class, () -> UpdateClient.select(json, 5));
        }
    }

    private final class Transport implements HttpFetcher {
        byte[] data = new byte[]{1, 2, 3};
        boolean fail;
        long requestedLimit;
        @Override public byte[] fetch(String url, long limit, int timeout, int redirects, boolean[] cancel) throws IOException {
            if (fail) throw new IOException("offline");
            assertEquals(UpdateClient.RELEASES_URL, url);
            return data;
        }
        @Override public long fetchToFile(String url, File file, long limit, int timeout, int redirects, boolean[] cancel) throws IOException {
            requestedLimit = limit;
            Files.write(file.toPath(), data);
            if (fail) throw new IOException("connection interrupted");
            return data.length;
        }
    }

    @Test public void checksPublishedApiWithoutCredentialsAndReportsNetworkFailure() throws Exception {
        Transport transport = new Transport();
        transport.data = JsonWriter.writeValue(List.of(release(6, false))).getBytes(StandardCharsets.UTF_8);
        assertEquals(6, new UpdateClient(transport).check(5, new AtomicBoolean()).versionCode);
        transport.fail = true;
        assertThrows(IOException.class, () -> new UpdateClient(transport).check(5, new AtomicBoolean()));
    }

    @Test public void verifiedDownloadUsesExactSizeAndStreamingHash() throws Exception {
        Transport transport = new Transport();
        File reference = temp.newFile();
        Files.write(reference.toPath(), transport.data);
        Map<String, Object> release = release(6, false);
        asset(release).put("digest", "sha256:" + UpdateClient.sha256(reference));
        File folder = temp.newFolder();
        java.util.List<Long> progress = new java.util.ArrayList<>();
        File apk = new UpdateClient(transport).download(select(release), folder, new AtomicBoolean(), progress::add);
        assertEquals(3, transport.requestedLimit);
        assertArrayEquals(transport.data, Files.readAllBytes(apk.toPath()));
        assertEquals(List.of(3L), progress);
    }

    @Test public void corruptTruncatedAndInterruptedDownloadsLeaveNoInstallableFile() throws Exception {
        for (int scenario = 0; scenario < 3; scenario++) {
            Transport transport = new Transport();
            if (scenario == 1) transport.data = new byte[]{1};
            if (scenario == 2) transport.fail = true;
            File folder = temp.newFolder();
            assertThrows(IOException.class, () -> new UpdateClient(transport).download(
                    select(release(6, false)), folder, new AtomicBoolean()));
            assertEquals(0, folder.list().length);
        }
    }

    @Test public void cancellationDoesNotLeaveAnApk() throws Exception {
        Transport transport = new Transport();
        File folder = temp.newFolder();
        assertThrows(IOException.class, () -> new UpdateClient(transport).download(
                select(release(6, false)), folder, new AtomicBoolean(true)));
        assertEquals(0, folder.list().length);
    }

    @Test public void cancellingFromProgressDeletesCompletedButUnverifiedFile() throws Exception {
        Transport transport = new Transport();
        File folder = temp.newFolder();
        AtomicBoolean cancel = new AtomicBoolean();
        assertThrows(IOException.class, () -> new UpdateClient(transport).download(
                select(release(6, false)), folder, cancel, bytes -> cancel.set(true)));
        assertEquals(0, folder.list().length);
    }

    private final class PageTransport implements HttpFetcher {
        String tag = "v1.0.5";
        String canonical = "/" + UpdateClient.REPOSITORY + "/releases/tag/" + tag;
        String download = "https://github.com/" + UpdateClient.REPOSITORY
                + "/releases/download/" + tag + "/tmoduled-manager-11.apk";
        String digest = "sha256:" + HASH;
        String assetsOverride;
        long length = 63_000_123;
        int heads;
        boolean cancelOnApi;
        final java.util.List<String> requests = new java.util.ArrayList<>();

        @Override public byte[] fetch(String url, long limit, int timeout, int redirects, boolean[] cancel) throws IOException {
            throw new AssertionError("Atomic cancellation overload required");
        }

        @Override public long fetchToFile(String url, File file, long limit, int timeout, int redirects, boolean[] cancel) {
            throw new AssertionError("Checking updates must not download an APK");
        }

        @Override public byte[] fetch(String url, long limit, int timeout, int redirects, AtomicBoolean cancel) throws IOException {
            requests.add(url);
            if (url.equals(UpdateClient.RELEASES_URL)) {
                if (cancelOnApi) cancel.set(true);
                throw new IOException("HTTP 403 for GitHub API (rate limit)");
            }
            String body;
            if (url.equals(UpdateClient.LATEST_PAGE_URL)) {
                body = "<meta property='og:url' content='" + canonical + "'>"
                        + "<div class='markdown-body'>Published notes</div>";
            } else if (url.equals("https://github.com/" + UpdateClient.REPOSITORY + "/releases/expanded_assets/" + tag)) {
                body = assetsOverride != null ? assetsOverride : "<ul><li><a href='" + download + "'>tmoduled-manager-11.apk</a>"
                        + "<clipboard-copy value='" + digest + "'></clipboard-copy><span>60.1 MB</span></li></ul>";
            } else throw new AssertionError("Unexpected fallback URL: " + url);
            return body.getBytes(StandardCharsets.UTF_8);
        }

        @Override public long contentLength(String url, int timeout, int redirects, AtomicBoolean cancel) throws IOException {
            assertEquals(download, url);
            heads++;
            if (length < 0) throw new IOException("HEAD is unavailable");
            return length;
        }
    }

    @Test public void api403FallsBackToOfficialReleaseWithExactHeadSizeAndDigest() throws Exception {
        PageTransport transport = new PageTransport();
        UpdateClient.Release release = new UpdateClient(transport).check(10, new AtomicBoolean());
        assertEquals(11, release.versionCode);
        assertEquals(transport.length, release.sizeBytes);
        assertEquals(HASH, release.sha256);
        assertEquals(transport.download, release.downloadUrl);
        assertEquals("Published notes", release.notes);
        assertEquals(3, transport.requests.size());
        assertEquals(1, transport.heads);
    }

    @Test public void pageFallbackCanConfirmCurrentVersionWithoutDownloadingOrHeadRequest() throws Exception {
        PageTransport transport = new PageTransport();
        assertNull(new UpdateClient(transport).check(11, new AtomicBoolean()));
        assertEquals(0, transport.heads);
    }

    @Test public void invalidPageMetadataNeverClaimsAlreadyUpToDate() throws Exception {
        for (int scenario = 0; scenario < 7; scenario++) {
            PageTransport transport = new PageTransport();
            if (scenario == 0) transport.canonical = "https://github.com/attacker/repo/releases/tag/v11";
            if (scenario == 1) transport.digest = "sha256:bad";
            if (scenario == 2) transport.download = transport.download.replace(UpdateClient.REPOSITORY, "attacker/repo");
            if (scenario == 3) transport.assetsOverride = "<p>Markup changed</p>";
            if (scenario == 4) transport.canonical += "-beta";
            if (scenario == 5) transport.assetsOverride = "<li><a href='/foo'>tmoduled-manager-11.apk</a></li>";
            if (scenario == 6) transport.download += "?unexpected=1";
            IOException failure = assertThrows(IOException.class,
                    () -> new UpdateClient(transport).check(11, new AtomicBoolean()));
            assertEquals(1, failure.getSuppressed().length);
            assertTrue(failure.getSuppressed()[0].getMessage().contains("403"));
            assertEquals(0, transport.heads);
        }
    }

    @Test public void fallbackRequiresExactPlausibleSizeAndPreservesApiFailure() {
        for (long size : new long[] {-1, 0, UpdateClient.MAX_APK_BYTES + 1}) {
            PageTransport transport = new PageTransport();
            transport.length = size;
            IOException failure = assertThrows(IOException.class,
                    () -> new UpdateClient(transport).check(10, new AtomicBoolean()));
            assertEquals(1, failure.getSuppressed().length);
        }
    }

    @Test public void cancellationDoesNotStartPageFallback() {
        PageTransport transport = new PageTransport();
        transport.cancelOnApi = true;
        assertThrows(IOException.class, () -> new UpdateClient(transport).check(10, new AtomicBoolean()));
        assertEquals(List.of(UpdateClient.RELEASES_URL), transport.requests);
        assertEquals(0, transport.heads);
    }
}

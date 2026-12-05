package dev.moduled.manager.update;

import dev.moduled.core.JsonParser;
import dev.moduled.manager.repo.HttpFetcher;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/** GitHub's asset digest and numeric APK filename are the release contract. */
public final class UpdateClient {
    public static final String REPOSITORY = "RubCut/TIkTok-Moduled";
    public static final String RELEASES_URL = "https://api.github.com/repos/" + REPOSITORY
            + "/releases?per_page=100";
    public static final String LATEST_PAGE_URL = "https://github.com/" + REPOSITORY + "/releases/latest";
    private static final String TAG_PREFIX = "https://github.com/" + REPOSITORY + "/releases/tag/";
    private static final String ASSETS_PREFIX = "https://github.com/" + REPOSITORY + "/releases/expanded_assets/";
    public static final long MAX_APK_BYTES = 256L * 1024 * 1024;
    private static final String DOWNLOAD_PREFIX = "https://github.com/" + REPOSITORY + "/releases/download/";
    private static final Pattern APK_NAME = Pattern.compile("tmoduled-manager-([1-9][0-9]{0,9})\\.apk");
    private final HttpFetcher fetcher;

    public UpdateClient(HttpFetcher fetcher) {
        this.fetcher = fetcher;
    }

    public Release check(long installedVersion, AtomicBoolean cancel) throws IOException {
        try {
            byte[] bytes = fetcher.fetch(RELEASES_URL, 4L * 1024 * 1024, 15_000, 5, cancel);
            if (cancel.get()) throw new IOException("Update check cancelled");
            return select(new String(bytes, StandardCharsets.UTF_8), installedVersion);
        } catch (IOException apiFailure) {
            if (cancel.get()) throw apiFailure;
            try {
                return checkPublishedPage(installedVersion, cancel);
            } catch (IOException pageFailure) {
                pageFailure.addSuppressed(apiFailure);
                throw pageFailure;
            }
        }
    }

    /** Public latest excludes drafts/prereleases and has no dependency on the REST quota. */
    private Release checkPublishedPage(long installedVersion, AtomicBoolean cancel) throws IOException {
        Document page = Jsoup.parse(fetchText(LATEST_PAGE_URL, cancel), LATEST_PAGE_URL);
        Element canonical = page.selectFirst("meta[property=og:url]");
        String url = canonical == null ? "" : canonical.absUrl("content");
        if (!url.startsWith(TAG_PREFIX)) throw new IOException("Invalid published release page");
        String tag = url.substring(TAG_PREFIX.length());
        if (!tag.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,119}")
                || Pattern.compile("(?i)alpha|beta|preview|rc|nightly|canary").matcher(tag).find()) {
            throw new IOException("Invalid stable release tag");
        }
        Document assets = Jsoup.parse(fetchText(ASSETS_PREFIX + tag, cancel), ASSETS_PREFIX + tag);
        Release newest = null;
        boolean foundManager = false;
        for (Element row : assets.select("li")) {
            Element link = row.selectFirst("a[href]");
            Element digest = row.selectFirst("clipboard-copy[value^=sha256:]");
            if (link == null) continue;
            Matcher name = APK_NAME.matcher(link.text().trim());
            if (!name.matches()) continue;
            String download = link.absUrl("href");
            String hash = digest == null ? "" : digest.attr("value");
            long version = Long.parseLong(name.group(1));
            if (version > Integer.MAX_VALUE || !validDownloadUrl(download)
                    || !download.equals(DOWNLOAD_PREFIX + tag + "/" + link.text().trim())
                    || !hash.matches("sha256:[a-fA-F0-9]{64}")) {
                throw new IOException("Published manager APK metadata is invalid or incomplete");
            }
            foundManager = true;
            if (version <= installedVersion
                    || (newest != null && version <= newest.versionCode)) continue;
            long size = fetcher.contentLength(download, 15_000, 5, cancel);
            if (size <= 0 || size > MAX_APK_BYTES) throw new IOException("Invalid update APK size");
            Element body = page.selectFirst(".markdown-body");
            String notes = body == null ? "" : body.wholeText();
            newest = new Release(version, tag, notes.substring(0, Math.min(4000, notes.length())),
                    download, hash.substring(7).toLowerCase(java.util.Locale.ROOT), size);
        }
        if (cancel.get()) throw new IOException("Update check cancelled");
        // A changed GitHub markup must never be mistaken for 'already up to date'.
        if (!foundManager) {
            throw new IOException("Published manager APK metadata is unavailable");
        }
        return newest;
    }

    private String fetchText(String url, AtomicBoolean cancel) throws IOException {
        if (cancel.get()) throw new IOException("Update check cancelled");
        byte[] bytes = fetcher.fetch(url, 4L * 1024 * 1024, 15_000, 5, cancel);
        if (cancel.get()) throw new IOException("Update check cancelled");
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** Stable published releases only; test/prerelease builds are never offered. */
    public static Release select(String json, long installedVersion) throws IOException {
        try {
            Object parsed = JsonParser.parse(json);
            if (!(parsed instanceof List)) throw new IOException("Invalid GitHub release response");
            Release newest = null;
            for (Object item : (List<?>) parsed) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> release = (Map<?, ?>) item;
                if (!Boolean.FALSE.equals(release.get("draft"))
                        || !Boolean.FALSE.equals(release.get("prerelease"))) continue;
                Object assets = release.get("assets");
                if (!(assets instanceof List)) continue;
                for (Object value : (List<?>) assets) {
                    if (!(value instanceof Map)) continue;
                    Map<?, ?> asset = (Map<?, ?>) value;
                    Matcher name = APK_NAME.matcher(string(asset.get("name")));
                    if (!name.matches() || !"uploaded".equals(asset.get("state"))) continue;
                    long version = Long.parseLong(name.group(1));
                    if (version > Integer.MAX_VALUE || version <= installedVersion
                            || (newest != null && version <= newest.versionCode)) continue;
                    String url = string(asset.get("browser_download_url"));
                    String digest = string(asset.get("digest"));
                    Object size = asset.get("size");
                    if (!validDownloadUrl(url) || !url.endsWith("/" + asset.get("name"))
                            || !digest.matches("sha256:[a-fA-F0-9]{64}")
                            || !(size instanceof Long) || (Long) size <= 0 || (Long) size > MAX_APK_BYTES) continue;
                    String tag = string(release.get("tag_name"));
                    if (tag.isEmpty() || tag.length() > 120) continue;
                    String notes = string(release.get("body"));
                    newest = new Release(version, tag, notes.substring(0, Math.min(4000, notes.length())),
                            url, digest.substring(7).toLowerCase(java.util.Locale.ROOT), (Long) size);
                }
            }
            return newest;
        } catch (IllegalArgumentException | JsonParser.JsonException e) {
            throw new IOException("Invalid GitHub release metadata", e);
        }
    }

    private static String string(Object value) {
        return value instanceof String ? (String) value : "";
    }

    private static boolean validDownloadUrl(String url) {
        try {
            URI uri = URI.create(url);
            return url.startsWith(DOWNLOAD_PREFIX) && uri.getUserInfo() == null
                    && uri.getPort() == -1 && uri.getQuery() == null && uri.getFragment() == null
                    && uri.getRawPath().substring(("/" + REPOSITORY + "/releases/download/").length())
                        .matches("[^/]+/tmoduled-manager-[1-9][0-9]{0,9}\\.apk");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public File download(Release release, File directory, AtomicBoolean cancel) throws IOException {
        return download(release, directory, cancel, null);
    }

    public File download(Release release, File directory, AtomicBoolean cancel,
                         HttpFetcher.ProgressListener progress) throws IOException {
        if (!validDownloadUrl(release.downloadUrl)) throw new IOException("Invalid update URL");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Update directory unavailable");
        File target = File.createTempFile("manager-", ".apk", directory);
        try {
            long written = fetcher.fetchToFile(release.downloadUrl, target, release.sizeBytes,
                    30_000, 5, cancel, progress);
            if (cancel.get()) throw new IOException("Update download cancelled");
            if (written != release.sizeBytes || target.length() != release.sizeBytes
                    || !sha256(target).equals(release.sha256)) {
                throw new IOException("Update APK failed SHA-256 or size verification");
            }
            return target;
        } catch (IOException | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            throw e;
        }
    }

    public static String sha256(File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(file.toPath())) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static final class Release {
        public final long versionCode;
        public final String versionName;
        public final String notes;
        public final String downloadUrl;
        public final String sha256;
        public final long sizeBytes;

        private Release(long versionCode, String versionName, String notes, String downloadUrl,
                        String sha256, long sizeBytes) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.notes = notes;
            this.downloadUrl = downloadUrl;
            this.sha256 = sha256;
            this.sizeBytes = sizeBytes;
        }
    }
}

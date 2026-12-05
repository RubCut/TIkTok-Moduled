package dev.moduled.manager.repo;

import dev.moduled.core.UrlPolicy;
import java.net.URI;

/** Pinned official source. Names, module IDs and similar URL prefixes confer no trust. */
public final class OfficialRepository {
    public static final String BASE_URL = "https://rubcut.github.io/TModuled-OFRepo/";
    public static final String CATALOG_URL = BASE_URL + "catalog.json";
    /** Rich native/browser index; the source identity and trust pin stay CATALOG_URL. */
    public static final String PRESENTATION_URL = BASE_URL + "data/catalog.json";
    public static final String LEGACY_CATALOG_URL = "https://rubcut.github.io/TIkTok-Moduled/catalog.json";

    private OfficialRepository() { }

    public static boolean isOfficial(String url) {
        return CATALOG_URL.equals(url);
    }

    /**
     * Called only for a descriptor URL selected from the validated official catalog,
     * after CatalogClient has validated the descriptor, hash and ZIP. External
     * descriptor/archive URLs are intentional: the reviewed catalog entry delegates
     * ongoing version publication to that approved descriptor URL.
     */
    public static boolean trustsDownload(String catalogUrl, String descriptorUrl,
                                         CatalogClient.DownloadedModule module) {
        if (!isOfficial(catalogUrl) || module == null || module.manifest == null
                || module.descriptor == null || !isApprovedDescriptorUrl(module.manifest.id, descriptorUrl)
                || !isApprovedDownloadUrl(module.manifest.id, module.manifest.versionCode,
                                          module.archiveSha256, module.descriptor.downloadUrl)) return false;
        return module.manifest.id.equals(module.descriptor.manifest.id)
                && module.archiveSha256.equalsIgnoreCase(module.descriptor.archiveSha256);
    }

    private static boolean isApprovedDescriptorUrl(String id, String url) {
        if (!UrlPolicy.isAllowedHttps(url)) return false;
        if ((BASE_URL + "descriptors/" + id + ".json").equals(url)) return true;
        try {
            URI uri = new URI(url);
            return "raw.githubusercontent.com".equalsIgnoreCase(uri.getHost())
                    && uri.getQuery() == null
                    && uri.getPath().matches("/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/(?:[A-Za-z0-9_.-]+/)*module\\.json");
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }

    private static boolean isApprovedDownloadUrl(String id, long versionCode, String hash, String url) {
        if (!UrlPolicy.isAllowedHttps(url) || hash == null || !hash.matches("(?i)[a-f0-9]{64}")) return false;
        String local = BASE_URL + "downloads/" + id + "/" + versionCode + "/" + hash + ".zip";
        if (local.equalsIgnoreCase(url)) return true;
        try {
            URI uri = new URI(url);
            return "github.com".equalsIgnoreCase(uri.getHost()) && uri.getQuery() == null
                    && (uri.getPath().matches("/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/releases/download/[^/]+/[^/]+\\.zip")
                        || uri.getPath().matches("/user-attachments/files/[0-9]+/[^/]+\\.zip"));
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }
}

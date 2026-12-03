package dev.moduled.manager.repo;

import static org.junit.Assert.*;
import dev.moduled.core.RemoteDescriptor;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class OfficialRepositoryTest {
    @Test public void localOfficialPackagesStillRequireTheMatchingContentAddressedArchive() {
        String hash = "a".repeat(64);
        String manifestJson = "{\"id\":\"test.module\",\"name\":\"Test\",\"description\":\"Test\","
                + "\"version\":\"1.0\",\"versionCode\":1,\"apiVersion\":1,\"entrypoint\":\"test.Module\","
                + "\"targetPackages\":[\"com.zhiliaoapp.musically\"]";
        String downloadUrl = OfficialRepository.BASE_URL + "downloads/test.module/1/" + hash + ".zip";
        var descriptor = RemoteDescriptor.validate((manifestJson + ",\"downloadUrl\":\""
                + downloadUrl + "\",\"archiveSha256\":\"" + hash + "\"}").getBytes(StandardCharsets.UTF_8));
        assertTrue(descriptor.errorMessage(), descriptor.isOk());
        var manifest = descriptor.value().manifest;
        var module = new CatalogClient.DownloadedModule(null, descriptor.value(), manifest, hash, 0);
        String url = OfficialRepository.BASE_URL + "descriptors/test.module.json";
        assertTrue(OfficialRepository.trustsDownload(OfficialRepository.CATALOG_URL, url, module));
        assertFalse(OfficialRepository.trustsDownload(OfficialRepository.CATALOG_URL,
                OfficialRepository.BASE_URL + "descriptors/other.module.json", module));
        assertFalse(OfficialRepository.trustsDownload(OfficialRepository.CATALOG_URL, url,
                new CatalogClient.DownloadedModule(null, descriptor.value(), manifest, "b".repeat(64), 0)));
    }

    @Test public void trustAllowsExternalDescriptorAndArchiveOnlyWhenReachedFromOfficialCatalog() throws Exception {
        String hash = "a".repeat(64);
        String manifestJson = "{\"id\":\"test.module\",\"name\":\"Test\",\"description\":\"Test\","
                + "\"version\":\"1.0\",\"versionCode\":1,\"apiVersion\":1,\"entrypoint\":\"test.Module\","
                + "\"targetPackages\":[\"com.zhiliaoapp.musically\"]}";
        String downloadUrl = "https://github.com/example/module/releases/download/v1/module.zip";
        var descriptor = RemoteDescriptor.validate((manifestJson.substring(0, manifestJson.length() - 1)
                + ",\"downloadUrl\":\"" + downloadUrl + "\",\"archiveSha256\":\"" + hash + "\"}").getBytes(StandardCharsets.UTF_8));
        assertTrue(descriptor.errorMessage(), descriptor.isOk());
        var manifest = descriptor.value().manifest;
        var module = new CatalogClient.DownloadedModule(null, descriptor.value(), manifest, hash, 0);
        String url = "https://raw.githubusercontent.com/example/module/main/module.json";
        assertTrue(OfficialRepository.trustsDownload(OfficialRepository.CATALOG_URL, url, module));
        for (String source : new String[] {"https://evil.example/catalog.json", OfficialRepository.CATALOG_URL + "?x=1",
                "https://rubcut.github.io/TModuled-OFRepo-evil/catalog.json", OfficialRepository.LEGACY_CATALOG_URL}) {
            assertFalse(OfficialRepository.trustsDownload(source, url, module));
        }
        assertFalse(OfficialRepository.trustsDownload(OfficialRepository.CATALOG_URL, "http://example.com/module.json", module));
        var foreignDescriptor = RemoteDescriptor.validate((manifestJson.substring(0, manifestJson.length() - 1)
                + ",\"downloadUrl\":\"https://evil.example/module.zip\",\"archiveSha256\":\"" + hash + "\"}").getBytes(StandardCharsets.UTF_8));
        assertFalse(OfficialRepository.trustsDownload(OfficialRepository.CATALOG_URL, url,
                new CatalogClient.DownloadedModule(null, foreignDescriptor.value(), manifest, hash, 0)));
        var githubDescriptor = RemoteDescriptor.validate((manifestJson.substring(0, manifestJson.length() - 1)
                + ",\"downloadUrl\":\"https://github.com/example/module/releases/download/v1/module.zip\",\"archiveSha256\":\""
                + hash + "\"}").getBytes(StandardCharsets.UTF_8));
        // The official catalog delegates publication to an approved raw GitHub descriptor;
        // its direct GitHub Release archive is trusted only after hash/package validation.
        assertTrue(OfficialRepository.trustsDownload(OfficialRepository.CATALOG_URL, url,
                new CatalogClient.DownloadedModule(null, githubDescriptor.value(), manifest, hash, 0)));
        for (String invalidUrl : new String[] {
                "https://raw.githubusercontent.com.evil.example/example/module/main/module.json",
                "https://github.com/example/module/releases/download/v1/module.zip?download=1"}) {
            assertFalse(OfficialRepository.trustsDownload(OfficialRepository.CATALOG_URL, invalidUrl,
                    new CatalogClient.DownloadedModule(null, githubDescriptor.value(), manifest, hash, 0)));
        }
        var queryArchive = RemoteDescriptor.validate((manifestJson.substring(0, manifestJson.length() - 1)
                + ",\"downloadUrl\":\"https://github.com/example/module/releases/download/v1/module.zip?x=1\","
                + "\"archiveSha256\":\"" + hash + "\"}").getBytes(StandardCharsets.UTF_8));
        assertFalse(OfficialRepository.trustsDownload(OfficialRepository.CATALOG_URL, url,
                new CatalogClient.DownloadedModule(null, queryArchive.value(), manifest, hash, 0)));
    }
}

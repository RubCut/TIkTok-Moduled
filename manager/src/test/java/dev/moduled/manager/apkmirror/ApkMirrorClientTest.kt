package dev.moduled.manager.apkmirror

import dev.moduled.manager.repo.HttpFetcher
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

class ApkMirrorClientTest {
    @get:Rule val temporary = TemporaryFolder()
    private val release = MirrorRelease("48.1.3", ApkMirrorClient.LISTING + "tiktok-48-1-3-release/")
    private val variant = MirrorVariant("48.1.3", 2024801030, release.url + "tiktok-48-1-3-android-apk-download/", listOf("arm64-v8a"), 0)
    private val bytes = "verified apk bytes".toByteArray()
    private val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun row(version: String, path: String, title: String = "TikTok $version") =
        """<h5 class="appRowTitle"><a href="${ApkMirrorClient.LISTING}$path-release/">$title</a></h5>"""

    private fun variantRow(code: Long = 2024801030, badge: String = "APK", arch: String = "arm64-v8a + armeabi-v7a",
                           minimum: String = "Android 6.0+", path: String = "tiktok-48-1-3-android-apk-download/") = """
        <div class="table-row"><div class="table-cell"><a href="${release.url}$path">48.1.3</a>
        <span class="apkm-badge">$badge</span><br><span class="colorLightBlack">$code</span></div>
        <div class="table-cell">$arch</div><div class="table-cell">$minimum</div><div class="table-cell">nodpi</div></div>
    """

    private fun metadata(fileHash: String = hash, signer: String = ApkMirrorClient.SIGNER_SHA256,
                         pkg: String = ApkMirrorClient.PACKAGE) = """
        <div class="apk-detail-table">App: TikTok<br>Version: 48.1.3 (2024801030)<br>Package: $pkg<br>
        0.01 MB (${bytes.size} bytes)</div>
        <a class="downloadButton" href="${variant.url}download/?key=session&amp;forcebaseapk=true">Download APK</a>
        <div id="safeDownload"><h4>APK certificate fingerprints</h4>SHA-256: <span>$signer</span>
        <h4>APK file hashes</h4>SHA-256: <span>$fileHash</span></div>
    """

    @Test fun stableReleasesAreSortedNumericallyAndOtherProductsAreExcluded() {
        val html = row("48.0.4", "old") + row("49.0.0", "beta", "TikTok 49.0.0 beta") +
            row("48.1.3", "new") + row("99.0", "lite", "TikTok Lite 99.0") +
            """<h5 class="appRowTitle"><a href="https://evil.example/app-release/">TikTok 99.0</a></h5>"""
        assertEquals(listOf("48.1.3", "48.0.4"), ApkMirrorClient.releases(html).map { it.version })
        assertTrue(ApkMirrorClient.compareVersions("48.10.0", "48.9.99") > 0)
    }

    @Test fun standaloneApkIsChosenForDeviceAbiAndMinimumSdk() {
        val html = "<div class='variants-table'>" + variantRow(badge = "BUNDLE", path = "bundle-android-apk-download/") +
            variantRow(arch = "x86_64", path = "x86-android-apk-download/") +
            variantRow(minimum = "Android 16+", path = "new-android-apk-download/") + variantRow() + "</div>"
        val selected = ApkMirrorClient.variants(html, release, listOf("arm64-v8a", "armeabi-v7a"), 35)
        assertEquals(2, selected.size)
        assertEquals(2024801030, selected.first().versionCode)
        assertEquals(variant.url, selected.first().url)
        assertFalse(selected.first().bundle)
        assertTrue(selected.last().bundle)
    }

    @Test fun bundleIsAcceptedWhenCompatibleButUnknownSdkAndWrongAbiAreExcluded() {
        val html = "<div class='variants-table'>" + variantRow(badge = "BUNDLE") +
            variantRow(minimum = "Android 90+") + variantRow(arch = "x86", path = "x86-android-apk-download/") + "</div>"
        val compatible = ApkMirrorClient.variants(html, release, listOf("arm64-v8a"), 35)
        assertEquals(1, compatible.size)
        assertTrue(compatible.single().bundle)
    }

    @Test fun bundleMetadataUsesBundleHashAndFormatCannotChangeDuringResolution() {
        val bundle = variant.copy(bundle = true)
        val html = metadata().replace("Download APK</a>", "Download APK Bundle</a>")
            .replace("APK file hashes", "APKM file hashes")
        val result = ApkMirrorClient.metadata(html, bundle)
        assertEquals(hash, result.sha256)
        assertTrue(result.variant.bundle)
        assertThrows(IOException::class.java) { ApkMirrorClient.metadata(html, variant) }
        assertThrows(IOException::class.java) { ApkMirrorClient.metadata(metadata(), bundle) }
    }

    @Test fun fileHashIsReadAfterFileHashesHeadingRatherThanCertificateFingerprint() {
        val apk = ApkMirrorClient.metadata(metadata(), variant)
        assertEquals(hash, apk.sha256)
        assertNotEquals(ApkMirrorClient.SIGNER_SHA256, apk.sha256)
        assertEquals(bytes.size.toLong(), apk.size)
        assertTrue(apk.downloadPage.contains("key=session&forcebaseapk=true"))
    }

    @Test fun unexpectedPackageCertificateAndMissingFileHashAreRejected() {
        assertThrows(IOException::class.java) { ApkMirrorClient.metadata(metadata(pkg = "com.fake.tiktok"), variant) }
        assertThrows(IOException::class.java) { ApkMirrorClient.metadata(metadata(signer = "a".repeat(64)), variant) }
        assertThrows(IOException::class.java) { ApkMirrorClient.metadata(metadata().replace("APK file hashes", "Other"), variant) }
    }

    @Test fun browserChallengeAndUntrustedLinksFailWithActionableErrors() {
        assertThrows(IOException::class.java) { ApkMirrorClient.releases("<title>Just a moment...</title>") }
        assertThrows(IOException::class.java) { ApkMirrorClient.downloadLink("<a id='download-link' href='https://evil.example/tiktok.apk'>here</a>", variant.url) }
        assertThrows(IOException::class.java) { ApkMirrorClient.downloadLink("<a id='download-link' href='/ad.php'>here</a>", variant.url) }
        assertThrows(IOException::class.java) { ApkMirrorTransport.allowedUri("http://www.apkmirror.com/app", true) }
        assertThrows(IOException::class.java) { ApkMirrorTransport.allowedUri("https://apkmirror.com.evil.example/app", true) }
        assertThrows(IOException::class.java) { ApkMirrorTransport.allowedUri("https://user@www.apkmirror.com/app", true) }
        val cdn = "https://${"a".repeat(32)}.r2.cloudflarestorage.com/downloadprod/tiktok.apk?token=value"
        assertThrows(IOException::class.java) { ApkMirrorTransport.allowedUri(cdn, false) }
        assertEquals("https", ApkMirrorTransport.allowedUri(cdn, true).scheme)
    }

    private inner class Transport : HttpFetcher {
        var corrupt = false
        var cancelAfterWrite = false
        override fun fetch(url: String, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?): ByteArray =
            "<a id='download-link' href='/wp-content/themes/APKMirror/download.php?id=1&amp;key=test'>here</a>".toByteArray()
        override fun fetchToFile(url: String, target: File, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?): Long =
            throw AssertionError("Atomic cancellation overload required")
        override fun fetchToFile(url: String, target: File, maxBytes: Long, timeoutMs: Int, maxRedirects: Int,
                                 cancel: AtomicBoolean, progress: HttpFetcher.ProgressListener?): Long {
            target.writeBytes(if (corrupt) ByteArray(bytes.size) else bytes)
            progress?.onProgress(target.length())
            if (cancelAfterWrite) cancel.set(true)
            return target.length()
        }
    }

    @Test fun completeDownloadChecksExactBytesAndRenamesPartialFile() {
        val transport = Transport()
        val dir = temporary.newFolder()
        val apk = ApkMirrorClient.metadata(metadata(), variant)
        var progress = 0L
        val result = ApkMirrorClient(transport).download(apk, dir, AtomicBoolean(false)) { progress = it }
        assertArrayEquals(bytes, result.readBytes())
        assertEquals(bytes.size.toLong(), progress)
        assertTrue(result.name.endsWith(".apk"))
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test fun hashFailureAndLateCancellationDeletePartialFiles() {
        for (cancel in listOf(false, true)) {
            val transport = Transport().apply { corrupt = !cancel; cancelAfterWrite = cancel }
            val dir = temporary.newFolder()
            assertThrows(IOException::class.java) {
                ApkMirrorClient(transport).download(ApkMirrorClient.metadata(metadata(), variant), dir, AtomicBoolean(false)) { }
            }
            assertTrue(dir.listFiles()!!.isEmpty())
        }
    }
}

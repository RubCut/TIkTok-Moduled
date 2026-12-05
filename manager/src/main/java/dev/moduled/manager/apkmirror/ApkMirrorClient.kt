package dev.moduled.manager.apkmirror

import dev.moduled.core.Limits
import dev.moduled.manager.repo.HttpFetcher
import dev.moduled.manager.update.UpdateClient
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

/** HTML metadata is discovery only. Bytes, package, version and signer are checked separately. */
class ApkMirrorClient(private val transport: HttpFetcher = ApkMirrorTransport()) {
    companion object {
        const val LISTING = "https://www.apkmirror.com/apk/tiktok-pte-ltd/tik-tok-including-musical-ly/"
        const val PACKAGE = "com.zhiliaoapp.musically"
        // Original musical.ly/TikTok signing certificate, also published on APKMirror's variant pages.
        const val SIGNER_SHA256 = "9041803e91bcb814b4b4399fb5c85a91640b755e5e8ba76813814bf4cf2ab5ba"
        private const val MAX_HTML = 4L * 1024 * 1024

        internal fun page(html: String, url: String): Document {
            val document = Jsoup.parse(html, url)
            if (document.title().contains("Just a moment", true) ||
                document.selectFirst("#challenge-running, #cf-challenge-running") != null) {
                throw IOException("APKMirror requires a browser check. Try a VPN or choose an APK file.")
            }
            return document
        }

        internal fun releases(html: String): List<MirrorRelease> {
            val document = page(html, LISTING)
            return document.select(".appRowTitle a[href]").mapNotNull { link ->
                val title = link.text()
                val url = link.absUrl("href")
                if (!url.startsWith(LISTING) || !url.endsWith("-release/") ||
                    Regex("(?i)beta|alpha|preview|lite").containsMatchIn(title)) return@mapNotNull null
                val version = Regex("\\b(\\d+(?:\\.\\d+){1,3})\\s*$").find(title)?.groupValues?.get(1)
                    ?: return@mapNotNull null
                MirrorRelease(version, url)
            }.distinctBy { it.url }.sortedWith { a, b -> compareVersions(b.version, a.version) }
        }

        internal fun variants(html: String, release: MirrorRelease, abis: List<String>, sdk: Int): List<MirrorVariant> {
            val document = page(html, release.url)
            return document.select(".variants-table .table-row").mapNotNull { row ->
                val cells = row.select(".table-cell")
                val bundle = row.select(".apkm-badge").any { it.text().equals("BUNDLE", true) }
                if (cells.size < 4 || (!bundle && row.select(".apkm-badge").none { it.text() == "APK" })) return@mapNotNull null
                val link = cells[0].selectFirst("a[href*=-android-apk-download/]") ?: return@mapNotNull null
                val url = link.absUrl("href")
                if (!url.startsWith(release.url) || URI(url).fragment != null) return@mapNotNull null
                val arches = cells[1].text().replace("arm-v7a", "armeabi-v7a")
                    .split(Regex("\\s*\\+\\s*|\\s*,\\s*")).map { it.trim() }
                val rank = abis.indexOfFirst { it in arches }.takeIf { it >= 0 }
                    ?: if (arches == listOf("universal") || arches == listOf("noarch")) abis.size else return@mapNotNull null
                val minimum = Regex("Android\\s+(\\d+(?:\\.\\d+){0,2}L?)(?=\\+|\\s|$)").find(cells[2].text())
                    ?.groupValues?.get(1)?.let(::androidApi) ?: return@mapNotNull null
                if (minimum > sdk) return@mapNotNull null
                val versionCode = cells[0].select(".colorLightBlack").firstOrNull { it.text().matches(Regex("\\d+")) }
                    ?.text()?.toLongOrNull() ?: return@mapNotNull null
                MirrorVariant(release.version, versionCode, url, arches, rank, bundle)
            }.distinctBy { it.url }.sortedWith(compareBy<MirrorVariant> { it.rank }.thenBy { it.bundle })
        }

        internal fun metadata(html: String, variant: MirrorVariant): MirrorApk {
            val document = page(html, variant.url)
            val details = document.select(".apk-detail-table").text()
            if (!Regex("Package:\\s+${Regex.escape(PACKAGE)}(?:\\s|$)").containsMatchIn(details) ||
                !Regex("Version:\\s+${Regex.escape(variant.version)}\\s+\\(${variant.versionCode}\\)").containsMatchIn(details)) {
                throw IOException("APKMirror returned an unexpected TikTok package or version")
            }
            val bytes = Regex("\\(([\\d,]+) bytes\\)").find(details)?.groupValues?.get(1)
                ?.replace(",", "")?.toLongOrNull() ?: throw IOException("APK size is missing")
            val maxBytes = if (variant.bundle) Limits.MAX_APK_SET_FILE_BYTES else Limits.MAX_APK_FILE_BYTES
            if (bytes <= 0 || bytes > maxBytes) throw IOException("APK exceeds the file size limit")
            val safe = document.selectFirst("#safeDownload") ?: throw IOException("APK hashes are missing")
            val hashes = safe.text().split(Regex("(?i)(?:APK|APKM|bundle) file hashes"), limit = 2).getOrElse(1) { "" }
            val sha256 = Regex("SHA-256:\\s*([a-fA-F0-9]{64})\\b").find(hashes)?.groupValues?.get(1)?.lowercase()
                ?: throw IOException("APK SHA-256 is missing")
            val certificates = safe.text().split(Regex("(?i)(?:APK|APKM|bundle) file hashes"), limit = 2)[0]
            if (!certificates.contains(SIGNER_SHA256, true)) throw IOException("Unknown original TikTok signing certificate")
            val button = document.selectFirst("a.downloadButton[href]") ?: throw IOException("APK download is unavailable")
            if (!button.text().startsWith("Download APK") ||
                button.text().contains("BUNDLE", true) != variant.bundle) {
                throw IOException("APKMirror returned a different package format than selected")
            }
            val download = button.absUrl("href")
            requirePageUrl(download)
            return MirrorApk(variant, download, sha256, bytes)
        }

        internal fun downloadLink(html: String, url: String): String {
            val document = page(html, url)
            val link = document.selectFirst("a#download-link[href]")?.absUrl("href")
                ?: throw IOException("APKMirror did not provide a download link. Try a VPN or download in your browser.")
            requirePageUrl(link)
            if (URI(link).path != "/wp-content/themes/APKMirror/download.php") throw IOException("Unexpected APK download link")
            return link
        }

        private fun requirePageUrl(url: String) {
            val uri = try { URI(url) } catch (error: Exception) { throw IOException("Invalid APKMirror URL", error) }
            if (uri.scheme != "https" || uri.host != "www.apkmirror.com" || uri.userInfo != null ||
                uri.port != -1 || uri.fragment != null) throw IOException("Unexpected APKMirror URL")
        }

        internal fun compareVersions(a: String, b: String): Int {
            val left = a.split('.').map { it.toIntOrNull() ?: 0 }
            val right = b.split('.').map { it.toIntOrNull() ?: 0 }
            for (index in 0 until maxOf(left.size, right.size)) {
                val compared = (left.getOrElse(index) { 0 }).compareTo(right.getOrElse(index) { 0 })
                if (compared != 0) return compared
            }
            return 0
        }

        private fun androidApi(version: String): Int? = mapOf(
            "4.0" to 14, "4.0.3" to 15, "4.1" to 16, "4.2" to 17, "4.3" to 18,
            "4.4" to 19, "5.0" to 21, "5.1" to 22, "6.0" to 23, "7.0" to 24,
            "7.1" to 25, "8.0" to 26, "8.1" to 27, "9.0" to 28, "9" to 28,
            "10" to 29, "11" to 30, "12" to 31, "12L" to 32, "13" to 33,
            "14" to 34, "15" to 35, "16" to 36,
        )[version]
    }

    fun latest(cancel: AtomicBoolean): MirrorRelease = releases(fetchHtml(LISTING, cancel)).firstOrNull()
        ?: throw IOException("No stable TikTok release found on APKMirror")

    fun resolve(abis: List<String>, sdk: Int, cancel: AtomicBoolean): MirrorApk {
        // Do not silently substitute an older release when no compatible APK/set exists.
        val latest = latest(cancel)
        val variant = variants(fetchHtml(latest.url, cancel), latest, abis, sdk).firstOrNull()
            ?: throw IOException("The latest stable TikTok has no compatible APK or bundle for this device. Choose a file instead.")
        return metadata(fetchHtml(variant.url, cancel), variant)
    }

    fun download(apk: MirrorApk, directory: File, cancel: AtomicBoolean, progress: HttpFetcher.ProgressListener): File {
        val url = downloadLink(fetchHtml(apk.downloadPage, cancel), apk.downloadPage)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("APK download directory unavailable")
        val partial = File.createTempFile("tiktok-", if (apk.variant.bundle) ".apkm.part" else ".apk.part", directory)
        try {
            val bytes = transport.fetchToFile(url, partial, apk.size, 30_000, 5, cancel, progress)
            if (cancel.get()) throw IOException("Download cancelled")
            if (bytes != apk.size || partial.length() != apk.size || UpdateClient.sha256(partial) != apk.sha256) {
                throw IOException("Downloaded TikTok APK failed size or SHA-256 verification")
            }
            if (cancel.get()) throw IOException("Download cancelled")
            val target = File(directory, partial.name.removeSuffix(".part"))
            if (!partial.renameTo(target)) throw IOException("Could not finish the APK download")
            return target
        } catch (error: Exception) {
            partial.delete()
            throw error
        }
    }

    private fun fetchHtml(url: String, cancel: AtomicBoolean): String {
        requirePageUrl(url)
        val bytes = transport.fetch(url, MAX_HTML, 20_000, 5, cancel)
        if (cancel.get()) throw IOException("Download cancelled")
        return bytes.toString(Charsets.UTF_8)
    }
}

data class MirrorRelease(val version: String, val url: String)
data class MirrorVariant(val version: String, val versionCode: Long, val url: String, val abis: List<String>, val rank: Int,
                         val bundle: Boolean = false)
data class MirrorApk(val variant: MirrorVariant, val downloadPage: String, val sha256: String, val size: Long)

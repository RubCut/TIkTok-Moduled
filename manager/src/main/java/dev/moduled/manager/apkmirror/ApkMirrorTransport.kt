package dev.moduled.manager.apkmirror

import dev.moduled.manager.repo.HttpFetcher
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/** Cookies belong to this resolution/download session, never to a global CookieHandler. */
class ApkMirrorTransport internal constructor(private val open: (URL) -> HttpURLConnection) : HttpFetcher {
    constructor() : this({ it.openConnection() as HttpURLConnection })

    private val cookies = CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER)
    private var previousPage = ApkMirrorClient.LISTING

    override fun fetch(url: String, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?): ByteArray =
        readPage(url, maxBytes, timeoutMs, maxRedirects) { cancel?.getOrNull(0) == true }

    override fun fetch(url: String, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: AtomicBoolean?): ByteArray =
        readPage(url, maxBytes, timeoutMs, maxRedirects) { cancel?.get() == true }

    private fun readPage(url: String, maxBytes: Long, timeoutMs: Int, maxRedirects: Int,
                         cancelled: () -> Boolean): ByteArray = ByteArrayOutputStream().use { output ->
            copy(url, output, maxBytes, timeoutMs, maxRedirects, cancelled, false, null)
            output.toByteArray()
        }

    override fun fetchToFile(url: String, target: File, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?): Long =
        writeFile(url, target, maxBytes, timeoutMs, maxRedirects, { cancel?.getOrNull(0) == true }, null)

    override fun fetchToFile(url: String, target: File, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: AtomicBoolean?): Long =
        writeFile(url, target, maxBytes, timeoutMs, maxRedirects, { cancel?.get() == true }, null)

    override fun fetchToFile(url: String, target: File, maxBytes: Long, timeoutMs: Int, maxRedirects: Int,
                             cancel: AtomicBoolean?, progress: HttpFetcher.ProgressListener?): Long =
        writeFile(url, target, maxBytes, timeoutMs, maxRedirects, { cancel?.get() == true }, progress)

    private fun writeFile(url: String, target: File, maxBytes: Long, timeoutMs: Int, maxRedirects: Int,
                          cancelled: () -> Boolean, progress: HttpFetcher.ProgressListener?): Long {
        try {
            return FileOutputStream(target).use { output ->
                val count = copy(url, output, maxBytes, timeoutMs, maxRedirects, cancelled, true, progress)
                output.fd.sync()
                count
            }
        } catch (error: Exception) {
            target.delete()
            throw error
        }
    }

    private fun copy(initial: String, output: OutputStream, limit: Long, timeout: Int, redirects: Int,
                     cancelled: () -> Boolean, binary: Boolean, progress: HttpFetcher.ProgressListener?): Long {
        allowedUri(initial, false)
        var current = initial
        var referer = previousPage
        repeat(redirects + 1) {
            checkCancelled(cancelled)
            val uri = allowedUri(current, binary)
            val connection = open(URL(current))
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = timeout
                connection.readTimeout = timeout
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                connection.setRequestProperty("Accept", if (binary) "application/vnd.android.package-archive, application/octet-stream" else "text/html,application/xhtml+xml")
                connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                connection.setRequestProperty("Referer", referer)
                cookies.get(uri, emptyMap()).forEach { (key, values) ->
                    if (values.isNotEmpty()) connection.setRequestProperty(key, values.joinToString("; "))
                }
                val status = connection.responseCode
                cookies.put(uri, connection.headerFields.filterKeys { it != null })
                checkCancelled(cancelled)
                if (status in listOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location") ?: throw IOException("APKMirror redirect has no destination")
                    referer = current
                    current = URL(URL(current), location).toString()
                } else {
                    if (status != 200) throw IOException("APKMirror returned HTTP $status. A VPN or browser check may be required.")
                    val type = connection.contentType.orEmpty().lowercase()
                    if (binary && (type.contains("text/") || type.contains("html"))) throw IOException("APKMirror returned a web page instead of an APK. Try a VPN or browser download.")
                    val expected = connection.contentLengthLong
                    if (expected > limit) throw IOException("APKMirror response exceeds the size limit")
                    var count = 0L
                    var lastProgress = 0L
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            checkCancelled(cancelled)
                            val read = input.read(buffer)
                            checkCancelled(cancelled)
                            if (read < 0) break
                            count += read
                            if (count > limit) throw IOException("APKMirror response exceeds the size limit")
                            output.write(buffer, 0, read)
                            val now = System.nanoTime()
                            if (now - lastProgress >= 250_000_000L) {
                                progress?.onProgress(count)
                                lastProgress = now
                            }
                        }
                    }
                    checkCancelled(cancelled)
                    if (expected >= 0 && count != expected) throw IOException("APKMirror download was interrupted")
                    progress?.onProgress(count)
                    if (!binary) previousPage = current
                    return count
                }
            } finally { connection.disconnect() }
        }
        throw IOException("Too many APKMirror redirects")
    }

    private fun checkCancelled(cancelled: () -> Boolean) {
        if (cancelled() || Thread.currentThread().isInterrupted) throw IOException("Download cancelled")
    }

    companion object {
        internal fun allowedUri(value: String, binary: Boolean): URI {
            val uri = try { URI(value) } catch (error: Exception) { throw IOException("Invalid APKMirror URL", error) }
            val host = uri.host.orEmpty().lowercase()
            val mirror = host == "apkmirror.com" || host.endsWith(".apkmirror.com")
            // APKMirror's signed download CDN. It is accepted only after following the site's binary link.
            val cdn = host.matches(Regex("[a-f0-9]{32}\\.r2\\.cloudflarestorage\\.com"))
            if (value.length > 8192 || uri.scheme != "https" || uri.userInfo != null || uri.port != -1 ||
                uri.fragment != null || (!mirror && !(binary && cdn))) throw IOException("Untrusted APKMirror redirect")
            return uri
        }
    }
}

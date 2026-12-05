package dev.moduled.manager.apkmirror

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkMirrorTransportTest {
    @get:Rule val temporary = TemporaryFolder()
    private val site = "https://www.apkmirror.com"
    private val cdn = "https://${"a".repeat(32)}.r2.cloudflarestorage.com/tiktok.apk?token=test"

    private class Connection(url: URL, private val body: ByteArray = byteArrayOf(1, 2, 3),
                             private val status: Int = 200, private val headers: Map<String, List<String>> = emptyMap(),
                             private val stream: InputStream = ByteArrayInputStream(body)) : HttpURLConnection(url) {
        var disconnected = false
        override fun connect() { }
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getContentLengthLong() = headers["Content-Length"]?.single()?.toLong() ?: body.size.toLong()
        override fun getContentType() = headers["Content-Type"]?.single() ?: "application/vnd.android.package-archive"
        override fun getHeaderFields() = headers
        override fun getHeaderField(name: String) = headers[name]?.firstOrNull()
        override fun getInputStream() = stream
    }

    @Test fun sessionCookiesAndPageRefererFollowTheSiteButCookiesDoNotLeakToCdn() {
        val responses = mutableListOf<Connection>()
        val transport = ApkMirrorTransport { url ->
            Connection(url, headers = when (url.path) {
                "/page" -> mapOf("Set-Cookie" to listOf("session=private; Path=/; Secure"))
                "/binary" -> mapOf("Location" to listOf(cdn))
                else -> emptyMap()
            }, status = if (url.path == "/binary") 302 else 200).also { responses += it }
        }
        transport.fetch("$site/page", 100, 1000, 2, AtomicBoolean())
        val target = temporary.newFile()
        assertEquals(3L, transport.fetchToFile("$site/binary", target, 100, 1000, 2, AtomicBoolean()))
        assertTrue(responses[1].getRequestProperty("Cookie").contains("session=private"))
        assertEquals("$site/page", responses[1].getRequestProperty("Referer"))
        assertNull(responses[2].getRequestProperty("Cookie"))
        assertEquals("$site/binary", responses[2].getRequestProperty("Referer"))
        assertTrue(responses.all { it.disconnected && !it.instanceFollowRedirects })
    }

    @Test fun untrustedRedirectAndRedirectLoopNeverOpenAnUnvalidatedConnection() {
        var connections = 0
        var destination = "http://127.0.0.1/private"
        val transport = ApkMirrorTransport { url ->
            connections++
            Connection(url, status = 302, headers = mapOf("Location" to listOf(destination)))
        }
        val target = temporary.newFile()
        assertThrows(IOException::class.java) { transport.fetchToFile("$site/binary", target, 100, 1000, 3, AtomicBoolean()) }
        assertEquals(1, connections)
        assertFalse(target.exists())
        destination = "/loop"
        connections = 0
        assertThrows(IOException::class.java) { transport.fetch("$site/page", 100, 1000, 2, AtomicBoolean()) }
        assertEquals(3, connections)
        assertThrows(IOException::class.java) { transport.fetchToFile(cdn, target, 100, 1000, 2, AtomicBoolean()) }
        assertEquals(3, connections)
    }

    @Test fun pagesTruncatedBodiesAndOversizeResponsesNeverBecomeApks() {
        for (headers in listOf(
            mapOf("Content-Type" to listOf("text/html")),
            mapOf("Content-Length" to listOf("4")),
            mapOf("Content-Length" to listOf("999")),
        )) {
            val connection = Connection(URL("$site/binary"), headers = headers)
            val transport = ApkMirrorTransport { connection }
            val target = temporary.newFile()
            assertThrows(IOException::class.java) { transport.fetchToFile("$site/binary", target, 10, 1000, 2, AtomicBoolean()) }
            assertFalse(target.exists())
            assertTrue(connection.disconnected)
        }
        val transport = ApkMirrorTransport { Connection(it, ByteArray(20), headers = mapOf("Content-Length" to listOf("-1"))) }
        val target = temporary.newFile()
        assertThrows(IOException::class.java) { transport.fetchToFile("$site/binary", target, 10, 1000, 2, AtomicBoolean()) }
        assertFalse(target.exists())
    }

    @Test fun bothCancellationContractsRemainLiveWhileReadingAndDeleteThePartialFile() {
        for (atomic in listOf(false, true)) {
            val flag = AtomicBoolean()
            val array = booleanArrayOf(false)
            val stream = object : ByteArrayInputStream(ByteArray(20)) {
                override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                    flag.set(true)
                    array[0] = true
                    return super.read(buffer, offset, count)
                }
            }
            val connection = Connection(URL("$site/binary"), ByteArray(20), stream = stream)
            val target = temporary.newFile()
            val transport = ApkMirrorTransport { connection }
            assertThrows(IOException::class.java) {
                if (atomic) transport.fetchToFile("$site/binary", target, 100, 1000, 2, flag)
                else transport.fetchToFile("$site/binary", target, 100, 1000, 2, array)
            }
            assertFalse(target.exists())
            assertTrue(connection.disconnected)
        }
    }
}

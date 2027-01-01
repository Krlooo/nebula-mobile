package io.github.krlooo.nebula.fixtures

import io.github.krlooo.nebula.net.EndpointPolicy
import io.github.krlooo.nebula.net.HttpClientFactory
import io.github.krlooo.nebula.net.NetworkBinding
import io.github.krlooo.nebula.net.TlsTrust
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Dns
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import java.io.Closeable
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** One switchable fault of the fixture providers. */
enum class Fault {
    TRUNCATED_SOURCE, EXTRA_BYTES, WRONG_LENGTH, STALLED_SOURCE, REDIRECT_OFF_ORIGIN,
    RATE_LIMITED, AUTH_ERROR, DESTINATION_HTML, DROP_MID_UPLOAD, DROP_AFTER_UPLOAD,
    MISSING_RECEIPT, LATE_RECEIPT, WRONG_RECEIPT_SIZE, STALLED_UPLOAD,
}

/**
 * AllDebrid, TorBox and 1fichier on loopback with generated files. Test mode and tests only:
 * this file is not compiled into release builds. Every request is checked; see [violations].
 * Construct it off the main thread: it starts a server. [generated] is the test mode library: several files of
 * different sizes, and no request is kept, since every upload body would stay in memory.
 */
class FixtureProviders(val fileSize: Int = 3 * 1024 * 1024, private val generated: Boolean = false) : Closeable {
    @Volatile var fault: Fault? = null
        set(value) {
            field = value
            // An upload that never came must not make this fault cut the first request of the next attempt.
            uploadExpected = false
        }

    /** Lets a test answer a request itself; null falls through to the fixture. */
    @Volatile var respond: ((RecordedRequest) -> MockResponse?)? = null

    val requests = CopyOnWriteArrayList<RecordedRequest>()
    val violations = CopyOnWriteArrayList<String>()

    /** Ids of uploads whose whole body arrived and matched. */
    val completedUploads = CopyOnWriteArrayList<String>()

    private val uploadSizes = HashMap<String, Int>()
    private var targets = 0
    private var receiptQueries = 0
    private var served = ByteArray(0)

    /** True from the answer that names the upload node to its upload: only that request may be cut. */
    @Volatile var uploadExpected = false
        private set

    private val server = MockWebServer()
    private val certificate = HeldCertificate.Builder()
        .apply { HOSTS.forEach { addSubjectAlternativeName(it) } }
        .build()

    val trust: TlsTrust
    val policy: EndpointPolicy
    val binding = NetworkBinding(
        SocketFactory.getDefault(),
        Dns { listOf(InetAddress.getByAddress(it, byteArrayOf(127, 0, 0, 1))) },
    )

    init {
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        trust = TlsTrust(clientTls.sslSocketFactory(), clientTls.trustManager)
        server.useHttps(serverTls.sslSocketFactory())
        server.bodyLimit = (if (generated) GENERATED_SIZES.max() else fileSize) + 8192L
        server.dispatcher = object : Dispatcher() {
            override fun peek(): MockResponse {
                val effect = when (fault) {
                    Fault.DROP_MID_UPLOAD -> SocketEffect.CloseSocket()
                    Fault.STALLED_UPLOAD -> SocketEffect.Stall
                    else -> null
                }
                return if (uploadExpected && effect != null) MockResponse.Builder().onRequestBody(effect).build() else MockResponse()
            }

            override fun dispatch(request: RecordedRequest): MockResponse = handle(request)
        }
        server.start(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0)
        val port = server.port
        policy = EndpointPolicy(port) { it.isLoopbackAddress }
    }

    fun factory(binding: NetworkBinding = this.binding) = HttpClientFactory(binding, policy, trust)

    override fun close() = server.close()

    /** The deterministic bytes of the file with this seed. */
    fun content(seed: Int, size: Int = sizeOf(seed)) = ByteArray(size) { (it * 31 + (it ushr 10) + seed).toByte() }

    private fun sizeOf(seed: Int) = if (generated) GENERATED_SIZES.getOrElse(seed - FIRST_GENERATED) { GENERATED_SIZES[0] } else fileSize

    private fun named(number: Int, otherwise: String) = if (generated) "Archivo generado $number.bin" else otherwise

    private fun links() = if (!generated) {
        """{"link":"$SAVED_LINK","filename":"Prueba - vídeo.mkv","size":$fileSize,"date":1,"host":"fixture"}"""
    } else {
        GENERATED_SIZES.indices.joinToString(",") {
            """{"link":"$SAVED_LINK-$it","filename":"${named(it + 1, "")}","size":${GENERATED_SIZES[it]},"date":1,"host":"fixture"}"""
        }
    }

    private fun url(host: String, path: String) = "https://$host:${server.port}$path"

    @Synchronized
    private fun handle(request: RecordedRequest): MockResponse {
        // The server also queues every request, upload bodies included: nobody reads that queue.
        server.takeRequest(0, TimeUnit.MILLISECONDS)
        if (!generated) requests += request
        val path = request.url.encodedPath
        val host = request.headers["Host"].orEmpty().substringBefore(':')
        // A body cut by a fault or an aborted call: nothing was received.
        val declared = request.headers["Content-Length"]?.toLongOrNull() ?: 0
        if (request.failure != null || request.bodySize < declared) return status(400)
        respond?.invoke(request)?.let { return it }
        if (fault == Fault.RATE_LIMITED) return status(429)
        return when (host) {
            "api.alldebrid.com" -> allDebrid(request, path)
            "api.torbox.app" -> torBox(request, path)
            "api.1fichier.com" -> fichierApi(request, path)
            NODE -> node(request, path)
            ALLDEBRID_CDN, TORBOX_CDN -> download(request, path)
            else -> violation("host")
        }
    }

    private fun allDebrid(request: RecordedRequest, path: String): MockResponse {
        if (request.headers["Authorization"] != "Bearer $ALLDEBRID_KEY") return violation("alldebrid auth")
        if (fault == Fault.AUTH_ERROR) return json("""{"status":"error","error":{"code":"AUTH_BAD_APIKEY"}}""")
        val form = request.body?.utf8().orEmpty()
        val data = when ("${request.method} $path") {
            "GET /v4/user/links" -> """{"links":[${links()}]}"""
            "POST /v4.1/magnet/status" -> {
                if (form != "status=ready") return violation("magnet status form")
                """{"magnets":[{"id":1,"filename":"${if (generated) "Carpeta generada" else "Prueba carpeta"}","size":${sizeOf(2)},"statusCode":4}]}"""
            }
            "POST /v4/magnet/files" -> {
                if (form != "id%5B%5D=1") return violation("magnet files form")
                """{"magnets":[{"id":"1","files":[{"n":"sub","e":[{"n":"${named(4, "clip.bin")}","s":${sizeOf(2)},"l":"$MAGNET_LINK"}]}]}]}"""
            }
            "POST /v4/link/unlock" -> {
                val saved = GENERATED_SIZES.indices.find { generated && form == "link=${encode("$SAVED_LINK-$it")}" }
                val seed = if (saved != null) FIRST_GENERATED + saved else when (form) {
                    "link=${encode(SAVED_LINK)}" -> 1
                    "link=${encode(MAGNET_LINK)}" -> 2
                    else -> return violation("unlock form")
                }
                """{"link":"${url(ALLDEBRID_CDN, "/dl/$seed")}","filename":"Prueba.bin","filesize":${sizeOf(seed)}}"""
            }
            else -> return violation("alldebrid path")
        }
        return json("""{"status":"success","data":$data}""")
    }

    private fun torBox(request: RecordedRequest, path: String): MockResponse {
        val query = request.url
        val link = path == "/v1/api/torrents/requestdl"
        val authorized = if (link) {
            query.queryParameter("token") == TORBOX_TOKEN && request.headers["Authorization"] == null
        } else {
            request.headers["Authorization"] == "Bearer $TORBOX_TOKEN" && query.queryParameter("token") == null
        }
        if (!authorized || request.method != "GET") return violation("torbox auth")
        if (fault == Fault.AUTH_ERROR) return json("""{"success":false,"error":"BAD_TOKEN"}""", 403)
        val data = when (path) {
            "/v1/api/torrents/mylist" ->
                """[{"id":7,"name":"${if (generated) "Torrent generado" else "Prueba torrent"}","size":${sizeOf(3)},"download_finished":true,"download_present":true,
                "files":[{"id":0,"name":"${named(5, "Prueba torrent/sample.bin")}","short_name":"${named(5, "sample.bin")}","size":${sizeOf(3)},"infected":false}]}]"""
            "/v1/api/webdl/mylist", "/v1/api/usenet/mylist" -> "null"
            "/v1/api/torrents/requestdl" -> {
                if (query.queryParameter("torrent_id") != "7" || query.queryParameter("file_id") != "0" ||
                    query.queryParameter("redirect") != "false"
                ) return violation("requestdl query")
                "\"${url(TORBOX_CDN, "/dl/3")}\""
            }
            else -> return violation("torbox path")
        }
        return json("""{"success":true,"error":null,"detail":"ok","data":$data}""")
    }

    private fun fichierApi(request: RecordedRequest, path: String): MockResponse {
        if (request.headers["Authorization"] != "Bearer $FICHIER_KEY") return violation("1fichier auth")
        if (request.headers["Content-Type"] != "application/json") return violation("1fichier content type")
        if (request.method != "GET" || path != "/v1/upload/get_upload_server.cgi") return violation("1fichier path")
        if (fault == Fault.AUTH_ERROR) return status(401)
        uploadExpected = true
        return json("""{"url":"$NODE","id":"fixture${++targets}"}""")
    }

    private fun node(request: RecordedRequest, path: String): MockResponse {
        if (request.headers["Authorization"] != "Bearer $FICHIER_KEY") return violation("node auth")
        return when ("${request.method} $path") {
            "POST /upload.cgi" -> upload(request)
            "GET /end.pl" -> receipt(request)
            else -> violation("node path")
        }
    }

    private fun upload(request: RecordedRequest): MockResponse {
        uploadExpected = false
        val id = request.url.queryParameter("id") ?: return violation("upload id")
        val body = request.body ?: return violation("upload body")
        if (request.headers["Content-Length"]?.toLongOrNull() != request.bodySize || body.size.toLong() != request.bodySize) {
            return violation("upload length")
        }
        val type = request.headers["Content-Type"].orEmpty()
        if (!type.startsWith("multipart/form-data; boundary=")) return violation("upload type")
        val boundary = type.substringAfter("boundary=")
        val headEnd = body.indexOf("\r\n\r\n".encodeToByteArray())
        val tail = "\r\n--$boundary--\r\n".encodeToByteArray()
        if (headEnd < 0) return violation("multipart head")
        val head = body.substring(0, headEnd).utf8()
        if (!head.startsWith("--$boundary\r\n") || "Content-Disposition: form-data; name=\"file[]\"; filename=\"" !in head) {
            return violation("multipart part")
        }
        val start = headEnd + 4
        val end = body.size - tail.size
        if (end - start != served.size || !body.rangeEquals(end, tail, 0, tail.size)) return violation("multipart size")
        if (!body.rangeEquals(start, served, 0, served.size)) return violation("upload bytes")
        if (fault == Fault.DESTINATION_HTML) {
            return MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html>Error</html>").build()
        }
        completedUploads += id
        uploadSizes[id] = served.size
        if (generated) served = ByteArray(0)
        return MockResponse.Builder().code(302).addHeader("Location", "/end.pl?xid=$id")
            .apply { if (fault == Fault.DROP_AFTER_UPLOAD) onResponseStart(SocketEffect.CloseSocket()) }
            .build()
    }

    private fun receipt(request: RecordedRequest): MockResponse {
        if (request.headers["JSON"] != "1") return violation("receipt header")
        val size = uploadSizes[request.url.queryParameter("xid")]
        val late = fault == Fault.LATE_RECEIPT && receiptQueries++ == 0
        if (size == null || late || fault == Fault.MISSING_RECEIPT) return json("""{"incoming":0,"links":[]}""")
        val reported = if (fault == Fault.WRONG_RECEIPT_SIZE) size - 1 else size
        return json(
            """{"incoming":0,"links":[{"download":"https://1fichier.com/?fixture","filename":"fixture.bin",
            "remove":"https://1fichier.com/remove/fixture","size":"$reported","whirlpool":"00"}]}""",
        )
    }

    private fun download(request: RecordedRequest, path: String): MockResponse {
        val credentials = listOf("Authorization", "Cookie", "Referer").any { request.headers[it] != null }
        if (credentials || request.url.queryParameter("token") != null) return violation("credential on download")
        if (request.method != "GET" || request.headers["Accept-Encoding"] != "identity") return violation("download request")
        val seed = path.removePrefix("/dl/").toIntOrNull() ?: return violation("download path")
        if (fault == Fault.REDIRECT_OFF_ORIGIN) {
            return MockResponse.Builder().code(302).addHeader("Location", url("other.debrid.it", path)).build()
        }
        val bytes = content(seed, if (fault == Fault.WRONG_LENGTH) sizeOf(seed) - 1 else sizeOf(seed))
        served = bytes
        val response = MockResponse.Builder()
        if (fault == Fault.EXTRA_BYTES) {
            response.chunkedBody(Buffer().write(bytes).writeByte(0), 64 * 1024).addHeader("Content-Length", bytes.size)
        } else {
            response.body(Buffer().write(bytes))
        }
        if (fault == Fault.TRUNCATED_SOURCE) response.onResponseBody(SocketEffect.CloseSocket())
        if (fault == Fault.STALLED_SOURCE) response.onResponseBody(SocketEffect.Stall)
        return response.build()
    }

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun status(code: Int) = MockResponse.Builder().code(code).build()

    private fun violation(what: String): MockResponse {
        violations += what
        return status(400)
    }

    private fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8")

    companion object {
        const val ALLDEBRID_KEY = "fixture-alldebrid-key"
        const val TORBOX_TOKEN = "fixture-torbox-token"
        const val FICHIER_KEY = "fixture-1fichier-key"
        const val SAVED_LINK = "https://alldebrid.com/f/saved"
        const val MAGNET_LINK = "https://alldebrid.com/f/magnet"
        private const val FIRST_GENERATED = 11
        private val GENERATED_SIZES = listOf(4, 8, 16).map { it * 1024 * 1024 }
        private const val NODE = "up1.1fichier.com"
        private const val ALLDEBRID_CDN = "dl.debrid.it"
        private const val TORBOX_CDN = "cdn.torbox.example"
        private val HOSTS = listOf(
            "api.alldebrid.com", "api.torbox.app", "api.1fichier.com", NODE, ALLDEBRID_CDN, "other.debrid.it", TORBOX_CDN,
        )
    }
}

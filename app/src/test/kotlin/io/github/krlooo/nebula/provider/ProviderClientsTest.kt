package io.github.krlooo.nebula.provider

import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertFalse
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Protocol
import okhttp3.Response
import io.github.krlooo.nebula.fixtures.Fault
import io.github.krlooo.nebula.fixtures.FixtureProviders
import io.github.krlooo.nebula.net.Failure
import io.github.krlooo.nebula.net.TransferException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProviderClientsTest {
    private val fixture = FixtureProviders(1000)
    private val allDebrid = AllDebridClient(fixture.factory(), FixtureProviders.ALLDEBRID_KEY)
    private val torBox = TorBoxClient(fixture.factory(), FixtureProviders.TORBOX_TOKEN)
    private val fichier = OneFichierClient(fixture.factory(), FixtureProviders.FICHIER_KEY)
    private val target = UploadTarget("up1.1fichier.com", "abc123")

    @After
    fun tearDown() {
        assertEquals(emptyList<String>(), fixture.violations.toList())
        fixture.close()
    }

    private fun reply(body: String, code: Int = 200) {
        fixture.respond = { MockResponse.Builder().code(code).body(body).build() }
    }

    private fun replyByPath(bodies: (String) -> String) {
        fixture.respond = { MockResponse.Builder().body(bodies(it.url.encodedPath)).build() }
    }

    private suspend fun failure(block: suspend () -> Unit): Failure {
        try {
            block()
        } catch (e: TransferException) {
            assertNull(e.cause)
            assertEquals(e.failure.name, e.message)
            return e.failure
        }
        throw AssertionError("expected a failure")
    }

    @Test
    fun listsAndResolvesAllFixtureFiles() = runTest {
        val root = allDebrid.browse(null)
        assertEquals(listOf("Prueba - vídeo.mkv"), root.files.map { it.name })
        val inside = allDebrid.browse(root.folders.single().ref)
        assertEquals("sub/clip.bin", inside.files.single().name)
        assertEquals("/dl/2", allDebrid.resolve(inside.files.single().ref).url.encodedPath)

        val items = torBox.browse(null)
        val file = torBox.browse(items.folders.single().ref).files.single()
        assertEquals(SourceRef.TorBox(TorBoxKind.TORRENT, 7, 0), file.ref)
        assertEquals("/dl/3", torBox.resolve(file.ref).url.encodedPath)
    }

    @Test
    fun sourceRefsSurviveTheQueue() {
        for (ref in listOf(SourceRef.AllDebrid("https://host.example/a:b?c=1"), SourceRef.TorBox(TorBoxKind.USENET, 12, 3))) {
            assertEquals(ref, SourceRef.decode(ref.encode()))
        }
        for (bad in listOf("", "ad:", "tb:torrents:1", "tb:other:1:2", "tb:torrents:x:2", "zz:1")) assertNull(bad, SourceRef.decode(bad))
    }

    @Test
    fun parsesDocumentedAllDebridLists() = runTest {
        replyByPath { path ->
            if (path == "/v4/user/links") {
                """{"status":"success","data":{"links":[{"link":"https://example.com/f/1","filename":"a.zip","size":"12","date":1,"host":"h"}]}}"""
            } else {
                """{"status":"success","data":{"magnets":[{"id":56,"filename":"m","size":34,"statusCode":4},{"id":57,"statusCode":1}]}}"""
            }
        }
        val page = allDebrid.browse(null)
        assertEquals(listOf(LibraryFile(SourceRef.AllDebrid("https://example.com/f/1"), "a.zip", 12)), page.files)
        assertEquals(listOf(LibraryFolder(FolderRef("56"), "m", 34)), page.folders)
    }

    @Test
    fun flattensMagnetTreesWithinLimits() = runTest {
        var deep = """{"n":"leaf","s":1,"l":"https://l/deep"}"""
        repeat(40) { deep = """{"n":"d","e":[$deep]}""" }
        reply("""{"status":"success","data":{"magnets":[{"id":"1","files":[$deep,{"n":"ok","s":2,"l":"https://l/ok"}]}]}}""")
        val page = allDebrid.browse(FolderRef("1"))
        assertEquals(listOf("ok"), page.files.map { it.name })
        assertTrue(page.truncated)

        val many = List(10_001) { """{"n":"f$it","s":1,"l":"https://l/$it"}""" }.joinToString(",")
        reply("""{"status":"success","data":{"magnets":[{"id":"1","files":[$many]}]}}""")
        val large = allDebrid.browse(FolderRef("1"))
        assertEquals(10_000, large.files.size)
        assertTrue(large.truncated)
    }

    private suspend fun TestScope.delayed(vararg statuses: Int): ResolvedSource {
        var poll = 0
        replyByPath { path ->
            val data = if (path == "/v4/link/unlock") {
                """{"link":"","filename":"v.mp4","filesize":9,"delayed":77}"""
            } else {
                val status = statuses[minOf(poll++, statuses.size - 1)]
                if (status == 2) """{"status":2,"time_left":0,"link":"https://s.debrid.it/v"}""" else """{"status":$status}"""
            }
            """{"status":"success","data":$data}"""
        }
        return allDebrid.resolve(SourceRef.AllDebrid("https://example.com/f"))
    }

    @Test
    fun delayedLinkIsPolledEveryFiveSeconds() = runTest {
        val source = delayed(1, 1, 2)
        assertEquals("https://s.debrid.it/v", source.url.toString())
        assertEquals(9L, source.size)
        assertEquals(15_000, currentTime)
    }

    @Test
    fun delayedLinkFailsOrGivesUp() = runTest {
        assertEquals(Failure.SOURCE_FAILED, failure { delayed(3) })
        val before = currentTime
        val requests = fixture.requests.size
        assertEquals(Failure.SOURCE_TIMEOUT, failure { delayed(1) })
        assertEquals(300_000, currentTime - before)
        assertEquals(61, fixture.requests.size - requests)
    }

    @Test
    fun streamOnlyLinksAreUnsupported() = runTest {
        reply("""{"status":"success","data":{"link":"","streams":[{"id":"x"}]}}""")
        assertEquals(Failure.UNSUPPORTED_SOURCE, failure { allDebrid.resolve(SourceRef.AllDebrid("https://e/f")) })
    }

    @Test
    fun torBoxHandlesEveryShapeOfData() = runTest {
        val item = """{"id":1,"name":"n","size":5,"download_finished":true,"download_present":true,
            "files":[{"id":2,"name":"d/x","short_name":"x","size":5,"infected":true}]}"""
        replyByPath { path ->
            val data = when (path) {
                "/v1/api/torrents/mylist" -> item
                "/v1/api/webdl/mylist" -> "null"
                else -> """[{"id":3,"name":"unfinished","download_finished":false,"download_present":true},
                    {"id":4,"name":"gone","download_finished":true,"download_present":false}]"""
            }
            """{"success":true,"data":$data}"""
        }
        val root = torBox.browse(null)
        assertEquals(listOf(LibraryFolder(FolderRef("torrents:1"), "n", 5)), root.folders)
        assertEquals(false, root.truncated)
        val file = torBox.browse(root.folders.single().ref).files.single()
        assertEquals("x", file.name)
        assertEquals(false, file.selectable)

        val full = List(1000) { """{"id":$it,"name":"n","download_finished":false}""" }.joinToString(",")
        reply("""{"success":true,"data":[$full]}""")
        assertTrue(torBox.browse(null).truncated)
    }

    @Test
    fun torBoxAsksEachKindForItsOwnLink() = runTest {
        reply("""{"success":true,"data":"https://cdn.example/x"}""")
        for ((kind, parameter) in listOf(TorBoxKind.WEBDL to "web_id", TorBoxKind.USENET to "usenet_id")) {
            torBox.resolve(SourceRef.TorBox(kind, 4, 2))
            val url = fixture.requests.last().url
            assertEquals("/v1/api/${kind.path}/requestdl", url.encodedPath)
            assertEquals("4", url.queryParameter(parameter))
            assertEquals(FixtureProviders.TORBOX_TOKEN, url.queryParameter("token"))
            assertNull(fixture.requests.last().headers["Authorization"])
        }
    }

    @Test
    fun providerErrorsMapToAClosedSet() = runTest {
        reply("""{"status":"error","error":{"code":"LINK_DOWN","message":"secret text"}}""")
        assertEquals(Failure.PROVIDER_ERROR, failure { allDebrid.browse(null) })
        reply("""{"success":false,"error":"DATABASE_ERROR","detail":"secret text"}""", 500)
        assertEquals(Failure.PROVIDER_ERROR, failure { torBox.browse(null) })
        reply("""{"status":"KO","message":"Flood detected"}""")
        assertEquals(Failure.PROVIDER_ERROR, failure { fichier.uploadTarget() })
        reply("<html>")
        assertEquals(Failure.BAD_RESPONSE, failure { torBox.browse(null) })
        fixture.respond = { MockResponse.Builder().code(503).addHeader("Retry-After", "0").build() }
        val before = fixture.requests.size
        assertEquals(Failure.RATE_LIMITED, failure { torBox.browse(null) })
        assertEquals(1, fixture.requests.size - before)
    }

    @Test
    fun authAndRateLimitFaults() = runTest {
        for ((fault, expected) in listOf(Fault.AUTH_ERROR to Failure.CREDENTIAL_REJECTED, Fault.RATE_LIMITED to Failure.RATE_LIMITED)) {
            fixture.fault = fault
            assertEquals(expected, failure { allDebrid.browse(null) })
            assertEquals(expected, failure { torBox.browse(null) })
            assertEquals(expected, failure { fichier.uploadTarget() })
        }
    }

    @Test
    fun aKeyThatCannotBeAHeaderIsRejectedWithoutARequest() = runTest {
        assertEquals(Failure.CREDENTIAL_REJECTED, failure { AllDebridClient(fixture.factory(), "bad\nkey").browse(null) })
        assertEquals(0, fixture.requests.size)
    }

    @Test
    fun apiRedirectsAreNotFollowed() = runTest {
        fixture.respond = { MockResponse.Builder().code(302).addHeader("Location", "/elsewhere").build() }
        assertEquals(Failure.REDIRECT_REJECTED, failure { allDebrid.browse(null) })
        assertEquals(1, fixture.requests.size)
    }

    @Test
    fun responseSizeIsCapped() = runTest {
        reply("""{"url":"up1.1fichier.com","id":"a","pad":"${"x".repeat(256 * 1024)}"}""")
        assertEquals(Failure.RESPONSE_TOO_LARGE, failure { fichier.uploadTarget() })
        reply("""{"success":true,"data":null,"pad":"${"x".repeat(16 * 1024 * 1024)}"}""")
        assertEquals(Failure.RESPONSE_TOO_LARGE, failure { torBox.browse(null) })
    }

    @Test
    fun uploadTargetIsValidated() = runTest {
        reply("""{"url":"up3.1fichier.com","id":"AbC123"}""")
        assertEquals(UploadTarget("up3.1fichier.com", "AbC123"), fichier.uploadTarget())
        for (bad in listOf(
            """{"url":"evil1fichier.com","id":"a"}""", """{"url":"1fichier.com.evil.tld","id":"a"}""",
            """{"url":"evil.tld/x.1fichier.com","id":"a"}""", """{"url":"a@up.1fichier.com","id":"a"}""",
            """{"url":"up.1fichier.com","id":"a&b"}""", """{"url":"up.1fichier.com","id":"${"a".repeat(65)}"}""",
        )) {
            reply(bad)
            assertEquals(bad, Failure.BAD_RESPONSE, failure { fichier.uploadTarget() })
        }
    }

    @Test
    fun receiptNeedsExactlyOneMatchingLink() = runTest {
        fun link(url: String = "https://1fichier.com/?abc", size: String = "5") =
            """{"download":"$url","filename":"f","remove":"r","size":$size,"whirlpool":"w"}"""
        fun links(vararg items: String) = reply("""{"incoming":0,"links":[${items.joinToString(",")}]}""")

        for (size in listOf("5", "\"5\"")) {
            links(link(size = size))
            assertEquals("https://1fichier.com/?abc", fichier.receipt(target, 5).link)
        }
        links()
        assertEquals(Failure.RECEIPT_MISSING, failure { fichier.receipt(target, 5) })
        for (bad in listOf(
            listOf(link(), link()), listOf(link(size = "4")), listOf(link(url = "http://1fichier.com/?a")),
            listOf(link(url = "https://evil1fichier.com/?a")), listOf(link(url = "https://1fichier.com.evil.tld/?a")),
        )) {
            links(*bad.toTypedArray())
            assertEquals(Failure.RECEIPT_INVALID, failure { fichier.receipt(target, 5) })
        }
    }

    @Test
    fun receiptIsOnlyAskedOfA1fichierNode() = runTest {
        assertEquals(Failure.ENDPOINT_REJECTED, failure { fichier.receipt(UploadTarget("evil.tld", "a"), 5) })
        assertEquals(0, fixture.requests.size)
    }

    @Test
    fun fileNamesAreSafeForTheUpload() {
        assertEquals("a_b_c_d_e_f", uploadFileName("a/b\\c\"d'e\nf"))
        assertEquals("file", uploadFileName(""))
        val long = uploadFileName("ñ".repeat(300) + ".mkv")
        assertEquals(200, long.encodeToByteArray().size)
        assertTrue(long.endsWith("ñ.mkv"))
        val emoji = uploadFileName("😀".repeat(100))
        assertEquals("😀".repeat(50), emoji)
        assertEquals(200, uploadFileName("a." + "b".repeat(400)).length)
    }

    @Test
    fun aReceiptAnswerWithoutAListOfLinksIsNotUnderstood() = runTest {
        for (body in listOf("{}", """{"links":null}""", """{"status":"KO"}""", "<html></html>")) {
            reply(body)
            assertEquals(body, Failure.BAD_RESPONSE, failure { fichier.receipt(target, 5) })
        }
    }

    @Test
    fun aFolderThatCannotBeListedIsNotEmpty() = runTest {
        for ((magnets, expected) in listOf(
            "[]" to Failure.BAD_RESPONSE,
            """[{"id":"2","files":[]}]""" to Failure.BAD_RESPONSE,
            """[{"id":"1"}]""" to Failure.BAD_RESPONSE,
            """[{"id":"1","error":{"code":"MAGNET_INVALID_ID"}}]""" to Failure.PROVIDER_ERROR,
        )) {
            reply("""{"status":"success","data":{"magnets":$magnets}}""")
            assertEquals(magnets, expected, failure { allDebrid.browse(FolderRef("1")) })
        }
        reply("""{"status":"success","data":{"magnets":[{"id":1,"files":[]}]}}""")
        assertTrue(allDebrid.browse(FolderRef("1")).files.isEmpty())
    }

    @Test
    fun onlyARedirectToThisUploadsReceiptPageIsAccepted() {
        val call = fichier.uploadCall(target, "f", "x".toRequestBody())
        assertEquals("https", call.request().url.scheme)
        assertEquals(target.host, call.request().url.host)
        assertEquals("/upload.cgi", call.request().url.encodedPath)
        assertEquals(target.id, call.request().url.queryParameter("id"))
        fun accepted(location: String?, code: Int = 302) = fichier.accepted(
            target,
            Response.Builder().request(call.request()).protocol(Protocol.HTTP_1_1).code(code).message("")
                .apply { if (location != null) header("Location", location) }.build(),
        )
        val port = call.request().url.port
        assertTrue(accepted("/end.pl?xid=abc123"))
        assertTrue(accepted("https://up1.1fichier.com:$port/end.pl?xid=abc123"))
        assertFalse(accepted("/end.pl?xid=abc123", code = 200))
        assertFalse(accepted(null))
        assertFalse(accepted("https://up2.1fichier.com:$port/end.pl?xid=abc123"))
        assertFalse(accepted("/other.pl?xid=abc123"))
        assertFalse(accepted("/end.pl?xid=other"))
    }

    @Test
    fun cancellingABlockedCallIsACancellationAtOnce() {
        val release = CountDownLatch(1)
        val asked = CountDownLatch(1)
        fixture.respond = {
            asked.countDown()
            release.await(20, TimeUnit.SECONDS)
            null
        }
        runBlocking {
            var thrown: Throwable? = null
            val watched = launch(Dispatchers.Default) {
                try {
                    fichier.receipt(target, 5)
                } catch (e: Throwable) {
                    thrown = e
                }
            }
            assertTrue(asked.await(5, TimeUnit.SECONDS))
            withTimeout(5_000) { watched.cancelAndJoin() }
            assertTrue("$thrown", thrown is CancellationException)
        }
        release.countDown()
    }
}

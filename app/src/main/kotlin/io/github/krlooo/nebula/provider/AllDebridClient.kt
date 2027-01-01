package io.github.krlooo.nebula.provider

import io.github.krlooo.nebula.net.Failure
import io.github.krlooo.nebula.net.HttpClientFactory
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.net.TransferException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody

private const val READY = 4L
private const val MAX_DEPTH = 32
private const val MAX_NODES = 10_000
private const val POLL_MILLIS = 5_000L
private const val MAX_POLLS = 60

class AllDebridClient(factory: HttpClientFactory, apiKey: String) : LibrarySource {
    private val policy = factory.policy
    private val client = factory.client({ policy.api(Provider.ALLDEBRID, it) }) { it.bearer(apiKey) }

    /** The root has the saved links as files and the ready magnets as folders. */
    override suspend fun browse(folder: FolderRef?): LibraryPage = if (folder == null) root() else magnet(folder)

    override suspend fun resolve(ref: SourceRef): ResolvedSource {
        require(ref is SourceRef.AllDebrid)
        val data = call("v4/link/unlock", form("link", ref.link))
        val name = data["filename"].text
        val size = data["filesize"].number
        val delayed = data["delayed"].text
        val link = when {
            delayed != null -> awaitDelayed(delayed)
            else -> data["link"].text?.takeIf { it.isNotEmpty() }
                ?: throw TransferException(if (data["streams"].items.isEmpty()) Failure.BAD_RESPONSE else Failure.UNSUPPORTED_SOURCE)
        }
        return ResolvedSource(link.toHttpUrlOrNull() ?: badResponse(), name, size)
    }

    private suspend fun awaitDelayed(id: String): String {
        repeat(MAX_POLLS) {
            delay(POLL_MILLIS)
            val data = call("v4/link/delayed", form("id", id))
            when (data["status"].number) {
                1L -> Unit
                2L -> return data["link"].text ?: badResponse()
                3L -> throw TransferException(Failure.SOURCE_FAILED)
                else -> badResponse()
            }
        }
        throw TransferException(Failure.SOURCE_TIMEOUT)
    }

    private suspend fun root(): LibraryPage {
        val links = call("v4/user/links", cap = LIST_CAP)["links"].items.mapNotNull {
            val link = it["link"].text?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            LibraryFile(SourceRef.AllDebrid(link), it["filename"].text ?: return@mapNotNull null, it["size"].number)
        }
        val magnets = call("v4.1/magnet/status", form("status", "ready"), LIST_CAP)["magnets"].items.mapNotNull {
            val id = it["id"].text ?: return@mapNotNull null
            if ((it["statusCode"].number ?: READY) != READY) return@mapNotNull null
            LibraryFolder(FolderRef(id), it["filename"].text ?: id, it["size"].number)
        }
        return LibraryPage(magnets, links)
    }

    private suspend fun magnet(folder: FolderRef): LibraryPage {
        val data = call("v4/magnet/files", form("id[]", folder.id), LIST_CAP)
        val files = mutableListOf<LibraryFile>()
        var nodes = 0
        var truncated = false
        fun walk(children: List<JsonElement>, prefix: String, depth: Int) {
            for (node in children) {
                if (depth > MAX_DEPTH || nodes == MAX_NODES) {
                    truncated = true
                    return
                }
                nodes++
                val name = prefix + (node["n"].text ?: continue)
                val link = node["l"].text
                if (link != null) {
                    files += LibraryFile(SourceRef.AllDebrid(link), name, node["s"].number)
                } else {
                    walk(node["e"].items, "$name/", depth + 1)
                }
            }
        }
        // A folder that cannot be listed is not an empty one.
        val magnet = data["magnets"].items.firstOrNull { it["id"].text == folder.id } ?: badResponse()
        if (magnet["error"] is JsonObject) throw TransferException(Failure.PROVIDER_ERROR)
        walk(magnet["files"] as? JsonArray ?: badResponse(), "", 1)
        return LibraryPage(emptyList(), files, truncated)
    }

    private fun form(name: String, value: String) = FormBody.Builder().add(name, value).build()

    /** Returns the `data` of a successful envelope. */
    private suspend fun call(path: String, body: RequestBody? = null, cap: Long = REPLY_CAP): JsonElement? {
        val url = policy.urlFor(Provider.ALLDEBRID.apiHost).addPathSegments(path).build()
        val request = Request.Builder().url(url).apply { if (body != null) post(body) }.build()
        val reply = client.fetch(request, cap)
        val json = reply.json
        if (reply.successful && json["status"].text == "success") return json["data"]
        val failure = when {
            json["error"]["code"].text?.startsWith("AUTH_") == true -> Failure.CREDENTIAL_REJECTED
            json["status"].text == "error" || !reply.successful -> Failure.PROVIDER_ERROR
            else -> Failure.BAD_RESPONSE
        }
        throw TransferException(failure)
    }
}

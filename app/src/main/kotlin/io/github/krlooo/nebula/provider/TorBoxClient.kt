package io.github.krlooo.nebula.provider

import io.github.krlooo.nebula.net.Failure
import io.github.krlooo.nebula.net.HttpClientFactory
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.net.TransferException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

private const val PAGE = 1000
private val AUTH_ERRORS = setOf("NO_AUTH", "BAD_TOKEN", "AUTH_ERROR")

class TorBoxClient(factory: HttpClientFactory, token: String) : LibrarySource {
    private val policy = factory.policy
    private val client = factory.client({ policy.api(Provider.TORBOX, it) }) { request ->
        // requestdl is documented to take the token in the query; everything else takes the header.
        if (request.url.encodedPath.endsWith("/requestdl")) {
            request.newBuilder().url(request.url.newBuilder().addQueryParameter("token", token).build()).build()
        } else {
            request.bearer(token)
        }
    }

    /** The root has one folder per finished item. Only the first [PAGE] of each kind is listed. */
    override suspend fun browse(folder: FolderRef?): LibraryPage {
        if (folder == null) {
            val folders = mutableListOf<LibraryFolder>()
            var truncated = false
            for (kind in TorBoxKind.entries) {
                val items = list(kind)
                if (items.size >= PAGE) truncated = true
                folders += items.filter(::ready).mapNotNull {
                    val id = it["id"].number ?: return@mapNotNull null
                    LibraryFolder(FolderRef("${kind.path}:$id"), it["name"].text ?: "$id", it["size"].number)
                }
            }
            return LibraryPage(folders, emptyList(), truncated)
        }
        val kind = TorBoxKind.entries.find { it.path == folder.id.substringBefore(':') }
        val id = folder.id.substringAfter(':').toLongOrNull()
        require(kind != null && id != null)
        val items = list(kind)
        val item = items.find { it["id"].number == id && ready(it) }
        val files = item["files"].items.mapNotNull {
            val fileId = it["id"].number ?: return@mapNotNull null
            val name = it["short_name"].text ?: it["name"].text ?: return@mapNotNull null
            LibraryFile(SourceRef.TorBox(kind, id, fileId), name, it["size"].number, selectable = !it["infected"].isTrue)
        }
        return LibraryPage(emptyList(), files, truncated = item == null && items.size >= PAGE)
    }

    override suspend fun resolve(ref: SourceRef): ResolvedSource {
        require(ref is SourceRef.TorBox)
        val url = url("v1/api/${ref.kind.path}/requestdl")
            .addQueryParameter(ref.kind.idParameter, ref.itemId.toString())
            .addQueryParameter("file_id", ref.fileId.toString())
            .addQueryParameter("redirect", "false")
            .build()
        val link = call(url, REPLY_CAP).text?.toHttpUrlOrNull() ?: badResponse()
        return ResolvedSource(link, null, null)
    }

    private fun ready(item: JsonElement) = item["download_finished"].isTrue && item["download_present"].isTrue

    private suspend fun list(kind: TorBoxKind): List<JsonElement> {
        val url = url("v1/api/${kind.path}/mylist")
            .addQueryParameter("bypass_cache", "false")
            .addQueryParameter("offset", "0")
            .addQueryParameter("limit", "$PAGE")
            .build()
        // `data` may be null, one object or an array.
        return when (val data = call(url, LIST_CAP)) {
            is JsonObject -> listOf(data)
            else -> data.items
        }
    }

    private fun url(path: String): HttpUrl.Builder = policy.urlFor(Provider.TORBOX.apiHost).addPathSegments(path)

    private suspend fun call(url: HttpUrl, cap: Long): JsonElement? {
        val reply = client.fetch(Request.Builder().url(url).build(), cap)
        val json = reply.json
        if (reply.successful && json["success"].isTrue) return json["data"]
        val failure = when {
            json["error"].text in AUTH_ERRORS -> Failure.CREDENTIAL_REJECTED
            json["success"].text == "false" || !reply.successful -> Failure.PROVIDER_ERROR
            else -> Failure.BAD_RESPONSE
        }
        throw TransferException(failure)
    }
}

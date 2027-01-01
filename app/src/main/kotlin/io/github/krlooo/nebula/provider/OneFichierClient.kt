package io.github.krlooo.nebula.provider

import io.github.krlooo.nebula.net.Failure
import io.github.krlooo.nebula.net.HttpClientFactory
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.net.TransferException
import kotlinx.serialization.json.JsonArray
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response

/** Where one upload goes. Persist it: it is the only way to ask for the receipt. */
data class UploadTarget(val host: String, val id: String) {
    override fun toString() = "UploadTarget"
}

/** Proof from 1fichier that it holds the whole file. [link] is private. */
class Receipt(val link: String, val name: String, val size: Long)

private const val MAX_NAME_BYTES = 200
private val UPLOAD_ID = Regex("[A-Za-z0-9]{1,64}")

/** A name safe for the multipart part: no separators (1fichier would make folders), at most 200 UTF-8 bytes. */
fun uploadFileName(name: String): String {
    val clean = name.map { if (it in "/\\\"'" || it.isISOControl()) '_' else it }.joinToString("")
    if (clean.isEmpty()) return "file"
    if (clean.utf8Size() <= MAX_NAME_BYTES) return clean
    val dot = clean.lastIndexOf('.')
    val extension = if (dot > 0) clean.substring(dot).takeIf { it.utf8Size() < MAX_NAME_BYTES / 2 }.orEmpty() else ""
    val stem = clean.dropLast(extension.length)
    var end = 0
    var bytes = extension.utf8Size()
    while (end < stem.length) {
        val next = end + Character.charCount(stem.codePointAt(end))
        bytes += stem.substring(end, next).utf8Size()
        if (bytes > MAX_NAME_BYTES) break
        end = next
    }
    return stem.substring(0, end) + extension
}

private fun String.utf8Size() = encodeToByteArray().size

class OneFichierClient(factory: HttpClientFactory, apiKey: String) {
    private val policy = factory.policy
    private val client = factory.client({ policy.api(Provider.ONEFICHIER, it) || policy.uploadNode(it) }) { it.bearer(apiKey) }

    suspend fun uploadTarget(): UploadTarget {
        val url = policy.urlFor(Provider.ONEFICHIER.apiHost).addPathSegments("v1/upload/get_upload_server.cgi").build()
        val request = Request.Builder().url(url).header("Content-Type", "application/json").build()
        val reply = client.fetch(request, REPLY_CAP)
        if (!reply.successful || reply.json["status"].text == "KO") throw TransferException(Failure.PROVIDER_ERROR)
        val json = reply.json
        val target = UploadTarget(json["url"].text ?: badResponse(), json["id"].text ?: badResponse())
        // The node must be a bare host under 1fichier.com.
        if (!UPLOAD_ID.matches(target.id) || nodeUrl(target.host, "upload.cgi") == null) badResponse()
        return target
    }

    /** Asks the upload node what it received. Transfers no file data. */
    suspend fun receipt(target: UploadTarget, expectedSize: Long): Receipt {
        val url = nodeUrl(target.host, "end.pl")?.takeIf { UPLOAD_ID.matches(target.id) }
            ?: throw TransferException(Failure.ENDPOINT_REJECTED)
        val request = Request.Builder().url(url.newBuilder().addQueryParameter("xid", target.id).build()).header("JSON", "1").build()
        val reply = client.fetch(request, REPLY_CAP)
        if (!reply.successful) throw TransferException(Failure.PROVIDER_ERROR)
        val links = reply.json["links"] as? JsonArray ?: badResponse()
        if (links.isEmpty()) throw TransferException(Failure.RECEIPT_MISSING)
        val only = links.singleOrNull()
        val download = only["download"].text
        val host = download?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() }?.host
        if (only["size"].number != expectedSize || host == null || !(host == "1fichier.com" || host.endsWith(".1fichier.com"))) {
            throw TransferException(Failure.RECEIPT_INVALID)
        }
        return Receipt(download, only["filename"].text.orEmpty(), expectedSize)
    }

    internal fun uploadCall(target: UploadTarget, name: String, body: RequestBody): Call {
        val url = nodeUrl(target.host, "upload.cgi") ?: throw TransferException(Failure.ENDPOINT_REJECTED)
        val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("file[]", uploadFileName(name), body).build()
        return client.newCall(Request.Builder().url(url.newBuilder().addQueryParameter("id", target.id).build()).post(form).build())
    }

    /** The documented success: a redirect to the receipt page of this very upload. */
    internal fun accepted(target: UploadTarget, response: Response): Boolean {
        val location = response.header("Location")?.let(response.request.url::resolve) ?: return false
        return response.code == 302 && location.host == target.host && location.encodedPath == "/end.pl" &&
            location.queryParameter("xid") == target.id
    }

    private fun nodeUrl(host: String, path: String): HttpUrl? {
        val url = try {
            policy.urlFor(host).addPathSegment(path).build()
        } catch (_: IllegalArgumentException) {
            return null
        }
        return url.takeIf { it.host == host && policy.uploadNode(it) }
    }
}

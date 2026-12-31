package io.github.krlooo.nebula.provider

import io.github.krlooo.nebula.net.Failure
import io.github.krlooo.nebula.net.TransferException
import io.github.krlooo.nebula.net.cancellableIo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

internal const val LIST_CAP = 16L * 1024 * 1024
internal const val REPLY_CAP = 256L * 1024

/** [json] is null when the body is not JSON. */
internal class ApiReply(val successful: Boolean, val json: JsonElement?)

internal suspend fun OkHttpClient.fetch(request: Request, cap: Long): ApiReply = cancellableIo { calls ->
    calls.track(newCall(request)).execute().use { response ->
        if (response.code in 300..399) throw TransferException(Failure.REDIRECT_REJECTED)
        if (response.code == 401 || response.code == 403) throw TransferException(Failure.CREDENTIAL_REJECTED)
        val source = response.body.source()
        if (source.request(cap + 1)) throw TransferException(Failure.RESPONSE_TOO_LARGE)
        val json = try {
            Json.parseToJsonElement(source.readUtf8())
        } catch (_: IllegalArgumentException) {
            null
        }
        ApiReply(response.isSuccessful, json)
    }
}

/** A header value with control characters would make OkHttp throw something other than an IOException. */
internal fun Request.bearer(key: String): Request {
    if (key.any { it !in '!'..'~' }) throw TransferException(Failure.CREDENTIAL_REJECTED)
    return newBuilder().header("Authorization", "Bearer $key").build()
}

internal fun badResponse(): Nothing = throw TransferException(Failure.BAD_RESPONSE)

internal operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
internal val JsonElement?.items: List<JsonElement> get() = (this as? JsonArray).orEmpty()
internal val JsonElement?.text: String? get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
internal val JsonElement?.number: Long? get() = text?.toLongOrNull()
internal val JsonElement?.isTrue: Boolean get() = text == "true"

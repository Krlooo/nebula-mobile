package io.github.krlooo.nebula.net

import java.io.IOException

/** Everything that can go wrong. Deliberately carries no URL, token, file name or provider text. */
enum class Failure {
    NETWORK,
    ENDPOINT_REJECTED,
    REDIRECT_REJECTED,
    RATE_LIMITED,
    CREDENTIAL_REJECTED,
    PROVIDER_ERROR,
    BAD_RESPONSE,
    RESPONSE_TOO_LARGE,
    UNSUPPORTED_SOURCE,
    SOURCE_FAILED,
    SOURCE_TIMEOUT,
    SIZE_CHANGED,
    TRUNCATED,
    OVERRUN,
    DESTINATION_REJECTED,
    RECEIPT_MISSING,
    RECEIPT_INVALID,
}

/** IOException so that it can cross OkHttp. It never gets a cause. */
class TransferException(val failure: Failure) : IOException(failure.name)

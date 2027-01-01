package io.github.krlooo.nebula.net

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/** Sockets and DNS of the approved android.net.Network, so a transfer cannot move to another one. */
class NetworkBinding(val socketFactory: SocketFactory, val dns: Dns)

/** Extra TLS trust for the debug fixtures. Refused for any policy that can reach the internet. */
class TlsTrust(val socketFactory: SSLSocketFactory, val trustManager: X509TrustManager)

class HttpClientFactory(private val binding: NetworkBinding, val policy: EndpointPolicy, private val trust: TlsTrust? = null) {
    init {
        require(trust == null || !policy.isLive) { "Extra trust is for loopback fixtures only" }
    }

    /** [authorize] adds the credential and only ever sees requests that [allows] accepted. */
    internal fun client(allows: (HttpUrl) -> Boolean, authorize: (Request) -> Request = { it }): OkHttpClient =
        OkHttpClient.Builder()
            // 1fichier documents HTTP/1.1; it also keeps receive windows bounded.
            .protocols(listOf(Protocol.HTTP_1_1))
            .proxy(Proxy.NO_PROXY)
            // Nothing stays connected once a call ends, so a stopped transfer leaves no socket behind.
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .socketFactory(binding.socketFactory)
            .dns(PublicOnlyDns(binding.dns, policy.addressAllowed))
            .apply { if (trust != null) sslSocketFactory(trust.socketFactory, trust.trustManager) }
            .addInterceptor { chain ->
                if (!allows(chain.request().url)) throw TransferException(Failure.ENDPOINT_REJECTED)
                chain.proceed(chain.request())
            }
            // Added after the check, so it never runs for a refused request.
            .addInterceptor { chain -> chain.proceed(authorize(chain.request())) }
            // Thrown below OkHttp's follow-up logic, which would otherwise repeat a 503 with Retry-After: 0.
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (response.code == 429 || response.code == 503) {
                    response.close()
                    throw TransferException(Failure.RATE_LIMITED)
                }
                response
            }
            .build()
}

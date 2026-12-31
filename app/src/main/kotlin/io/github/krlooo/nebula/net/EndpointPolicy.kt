package io.github.krlooo.nebula.net

import okhttp3.Dns
import okhttp3.HttpUrl
import java.net.InetAddress

enum class Provider(val apiHost: String) {
    ALLDEBRID("api.alldebrid.com"),
    TORBOX("api.torbox.app"),
    ONEFICHIER("api.1fichier.com"),
}

fun isPublicAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress
    ) return false
    val bytes = address.address
    val first = bytes[0].toInt() and 0xff
    if (bytes.size == 4) {
        val cgnat = first == 100 && (bytes[1].toInt() and 0xc0) == 64
        return !cgnat && first != 0 && first < 224
    }
    if (first and 0xfe == 0xfc) return false // unique local, fc00::/7
    // IPv4-mapped, IPv4-compatible and NAT64 (64:ff9b::/96) addresses are as public as the IPv4 inside them.
    val embedded = (0 until 10).all { bytes[it].toInt() == 0 } || bytes.copyOf(12).contentEquals(NAT64_PREFIX)
    return !embedded || isPublicAddress(InetAddress.getByAddress(bytes.copyOfRange(12, 16)))
}

private val NAT64_PREFIX = byteArrayOf(0, 0x64, 0xff.toByte(), 0x9b.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)

/**
 * Which URLs may be requested. The defaults are the only production values; the two
 * parameters exist so that the debug fixtures can point the same rules at loopback.
 */
class EndpointPolicy(val port: Int = 443, val addressAllowed: (InetAddress) -> Boolean = ::isPublicAddress) {
    /** True when this policy can reach the public internet. */
    val isLive: Boolean get() = addressAllowed(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)))

    fun api(provider: Provider, url: HttpUrl): Boolean = safe(url) && url.host == provider.apiHost

    fun uploadNode(url: HttpUrl): Boolean = safe(url) && url.host.endsWith(".1fichier.com")

    /** Signed download links. They never carry a credential. */
    fun download(provider: Provider, url: HttpUrl): Boolean = safe(url) && when (provider) {
        // The only download hosts in AllDebrid's documentation.
        Provider.ALLDEBRID -> listOf("debrid.it", "alldeb.ovh").any { url.host == it || url.host.endsWith(".$it") }
        // TorBox documents none; PublicOnlyDns still applies.
        Provider.TORBOX -> true
        Provider.ONEFICHIER -> false
    }

    fun urlFor(host: String): HttpUrl.Builder = HttpUrl.Builder().scheme("https").host(host).port(port)

    private fun safe(url: HttpUrl): Boolean {
        val literalIp = ':' in url.host || url.host.all { it.isDigit() || it == '.' }
        return url.isHttps && url.port == port && url.username.isEmpty() && url.password.isEmpty() && !literalIp
    }
}

/** Rejects the whole answer if any address is not allowed. */
class PublicOnlyDns(private val delegate: Dns, private val allowed: (InetAddress) -> Boolean = ::isPublicAddress) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (!addresses.all(allowed)) throw TransferException(Failure.ENDPOINT_REJECTED)
        return addresses
    }
}

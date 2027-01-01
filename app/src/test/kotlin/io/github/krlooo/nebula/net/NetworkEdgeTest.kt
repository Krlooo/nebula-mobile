package io.github.krlooo.nebula.net

import io.github.krlooo.nebula.fixtures.FixtureProviders
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import javax.net.SocketFactory

class NetworkEdgeTest {
    private val policy = EndpointPolicy()

    private fun url(value: String) = value.toHttpUrl()

    @Test
    fun apiOriginsAreExact() {
        assertTrue(policy.api(Provider.ONEFICHIER, url("https://api.1fichier.com/v1")))
        assertTrue(policy.api(Provider.ALLDEBRID, url("https://api.alldebrid.com/v4")))
        for (bad in listOf(
            "http://api.1fichier.com/", "https://api.1fichier.com:8443/", "https://user@api.1fichier.com/",
            "https://:pw@api.1fichier.com/", "https://evil1fichier.com/", "https://api.1fichier.com.evil.tld/",
            "https://api.1fichier.com./", "https://x.api.1fichier.com/", "https://api.alldebrid.com/",
        )) assertFalse(bad, policy.api(Provider.ONEFICHIER, url(bad)))
    }

    @Test
    fun uploadNodeMustBeUnder1fichier() {
        assertTrue(policy.uploadNode(url("https://up2.1fichier.com/upload.cgi")))
        for (bad in listOf(
            "https://1fichier.com/", "https://evil1fichier.com/", "https://1fichier.com.evil.tld/",
            "http://up2.1fichier.com/", "https://up2.1fichier.com:444/", "https://a@up2.1fichier.com/", "https://127.0.0.1/",
        )) assertFalse(bad, policy.uploadNode(url(bad)))
    }

    @Test
    fun downloadHostsFollowTheProvider() {
        for (good in listOf("https://debrid.it/f", "https://s1.debrid.it/f", "https://alldeb.ovh/f", "https://a.b.alldeb.ovh/f")) {
            assertTrue(good, policy.download(Provider.ALLDEBRID, url(good)))
        }
        for (bad in listOf(
            "http://s1.debrid.it/f", "https://evildebrid.it/f", "https://debrid.it.evil.tld/f", "https://example.com/f",
            "https://u:p@s1.debrid.it/f", "https://s1.debrid.it:8443/f",
        )) assertFalse(bad, policy.download(Provider.ALLDEBRID, url(bad)))
        assertTrue(policy.download(Provider.TORBOX, url("https://anything.example/f")))
        for (bad in listOf("http://cdn.example/f", "https://93.184.216.34/f", "https://[2606:4700::1]/f", "https://a@cdn.example/f")) {
            assertFalse(bad, policy.download(Provider.TORBOX, url(bad)))
        }
        assertFalse(policy.download(Provider.ONEFICHIER, url("https://a.1fichier.com/f")))
    }

    @Test
    fun rejectsNonPublicAddresses() {
        for (bad in listOf(
            "127.0.0.1", "0.0.0.0", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.1.1", "100.64.0.1", "100.127.255.255",
            "224.0.0.1", "255.255.255.255", "::1", "::", "fe80::1", "fec0::1", "fc00::1", "fd12::1", "ff02::1",
            "::ffff:127.0.0.1", "::ffff:10.0.0.1", "::7f00:1", "64:ff9b::c0a8:101",
        )) assertFalse(bad, isPublicAddress(InetAddress.getByName(bad)))
        for (good in listOf("1.1.1.1", "100.128.0.1", "172.32.0.1", "2606:4700::1", "64:ff9b::101:101")) {
            assertTrue(good, isPublicAddress(InetAddress.getByName(good)))
        }
    }

    @Test
    fun oneBadAddressRejectsTheWholeDnsAnswer() {
        val dns = PublicOnlyDns(Dns { listOf(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("10.0.0.1")) })
        val error = assertThrows(TransferException::class.java) { dns.lookup("api.1fichier.com") }
        assertEquals(Failure.ENDPOINT_REJECTED, error.failure)
    }

    @Test
    fun aPrivateAnswerFailsTheRequestAsARejectedEndpoint() {
        val dns = Dns { listOf(InetAddress.getByName("192.168.1.1")) }
        val client = HttpClientFactory(NetworkBinding(SocketFactory.getDefault(), dns), policy).client({ true })
        val error = assertThrows(IOException::class.java) {
            client.newCall(Request.Builder().url("https://api.1fichier.com/").build()).execute()
        }
        assertEquals(Failure.ENDPOINT_REJECTED, failureOf(error))
    }

    @Test
    fun productionPolicyIsLiveAndRefusesExtraTrust() {
        assertTrue(policy.isLive)
        FixtureProviders(1).use { fixture ->
            assertFalse(fixture.policy.isLive)
            assertThrows(IllegalArgumentException::class.java) { HttpClientFactory(fixture.binding, policy, fixture.trust) }
        }
    }

    @Test
    fun clientsAreLockedDown() {
        val client = HttpClientFactory(NetworkBinding(SocketFactory.getDefault(), Dns.SYSTEM), policy).client({ true })
        assertEquals(listOf(Protocol.HTTP_1_1), client.protocols)
        assertEquals(Proxy.NO_PROXY, client.proxy)
        assertFalse(client.retryOnConnectionFailure)
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertEquals(null, client.cache)
    }

    @Test
    fun refusedRequestsNeverReachTheNetworkOrGetACredential() {
        var lookups = 0
        var authorized = 0
        val factory = HttpClientFactory(NetworkBinding(SocketFactory.getDefault(), Dns { lookups++; emptyList() }), policy)
        val client = factory.client({ policy.api(Provider.ONEFICHIER, it) }) { authorized++; it }
        val error = assertThrows(TransferException::class.java) {
            client.newCall(Request.Builder().url("https://evil1fichier.com/").build()).execute()
        }
        assertEquals(Failure.ENDPOINT_REJECTED, error.failure)
        assertEquals(0, lookups)
        assertEquals(0, authorized)
    }
}

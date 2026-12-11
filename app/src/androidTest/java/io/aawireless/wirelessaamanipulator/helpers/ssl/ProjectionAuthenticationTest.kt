package io.aawireless.wirelessaamanipulator.helpers.ssl

import androidx.test.platform.app.InstrumentationRegistry
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.*
import org.junit.Test

class ProjectionAuthenticationTest {
    private val store = ProjectionPeerStore(InstrumentationRegistry.getInstrumentation().context)
    private val address = UUID.randomUUID().toString()
    private val channel = ProjectionPeerStore.Channel.PROJECTION

    private class Identity(name: String) {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val dn = X500Name("CN=$name")
        val now = System.currentTimeMillis()
        val cert: X509Certificate = JcaX509CertificateConverter().getCertificate(
            JcaX509v3CertificateBuilder(dn, BigInteger(80, SecureRandom()), Date(now - 60_000),
                Date(now + 86_400_000), dn, keys.public)
                .build(JcaContentSignerBuilder("SHA256withRSA").build(keys.private)))
        val keyStore: KeyStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("test", keys.private, "aa".toCharArray(), arrayOf(cert))
        }
    }

    /** A byte only reaches the server after both sides complete mutual TLS. */
    private fun connects(server: SSLContext, client: SSLContext): Boolean {
        val loopback = InetAddress.getLoopbackAddress()
        val executor = Executors.newSingleThreadExecutor()
        try {
            (server.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket).use { listener ->
                listener.needClientAuth = true
                listener.enabledProtocols = arrayOf("TLSv1.2")
                listener.soTimeout = 5_000
                val received = executor.submit<Boolean> {
                    try {
                        (listener.accept() as SSLSocket).use {
                            it.soTimeout = 5_000
                            it.startHandshake()
                            it.inputStream.read() == 17
                        }
                    } catch (_: java.io.IOException) { false }
                }
                try {
                    (client.socketFactory.createSocket(loopback, listener.localPort) as SSLSocket).use {
                        it.soTimeout = 5_000
                        it.enabledProtocols = arrayOf("TLSv1.2")
                        it.startHandshake()
                        it.outputStream.write(17)
                        it.outputStream.flush()
                    }
                } catch (_: java.io.IOException) { /* The server can reject the client certificate. */ }
                return received.get(7, TimeUnit.SECONDS)
            }
        } finally { executor.shutdownNow() }
    }

    @Test fun mutualTlsRequiresTheReviewedLeafForThisBondAndRole() {
        val phone = Identity("test-phone")
        val car = Identity("test-car")
        val other = Identity("test-car") // same subject, different key and certificate
        var bonded = true
        val carTrust = ProjectionPeerTrust.headUnit(store, address, channel) { bonded }
        val key = ProjectionPeerStore.key(address, channel)
        val fingerprint = ProjectionPeerTrust.fingerprint(car.cert)
        fun server() = sslEngineBuilder.context(phone.keyStore, carTrust)
        fun client(id: Identity) = sslEngineBuilder.context(id.keyStore, ProjectionPeerTrust.localPhone(phone.cert))

        assertFalse(connects(server(), client(car)))
        assertFalse(store.approve(key, ProjectionPeerTrust.fingerprint(other.cert)))
        assertTrue(store.approve(key, fingerprint))
        assertTrue(connects(server(), client(car)))
        assertFalse(connects(server(), client(other)))
        assertFalse(store.approve(key, ProjectionPeerTrust.fingerprint(other.cert)))
        assertTrue(connects(server(), client(car)))
        val anonymous = SSLContext.getInstance("TLSv1.2").apply {
            init(emptyArray(), arrayOf(ProjectionPeerTrust.localPhone(phone.cert)), null)
        }
        assertFalse(connects(server(), anonymous))
        bonded = false
        assertFalse(connects(server(), client(car)))
        bonded = true
        val otherChannel = ProjectionPeerTrust.headUnit(store, address, ProjectionPeerStore.Channel.WIRELESS_SETUP) { true }
        assertFalse(connects(sslEngineBuilder.context(phone.keyStore, otherChannel), client(car)))
        val otherCar = ProjectionPeerTrust.headUnit(store, address + "-other", channel) { true }
        assertFalse(connects(sslEngineBuilder.context(phone.keyStore, otherCar), client(car)))
        assertFalse(connects(server(), sslEngineBuilder.context(car.keyStore, ProjectionPeerTrust.localPhone(other.cert))))
        store.forget(key, fingerprint)
        assertFalse(connects(server(), client(car)))
    }
}

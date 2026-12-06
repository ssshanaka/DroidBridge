package com.example.network

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * Generates and caches a local self-signed RSA X.509 certificate in PKCS12 format
 * so the embedded WebSocket server can optionally serve wss:// over LAN without external dependencies.
 */
object LocalTlsHelper {

    private const val CERT_FILE_NAME = "droidbridge_local_tls.p12"
    private val STORE_PASS = "droidbridge-local".toCharArray()

    fun getOrCreateServerSslContext(context: Context): SSLContext {
        val file = File(context.filesDir, CERT_FILE_NAME)
        val keyStore = KeyStore.getInstance("PKCS12")

        if (file.exists()) {
            val loaded = runCatching {
                file.inputStream().use { keyStore.load(it, STORE_PASS) }
                true
            }.getOrDefault(false)
            if (loaded && keyStore.containsAlias("droidbridge")) {
                return buildSslContext(keyStore)
            }
        }

        val keyPairGen = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }
        val keyPair = keyPairGen.generateKeyPair()
        val cert = generateSelfSignedX509(keyPair.public.encoded, keyPair.private)

        keyStore.load(null, null)
        keyStore.setKeyEntry("droidbridge", keyPair.private, STORE_PASS, arrayOf(cert))
        file.outputStream().use { keyStore.store(it, STORE_PASS) }

        return buildSslContext(keyStore)
    }

    private fun buildSslContext(keyStore: KeyStore): SSLContext {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, STORE_PASS)
        return SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, SecureRandom())
        }
    }

    private fun generateSelfSignedX509(
        subjectPublicKeyInfoDer: ByteArray,
        privateKey: PrivateKey
    ): X509Certificate {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 86_400_000L)
        val notAfter = Date(now + 365L * 86_400_000L * 3)
        val serial = BigInteger(64, SecureRandom()).abs().max(BigInteger.ONE)

        val sha256WithRsaOid = derOid(byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B))
        val sigAlgId = derSeq(sha256WithRsaOid, byteArrayOf(0x05, 0x00))

        val cnOid = derOid(byteArrayOf(0x55, 0x04, 0x03))
        val rdn = derSet(derSeq(cnOid, derUtf8("DroidBridge Local")))
        val name = derSeq(rdn)

        val validity = derSeq(derUtcTime(notBefore), derUtcTime(notAfter))
        val version = derContextExplicit(0, derInteger(BigInteger.valueOf(2)))

        val tbsCertificate = derSeq(
            version,
            derInteger(serial),
            sigAlgId,
            name,
            validity,
            name,
            subjectPublicKeyInfoDer
        )

        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(privateKey)
            update(tbsCertificate)
        }.sign()

        val fullCert = derSeq(
            tbsCertificate,
            sigAlgId,
            derBitString(signature)
        )

        val factory = CertificateFactory.getInstance("X.509")
        return factory.generateCertificate(ByteArrayInputStream(fullCert)) as X509Certificate
    }

    private fun derSeq(vararg items: ByteArray): ByteArray = wrapTag(0x30, concat(*items))
    private fun derSet(vararg items: ByteArray): ByteArray = wrapTag(0x31, concat(*items))
    private fun derOid(encodedOid: ByteArray): ByteArray = wrapTag(0x06, encodedOid)
    private fun derUtf8(value: String): ByteArray = wrapTag(0x0C, value.toByteArray(StandardCharsets.UTF_8))
    private fun derInteger(value: BigInteger): ByteArray = wrapTag(0x02, value.toByteArray())
    private fun derContextExplicit(tagNum: Int, inner: ByteArray): ByteArray = wrapTag(0xA0 or tagNum, inner)

    private fun derBitString(bytes: ByteArray): ByteArray {
        val withUnused = ByteArray(bytes.size + 1)
        withUnused[0] = 0x00
        System.arraycopy(bytes, 0, withUnused, 1, bytes.size)
        return wrapTag(0x03, withUnused)
    }

    private fun derUtcTime(date: Date): ByteArray {
        val fmt = java.text.SimpleDateFormat("yyMMddHHmmss'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        return wrapTag(0x17, fmt.format(date).toByteArray(StandardCharsets.US_ASCII))
    }

    private fun wrapTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        if (len < 128) {
            out.write(len)
        } else {
            val lenBytes = mutableListOf<Byte>()
            var rem = len
            while (rem > 0) {
                lenBytes.add(0, (rem and 0xFF).toByte())
                rem = rem ushr 8
            }
            out.write(0x80 or lenBytes.size)
            lenBytes.forEach { out.write(it.toInt()) }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun concat(vararg arrays: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        arrays.forEach { out.write(it) }
        return out.toByteArray()
    }
}

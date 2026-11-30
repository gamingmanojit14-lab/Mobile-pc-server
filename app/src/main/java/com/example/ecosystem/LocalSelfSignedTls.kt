package com.example.ecosystem

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocketFactory

/**
 * Pure-JDK ASN.1 DER X.509 v3 self-signed certificate generator so the embedded LAN Wireless Camera
 * Server serves real HTTPS + WSS (required by mobile browser getUserMedia() Secure Context rules)
 * without external BouncyCastle dependencies.
 */
object LocalSelfSignedTls {

    data class TlsMaterial(
        val sslContext: SSLContext,
        val serverSocketFactory: SSLServerSocketFactory,
        val certificate: X509Certificate,
        val sha256Fingerprint: String
    )

    fun createForLanHost(lanIp: String): TlsMaterial {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val keyPair = kpg.generateKeyPair()
        val cert = buildSelfSignedX509Certificate(keyPair, lanIp)

        val password = "loopcast-local".toCharArray()
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("loopcast-cam", keyPair.private, password, arrayOf(cert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, password)
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, SecureRandom())
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        val fp = digest.joinToString(":") { "%02X".format(it) }
        return TlsMaterial(
            sslContext = sslContext,
            serverSocketFactory = sslContext.serverSocketFactory,
            certificate = cert,
            sha256Fingerprint = fp
        )
    }

    internal fun buildSelfSignedX509Certificate(keyPair: KeyPair, lanIp: String): X509Certificate {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 60_000L)
        val notAfter = Date(now + 30L * 86_400_000L) // 30 days
        val serial = BigInteger(63, SecureRandom()).abs().add(BigInteger.ONE)

        val sigAlgId = derSequence(
            derOid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)), // sha256WithRSAEncryption
            derNull()
        )
        val subject = derSequence(
            derSet(
                derSequence(
                    derOid(intArrayOf(2, 5, 4, 3)), // CN
                    derUtf8String("LoopCast Wireless Studio")
                )
            )
        )
        val validity = derSequence(
            derUtcTime(notBefore),
            derUtcTime(notAfter)
        )
        val sanExt = buildSanExtension(lanIp)
        val bcExt = buildBasicConstraintsExtension()
        val extensions = derExplicit(
            tag = 3,
            content = derSequence(bcExt, sanExt)
        )
        val tbsCertificate = derSequence(
            derExplicit(0, derInteger(BigInteger.valueOf(2))), // v3
            derInteger(serial),
            sigAlgId,
            subject,
            validity,
            subject,
            keyPair.public.encoded,
            extensions
        )

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keyPair.private)
        signer.update(tbsCertificate)
        val signatureBytes = signer.sign()

        val certBytes = derSequence(
            tbsCertificate,
            sigAlgId,
            derBitString(signatureBytes)
        )
        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate
    }

    private fun buildBasicConstraintsExtension(): ByteArray {
        val value = derSequence() // cA = false default
        return derSequence(
            derOid(intArrayOf(2, 5, 29, 19)), // basicConstraints
            derOctetString(value)
        )
    }

    private fun buildSanExtension(lanIp: String): ByteArray {
        val names = mutableListOf<ByteArray>()
        names += derContextPrimitive(2, "localhost".toByteArray(Charsets.US_ASCII)) // dNSName
        runCatching { InetAddress.getByName("127.0.0.1").address }.getOrNull()?.let {
            names += derContextPrimitive(7, it) // iPAddress
        }
        runCatching { InetAddress.getByName(lanIp).address }.getOrNull()?.let {
            names += derContextPrimitive(7, it)
        }
        val sanSeq = derSequence(*names.toTypedArray())
        return derSequence(
            derOid(intArrayOf(2, 5, 29, 17)), // subjectAltName
            derOctetString(sanSeq)
        )
    }

    private fun derSequence(vararg items: ByteArray): ByteArray = derTag(0x30, concat(*items))
    private fun derSet(vararg items: ByteArray): ByteArray = derTag(0x31, concat(*items))
    private fun derExplicit(tag: Int, content: ByteArray): ByteArray = derTag(0xA0 or tag, content)
    private fun derContextPrimitive(tag: Int, content: ByteArray): ByteArray = derTag(0x80 or tag, content)
    private fun derOctetString(bytes: ByteArray): ByteArray = derTag(0x04, bytes)
    private fun derUtf8String(text: String): ByteArray = derTag(0x0C, text.toByteArray(Charsets.UTF_8))
    private fun derNull(): ByteArray = byteArrayOf(0x05, 0x00)
    private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

    private fun derBitString(bytes: ByteArray): ByteArray {
        val prefixed = ByteArray(bytes.size + 1)
        prefixed[0] = 0x00
        System.arraycopy(bytes, 0, prefixed, 1, bytes.size)
        return derTag(0x03, prefixed)
    }

    private fun derUtcTime(date: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return derTag(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
    }

    private fun derOid(arc: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arc[0] * 40 + arc[1])
        for (i in 2 until arc.size) {
            var v = arc[i]
            val stack = IntArray(6)
            var len = 0
            do {
                stack[len++] = v and 0x7F
                v = v ushr 7
            } while (v > 0)
            for (j in len - 1 downTo 0) {
                var b = stack[j]
                if (j > 0) b = b or 0x80
                out.write(b)
            }
        }
        return derTag(0x06, out.toByteArray())
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len <= 0xFF -> {
                out.write(0x81)
                out.write(len)
            }
            len <= 0xFFFF -> {
                out.write(0x82)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x83)
                out.write((len ushr 16) and 0xFF)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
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

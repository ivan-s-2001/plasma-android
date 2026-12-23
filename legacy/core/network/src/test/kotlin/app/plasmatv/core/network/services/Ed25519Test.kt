package app.plasmatv.core.network.services

import java.security.KeyPairGenerator
import java.security.Signature
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class Ed25519Test {
    /** RFC 8032 SPKI prefix for Ed25519; the raw 32-byte key follows it. */
    private val spki = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)

    private fun rawPublicKey(pair: java.security.KeyPair): ByteArray {
        val encoded = pair.public.encoded // X.509 SubjectPublicKeyInfo DER for Ed25519
        assertTrue("unexpected SPKI header", encoded.copyOfRange(0, spki.size).contentEquals(spki))
        return encoded.copyOfRange(spki.size, spki.size + 32)
    }

    private fun sign(message: ByteArray, pair: java.security.KeyPair): ByteArray {
        val sig = Signature.getInstance("Ed25519")
        sig.initSign(pair.private)
        sig.update(message)
        return sig.sign()
    }

    @Test fun `verifies a JDK signature of a throwaway key pair`() {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val message = "plasma services manifest".toByteArray()
        assertTrue(Ed25519.verify(message, sign(message, pair), rawPublicKey(pair)))
    }

    @Test fun `rejects a tampered message`() {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val message = "plasma services manifest".toByteArray()
        val signature = sign(message, pair)
        val tampered = message.copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertFalse(Ed25519.verify(tampered, signature, rawPublicKey(pair)))
    }

    @Test fun `rejects a tampered signature`() {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val message = "plasma services manifest".toByteArray()
        val signature = sign(message, pair)
        val tampered = signature.copyOf().also { it[10] = (it[10] + 1).toByte() }
        assertFalse(Ed25519.verify(message, tampered, rawPublicKey(pair)))
    }

    @Test fun `rejects another key pair`() {
        val a = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val b = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val message = "plasma services manifest".toByteArray()
        assertFalse(Ed25519.verify(message, sign(message, a), rawPublicKey(b)))
    }

    @Test fun `rejects malformed inputs without throwing`() {
        assertFalse(Ed25519.verify("x".toByteArray(), ByteArray(10), ByteArray(32)))
        assertFalse(Ed25519.verify("x".toByteArray(), ByteArray(64), ByteArray(10)))
        assertFalse(Ed25519.verify("x".toByteArray(), ByteArray(64), ByteArray(32)))
    }

    /** Cross-check against the committed OpenSSL-signed manifest with the embedded public key. */
    @Test fun `verifies the committed OpenSSL signed manifest`() {
        val root = locateRepoRoot() ?: return // not run from the repo layout; skipped
        val manifest = File(root, "services/services.json")
        val signature = File(root, "services/services.json.sig")
        if (!manifest.isFile || !signature.isFile) return
        val publicKey = java.util.Base64.getDecoder().decode("isu4RawkF39IlJL5JbPivCobspvhe4FAOsO6J1RtOBA=")
        val sig = java.util.Base64.getDecoder().decode(signature.readText().trim())
        assertTrue("committed manifest must verify with the embedded key", Ed25519.verify(manifest.readBytes(), sig, publicKey))
        val tampered = manifest.readBytes().copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertFalse("a tampered manifest must not verify", Ed25519.verify(tampered, sig, publicKey))
    }

    private fun locateRepoRoot(): File? {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "services/services.json").isFile) return dir
            dir = dir.parentFile
        }
        return null
    }
}
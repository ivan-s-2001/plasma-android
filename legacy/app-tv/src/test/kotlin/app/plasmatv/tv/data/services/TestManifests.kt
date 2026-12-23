package app.plasmatv.tv.data.services

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature

/** Throwaway Ed25519 key pair and manifest builder for tests; never the real key. */
internal object TestManifests {
    private val spki = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)

    fun keyPair(): KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    fun rawPublicKey(pair: KeyPair): ByteArray {
        val encoded = pair.public.encoded
        return encoded.copyOfRange(spki.size, spki.size + 32)
    }

    fun sign(message: ByteArray, pair: KeyPair): ByteArray {
        val sig = Signature.getInstance("Ed25519")
        sig.initSign(pair.private)
        sig.update(message)
        return sig.sign()
    }

    /** A minimal verified manifest issued at [issuedIso]; signed with [pair]. */
    fun signed(issuedIso: String, pair: KeyPair, apiHost: String = "api.example"): Pair<ByteArray, ByteArray> {
        val json = """
            {"schema":1,"issued":"$issuedIso",
             "tmdbApi":[{"id":"$apiHost","url":"https://$apiHost/3/"}],
             "tmdbImage":[{"id":"img.example","url":"https://img.example/t/p/"}],
             "jacred":[{"id":"jac.example","name":"jac","url":"https://jac.example/","group":"A","enabled":true,"position":0}]}
        """.trimIndent().toByteArray()
        return json to sign(json, pair)
    }
}

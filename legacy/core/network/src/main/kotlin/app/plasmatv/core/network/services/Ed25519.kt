package app.plasmatv.core.network.services

import java.security.MessageDigest
import java.math.BigInteger

/**
 * Minimal Ed25519 signature verification (RFC 8032 §5.1), pure JVM with no native Ed25519
 * provider: Android `Signature("Ed25519")` needs API 33 while the app targets minSdk 28.
 * Verification only — the app never signs. Cross-checked against JDK-produced signatures and the
 * committed OpenSSL-signed manifest in [app.plasmatv.core.network.services.Ed25519Test].
 */
object Ed25519 {
    private val p = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val m255 = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.ONE)
    private val l = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    /** Curve constant d = -121665/121666 mod p (RFC 8032 §5.1). */
    private val d = BigInteger("121665").multiply(BigInteger("121666").modInverse(p)).negate().mod(p)
    /** sqrt(-1) mod p: 2^((p-1)/4), since p ≡ 5 (mod 8) makes Legendre(2) = -1. */
    private val sqrtM1 = BigInteger.valueOf(2).modPow(p.subtract(BigInteger.ONE).shiftRight(2), p)
    private val baseX = BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202")
    private val baseY = BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960")

    private data class Point(val x: BigInteger, val y: BigInteger)

    private val identity = Point(BigInteger.ZERO, BigInteger.ONE)

    private fun BigInteger.modMul(other: BigInteger): BigInteger = multiply(other).mod(p)

    /** Chord formula; valid for doubling too (denominators are non-zero on the curve). */
    private fun add(a: Point, b: Point): Point {
        val t = d.modMul(a.x).modMul(b.x).modMul(a.y).modMul(b.y)
        val x = a.x.modMul(b.y).add(a.y.modMul(b.x)).mod(p).modMul(BigInteger.ONE.add(t).mod(p).modInverse(p)).mod(p)
        val y = a.x.modMul(b.x).add(a.y.modMul(b.y)).mod(p).modMul(BigInteger.ONE.subtract(t).mod(p).modInverse(p)).mod(p)
        return Point(x, y)
    }

    private fun negate(a: Point): Point = Point(p.subtract(a.x).mod(p), a.y)

    /** Double-and-add scalar multiplication over the affine group. */
    private fun scalarMult(s: BigInteger, base: Point): Point {
        var result = identity
        var addend = base
        var n = s.mod(l)
        while (n.signum() > 0) {
            if (n.testBit(0)) result = add(result, addend)
            addend = add(addend, addend)
            n = n.shiftRight(1)
        }
        return result
    }

    /** Decode a 32-byte compressed point (RFC 8032 §5.1.3); null when it is not on the curve. */
    private fun decodePoint(bytes: ByteArray): Point? {
        if (bytes.size != 32) return null
        var y = BigInteger.ZERO
        for (i in 31 downTo 0) y = y.shiftLeft(8).or(BigInteger.valueOf((bytes[i].toInt() and 0xFF).toLong()))
        val sign = (bytes[31].toInt() shr 7) and 1
        y = y.and(m255).mod(p)
        val yy = y.modMul(y)
        val u = yy.subtract(BigInteger.ONE).mod(p)
        val right = u.modMul(d.modMul(yy).add(BigInteger.ONE).mod(p).modInverse(p)).mod(p)
        var x = right.modPow(p.add(BigInteger.valueOf(3)).shiftRight(3), p)
        if (x.modMul(x).mod(p) != right) {
            x = x.modMul(sqrtM1).mod(p)
            if (x.modMul(x).mod(p) != right) return null
        }
        if (x.signum() == 0 && sign == 1) return null
        if (x.testBit(0) != (sign == 1)) x = p.subtract(x).mod(p)
        return Point(x, y)
    }

    private fun encodePoint(point: Point): ByteArray {
        val out = ByteArray(32)
        var y = point.y
        for (i in 0 until 32) {
            out[i] = y.and(BigInteger.valueOf(0xFF)).toByte()
            y = y.shiftRight(8)
        }
        if (point.x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    private fun littleEndian(bytes: ByteArray, from: Int, to: Int): BigInteger {
        var value = BigInteger.ZERO
        for (i in to downTo from) value = value.shiftLeft(8).or(BigInteger.valueOf((bytes[i].toInt() and 0xFF).toLong()))
        return value
    }

    /**
     * True when [signature] (raw 64 bytes) is a valid Ed25519 signature of [message] under the
     * 32-byte compressed public key [publicKey]. Never throws: a malformed input is a failed check.
     */
    fun verify(message: ByteArray, signature: ByteArray, publicKey: ByteArray): Boolean = runCatching {
        if (signature.size != 64 || publicKey.size != 32) return false
        val s = littleEndian(signature, 32, 63)
        // s = 0 gives [S]B = identity, a degenerate scalar that can coincide with a malformed R.
        if (s.signum() == 0 || s >= l) return false
        val point = decodePoint(publicKey) ?: return false
        val sha = MessageDigest.getInstance("SHA-512")
        sha.update(signature, 0, 32)
        sha.update(publicKey)
        sha.update(message)
        val digest = sha.digest()
        val k = littleEndian(digest, 0, digest.size - 1).mod(l)
        val expected = add(scalarMult(s, Point(baseX, baseY)), negate(scalarMult(k, point)))
        encodePoint(expected).contentEquals(signature.copyOfRange(0, 32))
    }.getOrDefault(false)
}